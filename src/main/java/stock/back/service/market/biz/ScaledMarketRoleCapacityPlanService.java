package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketRoleCapacityPlanRequest;
import stock.back.service.market.vo.ScaledMarketRoleCapacityPlanResponse;
import stock.back.service.market.vo.ScaledMarketRoleCapacityScheduleRequest;

@Service
public class ScaledMarketRoleCapacityPlanService {

    private static final String ROLE_CAPACITY = "MARKET_ROLE_CAPACITY";
    private static final int EXPECTED_INSTITUTION_PORTFOLIO_COUNT = 4;
    private static final BigDecimal ONE = new BigDecimal("1.000000");
    private static final BigDecimal MAX_LP_LOSS_NAV_RATE =
            new BigDecimal("0.1000000000");
    private static final BigDecimal DIVERSIFIED_SYMBOL_LIMIT =
            new BigDecimal("0.300000");
    private static final BigDecimal WEIGHT_UNIT =
            new BigDecimal("0.000001");
    private static final BigDecimal AUTO_MAX_ORDER_DAILY_VOLUME_RATE =
            new BigDecimal("0.120000");
    private static final BigDecimal TARGET_INSTITUTION_GROSS_PARTICIPATION_RATE =
            new BigDecimal("0.200000");
    private static final BigDecimal MINIMUM_INSTITUTION_BUY_PARTICIPATION_RATE =
            new BigDecimal("0.050000");
    private static final BigDecimal MINIMUM_INSTITUTION_SELL_PARTICIPATION_RATE =
            new BigDecimal("0.050000");

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;

    public ScaledMarketRoleCapacityPlanService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketRoleCapacityPlanResponse createDraft(
            long contractVersion,
            ScaledMarketRoleCapacityPlanRequest request,
            String createdBy
    ) {
        validateCreateRequest(contractVersion, request);
        String reason = normalizeReason(request.changeReason());
        String actor = normalizeActor(createdBy);
        marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market role-capacity draft"
        );

        Contract contract = lockDraftContract(contractVersion);
        requireNoOpenRoleCapacityPlan();
        PricePlan pricePlan = lockPricePlan(
                request.priceCapitalRebasePlanId(),
                contract
        );
        long sourceStateVersion = lockAndReadStateVersion();
        if (!"APPLIED".equals(pricePlan.status())
                && sourceStateVersion != pricePlan.sourceStateVersion()) {
            throw StockException.conflict(
                    "Price-capital source state changed before role-capacity "
                            + "planning"
            );
        }
        List<Target> targets = lockTargets(contract);
        requirePricePlanTargets(pricePlan, targets);
        requireNoMarketBlockers(targets);
        requireNoScheduledRolePolicies(targets);

        List<AutoMarketCapacityPlan> autoMarketPlans =
                buildAutoMarketCapacityPlans(
                        targets,
                        lockAutoMarketSources(targets)
                );
        List<LiquiditySource> liquiditySources =
                lockLiquiditySources(
                        pricePlan.planId(),
                        contract.contractVersion(),
                        contract.baselineCloseRunId(),
                        targets
                );
        List<LiquidityPlan> liquidityPlans =
                buildLiquidityPlans(targets, liquiditySources);
        List<InstitutionPortfolio> portfolios =
                lockInstitutionPortfolios();
        List<InstitutionMandate> existingMandates =
                lockInstitutionMandates(portfolios);
        List<InstitutionPlan> institutionPlans =
                buildInstitutionPlans(
                        targets,
                        portfolios,
                        existingMandates
                );

        LocalDateTime createdAt = simulationClockService
                .currentSnapshot()
                .simulationDateTime();
        long planId = insertPlan(
                contract,
                pricePlan,
                sourceStateVersion,
                reason,
                actor,
                createdAt
        );
        insertRoleCapacityHeader(
                planId,
                pricePlan.planId(),
                liquidityPlans.size(),
                autoMarketPlans.size(),
                portfolios.size(),
                institutionPlans.size(),
                createdAt
        );
        insertAutoMarketPlans(planId, autoMarketPlans, createdAt);
        insertLiquidityPlans(planId, liquidityPlans, createdAt);
        insertInstitutionPlans(planId, institutionPlans, createdAt);
        requirePersistedReconciliation(
                planId,
                contract,
                liquidityPlans.size(),
                autoMarketPlans.size(),
                portfolios.size(),
                institutionPlans.size()
        );
        return getPlan(planId);
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketRoleCapacityPlanResponse schedule(
            long planId,
            ScaledMarketRoleCapacityScheduleRequest request,
            String scheduledBy
    ) {
        if (planId <= 0L
                || request == null
                || request.effectiveBusinessDate() == null) {
            throw StockException.badRequest(
                    "Role-capacity plan id and effective business date are "
                            + "required"
            );
        }
        String actor = normalizeActor(scheduledBy);
        LocalDate permittedBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "scaled-market role-capacity schedule"
                );
        if (!permittedBusinessDate.equals(
                request.effectiveBusinessDate()
        )) {
            throw StockException.conflict(
                    "Role-capacity plan must be scheduled for the prepared "
                            + "business date: " + permittedBusinessDate
            );
        }
        SchedulePlan plan = lockSchedulablePlan(planId);
        if (plan.sourceStateVersion()
                != request.expectedSourceStateVersion()) {
            throw StockException.conflict(
                    "Role-capacity source state version is stale"
            );
        }
        if (lockAndReadStateVersion() != plan.sourceStateVersion()) {
            throw StockException.conflict(
                    "Market business state changed after role-capacity draft "
                            + "creation"
            );
        }
        requirePricePlanScheduled(
                plan.priceCapitalPlanId(),
                plan.contractVersion(),
                permittedBusinessDate
        );
        List<Target> targets = lockTargets(
                lockDraftContract(plan.contractVersion())
        );
        requireNoMarketBlockers(targets);
        requireNoScheduledRolePolicies(targets);
        lockAndValidateAutoMarketSources(plan);
        lockAndValidateLiquiditySources(plan);
        lockAndValidateInstitutionSources(plan);

