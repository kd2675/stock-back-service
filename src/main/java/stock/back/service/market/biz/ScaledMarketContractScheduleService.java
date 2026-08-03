package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketContractScheduleRequest;
import stock.back.service.market.vo.ScaledMarketContractScheduleResponse;

@Service
public class ScaledMarketContractScheduleService {

    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final BigDecimal WEIGHT_TOLERANCE =
            new BigDecimal("0.00000001");

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;

    public ScaledMarketContractScheduleService(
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
    public ScaledMarketContractScheduleResponse schedule(
            long contractVersion,
            ScaledMarketContractScheduleRequest request,
            String scheduledBy
    ) {
        validateRequest(contractVersion, request);
        String reason = normalizeReason(request.changeReason());
        String actor = normalizeActor(scheduledBy);
        LocalDate permittedBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "scaled-market contract schedule"
                );
        if (!permittedBusinessDate.equals(
                request.effectiveBusinessDate()
        )) {
            throw StockException.conflict(
                    "Scaled-market contract must be scheduled for the "
                            + "prepared business date: "
                            + permittedBusinessDate
            );
        }

        Contract contract = lockDraftContract(contractVersion);
        requireNoOtherScheduledContract(contractVersion);
        Plan sharePlan = lockPlan(request.shareRebasePlanId());
        Plan pricePlan = lockPlan(request.priceCapitalRebasePlanId());
        Plan roleCapacityPlan = lockPlan(
                request.roleCapacityPlanId()
        );
        validatePlans(
                contract,
                sharePlan,
                pricePlan,
                roleCapacityPlan,
                permittedBusinessDate
        );
        requireRoleCapacityDependency(
                roleCapacityPlan.planId(),
                pricePlan.planId()
        );
        List<Target> targets = lockTargets(
                contract,
                permittedBusinessDate
        );
        Population population = lockPopulation(contractVersion);
        requirePopulationReady(population);
        requireShareStructureReady(contractVersion, targets);
        requireNoMarketBlockers(contractVersion);
        requireV4RuntimeReady(permittedBusinessDate);

        LocalDateTime scheduledAt =
                simulationClockService.currentSnapshot()
                        .simulationDateTime();
        int updated = jdbcTemplate.update(
                """
                update stock_scaled_market_contract
                   set effective_business_date = ?,
                       share_rebase_plan_id = ?,
                       price_capital_rebase_plan_id = ?,
                       role_capacity_plan_id = ?,
                       status = 'SCHEDULED',
                       schedule_reason = ?,
                       scheduled_by = ?,
                       scheduled_at = ?
                 where contract_version = ?
                   and status = 'DRAFT'
                   and effective_business_date is null
                   and share_rebase_plan_id is null
                   and price_capital_rebase_plan_id is null
                   and role_capacity_plan_id is null
                """,
                permittedBusinessDate,
                sharePlan.planId(),
                pricePlan.planId(),
                roleCapacityPlan.planId(),
                reason,
                actor,
                scheduledAt,
                contractVersion
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Scaled-market contract changed before scheduling: "
                            + contractVersion
            );
        }
        return response(
                contract,
                sharePlan,
                pricePlan,
                roleCapacityPlan,
                targets,
                population,
                permittedBusinessDate,
                reason,
                actor,
                scheduledAt
        );
    }

    private void validateRequest(
            long contractVersion,
            ScaledMarketContractScheduleRequest request
    ) {
        if (contractVersion <= 0L) {
            throw StockException.badRequest(
                    "Scaled-market contract version must be positive"
            );
        }
        if (request == null
                || request.effectiveBusinessDate() == null
                || request.shareRebasePlanId() <= 0L
                || request.priceCapitalRebasePlanId() <= 0L
                || request.roleCapacityPlanId() <= 0L) {
            throw StockException.badRequest(
                    "Effective date and positive share/price/role plan ids "
                            + "are required"
            );
        }
        Set<Long> planIds = Set.of(
                request.shareRebasePlanId(),
                request.priceCapitalRebasePlanId(),
                request.roleCapacityPlanId()
        );
        if (planIds.size() != 3) {
            throw StockException.badRequest(
                    "Share, price-capital, and role-capacity plans must be "
                            + "different"
            );
        }
    }

    private Contract lockDraftContract(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select contract_version, baseline_close_run_id,
                               baseline_business_date,
                               target_mature_symbol_count,
                               target_issued_shares,
                               target_market_capitalization,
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
                        rs.getLong("target_issued_shares"),
                        rs.getBigDecimal(
                                "target_market_capitalization"
                        ),
                        rs.getLong("target_daily_volume")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Exactly one DRAFT scaled-market contract is "
                                + "required: " + contractVersion
                ));
    }

    private void requireNoOtherScheduledContract(long contractVersion) {
        List<Long> scheduled = jdbcClient.sql(
                        """
                        select contract_version
                          from stock_scaled_market_contract
                         where status = 'SCHEDULED'
                         order by contract_version
                         for update
                        """
                )
                .query(Long.class)
                .list();
        if (scheduled.stream().anyMatch(version ->
                version != contractVersion
        )) {
            throw StockException.conflict(
                    "Another scaled-market contract is already scheduled: "
                            + scheduled
            );
        }
    }

    private Plan lockPlan(long planId) {
        return jdbcClient.sql(
                        """
                        select plan_id, contract_version, rebase_stage,
                               source_close_run_id, source_business_date,
                               effective_business_date, status
                          from stock_scaled_market_rebase_plan
                         where plan_id = :planId
                         for update
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new Plan(
                        rs.getLong("plan_id"),
                        rs.getLong("contract_version"),
                        rs.getString("rebase_stage"),
                        rs.getLong("source_close_run_id"),
                        rs.getObject(
                                "source_business_date",
                                LocalDate.class
                        ),
                        rs.getObject(
                                "effective_business_date",
                                LocalDate.class
                        ),
                        rs.getString("status")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Scaled-market rebase plan not found: " + planId
                ));
    }

    private void validatePlans(
            Contract contract,
            Plan sharePlan,
            Plan pricePlan,
            Plan roleCapacityPlan,
            LocalDate effectiveBusinessDate
    ) {
        boolean shareValid =
                "SHARE_STRUCTURE".equals(sharePlan.rebaseStage())
                        && "APPLIED".equals(sharePlan.status())
                        && sharePlan.effectiveBusinessDate() != null
                        && !sharePlan.effectiveBusinessDate().isAfter(
                                effectiveBusinessDate
                        );
        boolean priceValid =
                "PRICE_CAPITAL".equals(pricePlan.rebaseStage())
                        && pricePlan.effectiveBusinessDate() != null
                        && (
                        (
                                "SCHEDULED".equals(pricePlan.status())
                                        && effectiveBusinessDate.equals(
                                        pricePlan.effectiveBusinessDate()
                                )
                        )
                                || (
                                "APPLIED".equals(pricePlan.status())
                                        && !pricePlan
                                        .effectiveBusinessDate()
                                        .isAfter(effectiveBusinessDate)
                        )
                );
        boolean roleValid =
                "MARKET_ROLE_CAPACITY".equals(
                        roleCapacityPlan.rebaseStage()
                )
                        && roleCapacityPlan.effectiveBusinessDate()
                        != null
                        && (
                        (
                                "SCHEDULED".equals(
                                        roleCapacityPlan.status()
                                )
                                        && effectiveBusinessDate.equals(
                                        roleCapacityPlan
                                                .effectiveBusinessDate()
                                )
                        )
                                || (
                                "APPLIED".equals(
                                        roleCapacityPlan.status()
                                )
                                        && !roleCapacityPlan
                                        .effectiveBusinessDate()
                                        .isAfter(effectiveBusinessDate)
                        )
                );
        boolean sameContract =
                sharePlan.contractVersion() == contract.contractVersion()
                        && pricePlan.contractVersion()
                        == contract.contractVersion()
                        && roleCapacityPlan.contractVersion()
                        == contract.contractVersion();
        boolean sameBaseline =
                contract.baselineCloseRunId() != null
                        && contract.baselineBusinessDate() != null
                        && sharePlan.sourceCloseRunId()
                        == contract.baselineCloseRunId()
                        && pricePlan.sourceCloseRunId()
                        == contract.baselineCloseRunId()
                        && roleCapacityPlan.sourceCloseRunId()
                        == contract.baselineCloseRunId()
                        && contract.baselineBusinessDate().equals(
                                sharePlan.sourceBusinessDate()
                        )
                        && contract.baselineBusinessDate().equals(
                                pricePlan.sourceBusinessDate()
                        )
                        && contract.baselineBusinessDate().equals(
                                roleCapacityPlan.sourceBusinessDate()
                        );
        if (!shareValid
                || !priceValid
                || !roleValid
                || !sameContract
                || !sameBaseline) {
            throw StockException.conflict(
                    "Scaled-market contract requires one APPLIED share "
                            + "plan, one same-day SCHEDULED or earlier "
                            + "APPLIED price plan, and one same-day "
                            + "SCHEDULED or earlier APPLIED role plan "
                            + "from its fixed baseline"
            );
        }
    }

    private void requireRoleCapacityDependency(
            long roleCapacityPlanId,
            long pricePlanId
    ) {
        Long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_role_capacity_plan
                         where plan_id = :rolePlanId
                           and price_capital_plan_id = :pricePlanId
                        """
                )
                .param("rolePlanId", roleCapacityPlanId)
                .param("pricePlanId", pricePlanId)
                .query(Long.class)
                .single();
        if (count == null || count != 1L) {
            throw StockException.conflict(
                    "Role-capacity plan is not pinned to the selected "
                            + "price-capital plan"
            );
        }
    }

    private List<Target> lockTargets(
            Contract contract,
            LocalDate effectiveBusinessDate
    ) {
        List<Target> targets = jdbcClient.sql(
                        """
                        select symbol, target_issued_share_weight,
                               target_market_cap_weight,
                               target_issued_shares,
                               target_tradable_shares,
                               target_reference_price,
                               target_market_capitalization,
                               target_daily_volume,
                               distributed_tradable_share_rate,
                               lifecycle_status,
                               activation_business_date
                          from stock_scaled_market_symbol_target
                         where contract_version = :contractVersion
                         order by symbol
                         for update
                        """
                )
                .param("contractVersion", contract.contractVersion())
                .query((rs, rowNum) -> new Target(
                        rs.getString("symbol"),
                        rs.getBigDecimal(
                                "target_issued_share_weight"
                        ),
                        rs.getBigDecimal("target_market_cap_weight"),
                        rs.getLong("target_issued_shares"),
                        rs.getLong("target_tradable_shares"),
                        rs.getBigDecimal("target_reference_price"),
                        rs.getBigDecimal(
                                "target_market_capitalization"
                        ),
                        rs.getLong("target_daily_volume"),
                        rs.getBigDecimal(
                                "distributed_tradable_share_rate"
                        ),
                        rs.getString("lifecycle_status"),
                        rs.getObject(
                                "activation_business_date",
                                LocalDate.class
                        )
                ))
                .list();
        validateTargets(
                contract,
                targets,
                effectiveBusinessDate
        );
        return targets;
    }

    private void validateTargets(
            Contract contract,
            List<Target> targets,
            LocalDate effectiveBusinessDate
    ) {
        int matureCount = Math.toIntExact(targets.stream()
                .filter(target -> "MATURE".equals(
                        target.lifecycleStatus()
                ))
                .count());
        long issuedShares = targets.stream()
                .mapToLong(Target::issuedShares)
                .reduce(0L, Math::addExact);
        long dailyVolume = targets.stream()
                .mapToLong(Target::dailyVolume)
                .reduce(0L, Math::addExact);
        BigDecimal capitalization = targets.stream()
                .map(Target::marketCapitalization)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal issuedWeight = targets.stream()
                .map(Target::issuedShareWeight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal capitalizationWeight = targets.stream()
                .map(Target::marketCapitalizationWeight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean rowCountsMatch =
                targets.size() == contract.targetMatureSymbolCount()
                        && matureCount
                        == contract.targetMatureSymbolCount();
        boolean valuesMatch =
                issuedShares == contract.targetIssuedShares()
                        && dailyVolume == contract.targetDailyVolume()
                        && capitalization.compareTo(
                                contract.targetMarketCapitalization()
                        ) == 0
                        && withinWeightTolerance(issuedWeight)
                        && withinWeightTolerance(
                                capitalizationWeight
                        );
        boolean eachTargetReady = targets.stream().allMatch(target ->
                target.tradableShares() > 0L
                        && target.tradableShares()
                        <= target.issuedShares()
                        && target.referencePrice().multiply(
                                BigDecimal.valueOf(
                                        target.issuedShares()
                                )
                        ).compareTo(
                                target.marketCapitalization()
                        ) == 0
                        && target.distributedShareRate()
                        .compareTo(ONE) == 0
                        && target.activationBusinessDate() != null
                        && !target.activationBusinessDate().isAfter(
                                effectiveBusinessDate
                        )
        );
        if (!rowCountsMatch || !valuesMatch || !eachTargetReady) {
            throw StockException.conflict(
                    "Scaled-market symbol targets are not fully "
                            + "reconciled and mature"
            );
        }
    }

    private Population lockPopulation(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select engine_participant_count,
                               represented_participant_count,
                               population_weight,
                               target_auto_participant_aum
                          from stock_auto_participant_population_contract
                         where contract_version = :contractVersion
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new Population(
                        rs.getInt("engine_participant_count"),
                        rs.getLong("represented_participant_count"),
                        rs.getBigDecimal("population_weight"),
                        rs.getBigDecimal(
                                "target_auto_participant_aum"
                        )
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Scaled-market population contract is missing"
                ));
    }

    private void requirePopulationReady(Population population) {
        Integer enabledParticipants = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_auto_participant
                         where enabled = true
                           and withdrawn_at is null
                        """
                )
                .query(Integer.class)
                .single();
        BigDecimal represented = BigDecimal.valueOf(
                population.engineParticipantCount()
        ).multiply(population.populationWeight());
        if (population.engineParticipantCount() <= 0
                || population.representedParticipantCount()
                < population.engineParticipantCount()
                || population.populationWeight().compareTo(ONE) < 0
                || represented.compareTo(BigDecimal.valueOf(
                        population.representedParticipantCount()
                )) != 0
                || population.targetAutoParticipantAum().signum() <= 0
                || enabledParticipants == null
                || enabledParticipants
                != population.engineParticipantCount()) {
            throw StockException.conflict(
                    "Scaled-market population contract does not match "
                            + "enabled engine participants"
            );
        }
    }

    private void requireShareStructureReady(
            long contractVersion,
            List<Target> targets
    ) {
        List<RuntimeSymbol> runtimeSymbols = jdbcClient.sql(
                        """
                        select target.symbol,
                               instrument.issued_shares,
                               instrument.tradable_shares,
                               instrument.enabled as instrument_enabled,
                               market.enabled as market_enabled,
                               market.market_status
                          from stock_scaled_market_symbol_target target
                          join stock_order_book_instrument instrument
                            on instrument.symbol = target.symbol
                          join stock_order_book_market_config market
                            on market.symbol = target.symbol
                         where target.contract_version = :contractVersion
                         order by target.symbol
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new RuntimeSymbol(
                        rs.getString("symbol"),
                        rs.getLong("issued_shares"),
                        rs.getLong("tradable_shares"),
                        rs.getBoolean("instrument_enabled"),
                        rs.getBoolean("market_enabled"),
                        rs.getString("market_status")
                ))
                .list();
        Map<String, Target> targetBySymbol = new LinkedHashMap<>();
        targets.forEach(target ->
                targetBySymbol.put(target.symbol(), target)
        );
        boolean runtimeMatches =
                runtimeSymbols.size() == targets.size()
                        && runtimeSymbols.stream().allMatch(runtime -> {
                            Target target = targetBySymbol.get(
                                    runtime.symbol()
                            );
                            return target != null
                                    && runtime.issuedShares()
                                    == target.issuedShares()
                                    && runtime.tradableShares()
                                    == target.tradableShares()
                                    && runtime.instrumentEnabled()
                                    && runtime.marketEnabled()
                                    && "CLOSED".equals(
                                            runtime.marketStatus()
                                    );
                        });
        List<Holding> holdings = jdbcClient.sql(
                        """
                        select holding.account_id, holding.symbol,
                               holding.quantity,
                               holding.reserved_quantity
                          from stock_holding holding
                          join stock_scaled_market_symbol_target target
                            on target.symbol = holding.symbol
                           and target.contract_version =
                               :contractVersion
                         order by holding.symbol, holding.account_id
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new Holding(
                        rs.getString("symbol"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity")
                ))
                .list();
        Map<String, Long> quantityBySymbol = new LinkedHashMap<>();
        long reservedQuantity = 0L;
        for (Holding holding : holdings) {
            quantityBySymbol.merge(
                    holding.symbol(),
                    holding.quantity(),
                    Math::addExact
            );
            reservedQuantity = Math.addExact(
                    reservedQuantity,
                    holding.reservedQuantity()
            );
        }
        boolean holdingsMatch = reservedQuantity == 0L
                && targets.stream().allMatch(target ->
                quantityBySymbol.getOrDefault(
                        target.symbol(),
                        0L
                ) == target.issuedShares()
        );
        if (!runtimeMatches || !holdingsMatch) {
            throw StockException.conflict(
                    "Applied share structure does not match the exact "
                            + "eight-symbol target"
            );
        }
    }

    private void requireNoMarketBlockers(long contractVersion) {
        MarketBlockers blockers = jdbcClient.sql(
                        """
                        select (
                            select count(*)
                              from stock_order stock_order
                              join stock_scaled_market_symbol_target target
                                on target.symbol = stock_order.symbol
                               and target.contract_version =
                                   :contractVersion
                             where stock_order.market_type = 'ORDER_BOOK'
                               and stock_order.status in (
                                   'PENDING', 'PARTIALLY_FILLED'
                               )
                               and stock_order.quantity
                                   > stock_order.filled_quantity
                        ) as open_orders,
                        (
                            select count(*)
                              from stock_auto_participant_order_intent intent
                              join stock_scaled_market_symbol_target target
                                on target.symbol = intent.symbol
                               and target.contract_version =
                                   :contractVersion
                             where intent.status = 'ACTIVE'
                        ) as active_intents,
                        (
                            select count(*)
                              from stock_corporate_action action
                              join stock_scaled_market_symbol_target target
                                on target.symbol = action.symbol
                               and target.contract_version =
                                   :contractVersion
                             where (
                                   action.status in (
                                       'ANNOUNCED',
                                       'EX_RIGHTS_APPLIED'
                                   )
                                   or (
                                       action.status = 'PAID'
                                       and action.action_type in (
                                           'PAID_IN_CAPITAL_INCREASE',
                                           'BONUS_ISSUE',
                                           'STOCK_DIVIDEND'
                                       )
                                   )
                               )
                        ) as pending_actions,
                        (
                            select count(*)
                              from stock_underwriting_contract contract
                              join stock_scaled_market_symbol_target target
                                on target.symbol = contract.symbol
                               and target.contract_version =
                                   :contractVersion
                              left join stock_holding holding
                                on holding.account_id =
                                   contract.account_id
                               and holding.symbol = contract.symbol
                             where contract.status <> 'CANCELLED'
                               and (
                                   contract.status <> 'COMPLETED'
                                   or coalesce(holding.quantity, 0) <> 0
                                   or coalesce(
                                       holding.reserved_quantity,
                                       0
                                   ) <> 0
                               )
                        ) as unfinished_underwriters,
                        (
                            select count(*)
                              from stock_market_policy_version policy
                              join stock_underwriting_contract contract
                                on contract.contract_code =
                                   policy.scope_key
                              join stock_scaled_market_symbol_target target
                                on target.symbol = contract.symbol
                               and target.contract_version =
                                   :contractVersion
                             where policy.policy_scope =
                                   'UNDERWRITING_CONTRACT'
                               and policy.status in (
                                   'ACTIVE', 'SCHEDULED'
                               )
                        ) as active_underwriter_policies,
                        (
                            select count(*)
                              from stock_scaled_market_liquidity_distribution_plan
                             where contract_version = :contractVersion
                               and status in (
                                   'DRAFT', 'SCHEDULED', 'ACTIVE'
                               )
                        ) as open_liquidity_distribution_plans,
                        (
                            select count(*)
                              from stock_scaled_market_role_redistribution_plan
                             where contract_version = :contractVersion
                               and status in (
                                   'DRAFT', 'SCHEDULED', 'ACTIVE'
                               )
                        ) as open_role_redistribution_plans
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new MarketBlockers(
                        rs.getLong("open_orders"),
                        rs.getLong("active_intents"),
                        rs.getLong("pending_actions"),
                        rs.getLong("unfinished_underwriters"),
                        rs.getLong("active_underwriter_policies"),
                        rs.getLong(
                                "open_liquidity_distribution_plans"
                        ),
                        rs.getLong(
                                "open_role_redistribution_plans"
                        )
                ))
                .single();
        if (blockers.total() != 0L) {
            throw StockException.conflict(
                    "Scaled-market contract blockers remain: " + blockers
            );
        }
    }

    private void requireV4RuntimeReady(LocalDate effectiveBusinessDate) {
        List<Policy> policies = jdbcClient.sql(
                        """
                        select behavior_model_version, status,
                               effective_trade_date, runtime_enabled
                          from stock_auto_participant_policy_revision
                         where status in ('ACTIVE', 'SCHEDULED')
                         order by policy_version
                         for update
                        """
                )
                .query((rs, rowNum) -> new Policy(
                        rs.getString("behavior_model_version"),
                        rs.getString("status"),
                        rs.getObject(
                                "effective_trade_date",
                                LocalDate.class
                        ),
                        rs.getBoolean("runtime_enabled")
                ))
                .list();
        long liveV3 = policies.stream()
                .filter(policy -> "V3".equals(policy.modelVersion()))
                .count();
        long activeV4 = policies.stream()
                .filter(policy -> "V4".equals(policy.modelVersion()))
                .filter(policy -> "ACTIVE".equals(policy.status()))
                .filter(Policy::runtimeEnabled)
                .filter(policy -> policy.effectiveTradeDate() != null)
                .filter(policy -> !policy.effectiveTradeDate().isAfter(
                        effectiveBusinessDate
                ))
                .count();
        long dueScheduledV4 = policies.stream()
                .filter(policy -> "V4".equals(policy.modelVersion()))
                .filter(policy -> "SCHEDULED".equals(policy.status()))
                .filter(policy -> policy.effectiveTradeDate() != null)
                .filter(policy -> !policy.effectiveTradeDate().isAfter(
                        effectiveBusinessDate
                ))
                .count();
        if (liveV3 != 0L
                || activeV4 != 1L
                || dueScheduledV4 > 1L) {
            throw StockException.conflict(
                    "Scaled-market activation requires one executable "
                            + "ACTIVE V4 policy and no live V3 policy"
            );
        }
    }

    private ScaledMarketContractScheduleResponse response(
            Contract contract,
            Plan sharePlan,
            Plan pricePlan,
            Plan roleCapacityPlan,
            List<Target> targets,
            Population population,
            LocalDate effectiveBusinessDate,
            String reason,
            String actor,
            LocalDateTime scheduledAt
    ) {
        int matureCount = Math.toIntExact(targets.stream()
                .filter(target -> "MATURE".equals(
                        target.lifecycleStatus()
                ))
                .count());
        return new ScaledMarketContractScheduleResponse(
                contract.contractVersion(),
                "SCHEDULED",
                effectiveBusinessDate,
                sharePlan.planId(),
                sharePlan.status(),
                pricePlan.planId(),
                pricePlan.status(),
                roleCapacityPlan.planId(),
                roleCapacityPlan.status(),
                targets.size(),
                matureCount,
                contract.targetIssuedShares(),
                contract.targetMarketCapitalization(),
                contract.targetDailyVolume(),
                population.engineParticipantCount(),
                population.representedParticipantCount(),
                population.populationWeight(),
                reason,
                actor,
                scheduledAt
        );
    }

    private boolean withinWeightTolerance(BigDecimal weight) {
        return weight.subtract(ONE).abs()
                .compareTo(WEIGHT_TOLERANCE) <= 0;
    }

    private String normalizeReason(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty() || normalized.length() > 500) {
            throw StockException.badRequest(
                    "Contract schedule reason must contain 1 to 500 "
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

    private record Contract(
            long contractVersion,
            Long baselineCloseRunId,
            LocalDate baselineBusinessDate,
            int targetMatureSymbolCount,
            long targetIssuedShares,
            BigDecimal targetMarketCapitalization,
            long targetDailyVolume
    ) {
    }

    private record Plan(
            long planId,
            long contractVersion,
            String rebaseStage,
            long sourceCloseRunId,
            LocalDate sourceBusinessDate,
            LocalDate effectiveBusinessDate,
            String status
    ) {
    }

    private record Target(
            String symbol,
            BigDecimal issuedShareWeight,
            BigDecimal marketCapitalizationWeight,
            long issuedShares,
            long tradableShares,
            BigDecimal referencePrice,
            BigDecimal marketCapitalization,
            long dailyVolume,
            BigDecimal distributedShareRate,
            String lifecycleStatus,
            LocalDate activationBusinessDate
    ) {
    }

    private record Population(
            int engineParticipantCount,
            long representedParticipantCount,
            BigDecimal populationWeight,
            BigDecimal targetAutoParticipantAum
    ) {
    }

    private record RuntimeSymbol(
            String symbol,
            long issuedShares,
            long tradableShares,
            boolean instrumentEnabled,
            boolean marketEnabled,
            String marketStatus
    ) {
    }

    private record Holding(
            String symbol,
            long quantity,
            long reservedQuantity
    ) {
    }

    private record MarketBlockers(
            long openOrders,
            long activeIntents,
            long pendingActions,
            long unfinishedUnderwriters,
            long activeUnderwriterPolicies,
            long openLiquidityDistributionPlans,
            long openRoleRedistributionPlans
    ) {
        private long total() {
            return Math.addExact(
                    Math.addExact(
                            Math.addExact(openOrders, activeIntents),
                            Math.addExact(
                                    pendingActions,
                                    unfinishedUnderwriters
                            )
                    ),
                    Math.addExact(
                            activeUnderwriterPolicies,
                            Math.addExact(
                                    openLiquidityDistributionPlans,
                                    openRoleRedistributionPlans
                            )
                    )
            );
        }
    }

    private record Policy(
            String modelVersion,
            String status,
            LocalDate effectiveTradeDate,
            boolean runtimeEnabled
    ) {
    }
}