        LocalDateTime scheduledAt = simulationClockService
                .currentSnapshot()
                .simulationDateTime();
        int updated = jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set effective_business_date = ?,
                       status = 'SCHEDULED',
                       scheduled_at = ?,
                       scheduled_by = ?,
                       failed_at = null,
                       failure_message = null
                 where plan_id = ?
                   and rebase_stage = 'MARKET_ROLE_CAPACITY'
                   and status in ('DRAFT', 'FAILED')
                   and source_state_version = ?
                """,
                permittedBusinessDate,
                scheduledAt,
                actor,
                plan.planId(),
                plan.sourceStateVersion()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Role-capacity plan could not be scheduled: " + planId
            );
        }
        return getPlan(planId);
    }

    @Transactional(
            readOnly = true,
            timeout = 10,
            transactionManager = "pubJdbcTransactionManager"
    )
    public ScaledMarketRoleCapacityPlanResponse getPlan(long planId) {
        if (planId <= 0L) {
            throw StockException.badRequest(
                    "Role-capacity plan id must be positive"
            );
        }
        PlanRow plan = jdbcClient.sql(
                        """
                        select plan.plan_id, plan.contract_version,
                               role_plan.price_capital_plan_id,
                               plan.rebase_stage, plan.status,
                               plan.source_close_run_id,
                               plan.source_business_date,
                               plan.source_state_version,
                               plan.effective_business_date,
                               plan.target_numeric_value,
                               role_plan.target_liquidity_mandate_count,
                               role_plan.target_auto_market_config_count,
                               role_plan.target_institution_portfolio_count,
                               role_plan.target_institution_mandate_count,
                               role_plan.target_institution_gross_participation_rate,
                               role_plan.minimum_institution_buy_participation_rate,
                               role_plan.minimum_institution_sell_participation_rate,
                               plan.change_reason, plan.created_by,
                               plan.created_at, plan.scheduled_at,
                               plan.scheduled_by, plan.applied_at,
                               plan.failed_at, plan.failure_message
                          from stock_scaled_market_rebase_plan plan
                          join stock_scaled_market_role_capacity_plan
                               role_plan
                            on role_plan.plan_id = plan.plan_id
                         where plan.plan_id = :planId
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PlanRow(
                        rs.getLong("plan_id"),
                        rs.getLong("contract_version"),
                        rs.getLong("price_capital_plan_id"),
                        rs.getString("rebase_stage"),
                        rs.getString("status"),
                        rs.getLong("source_close_run_id"),
                        rs.getObject(
                                "source_business_date",
                                LocalDate.class
                        ),
                        rs.getLong("source_state_version"),
                        rs.getObject(
                                "effective_business_date",
                                LocalDate.class
                        ),
                        rs.getBigDecimal("target_numeric_value")
                                .longValueExact(),
                        rs.getInt("target_liquidity_mandate_count"),
                        rs.getInt("target_auto_market_config_count"),
                        rs.getInt(
                                "target_institution_portfolio_count"
                        ),
                        rs.getInt(
                                "target_institution_mandate_count"
                        ),
                        rs.getBigDecimal(
                                "target_institution_gross_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "minimum_institution_buy_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "minimum_institution_sell_participation_rate"
                        ),
                        rs.getString("change_reason"),
                        rs.getString("created_by"),
                        rs.getObject("created_at", LocalDateTime.class),
                        rs.getObject(
                                "scheduled_at",
                                LocalDateTime.class
                        ),
                        rs.getString("scheduled_by"),
                        rs.getObject("applied_at", LocalDateTime.class),
                        rs.getObject("failed_at", LocalDateTime.class),
                        rs.getString("failure_message")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Role-capacity plan not found: " + planId
                ));
        if (!ROLE_CAPACITY.equals(plan.rebaseStage())) {
            throw StockException.conflict(
                    "Rebase plan is not a role-capacity plan: " + planId
            );
        }
        List<ScaledMarketRoleCapacityPlanResponse.AutomaticMarketCapacity>
                automaticMarketConfigs = jdbcClient.sql(
                        """
                        select symbol, source_enabled,
                               source_max_order_quantity,
                               target_max_order_quantity,
                               source_order_ttl_seconds,
                               source_tradable_shares,
                               target_tradable_shares,
                               max_order_float_rate,
                               target_daily_volume
                          from
                            stock_scaled_market_auto_market_capacity_plan
                         where plan_id = :planId
                         order by symbol
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) ->
                        new ScaledMarketRoleCapacityPlanResponse
                                .AutomaticMarketCapacity(
                                rs.getString("symbol"),
                                rs.getBoolean("source_enabled"),
                                rs.getInt("source_max_order_quantity"),
                                rs.getInt("target_max_order_quantity"),
                                rs.getInt("source_order_ttl_seconds"),
                                rs.getLong("source_tradable_shares"),
                                rs.getLong("target_tradable_shares"),
                                rs.getBigDecimal("max_order_float_rate"),
                                rs.getLong("target_daily_volume")
                        )
                )
                .list();
        List<ScaledMarketRoleCapacityPlanResponse.LiquidityCapacity>
                liquidityProviders = jdbcClient.sql(
                        """
                        select mandate_id, account_id, symbol,
                               source_policy_version,
                               target_policy_version,
                               source_reference_daily_volume,
                               target_reference_daily_volume,
                               source_max_order_quantity,
                               target_max_order_quantity,
                               source_target_inventory_quantity,
                               target_target_inventory_quantity,
                               source_inventory_band_quantity,
                               target_inventory_band_quantity,
                               source_daily_loss_limit_amount,
                               target_daily_loss_limit_amount,
                               source_tradable_shares,
                               target_tradable_shares,
                               source_holding_quantity,
                               source_reserved_quantity,
                               source_account_nav, target_account_nav,
                               inventory_band_float_rate,
                               daily_loss_nav_rate
                          from stock_scaled_market_lp_capacity_plan
                         where plan_id = :planId
                         order by symbol
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) ->
                        new ScaledMarketRoleCapacityPlanResponse
                                .LiquidityCapacity(
                                rs.getLong("mandate_id"),
                                rs.getLong("account_id"),
                                rs.getString("symbol"),
                                rs.getLong("source_policy_version"),
                                rs.getLong("target_policy_version"),
                                rs.getLong(
                                        "source_reference_daily_volume"
                                ),
                                rs.getLong(
                                        "target_reference_daily_volume"
                                ),
                                rs.getLong(
                                        "source_max_order_quantity"
                                ),
                                rs.getLong(
                                        "target_max_order_quantity"
                                ),
                                rs.getLong(
                                        "source_target_inventory_quantity"
                                ),
                                rs.getLong(
                                        "target_target_inventory_quantity"
                                ),
                                rs.getLong(
                                        "source_inventory_band_quantity"
                                ),
                                rs.getLong(
                                        "target_inventory_band_quantity"
                                ),
                                rs.getBigDecimal(
                                        "source_daily_loss_limit_amount"
                                ),
                                rs.getBigDecimal(
                                        "target_daily_loss_limit_amount"
                                ),
                                rs.getLong("source_tradable_shares"),
                                rs.getLong("target_tradable_shares"),
                                rs.getLong("source_holding_quantity"),
                                rs.getLong("source_reserved_quantity"),
                                rs.getBigDecimal("source_account_nav"),
                                rs.getBigDecimal("target_account_nav"),
                                rs.getBigDecimal(
                                        "inventory_band_float_rate"
                                ),
                                rs.getBigDecimal("daily_loss_nav_rate")
                        )
                )
                .list();
        List<ScaledMarketRoleCapacityPlanResponse.InstitutionCapacity>
                institutions = jdbcClient.sql(
                        """
                        select portfolio_id, account_id, portfolio_code,
                               investment_style, source_policy_version,
                               target_policy_version, symbol,
                               source_mandate_id,
                               source_base_symbol_weight,
                               target_base_symbol_weight,
                               source_max_portfolio_allocation_rate,
                               target_max_portfolio_allocation_rate,
                               source_reference_daily_volume,
                               target_reference_daily_volume,
                               source_daily_participation_rate,
                               target_daily_participation_rate,
                               target_min_portfolio_allocation_rate,
                               target_price_pressure_sensitivity,
                               target_momentum_sensitivity,
                               target_value_sensitivity,
                               target_report_sensitivity
                          from stock_scaled_market_institution_capacity_plan
                         where plan_id = :planId
                         order by portfolio_code, symbol
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) ->
                        new ScaledMarketRoleCapacityPlanResponse
                                .InstitutionCapacity(
                                rs.getLong("portfolio_id"),
                                rs.getLong("account_id"),
                                rs.getString("portfolio_code"),
                                rs.getString("investment_style"),
                                rs.getLong("source_policy_version"),
                                rs.getLong("target_policy_version"),
                                rs.getString("symbol"),
                                rs.getObject(
                                        "source_mandate_id",
                                        Long.class
                                ),
                                rs.getBigDecimal(
                                        "source_base_symbol_weight"
                                ),
                                rs.getBigDecimal(
                                        "target_base_symbol_weight"
                                ),
                                rs.getBigDecimal(
                                        "source_max_portfolio_allocation_rate"
                                ),
                                rs.getBigDecimal(
                                        "target_max_portfolio_allocation_rate"
                                ),
                                rs.getObject(
                                        "source_reference_daily_volume",
                                        Long.class
                                ),
                                rs.getLong(
                                        "target_reference_daily_volume"
                                ),
                                rs.getBigDecimal(
                                        "source_daily_participation_rate"
                                ),
                                rs.getBigDecimal(
                                        "target_daily_participation_rate"
                                ),
                                rs.getBigDecimal(
                                        "target_min_portfolio_allocation_rate"
                                ),
                                rs.getBigDecimal(
                                        "target_price_pressure_sensitivity"
                                ),
                                rs.getBigDecimal(
                                        "target_momentum_sensitivity"
                                ),
                                rs.getBigDecimal(
                                        "target_value_sensitivity"
                                ),
                                rs.getBigDecimal(
                                        "target_report_sensitivity"
                                )
                        )
                )
                .list();
        return new ScaledMarketRoleCapacityPlanResponse(
                plan.planId(),
                plan.contractVersion(),
                plan.priceCapitalPlanId(),
                plan.status(),
                plan.sourceCloseRunId(),
                plan.sourceBusinessDate(),
                plan.sourceStateVersion(),
                plan.effectiveBusinessDate(),
                plan.targetDailyVolume(),
                plan.targetLiquidityMandateCount(),
                plan.targetAutoMarketConfigCount(),
                plan.targetInstitutionPortfolioCount(),
                plan.targetInstitutionMandateCount(),
                plan.targetInstitutionGrossParticipationRate(),
                plan.minimumInstitutionBuyParticipationRate(),
                plan.minimumInstitutionSellParticipationRate(),
                plan.changeReason(),
                plan.createdBy(),
                plan.createdAt(),
                plan.scheduledAt(),
                plan.scheduledBy(),
                plan.appliedAt(),
                plan.failedAt(),
                plan.failureMessage(),
                List.copyOf(automaticMarketConfigs),
                List.copyOf(liquidityProviders),
                List.copyOf(institutions)
        );
    }

    private void validateCreateRequest(
            long contractVersion,
            ScaledMarketRoleCapacityPlanRequest request
    ) {
        if (contractVersion <= 0L
                || request == null
                || request.priceCapitalRebasePlanId() <= 0L) {
            throw StockException.badRequest(
                    "Contract version and price-capital plan id must be "
                            + "positive"
            );
        }
    }

    private Contract lockDraftContract(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select contract_version, baseline_close_run_id,
                               baseline_business_date,
                               target_mature_symbol_count,
                               target_daily_volume
                          from stock_scaled_market_contract
                         where contract_version = :contractVersion
                           and status = 'DRAFT'
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new Contract(
                        rs.getLong("contract_version"),
                        rs.getObject("baseline_close_run_id", Long.class),
                        rs.getObject(
                                "baseline_business_date",
                                LocalDate.class
                        ),
                        rs.getInt("target_mature_symbol_count"),
                        rs.getLong("target_daily_volume")
                ))
                .optional()
                .filter(contract ->
                        contract.baselineCloseRunId() != null
                                && contract.baselineBusinessDate() != null
                )
                .orElseThrow(() -> StockException.conflict(
                        "One baseline-pinned DRAFT scaled-market contract is "
                                + "required: " + contractVersion
                ));
    }

    private void requireNoOpenRoleCapacityPlan() {
        List<Long> openPlans = jdbcClient.sql(
                        """
                        select plan_id
                          from stock_scaled_market_rebase_plan
                         where rebase_stage = 'MARKET_ROLE_CAPACITY'
                           and status in (
                               'DRAFT', 'SCHEDULED', 'APPLYING'
                           )
                         order by plan_id
                         for update
                        """
                )
                .query(Long.class)
                .list();
        if (!openPlans.isEmpty()) {
            throw StockException.conflict(
                    "An open role-capacity plan already exists: "
                            + openPlans
            );
        }
    }

    private PricePlan lockPricePlan(
            long planId,
            Contract contract
    ) {
        return jdbcClient.sql(
                        """
                        select plan_id, contract_version,
                               source_close_run_id,
                               source_business_date,
                               source_state_version, status
                          from stock_scaled_market_rebase_plan
                         where plan_id = :planId
                           and rebase_stage = 'PRICE_CAPITAL'
                           and status in ('DRAFT', 'SCHEDULED', 'APPLIED')
                         for update
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PricePlan(
                        rs.getLong("plan_id"),
                        rs.getLong("contract_version"),
                        rs.getLong("source_close_run_id"),
                        rs.getObject(
                                "source_business_date",
                                LocalDate.class
                        ),
                        rs.getLong("source_state_version"),
                        rs.getString("status")
                ))
                .optional()
                .filter(plan ->
                        plan.contractVersion() == contract.contractVersion()
                                && plan.sourceCloseRunId()
                                == contract.baselineCloseRunId()
                                && plan.sourceBusinessDate().equals(
                                contract.baselineBusinessDate()
                        )
                )
                .orElseThrow(() -> StockException.conflict(
                        "Role-capacity planning requires the contract's "
                                + "DRAFT, SCHEDULED, or APPLIED "
                                + "price-capital plan"
                ));
    }

    private long lockAndReadStateVersion() {
        return jdbcClient.sql(
                        """
                        select version
                          from stock_market_business_state
                         where state_id = 'DEFAULT'
                         for update
                        """
                )
                .query(Long.class)
                .single();
    }

    private List<Target> lockTargets(Contract contract) {
        List<Target> targets = jdbcClient.sql(
                        """
                        select target.symbol,
                               coalesce(
                                   target.pre_rebase_tradable_shares,
                                   baseline.tradable_shares
                               ) as source_tradable_shares,
                               target.target_tradable_shares,
                               target.target_reference_price,
                               target.target_daily_volume,
                               target.lifecycle_status
                          from stock_scaled_market_symbol_target target
                          left join stock_order_book_daily_snapshot baseline
                            on baseline.close_run_id = :baselineCloseRunId
                           and baseline.symbol = target.symbol
                         where target.contract_version = :contractVersion
                         order by target.symbol
                         for update
                        """
                )
                .param("contractVersion", contract.contractVersion())
                .param("baselineCloseRunId", contract.baselineCloseRunId())
                .query((rs, rowNum) -> new Target(
                        rs.getString("symbol"),
                        rs.getLong("source_tradable_shares"),
                        rs.getLong("target_tradable_shares"),
                        rs.getBigDecimal("target_reference_price"),
                        rs.getLong("target_daily_volume"),
                        rs.getString("lifecycle_status")
                ))
                .list();
        long targetVolume = targets.stream()
                .mapToLong(Target::targetDailyVolume)
                .reduce(0L, Math::addExact);
        if (targets.size() != contract.targetMatureSymbolCount()
                || targetVolume != contract.targetDailyVolume()
                || targets.stream().anyMatch(target ->
                !"MATURE".equals(target.lifecycleStatus())
                        || target.sourceTradableShares() <= 0L
                        || target.targetTradableShares() <= 0L
                        || target.targetReferencePrice().signum() <= 0
                        || target.targetDailyVolume() <= 0L
        )) {
            throw StockException.conflict(
                    "Role-capacity targets do not reconcile to the mature "
                            + "scaled-market contract"
            );
        }
        return targets;
    }

    private void requirePricePlanTargets(
            PricePlan pricePlan,
            List<Target> targets
    ) {
        Integer symbolCount = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_rebase_symbol_plan
                         where plan_id = :planId
                        """
                )
                .param("planId", pricePlan.planId())
                .query(Integer.class)
                .single();
        Long mismatch = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_rebase_symbol_plan plan
                          join stock_scaled_market_symbol_target target
                            on target.contract_version = :contractVersion
                           and target.symbol = plan.symbol
                         where plan.plan_id = :planId
                           and (
                               plan.target_tradable_shares
                                  <> target.target_tradable_shares
                               or plan.target_reference_price
                                  <> target.target_reference_price
                           )
                        """
                )
                .param("contractVersion", pricePlan.contractVersion())
                .param("planId", pricePlan.planId())
                .query(Long.class)
                .single();
        if (symbolCount == null
                || symbolCount != targets.size()
                || mismatch == null
                || mismatch != 0L) {
            throw StockException.conflict(
                    "Price-capital target rows do not reconcile to role "
                            + "capacity targets"
            );
        }
    }

    private void requireNoMarketBlockers(List<Target> targets) {
        Set<String> symbols = targets.stream()
                .map(Target::symbol)
                .collect(Collectors.toUnmodifiableSet());
        if (symbols.isEmpty()) {
            throw StockException.conflict(
                    "Role-capacity planning requires target symbols"
            );
        }
        String placeholders = String.join(
                ",",
                symbols.stream().map(ignored -> "?").toList()
        );
        Long openOrders = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_order
                 where market_type = 'ORDER_BOOK'
                   and status in ('PENDING', 'PARTIALLY_FILLED')
                   and quantity > filled_quantity
                   and symbol in (%s)
                """.formatted(placeholders),
                Long.class,
                symbols.toArray()
        );
        Long activeIntents = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_auto_participant_order_intent
                 where status = 'ACTIVE'
                   and symbol in (%s)
                """.formatted(placeholders),
                Long.class,
                symbols.toArray()
        );
        if (openOrders == null
                || openOrders != 0L
                || activeIntents == null
                || activeIntents != 0L) {
            throw StockException.conflict(
                    "Role-capacity planning requires zero open orders and "
                            + "active intents"
            );
        }
    }

    private void requireNoScheduledRolePolicies(List<Target> targets) {
        Set<String> symbols = targets.stream()
                .map(Target::symbol)
                .collect(Collectors.toUnmodifiableSet());
        List<String> portfolios = jdbcClient.sql(
                        """
                        select portfolio_code
                          from stock_institution_portfolio
                         where execution_mode = 'LIVE'
                           and status = 'ACTIVE'
                         order by portfolio_code
                        """
                )
                .query(String.class)
                .list();
        long scheduled = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_market_policy_version
                         where status = 'SCHEDULED'
                           and (
                               (
                                 policy_scope = 'LIQUIDITY_MANDATE'
                                 and scope_key in (:symbols)
                               )
                               or (
                                 policy_scope =
                                     'INSTITUTIONAL_PORTFOLIO'
                                 and scope_key in (:portfolios)
                               )
                           )
                        """
                )
                .param("symbols", symbols)
                .param("portfolios", portfolios)
                .query(Long.class)
                .single();
        if (scheduled != 0L) {
            throw StockException.conflict(
                    "Role-capacity planning cannot replace independently "
                            + "scheduled LP or institution policies"
            );
        }
    }

    private List<AutoMarketSource> lockAutoMarketSources(
            List<Target> targets
    ) {
        Set<String> targetSymbols = targets.stream()
                .map(Target::symbol)
                .collect(Collectors.toUnmodifiableSet());
        List<AutoMarketSource> sources = jdbcClient.sql(
                        """
                        select config.symbol, config.enabled,
                               config.max_order_quantity,
                               config.order_ttl_seconds,
                               instrument.tradable_shares
                          from stock_auto_market_config config
                          join stock_order_book_instrument instrument
                            on instrument.symbol = config.symbol
                         where config.symbol in (:symbols)
                         order by config.symbol
                         for update
                        """
                )
                .param("symbols", targetSymbols)
                .query((rs, rowNum) -> new AutoMarketSource(
                        rs.getString("symbol"),
                        rs.getBoolean("enabled"),
                        rs.getInt("max_order_quantity"),
                        rs.getInt("order_ttl_seconds"),
                        rs.getLong("tradable_shares")
                ))
                .list();
        Set<String> sourceSymbols = sources.stream()
                .map(AutoMarketSource::symbol)
                .collect(Collectors.toUnmodifiableSet());
        boolean invalidSource = sources.stream().anyMatch(source ->
                !source.enabled()
                        || source.maxOrderQuantity() <= 0
                        || source.orderTtlSeconds() <= 0
                        || source.tradableShares() <= 0L
                        || source.maxOrderQuantity()
                        > source.tradableShares()
        );
        if (sources.size() != targets.size()
                || !sourceSymbols.equals(targetSymbols)
                || invalidSource) {
            throw StockException.conflict(
                    "Exactly one enabled, bounded auto-market config is "
                            + "required for each target symbol"
            );
        }
        return sources;
    }

    private List<AutoMarketCapacityPlan> buildAutoMarketCapacityPlans(
            List<Target> targets,
            List<AutoMarketSource> sources
    ) {
        Map<String, Target> targetBySymbol = targets.stream()
                .collect(Collectors.toMap(
                        Target::symbol,
                        Function.identity(),
                        (left, right) -> left,
                        LinkedHashMap::new
                ));
        return sources.stream()
                .map(source -> {
                    Target target = targetBySymbol.get(source.symbol());
                    if (source.tradableShares()
                            != target.targetTradableShares()
                            || source.maxOrderQuantity()
                            > target.sourceTradableShares()) {
                        throw StockException.conflict(
                                "Auto-market capacity requires the applied "
                                        + "target shares and the pinned "
                                        + "baseline float: "
                                        + source.symbol()
                        );
                    }
                    AutoMarketSource baselineSource =
                            new AutoMarketSource(
                                    source.symbol(),
                                    source.enabled(),
                                    source.maxOrderQuantity(),
                                    source.orderTtlSeconds(),
                                    target.sourceTradableShares()
                            );
                    long targetQuantity = Math.min(
                            target.targetTradableShares(),
                            ceilQuantity(
                                    target.targetDailyVolume(),
                                    AUTO_MAX_ORDER_DAILY_VOLUME_RATE
                            )
                    );
                    if (targetQuantity <= 0L
                            || targetQuantity > Integer.MAX_VALUE) {
                        throw StockException.conflict(
                                "Scaled auto-market maximum order quantity "
                                        + "is outside the supported range: "
                                        + source.symbol()
                        );
                    }
                    return new AutoMarketCapacityPlan(
                            baselineSource,
                            Math.toIntExact(targetQuantity),
                            target.targetTradableShares(),
                            divide(
                                    BigDecimal.valueOf(
                                            source.maxOrderQuantity()
                                    ),
                                    BigDecimal.valueOf(
                                            target.sourceTradableShares()
                                    ),
                                    10
                            ),
                            target.targetDailyVolume()
                    );
                })
                .toList();
    }

    private List<LiquiditySource> lockLiquiditySources(
            long pricePlanId,
            long contractVersion,
            long baselineCloseRunId,
            List<Target> targets
    ) {
        List<LiquiditySource> sources = jdbcClient.sql(
                        """
                        select mandate.id as mandate_id,
                               mandate.account_id, mandate.symbol,
                               mandate.policy_version,
                               mandate.reference_daily_volume,
                               mandate.max_order_quantity,
                               mandate.max_single_order_participation_rate,
                               mandate.target_inventory_quantity
                                   as source_target_inventory_quantity,
                               mandate.inventory_band_quantity,
                               mandate.daily_loss_limit_amount,
                               coalesce(
                                   target.pre_rebase_tradable_shares,
                                   baseline.tradable_shares
                               ) as tradable_shares,
                               case
                                   when account_plan.baseline_snapshot_present
                                        = true
                                   then account_plan.baseline_aum
                                   else transition.seed_cash_amount
                                       + transition.seed_inventory_quantity
                                       * target.pre_rebase_reference_price
                               end as source_account_nav,
                               case
                                   when price_plan.status = 'APPLIED'
                                   then account.cash_balance + coalesce((
                                       select sum(
                                           all_holding.quantity
                                           * price.current_price
                                       )
                                         from stock_holding all_holding
                                         join stock_price price
                                           on price.symbol =
                                              all_holding.symbol
                                        where all_holding.account_id =
                                              mandate.account_id
                                   ), 0)
                                   else account_plan.target_cash_balance
                                       + account_plan
                                         .target_holding_market_value
                               end as target_account_nav,
                               holding.quantity
                                   as source_holding_quantity,
                               holding.reserved_quantity
                                   as source_reserved_quantity
                          from stock_liquidity_mandate mandate
                          join stock_order_book_instrument instrument
                            on instrument.symbol = mandate.symbol
                          join stock_scaled_market_symbol_target target
                            on target.contract_version = :contractVersion
                           and target.symbol = mandate.symbol
                          left join stock_order_book_daily_snapshot baseline
                            on baseline.close_run_id = :baselineCloseRunId
                           and baseline.symbol = mandate.symbol
                          join stock_account account
                            on account.id = mandate.account_id
                          join stock_scaled_market_rebase_account_plan
                               account_plan
                            on account_plan.plan_id = :pricePlanId
                           and account_plan.account_id =
                               mandate.account_id
                          join stock_scaled_market_rebase_plan price_plan
                            on price_plan.plan_id = :pricePlanId
                           and price_plan.rebase_stage = 'PRICE_CAPITAL'
                          join stock_holding holding
                            on holding.account_id = mandate.account_id
                           and holding.symbol = mandate.symbol
                          left join stock_liquidity_transition transition
                            on transition.mandate_id = mandate.id
                           and transition.symbol = mandate.symbol
                           and transition.liquidity_account_id =
                               mandate.account_id
                           and transition.stage = 'LIVE_ACTIVE'
                         where mandate.execution_mode = 'LIVE'
                           and mandate.status = 'ACTIVE'
                         order by mandate.symbol
                         for update
                        """
                )
                .param("pricePlanId", pricePlanId)
                .param("contractVersion", contractVersion)
                .param("baselineCloseRunId", baselineCloseRunId)
                .query(liquiditySourceMapper())
                .list();
        Set<String> targetSymbols = targets.stream()
                .map(Target::symbol)
                .collect(Collectors.toUnmodifiableSet());
        List<LiquiditySource> selected = sources.stream()
                .filter(source -> targetSymbols.contains(source.symbol()))
                .toList();
        Set<String> selectedSymbols = selected.stream()
                .map(LiquiditySource::symbol)
                .collect(Collectors.toSet());
        if (selected.size() != targets.size()
                || selectedSymbols.size() != targets.size()
                || !selectedSymbols.equals(targetSymbols)) {
            throw StockException.conflict(
                    "Exactly one ACTIVE LIVE liquidity mandate and price-plan "
                            + "holding are required for each target symbol"
            );
        }
        return selected;
    }

    private RowMapper<LiquiditySource> liquiditySourceMapper() {
        return (rs, rowNum) -> new LiquiditySource(
                rs.getLong("mandate_id"),
                rs.getLong("account_id"),
                rs.getString("symbol"),
                rs.getLong("policy_version"),
                rs.getLong("reference_daily_volume"),
                rs.getLong("max_order_quantity"),
                rs.getBigDecimal(
                        "max_single_order_participation_rate"
                ),
                rs.getLong("source_target_inventory_quantity"),
                rs.getLong("inventory_band_quantity"),
                rs.getBigDecimal("daily_loss_limit_amount"),
                rs.getLong("tradable_shares"),
                rs.getBigDecimal("source_account_nav"),
                rs.getBigDecimal("target_account_nav"),
                rs.getLong("source_holding_quantity"),
                rs.getLong("source_reserved_quantity")
        );
    }

    private List<LiquidityPlan> buildLiquidityPlans(
            List<Target> targets,
            List<LiquiditySource> sources
    ) {
        Map<String, Target> targetBySymbol = targets.stream()
                .collect(Collectors.toMap(
                        Target::symbol,
                        Function.identity(),
                        (left, right) -> left,
                        LinkedHashMap::new
                ));
        List<LiquidityPlan> plans = new ArrayList<>();
        for (LiquiditySource source : sources) {
            Target target = targetBySymbol.get(source.symbol());
            BigDecimal bandRate = divide(
                    BigDecimal.valueOf(
                            source.inventoryBandQuantity()
                    ),
                    BigDecimal.valueOf(source.tradableShares()),
                    10
            );
            BigDecimal lossRate = divide(
                    source.dailyLossLimitAmount(),
                    source.sourceAccountNav(),
                    10
            );
            BigDecimal targetInventoryRate = divide(
                    BigDecimal.valueOf(
                            source.sourceTargetInventoryQuantity()
                    ),
                    BigDecimal.valueOf(source.tradableShares()),
                    10
            );
            if (bandRate.signum() <= 0
                    || bandRate.compareTo(BigDecimal.ONE) > 0
                    || lossRate.signum() <= 0
                    || lossRate.compareTo(MAX_LP_LOSS_NAV_RATE) > 0
                    || targetInventoryRate.signum() <= 0
                    || targetInventoryRate.compareTo(BigDecimal.ONE) >= 0) {
                throw StockException.conflict(
                        "LP source inventory or loss rate is invalid: "
                                + source.symbol()
                );
            }
            long targetInventory = ceilQuantity(
                    target.targetTradableShares(),
                    targetInventoryRate
            );
            long inventoryRoom = Math.subtractExact(
                    target.targetTradableShares(),
                    targetInventory
            );
            if (inventoryRoom <= 0L) {
                throw StockException.conflict(
                        "LP target inventory leaves no inventory band: "
                                + source.symbol()
                );
            }
            long targetBand = Math.min(
                    inventoryRoom,
                    ceilQuantity(
                            target.targetTradableShares(),
                            bandRate
                    )
            );
            long targetMaxOrder = Math.min(
                    targetBand,
                    ceilQuantity(
                            target.targetDailyVolume(),
                            source.maxSingleOrderParticipationRate()
                    )
            );
            BigDecimal targetLoss = source.targetAccountNav()
                    .multiply(lossRate)
                    .setScale(2, RoundingMode.HALF_UP)
                    .max(new BigDecimal("0.01"));
            plans.add(new LiquidityPlan(
                    source,
                    Math.addExact(source.policyVersion(), 1L),
                    target.targetDailyVolume(),
                    targetMaxOrder,
                    targetInventory,
                    targetBand,
                    targetLoss,
                    target.targetTradableShares(),
                    bandRate,
                    lossRate
            ));
        }
        return List.copyOf(plans);
    }

    private List<InstitutionPortfolio> lockInstitutionPortfolios() {
        List<InstitutionPortfolio> portfolios = jdbcClient.sql(
                        """
                        select id, account_id, portfolio_code,
                               investment_style,
                               max_stock_allocation_rate,
                               policy_version
                          from stock_institution_portfolio
                         where execution_mode = 'LIVE'
                           and status = 'ACTIVE'
                         order by portfolio_code
                         for update
                        """
                )
                .query((rs, rowNum) -> new InstitutionPortfolio(
                        rs.getLong("id"),
                        rs.getLong("account_id"),
                        rs.getString("portfolio_code"),
                        rs.getString("investment_style"),
                        rs.getBigDecimal(
                                "max_stock_allocation_rate"
                        ),
                        rs.getLong("policy_version")
                ))
                .list();
        if (portfolios.size()
                != EXPECTED_INSTITUTION_PORTFOLIO_COUNT) {
            throw StockException.conflict(
                    "Exactly four ACTIVE LIVE institution portfolios are "
                            + "required"
            );
        }
        return portfolios;
    }

    private List<InstitutionMandate> lockInstitutionMandates(
            List<InstitutionPortfolio> portfolios
    ) {
        Set<Long> portfolioIds = portfolios.stream()
                .map(InstitutionPortfolio::portfolioId)
                .collect(Collectors.toUnmodifiableSet());
        return jdbcClient.sql(
                        """
                        select id, portfolio_id, symbol,
                               base_symbol_weight,
                               min_portfolio_allocation_rate,
                               max_portfolio_allocation_rate,
                               price_pressure_sensitivity,
                               momentum_sensitivity,
                               value_sensitivity,
                               report_sensitivity,
                               reference_daily_volume,
                               daily_participation_rate,
                               enabled
                          from stock_institution_symbol_mandate
                         where portfolio_id in (:portfolioIds)
                         order by portfolio_id, symbol
                         for update
                        """
                )
                .param("portfolioIds", portfolioIds)
                .query((rs, rowNum) -> new InstitutionMandate(
                        rs.getLong("id"),
                        rs.getLong("portfolio_id"),
                        rs.getString("symbol"),
                        rs.getBigDecimal("base_symbol_weight"),
                        rs.getBigDecimal(
                                "min_portfolio_allocation_rate"
                        ),
                        rs.getBigDecimal(
                                "max_portfolio_allocation_rate"
                        ),
                        rs.getBigDecimal(
                                "price_pressure_sensitivity"
                        ),
                        rs.getBigDecimal("momentum_sensitivity"),
                        rs.getBigDecimal("value_sensitivity"),
                        rs.getBigDecimal("report_sensitivity"),
                        rs.getLong("reference_daily_volume"),
                        rs.getBigDecimal("daily_participation_rate"),
                        rs.getBoolean("enabled")
                ))
                .list();
    }

    private List<InstitutionPlan> buildInstitutionPlans(
            List<Target> targets,
            List<InstitutionPortfolio> portfolios,
            List<InstitutionMandate> existingMandates
    ) {
        Set<String> targetSymbols = targets.stream()
                .map(Target::symbol)
                .collect(Collectors.toUnmodifiableSet());
        boolean hasUnexpectedEnabledMandate = existingMandates.stream()
                .anyMatch(mandate ->
                        mandate.enabled()
                                && !targetSymbols.contains(mandate.symbol())
                );
        if (hasUnexpectedEnabledMandate) {
            throw StockException.conflict(
                    "Institution portfolios contain an enabled symbol outside "
                            + "the scaled-market target"
            );
        }
        Map<String, BigDecimal> weights = floatCapitalWeights(targets);
        Map<String, Target> targetBySymbol = targets.stream()
                .collect(Collectors.toMap(
                        Target::symbol,
                        Function.identity()
                ));
        Map<String, InstitutionMandate> mandateByPortfolioSymbol =
                existingMandates.stream().collect(Collectors.toMap(
                        mandate -> mandate.portfolioId()
                                + "|" + mandate.symbol(),
                        Function.identity()
                ));
        List<InstitutionPlan> plans = new ArrayList<>();
        for (InstitutionPortfolio portfolio : portfolios) {
            InstitutionPortfolioPolicyCatalog.Policy style =
                    InstitutionPortfolioPolicyCatalog.require(
                            portfolio.investmentStyle()
                    );
            for (String symbol : targetSymbols.stream().sorted().toList()) {
                Target target = targetBySymbol.get(symbol);
                InstitutionMandate source =
                        mandateByPortfolioSymbol.get(
                                portfolio.portfolioId() + "|" + symbol
                        );
                BigDecimal baseWeight = weights.get(symbol);
                BigDecimal maxAllocation = baseWeight.multiply(
                                portfolio.maxStockAllocationRate()
                        )
                        .setScale(6, RoundingMode.HALF_UP)
                        .max(DIVERSIFIED_SYMBOL_LIMIT)
                        .min(ONE);
                plans.add(new InstitutionPlan(
                        portfolio,
                        source,
                        Math.addExact(portfolio.policyVersion(), 1L),
                        symbol,
                        baseWeight,
                        maxAllocation,
                        target.targetDailyVolume(),
                        style.dailyParticipationRate(),
                        source == null
                                ? BigDecimal.ZERO.setScale(6)
                                : source.minPortfolioAllocationRate(),
                        source == null
                                ? style.pricePressureSensitivity()
                                : source.pricePressureSensitivity(),
                        source == null
                                ? style.momentumSensitivity()
                                : source.momentumSensitivity(),
                        source == null
                                ? style.valueSensitivity()
                                : source.valueSensitivity(),
                        source == null
                                ? style.reportSensitivity()
                                : source.reportSensitivity()
                ));
            }
        }
        return List.copyOf(plans);
    }

    private Map<String, BigDecimal> floatCapitalWeights(
            List<Target> targets
    ) {
        BigDecimal total = targets.stream()
                .map(Target::floatCapitalization)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (total.signum() <= 0) {
            throw StockException.conflict(
                    "Target float capitalization must be positive"
            );
        }
        List<WeightAllocation> allocations = targets.stream()
                .map(target -> {
                    BigDecimal raw = target.floatCapitalization()
                            .divide(total, 18, RoundingMode.HALF_UP);
                    BigDecimal floor = raw.setScale(
                            6,
                            RoundingMode.DOWN
                    );
                    return new WeightAllocation(
                            target.symbol(),
                            floor,
                            raw.subtract(floor)
                    );
                })
                .sorted(
                        Comparator.comparing(
                                        WeightAllocation::remainder
                                )
                                .reversed()
                                .thenComparing(
                                        WeightAllocation::symbol
                                )
                )
                .toList();
        BigDecimal floorSum = allocations.stream()
                .map(WeightAllocation::weight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        int residualUnits = ONE.subtract(floorSum)
                .movePointRight(6)
                .intValueExact();
        if (residualUnits < 0
                || residualUnits > allocations.size()) {
            throw StockException.conflict(
                    "Float-cap weight residual is invalid: "
                            + residualUnits
            );
        }
        Map<String, BigDecimal> result = new LinkedHashMap<>();
        for (int index = 0; index < allocations.size(); index++) {
            WeightAllocation allocation = allocations.get(index);
            result.put(
                    allocation.symbol(),
                    index < residualUnits
                            ? allocation.weight().add(WEIGHT_UNIT)
                            : allocation.weight()
            );
        }
        BigDecimal resultSum = result.values().stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (resultSum.compareTo(ONE) != 0
                || result.values().stream()
                .anyMatch(weight -> weight.signum() <= 0)) {
            throw StockException.conflict(
                    "Float-cap weights do not reconcile to 1.000000"
            );
        }
        return result;
    }

    private long insertPlan(
            Contract contract,
            PricePlan pricePlan,
            long sourceStateVersion,
            String reason,
            String actor,
            LocalDateTime createdAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        int inserted = jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    insert into stock_scaled_market_rebase_plan(
                        contract_version, rebase_stage,
                        source_close_run_id, source_business_date,
                        source_state_version, effective_business_date,
                        status, target_numeric_value,
                        target_numeric_unit, change_reason,
                        created_by, created_at, scheduled_at,
                        scheduled_by, applied_at, failed_at,
                        failure_message
                    ) values (
                        ?, 'MARKET_ROLE_CAPACITY', ?, ?, ?,
                        null, 'DRAFT', ?, 'DAILY_VOLUME',
                        ?, ?, ?, null, null, null, null, null
                    )
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            statement.setLong(1, contract.contractVersion());
            statement.setLong(2, pricePlan.sourceCloseRunId());
            statement.setObject(3, pricePlan.sourceBusinessDate());
            statement.setLong(4, sourceStateVersion);
            statement.setBigDecimal(
                    5,
                    BigDecimal.valueOf(contract.targetDailyVolume())
            );
            statement.setString(6, reason);
            statement.setString(7, actor);
            statement.setObject(8, createdAt);
            return statement;
        }, keyHolder);
        if (inserted != 1 || keyHolder.getKey() == null) {
            throw new IllegalStateException(
                    "Role-capacity plan insert did not return one id"
            );
        }
        return keyHolder.getKey().longValue();
    }

    private void insertRoleCapacityHeader(
            long planId,
            long pricePlanId,
            int liquidityCount,
            int autoMarketConfigCount,
            int portfolioCount,
            int institutionMandateCount,
            LocalDateTime createdAt
    ) {
        requireSingleUpdate(
                jdbcTemplate.update(
                        """
                        insert into stock_scaled_market_role_capacity_plan(
                            plan_id, price_capital_plan_id,
                            target_liquidity_mandate_count,
                            target_auto_market_config_count,
                            target_institution_portfolio_count,
                            target_institution_mandate_count,
                            target_institution_gross_participation_rate,
                            minimum_institution_buy_participation_rate,
                            minimum_institution_sell_participation_rate,
                            created_at
                        ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        planId,
                        pricePlanId,
                        liquidityCount,
                        autoMarketConfigCount,
                        portfolioCount,
                        institutionMandateCount,
                        TARGET_INSTITUTION_GROSS_PARTICIPATION_RATE,
                        MINIMUM_INSTITUTION_BUY_PARTICIPATION_RATE,
                        MINIMUM_INSTITUTION_SELL_PARTICIPATION_RATE,
                        createdAt
                ),
                "role-capacity header insert"
        );
    }

    private void insertAutoMarketPlans(
            long planId,
            List<AutoMarketCapacityPlan> plans,
            LocalDateTime createdAt
    ) {
        jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_auto_market_capacity_plan(
                    plan_id, symbol, source_enabled,
                    source_max_order_quantity,
                    target_max_order_quantity,
                    source_order_ttl_seconds,
                    source_tradable_shares,
                    target_tradable_shares,
                    max_order_float_rate,
                    target_daily_volume, created_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                plans,
                plans.size(),
                (statement, plan) -> {
                    AutoMarketSource source = plan.source();
                    statement.setLong(1, planId);
                    statement.setString(2, source.symbol());
                    statement.setBoolean(3, source.enabled());
                    statement.setInt(4, source.maxOrderQuantity());
                    statement.setInt(5, plan.targetMaxOrderQuantity());
                    statement.setInt(6, source.orderTtlSeconds());
                    statement.setLong(7, source.tradableShares());
                    statement.setLong(8, plan.targetTradableShares());
                    statement.setBigDecimal(
                            9,
                            plan.maxOrderFloatRate()
                    );
                    statement.setLong(10, plan.targetDailyVolume());
                    statement.setObject(11, createdAt);
                }
        );
    }

    private void insertLiquidityPlans(
            long planId,
            List<LiquidityPlan> plans,
            LocalDateTime createdAt
    ) {
        jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_lp_capacity_plan(
                    plan_id, mandate_id, account_id, symbol,
                    source_policy_version, target_policy_version,
                    source_reference_daily_volume,
                    target_reference_daily_volume,
                    source_max_order_quantity,
                    target_max_order_quantity,
                    source_target_inventory_quantity,
                    target_target_inventory_quantity,
                    source_inventory_band_quantity,
                    target_inventory_band_quantity,
                    source_daily_loss_limit_amount,
                    target_daily_loss_limit_amount,
                    source_tradable_shares, target_tradable_shares,
                    source_holding_quantity, source_reserved_quantity,
                    source_account_nav, target_account_nav,
                    inventory_band_float_rate, daily_loss_nav_rate,
                    created_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, ?, ?, ?, ?
                )
                """,
                plans,
                plans.size(),
                (statement, plan) -> {
                    int index = 1;
                    LiquiditySource source = plan.source();
                    statement.setLong(index++, planId);
                    statement.setLong(index++, source.mandateId());
                    statement.setLong(index++, source.accountId());
                    statement.setString(index++, source.symbol());
                    statement.setLong(index++, source.policyVersion());
                    statement.setLong(index++, plan.targetPolicyVersion());
                    statement.setLong(
                            index++,
                            source.referenceDailyVolume()
                    );
                    statement.setLong(
                            index++,
                            plan.targetReferenceDailyVolume()
                    );
                    statement.setLong(
                            index++,
                            source.maxOrderQuantity()
                    );
                    statement.setLong(
                            index++,
                            plan.targetMaxOrderQuantity()
                    );
                    statement.setLong(
                            index++,
                            source.sourceTargetInventoryQuantity()
                    );
                    statement.setLong(
                            index++,
                            plan.targetTargetInventoryQuantity()
                    );
                    statement.setLong(
                            index++,
                            source.inventoryBandQuantity()
                    );
                    statement.setLong(
                            index++,
                            plan.targetInventoryBandQuantity()
                    );
                    statement.setBigDecimal(
                            index++,
                            source.dailyLossLimitAmount()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.targetDailyLossLimitAmount()
                    );
                    statement.setLong(
                            index++,
                            source.tradableShares()
                    );
                    statement.setLong(
                            index++,
                            plan.targetTradableShares()
                    );
                    statement.setLong(
                            index++,
                            source.sourceHoldingQuantity()
                    );
                    statement.setLong(
                            index++,
                            source.sourceReservedQuantity()
                    );
                    statement.setBigDecimal(
                            index++,
                            source.sourceAccountNav()
                    );
                    statement.setBigDecimal(
                            index++,
                            source.targetAccountNav()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.inventoryBandFloatRate()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.dailyLossNavRate()
                    );
                    statement.setObject(index, createdAt);
                }
        );
    }

    private void insertInstitutionPlans(
            long planId,
            List<InstitutionPlan> plans,
            LocalDateTime createdAt
    ) {
        jdbcTemplate.batchUpdate(
                """
                insert into
                    stock_scaled_market_institution_capacity_plan(
                    plan_id, portfolio_id, account_id,
                    portfolio_code, investment_style,
                    source_policy_version, target_policy_version,
                    symbol, source_mandate_id,
                    source_base_symbol_weight,
                    target_base_symbol_weight,
                    source_max_portfolio_allocation_rate,
                    target_max_portfolio_allocation_rate,
                    source_reference_daily_volume,
                    target_reference_daily_volume,
                    source_daily_participation_rate,
                    target_daily_participation_rate,
                    target_min_portfolio_allocation_rate,
                    target_price_pressure_sensitivity,
                    target_momentum_sensitivity,
                    target_value_sensitivity,
                    target_report_sensitivity, created_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, ?, ?
                )
                """,
                plans,
                plans.size(),
                (statement, plan) -> {
                    int index = 1;
                    InstitutionPortfolio portfolio = plan.portfolio();
                    InstitutionMandate source = plan.source();
                    statement.setLong(index++, planId);
                    statement.setLong(
                            index++,
                            portfolio.portfolioId()
                    );
                    statement.setLong(index++, portfolio.accountId());
                    statement.setString(
                            index++,
                            portfolio.portfolioCode()
                    );
                    statement.setString(
                            index++,
                            portfolio.investmentStyle()
                    );
                    statement.setLong(
                            index++,
                            portfolio.policyVersion()
                    );
                    statement.setLong(
                            index++,
                            plan.targetPolicyVersion()
                    );
                    statement.setString(index++, plan.symbol());
                    if (source == null) {
                        statement.setNull(
                                index++,
                                java.sql.Types.BIGINT
                        );
                        statement.setNull(
                                index++,
                                java.sql.Types.DECIMAL
                        );
                    } else {
                        statement.setLong(index++, source.mandateId());
                        statement.setBigDecimal(
                                index++,
                                source.baseSymbolWeight()
                        );
                    }
                    statement.setBigDecimal(
                            index++,
                            plan.targetBaseSymbolWeight()
                    );
                    if (source == null) {
                        statement.setNull(
                                index++,
                                java.sql.Types.DECIMAL
                        );
                    } else {
                        statement.setBigDecimal(
                                index++,
                                source.maxPortfolioAllocationRate()
                        );
                    }
                    statement.setBigDecimal(
                            index++,
                            plan.targetMaxPortfolioAllocationRate()
                    );
                    if (source == null) {
                        statement.setNull(
                                index++,
                                java.sql.Types.BIGINT
                        );
                    } else {
                        statement.setLong(
                                index++,
                                source.referenceDailyVolume()
                        );
                    }
                    statement.setLong(
                            index++,
                            plan.targetReferenceDailyVolume()
                    );
                    if (source == null) {
                        statement.setNull(
                                index++,
                                java.sql.Types.DECIMAL
                        );
                    } else {
                        statement.setBigDecimal(
                                index++,
                                source.dailyParticipationRate()
                        );
                    }
                    statement.setBigDecimal(
                            index++,
                            plan.targetDailyParticipationRate()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.targetMinPortfolioAllocationRate()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.targetPricePressureSensitivity()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.targetMomentumSensitivity()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.targetValueSensitivity()
                    );
                    statement.setBigDecimal(
                            index++,
                            plan.targetReportSensitivity()
                    );
                    statement.setObject(index, createdAt);
                }
        );
    }

    private void requirePersistedReconciliation(
            long planId,
            Contract contract,
            int liquidityCount,
            int autoMarketConfigCount,
            int portfolioCount,
            int institutionMandateCount
    ) {
        PersistedCounts counts = jdbcClient.sql(
                        """
                        select (
                            select count(*)
                              from
                                stock_scaled_market_auto_market_capacity_plan
                             where plan_id = :planId
                        ) as auto_market_config_count,
                        (
                            select count(*)
                              from stock_scaled_market_lp_capacity_plan
                             where plan_id = :planId
                        ) as liquidity_count,
                        (
                            select count(distinct portfolio_id)
                              from
                                stock_scaled_market_institution_capacity_plan
                             where plan_id = :planId
                        ) as portfolio_count,
                        (
                            select count(*)
                              from
                                stock_scaled_market_institution_capacity_plan
                             where plan_id = :planId
                        ) as institution_mandate_count,
                        (
                            select coalesce(
                                sum(target_reference_daily_volume),
                                0
                            )
                              from stock_scaled_market_lp_capacity_plan
                             where plan_id = :planId
                        ) as liquidity_target_volume
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PersistedCounts(
                        rs.getInt("auto_market_config_count"),
                        rs.getInt("liquidity_count"),
                        rs.getInt("portfolio_count"),
                        rs.getInt("institution_mandate_count"),
                        rs.getLong("liquidity_target_volume")
                ))
                .single();
        Long invalidInstitutionWeights = jdbcClient.sql(
                        """
                        select count(*)
                          from (
                            select portfolio_id
                              from
                                stock_scaled_market_institution_capacity_plan
                             where plan_id = :planId
                             group by portfolio_id
                            having sum(target_base_symbol_weight)
                                   <> 1.000000
                          ) invalid_weight
                        """
                )
                .param("planId", planId)
                .query(Long.class)
                .single();
        if (counts.autoMarketConfigCount() != autoMarketConfigCount
                || counts.liquidityCount() != liquidityCount
                || counts.portfolioCount() != portfolioCount
                || counts.institutionMandateCount()
                != institutionMandateCount
                || counts.liquidityTargetVolume()
                != contract.targetDailyVolume()
                || invalidInstitutionWeights == null
                || invalidInstitutionWeights != 0L) {
            throw new IllegalStateException(
                    "Persisted role-capacity plan does not reconcile"
            );
        }
    }

    private SchedulePlan lockSchedulablePlan(long planId) {
        return jdbcClient.sql(
                        """
                        select plan.plan_id, plan.contract_version,
                               plan.source_state_version,
                               role_plan.price_capital_plan_id
                          from stock_scaled_market_rebase_plan plan
                          join stock_scaled_market_role_capacity_plan
                               role_plan
                            on role_plan.plan_id = plan.plan_id
                         where plan.plan_id = :planId
                           and plan.rebase_stage =
                               'MARKET_ROLE_CAPACITY'
                           and plan.status in ('DRAFT', 'FAILED')
                         for update
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new SchedulePlan(
                        rs.getLong("plan_id"),
                        rs.getLong("contract_version"),
                        rs.getLong("source_state_version"),
                        rs.getLong("price_capital_plan_id")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "DRAFT or FAILED role-capacity plan not found: "
                                + planId
                ));
    }

    private void requirePricePlanScheduled(
            long pricePlanId,
            long contractVersion,
            LocalDate effectiveBusinessDate
    ) {
        Long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_rebase_plan
                         where plan_id = :planId
                           and contract_version = :contractVersion
                           and rebase_stage = 'PRICE_CAPITAL'
                           and (
                               (
                                   status = 'SCHEDULED'
                                   and effective_business_date = :businessDate
                               )
                               or (
                                   status = 'APPLIED'
                                   and effective_business_date
                                       <= :businessDate
                               )
                           )
                        """
                )
                .param("planId", pricePlanId)
                .param("contractVersion", contractVersion)
                .param("businessDate", effectiveBusinessDate)
                .query(Long.class)
                .single();
        if (count == null || count != 1L) {
            throw StockException.conflict(
                    "Role-capacity plan requires its pinned price-capital "
                            + "plan to be SCHEDULED for the same date or "
                            + "already APPLIED"
            );
        }
    }

    private void lockAndValidateAutoMarketSources(SchedulePlan plan) {
        Long mismatch = jdbcClient.sql(
                        """
                        select count(*)
                          from
                            stock_scaled_market_auto_market_capacity_plan
                            planned
                          left join stock_auto_market_config config
                            on config.symbol = planned.symbol
                          left join stock_order_book_instrument instrument
                            on instrument.symbol = planned.symbol
                          left join stock_scaled_market_symbol_target target
                            on target.contract_version = :contractVersion
                           and target.symbol = planned.symbol
                          left join stock_scaled_market_contract contract
                            on contract.contract_version =
                               target.contract_version
                          left join stock_order_book_daily_snapshot baseline
                            on baseline.close_run_id =
                               contract.baseline_close_run_id
                           and baseline.symbol = target.symbol
                         where planned.plan_id = :planId
                           and (
                               config.symbol is null
                               or config.enabled
                                  <> planned.source_enabled
                               or config.max_order_quantity
                                  <>
                                  planned.source_max_order_quantity
                               or config.order_ttl_seconds
                                  <>
                                  planned.source_order_ttl_seconds
                               or instrument.symbol is null
                               or instrument.tradable_shares
                                  <> planned.target_tradable_shares
                               or target.symbol is null
                               or coalesce(
                                   target.pre_rebase_tradable_shares,
                                   baseline.tradable_shares
                               )
                                  <> planned.source_tradable_shares
                               or target.target_tradable_shares
                                  <> planned.target_tradable_shares
                               or target.target_daily_volume
                                  <> planned.target_daily_volume
                           )
                        """
                )
                .param("contractVersion", plan.contractVersion())
                .param("planId", plan.planId())
                .query(Long.class)
                .single();
        if (mismatch == null || mismatch != 0L) {
            throw StockException.conflict(
                    "Auto-market source capacity changed after "
                            + "role-capacity draft creation"
            );
        }
    }

    private void lockAndValidateLiquiditySources(SchedulePlan plan) {
        Long mismatch = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_lp_capacity_plan planned
                          left join stock_scaled_market_role_capacity_plan
                               header
                            on header.plan_id = planned.plan_id
                          left join stock_liquidity_mandate mandate
                            on mandate.id = planned.mandate_id
                          left join stock_holding holding
                            on holding.account_id = planned.account_id
                           and holding.symbol = planned.symbol
                          left join stock_order_book_instrument instrument
                            on instrument.symbol = planned.symbol
                          left join stock_account account
                            on account.id = planned.account_id
                          left join stock_scaled_market_symbol_target target
                            on target.contract_version = :contractVersion
                           and target.symbol = planned.symbol
                          left join stock_scaled_market_contract contract
                            on contract.contract_version =
                               target.contract_version
                          left join stock_order_book_daily_snapshot baseline
                            on baseline.close_run_id =
                               contract.baseline_close_run_id
                           and baseline.symbol = target.symbol
                         where planned.plan_id = :planId
                           and (
                               mandate.id is null
                               or mandate.account_id
                                  <> planned.account_id
                               or mandate.symbol <> planned.symbol
                               or mandate.execution_mode <> 'LIVE'
                               or mandate.status <> 'ACTIVE'
                               or mandate.policy_version
                                  <> planned.source_policy_version
                               or mandate.reference_daily_volume
                                  <> planned.source_reference_daily_volume
                               or mandate.max_order_quantity
                                  <> planned.source_max_order_quantity
                               or mandate.target_inventory_quantity
                                  <> planned.source_target_inventory_quantity
                               or mandate.inventory_band_quantity
                                  <> planned.source_inventory_band_quantity
                               or mandate.daily_loss_limit_amount
                                  <> planned.source_daily_loss_limit_amount
                               or holding.account_id is null
                               or holding.quantity
                                  <> planned.source_holding_quantity
                               or holding.reserved_quantity
                                  <> planned.source_reserved_quantity
                               or holding.reserved_quantity <> 0
                               or instrument.tradable_shares
                                  <> planned.target_tradable_shares
                               or target.symbol is null
                               or coalesce(
                                   target.pre_rebase_tradable_shares,
                                   baseline.tradable_shares
                               )
                                  <> planned.source_tradable_shares
                               or account.id is null
                           )
                        """
                )
                .param("contractVersion", plan.contractVersion())
                .param("planId", plan.planId())
                .query(Long.class)
                .single();
        Long navMismatch = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_lp_capacity_plan planned
                          join stock_scaled_market_role_capacity_plan header
                            on header.plan_id = planned.plan_id
                          join stock_scaled_market_rebase_plan price_plan
                            on price_plan.plan_id =
                               header.price_capital_plan_id
                          left join stock_liquidity_mandate mandate
                            on mandate.id = planned.mandate_id
                          left join stock_scaled_market_rebase_account_plan
                               account_plan
                            on account_plan.plan_id =
                               header.price_capital_plan_id
                           and account_plan.account_id =
                               planned.account_id
                          left join stock_scaled_market_symbol_target target
                            on target.contract_version = :contractVersion
                           and target.symbol = planned.symbol
                          left join stock_liquidity_transition transition
                            on transition.mandate_id = mandate.id
                           and transition.symbol = mandate.symbol
                           and transition.liquidity_account_id =
                               mandate.account_id
                           and transition.stage = 'LIVE_ACTIVE'
                          left join stock_account account
                            on account.id = planned.account_id
                         where planned.plan_id = :planId
                           and (
                               account_plan.account_id is null
                               or target.symbol is null
                               or (
                                   account_plan.baseline_snapshot_present
                                   = false
                                   and (
                                       transition.id is null
                                       or target.pre_rebase_reference_price
                                          is null
                                   )
                               )
                               or planned.source_account_nav
                                  <> case
                                      when account_plan.baseline_snapshot_present
                                           = true
                                      then account_plan.baseline_aum
                                      else transition.seed_cash_amount
                                          + transition.seed_inventory_quantity
                                          * target.pre_rebase_reference_price
                                  end
                               or planned.target_account_nav
                                  <> case
                                      when price_plan.status = 'APPLIED'
                                      then account.cash_balance + coalesce((
                                          select sum(
                                              all_holding.quantity
                                              * price.current_price
                                          )
                                            from stock_holding all_holding
                                            join stock_price price
                                              on price.symbol =
                                                 all_holding.symbol
                                           where all_holding.account_id =
                                                 planned.account_id
                                      ), 0)
                                      else account_plan.target_cash_balance
                                          + account_plan
                                            .target_holding_market_value
                                  end
                           )
                        """
                )
                .param("contractVersion", plan.contractVersion())
                .param("planId", plan.planId())
                .query(Long.class)
                .single();
        if (mismatch == null
                || mismatch != 0L
                || navMismatch == null
                || navMismatch != 0L) {
            throw StockException.conflict(
                    "LP source state changed after role-capacity draft "
                            + "creation"
            );
        }
    }

    private void lockAndValidateInstitutionSources(SchedulePlan plan) {
        Long portfolioMismatch = jdbcClient.sql(
                        """
                        select count(*)
                          from (
                            select distinct portfolio_id, account_id,
                                   portfolio_code, investment_style,
                                   source_policy_version
                              from
                                stock_scaled_market_institution_capacity_plan
                             where plan_id = :planId
                          ) planned
                          left join stock_institution_portfolio portfolio
                            on portfolio.id = planned.portfolio_id
                         where portfolio.id is null
                            or portfolio.account_id <> planned.account_id
                            or portfolio.portfolio_code
                               <> planned.portfolio_code
                            or portfolio.investment_style
                               <> planned.investment_style
                            or portfolio.execution_mode <> 'LIVE'
                            or portfolio.status <> 'ACTIVE'
                            or portfolio.policy_version
                               <> planned.source_policy_version
                        """
                )
                .param("planId", plan.planId())
                .query(Long.class)
                .single();
        Long mandateMismatch = jdbcClient.sql(
                        """
                        select count(*)
                          from
                            stock_scaled_market_institution_capacity_plan
                            planned
                          left join stock_institution_symbol_mandate mandate
                            on mandate.portfolio_id = planned.portfolio_id
                           and mandate.symbol = planned.symbol
                         where planned.plan_id = :planId
                           and (
                               (
                                 planned.source_mandate_id is null
                                 and mandate.id is not null
                               )
                               or (
                                 planned.source_mandate_id is not null
                                 and (
                                   mandate.id is null
                                   or mandate.id
                                      <> planned.source_mandate_id
                                   or mandate.base_symbol_weight
                                      <> planned.source_base_symbol_weight
                                   or mandate.max_portfolio_allocation_rate
                                      <>
                                      planned
                                      .source_max_portfolio_allocation_rate
                                   or mandate.reference_daily_volume
                                      <>
                                      planned
                                      .source_reference_daily_volume
                                   or mandate.daily_participation_rate
                                      <>
                                      planned
                                      .source_daily_participation_rate
                                 )
                               )
                           )
                        """
                )
                .param("planId", plan.planId())
                .query(Long.class)
                .single();
        if (portfolioMismatch == null
                || portfolioMismatch != 0L
                || mandateMismatch == null
                || mandateMismatch != 0L) {
            throw StockException.conflict(
                    "Institution source state changed after role-capacity "
                            + "draft creation"
            );
        }
    }

    private long ceilQuantity(long base, BigDecimal rate) {
        return Math.max(
                1L,
                BigDecimal.valueOf(base)
                        .multiply(rate)
                        .setScale(0, RoundingMode.CEILING)
                        .longValueExact()
        );
    }

    private BigDecimal divide(
            BigDecimal numerator,
            BigDecimal denominator,
            int scale
    ) {
        if (denominator == null || denominator.signum() <= 0) {
            throw StockException.conflict(
                    "Role-capacity ratio denominator must be positive"
            );
        }
        return numerator.divide(
                denominator,
                scale,
                RoundingMode.HALF_UP
        );
    }

    private String normalizeReason(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > 500) {
            throw StockException.badRequest(
                    "Role-capacity change reason must contain 1 to 500 "
                            + "characters"
            );
        }
        return normalized;
    }

    private String normalizeActor(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty()) {
            normalized = "SYSTEM";
        }
        return normalized.length() <= 64
                ? normalized
                : normalized.substring(0, 64);
    }

    private void requireSingleUpdate(int count, String operation) {
        if (count != 1) {
            throw new IllegalStateException(
                    operation + " must update exactly one row"
            );
        }
    }

    private record Contract(
            long contractVersion,
            Long baselineCloseRunId,
            LocalDate baselineBusinessDate,
            int targetMatureSymbolCount,
            long targetDailyVolume
    ) {
    }

    private record PricePlan(
            long planId,
            long contractVersion,
            long sourceCloseRunId,
            LocalDate sourceBusinessDate,
            long sourceStateVersion,
            String status
    ) {
    }

    private record Target(
            String symbol,
            long sourceTradableShares,
            long targetTradableShares,
            BigDecimal targetReferencePrice,
            long targetDailyVolume,
            String lifecycleStatus
    ) {

        private BigDecimal floatCapitalization() {
            return targetReferencePrice.multiply(
                    BigDecimal.valueOf(targetTradableShares)
            );
        }
    }

    private record AutoMarketSource(
            String symbol,
            boolean enabled,
            int maxOrderQuantity,
            int orderTtlSeconds,
            long tradableShares
    ) {
    }

    private record AutoMarketCapacityPlan(
            AutoMarketSource source,
            int targetMaxOrderQuantity,
            long targetTradableShares,
            BigDecimal maxOrderFloatRate,
            long targetDailyVolume
    ) {
    }

    private record LiquiditySource(
            long mandateId,
            long accountId,
            String symbol,
            long policyVersion,
            long referenceDailyVolume,
            long maxOrderQuantity,
            BigDecimal maxSingleOrderParticipationRate,
            long sourceTargetInventoryQuantity,
            long inventoryBandQuantity,
            BigDecimal dailyLossLimitAmount,
            long tradableShares,
            BigDecimal sourceAccountNav,
            BigDecimal targetAccountNav,
            long sourceHoldingQuantity,
            long sourceReservedQuantity
    ) {
    }

    private record LiquidityPlan(
            LiquiditySource source,
            long targetPolicyVersion,
            long targetReferenceDailyVolume,
            long targetMaxOrderQuantity,
            long targetTargetInventoryQuantity,
            long targetInventoryBandQuantity,
            BigDecimal targetDailyLossLimitAmount,
            long targetTradableShares,
            BigDecimal inventoryBandFloatRate,
            BigDecimal dailyLossNavRate
    ) {
    }

    private record InstitutionPortfolio(
            long portfolioId,
            long accountId,
            String portfolioCode,
            String investmentStyle,
            BigDecimal maxStockAllocationRate,
            long policyVersion
    ) {
    }

    private record InstitutionMandate(
            long mandateId,
            long portfolioId,
            String symbol,
            BigDecimal baseSymbolWeight,
            BigDecimal minPortfolioAllocationRate,
            BigDecimal maxPortfolioAllocationRate,
            BigDecimal pricePressureSensitivity,
            BigDecimal momentumSensitivity,
            BigDecimal valueSensitivity,
            BigDecimal reportSensitivity,
            long referenceDailyVolume,
            BigDecimal dailyParticipationRate,
            boolean enabled
    ) {
    }

    private record InstitutionPlan(
            InstitutionPortfolio portfolio,
            InstitutionMandate source,
            long targetPolicyVersion,
            String symbol,
            BigDecimal targetBaseSymbolWeight,
            BigDecimal targetMaxPortfolioAllocationRate,
            long targetReferenceDailyVolume,
            BigDecimal targetDailyParticipationRate,
            BigDecimal targetMinPortfolioAllocationRate,
            BigDecimal targetPricePressureSensitivity,
            BigDecimal targetMomentumSensitivity,
            BigDecimal targetValueSensitivity,
            BigDecimal targetReportSensitivity
    ) {
    }

    private record WeightAllocation(
            String symbol,
            BigDecimal weight,
            BigDecimal remainder
    ) {
    }

    private record PersistedCounts(
            int autoMarketConfigCount,
            int liquidityCount,
            int portfolioCount,
            int institutionMandateCount,
            long liquidityTargetVolume
    ) {
    }

    private record SchedulePlan(
            long planId,
            long contractVersion,
            long sourceStateVersion,
            long priceCapitalPlanId
    ) {
    }

    private record PlanRow(
            long planId,
            long contractVersion,
            long priceCapitalPlanId,
            String rebaseStage,
            String status,
            long sourceCloseRunId,
            LocalDate sourceBusinessDate,
            long sourceStateVersion,
            LocalDate effectiveBusinessDate,
            long targetDailyVolume,
            int targetLiquidityMandateCount,
            int targetAutoMarketConfigCount,
            int targetInstitutionPortfolioCount,
            int targetInstitutionMandateCount,
            BigDecimal targetInstitutionGrossParticipationRate,
            BigDecimal minimumInstitutionBuyParticipationRate,
            BigDecimal minimumInstitutionSellParticipationRate,
            String changeReason,
            String createdBy,
            LocalDateTime createdAt,
            LocalDateTime scheduledAt,
            String scheduledBy,
            LocalDateTime appliedAt,
            LocalDateTime failedAt,
            String failureMessage
    ) {
    }
}
