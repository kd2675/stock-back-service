package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.BigInteger;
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

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketPriceCapitalRebasePlanRequest;
import stock.back.service.market.vo.ScaledMarketPriceCapitalRebasePlanResponse;
import stock.back.service.market.vo.ScaledMarketPriceCapitalRebaseScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

@Service
public class ScaledMarketPriceCapitalRebasePlanService {

    private static final String PRICE_CAPITAL = "PRICE_CAPITAL";
    private static final String DRAFT = "DRAFT";
    private static final String ACTIVE = "ACTIVE";
    private static final String MANUAL_PARTICIPANT =
            "MANUAL_PARTICIPANT";
    private static final String AUTO_PARTICIPANT = "AUTO_PARTICIPANT";
    private static final Set<String> ECONOMIC_CATEGORIES = Set.of(
            "MANUAL_PARTICIPANT",
            AUTO_PARTICIPANT,
            "INSTITUTIONAL_INVESTOR",
            "LIQUIDITY_PROVIDER"
    );
    private static final BigDecimal ZERO_MONEY =
            BigDecimal.ZERO.setScale(2);
    private static final BigDecimal RATE_TOLERANCE =
            new BigDecimal("0.00000001");
    private static final int INSERT_BATCH_SIZE = 500;

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;

    public ScaledMarketPriceCapitalRebasePlanService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.namedParameterJdbcTemplate =
                new NamedParameterJdbcTemplate(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketPriceCapitalRebasePlanResponse createDraft(
            long contractVersion,
            ScaledMarketPriceCapitalRebasePlanRequest request,
            String createdBy
    ) {
        String reason = normalizeReason(request);
        String actor = normalizeActor(createdBy);
        marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market price-capital rebase draft"
        );
        ContractRow contract = lockContract(contractVersion);
        requireNoOpenPlan();
        requireAppliedSharePlan(contractVersion);
        RebaseBaseline baseline = resolveRebaseBaseline(contract);
        requireCompletedBaseline(baseline);
        long sourceStateVersion = lockAndReadStateVersion();
        List<TargetSymbol> targets = lockTargets(contract);
        List<String> symbols = targets.stream()
                .map(TargetSymbol::symbol)
                .toList();
        requireNoMarketBlockers(symbols);
        List<CurrentSymbol> currentSymbols =
                lockAndValidateCurrentSymbols(targets);
        List<HoldingSource> holdings =
                lockAndValidateHoldings(targets, currentSymbols);
        List<AccountSource> accounts = lockCurrentAccounts();
        validateHoldingAccounts(holdings, accounts);
        List<BaselineAccount> baselineAccounts =
                findAndValidateBaselineAccounts(baseline, accounts);
        BigDecimal baselineMarketCapitalization =
                findBaselineMarketCapitalization(baseline, symbols);
        PopulationContract population =
                findPopulationContract(contractVersion);

        List<HoldingPlan> holdingPlans =
                buildHoldingPlans(holdings, currentSymbols);
        Map<Long, BigDecimal> targetHoldingValueByAccount =
                targetHoldingValueByAccount(holdingPlans, currentSymbols);
        List<CohortPlan> cohortPlans = buildCohortPlans(
                contract,
                population,
                accounts,
                baselineAccounts,
                targetHoldingValueByAccount,
                baselineMarketCapitalization
        );
        List<AccountPlan> accountPlans = cohortPlans.stream()
                .flatMap(cohort -> cohort.accounts().stream())
                .sorted(Comparator.comparingLong(AccountPlan::accountId))
                .toList();
        SimulationClockSnapshot clock =
                simulationClockService.currentSnapshot();
        LocalDateTime createdAt = clock.simulationDateTime();
        BigDecimal targetWeightedPrice = divide(
                contract.targetMarketCapitalization(),
                BigDecimal.valueOf(contract.targetIssuedShares()),
                8
        );
        long planId = insertPlan(
                contract,
                baseline,
                sourceStateVersion,
                targetWeightedPrice,
                reason,
                actor,
                createdAt
        );
        insertSymbolPlans(planId, currentSymbols, createdAt);
        insertHoldingPlans(planId, holdingPlans, createdAt);
        insertCohortPlans(planId, cohortPlans, createdAt);
        insertAccountPlans(planId, accountPlans, createdAt);
        requirePersistedReconciliation(
                planId,
                contract.targetMarketCapitalization()
        );
        return getPlan(planId);
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketPriceCapitalRebasePlanResponse schedule(
            long planId,
            ScaledMarketPriceCapitalRebaseScheduleRequest request,
            String scheduledBy
    ) {
        if (request == null || request.effectiveBusinessDate() == null) {
            throw StockException.badRequest(
                    "Price-capital rebase effective business date is required"
            );
        }
        String actor = normalizeActor(scheduledBy);
        LocalDate permittedBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "scaled-market price-capital rebase schedule"
                );
        if (!request.effectiveBusinessDate().equals(permittedBusinessDate)) {
            throw StockException.conflict(
                    "Price-capital rebase must be scheduled for the prepared "
                            + "business date: " + permittedBusinessDate
            );
        }
        SchedulePlanRow plan = lockDraftPlan(planId);
        if (request.expectedSourceStateVersion()
                != plan.sourceStateVersion()) {
            throw StockException.conflict(
                    "Price-capital rebase source state version is stale: "
                            + "expected="
                            + request.expectedSourceStateVersion()
                            + ", actual=" + plan.sourceStateVersion()
            );
        }
        long currentStateVersion = lockAndReadStateVersion();
        if (currentStateVersion != plan.sourceStateVersion()) {
            throw StockException.conflict(
                    "Market business state changed after price-capital rebase "
                            + "draft creation: " + currentStateVersion + "/"
                            + plan.sourceStateVersion()
            );
        }
        ContractRow contract = lockContract(plan.contractVersion());
        requireAppliedSharePlan(plan.contractVersion());
        RebaseBaseline baseline = resolveRebaseBaseline(contract);
        requireCompletedBaseline(baseline);
        if (baseline.closeRunId() != plan.sourceCloseRunId()
                || !baseline.businessDate().equals(
                        plan.sourceBusinessDate()
                )) {
            throw StockException.conflict(
                    "Price-capital rebase baseline changed after draft "
                            + "creation"
            );
        }
        List<TargetSymbol> targets = lockTargets(contract);
        List<String> symbols = targets.stream()
                .map(TargetSymbol::symbol)
                .toList();
        requireNoMarketBlockers(symbols);
        List<CurrentSymbol> currentSymbols =
                lockAndValidateCurrentSymbols(targets);
        List<HoldingSource> holdings =
                lockAndValidateHoldings(targets, currentSymbols);
        List<AccountSource> accounts = lockCurrentAccounts();
        validateHoldingAccounts(holdings, accounts);
        lockAndValidatePlanSources(
                planId,
                currentSymbols,
                holdings,
                accounts
        );
        LocalDateTime scheduledAt =
                simulationClockService.currentSnapshot().simulationDateTime();
        int updated = jdbcTemplate.update(
                """
                update stock_scaled_market_rebase_plan
                   set effective_business_date = ?,
                       status = 'SCHEDULED',
                       scheduled_at = ?,
                       scheduled_by = ?
                 where plan_id = ?
                   and rebase_stage = 'PRICE_CAPITAL'
                   and status = 'DRAFT'
                   and source_state_version = ?
                """,
                permittedBusinessDate,
                scheduledAt,
                actor,
                planId,
                plan.sourceStateVersion()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Price-capital rebase plan could not be scheduled: "
                            + planId
            );
        }
        return getPlan(planId);
    }

    @Transactional(
            readOnly = true,
            timeout = 10,
            transactionManager = "pubJdbcTransactionManager"
    )
    public ScaledMarketPriceCapitalRebasePlanResponse getPlan(long planId) {
        if (planId <= 0L) {
            throw StockException.badRequest(
                    "Price-capital rebase plan id must be positive"
            );
        }
        PlanRow plan = jdbcClient.sql(
                        """
                        select plan_id, contract_version, rebase_stage, status,
                               source_close_run_id, source_business_date,
                               source_state_version, target_numeric_value,
                               target_numeric_unit, change_reason, created_by,
                               created_at, effective_business_date,
                               scheduled_at, scheduled_by, applied_at,
                               failed_at, failure_message
                          from stock_scaled_market_rebase_plan
                         where plan_id = :planId
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PlanRow(
                        rs.getLong("plan_id"),
                        rs.getLong("contract_version"),
                        rs.getString("rebase_stage"),
                        rs.getString("status"),
                        rs.getLong("source_close_run_id"),
                        rs.getObject("source_business_date", LocalDate.class),
                        rs.getLong("source_state_version"),
                        rs.getBigDecimal("target_numeric_value"),
                        rs.getString("target_numeric_unit"),
                        rs.getString("change_reason"),
                        rs.getString("created_by"),
                        rs.getObject("created_at", LocalDateTime.class),
                        rs.getObject(
                                "effective_business_date",
                                LocalDate.class
                        ),
                        rs.getObject("scheduled_at", LocalDateTime.class),
                        rs.getString("scheduled_by"),
                        rs.getObject("applied_at", LocalDateTime.class),
                        rs.getObject("failed_at", LocalDateTime.class),
                        rs.getString("failure_message")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Price-capital rebase plan not found: " + planId
                ));
        if (!PRICE_CAPITAL.equals(plan.rebaseStage())) {
            throw StockException.conflict(
                    "Rebase plan is not a price-capital plan: " + planId
            );
        }
        List<ScaledMarketPriceCapitalRebasePlanResponse.SymbolPlan> symbols =
                findResponseSymbols(planId);
        List<ScaledMarketPriceCapitalRebasePlanResponse.CohortPlan> cohorts =
                findResponseCohorts(planId);
        PlanSummary summary = findPlanSummary(planId);
        BigDecimal sourceMarketCapitalization = symbols.stream()
                .map(ScaledMarketPriceCapitalRebasePlanResponse.SymbolPlan
                        ::sourceMarketCapitalization)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal targetMarketCapitalization = symbols.stream()
                .map(ScaledMarketPriceCapitalRebasePlanResponse.SymbolPlan
                        ::targetMarketCapitalization)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal sourceCash = cohorts.stream()
                .map(ScaledMarketPriceCapitalRebasePlanResponse.CohortPlan
                        ::sourceCash)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal targetCash = cohorts.stream()
                .map(ScaledMarketPriceCapitalRebasePlanResponse.CohortPlan
                        ::targetCash)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal baselineAum = cohorts.stream()
                .map(ScaledMarketPriceCapitalRebasePlanResponse.CohortPlan
                        ::baselineAum)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal targetAum = cohorts.stream()
                .map(ScaledMarketPriceCapitalRebasePlanResponse.CohortPlan
                        ::targetAum)
                .reduce(ZERO_MONEY, BigDecimal::add);
        return new ScaledMarketPriceCapitalRebasePlanResponse(
                plan.planId(),
                plan.contractVersion(),
                plan.rebaseStage(),
                plan.status(),
                plan.sourceCloseRunId(),
                plan.sourceBusinessDate(),
                plan.sourceStateVersion(),
                plan.targetNumericValue(),
                plan.targetNumericUnit(),
                plan.changeReason(),
                plan.createdBy(),
                plan.createdAt(),
                plan.effectiveBusinessDate(),
                plan.scheduledAt(),
                plan.scheduledBy(),
                plan.appliedAt(),
                plan.failedAt(),
                plan.failureMessage(),
                symbols.size(),
                summary.holdingPlanCount(),
                summary.accountPlanCount(),
                sourceMarketCapitalization,
                targetMarketCapitalization,
                sourceCash,
                targetCash,
                targetCash.subtract(sourceCash),
                baselineAum,
                targetAum,
                targetMarketCapitalization.compareTo(
                        summary.contractTargetMarketCapitalization()
                ) == 0,
                targetCash.compareTo(summary.accountTargetCash()) == 0,
                symbols,
                cohorts
        );
    }

    private ContractRow lockContract(long contractVersion) {
        if (contractVersion <= 0L) {
            throw StockException.badRequest(
                    "Scaled-market contract version must be positive"
            );
        }
        return jdbcTemplate.query(
                        """
                        select contract_version, status,
                               baseline_close_run_id,
                               baseline_business_date,
                               target_issued_shares,
                               target_market_capitalization
                          from stock_scaled_market_contract
                         where contract_version = ?
                           and status in ('DRAFT', 'ACTIVE')
                         for update
                        """,
                        (rs, rowNum) -> new ContractRow(
                                rs.getLong("contract_version"),
                                rs.getString("status"),
                                rs.getObject(
                                        "baseline_close_run_id",
                                        Long.class
                                ),
                                rs.getObject(
                                        "baseline_business_date",
                                        LocalDate.class
                                ),
                                rs.getLong("target_issued_shares"),
                                rs.getBigDecimal(
                                        "target_market_capitalization"
                                )
                        ),
                        contractVersion
                )
                .stream()
                .findFirst()
                .orElseThrow(() -> StockException.conflict(
                        "Exactly one DRAFT or ACTIVE scaled-market contract is "
                                + "required: "
                                + contractVersion
                ));
    }

    private void requireNoOpenPlan() {
        List<Long> rows = jdbcTemplate.query(
                """
                select plan_id
                  from stock_scaled_market_rebase_plan
                 where rebase_stage = 'PRICE_CAPITAL'
                   and status in ('DRAFT', 'SCHEDULED', 'APPLYING')
                 order by plan_id
                 for update
                """,
                (rs, rowNum) -> rs.getLong(1)
        );
        if (!rows.isEmpty()) {
            throw StockException.conflict(
                    "An open price-capital rebase plan already exists: "
                            + rows.getFirst()
            );
        }
    }

    private void requireAppliedSharePlan(long contractVersion) {
        Long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_rebase_plan
                         where contract_version = :contractVersion
                           and rebase_stage = 'SHARE_STRUCTURE'
                           and status = 'APPLIED'
                        """
                )
                .param("contractVersion", contractVersion)
                .query(Long.class)
                .single();
        if (count == null || count != 1L) {
            throw StockException.conflict(
                    "Exactly one APPLIED share-structure rebase is required "
                            + "before price-capital planning: "
                            + contractVersion
            );
        }
    }

    private RebaseBaseline resolveRebaseBaseline(ContractRow contract) {
        if ("DRAFT".equals(contract.status())) {
            if (contract.baselineCloseRunId() == null
                    || contract.baselineBusinessDate() == null) {
                throw StockException.conflict(
                        "Price-capital rebase requires a pinned completed "
                                + "baseline"
                );
            }
            return new RebaseBaseline(
                    contract.baselineCloseRunId(),
                    contract.baselineBusinessDate()
            );
        }
        return jdbcTemplate.query(
                        """
                        select close_run.id, close_run.business_date
                          from stock_market_close_run close_run
                          join stock_market_business_state state
                            on state.state_id = 'DEFAULT'
                           and state.active_business_date =
                               close_run.business_date
                         where close_run.symbol is null
                           and close_run.status = 'COMPLETED'
                         order by close_run.id desc
                         limit 1
                         for update
                        """,
                        (rs, rowNum) -> new RebaseBaseline(
                                rs.getLong("id"),
                                rs.getObject(
                                        "business_date",
                                        LocalDate.class
                                )
                        )
                )
                .stream()
                .findFirst()
                .orElseThrow(() -> StockException.conflict(
                        "Active price-capital rebase requires the latest "
                                + "completed full-market close"
                ));
    }

    private void requireCompletedBaseline(RebaseBaseline baseline) {
        if (baseline.closeRunId() <= 0L
                || baseline.businessDate() == null) {
            throw StockException.conflict(
                    "Price-capital rebase requires a pinned completed baseline"
            );
        }
        Long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_market_close_run
                         where id = :closeRunId
                           and symbol is null
                           and business_date = :businessDate
                           and status = 'COMPLETED'
                        """
                )
                .param("closeRunId", baseline.closeRunId())
                .param("businessDate", baseline.businessDate())
                .query(Long.class)
                .single();
        if (count == null || count != 1L) {
            throw StockException.conflict(
                    "Price-capital baseline run is not completed: "
                            + baseline.closeRunId()
            );
        }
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

    private List<TargetSymbol> lockTargets(ContractRow contract) {
        List<TargetSymbol> targets = jdbcTemplate.query(
                """
                select symbol, target_issued_shares,
                       target_tradable_shares, target_reference_price,
                       target_market_capitalization
                  from stock_scaled_market_symbol_target
                 where contract_version = ?
                 order by symbol
                 for update
                """,
                (rs, rowNum) -> new TargetSymbol(
                        rs.getString("symbol"),
                        rs.getLong("target_issued_shares"),
                        rs.getLong("target_tradable_shares"),
                        rs.getBigDecimal("target_reference_price"),
                        rs.getBigDecimal("target_market_capitalization")
                ),
                contract.contractVersion()
        );
        long issuedShares = targets.stream()
                .mapToLong(TargetSymbol::issuedShares)
                .reduce(0L, Math::addExact);
        BigDecimal marketCapitalization = targets.stream()
                .map(TargetSymbol::marketCapitalization)
                .reduce(ZERO_MONEY, BigDecimal::add);
        if (targets.isEmpty()
                || issuedShares != contract.targetIssuedShares()
                || marketCapitalization.compareTo(
                        contract.targetMarketCapitalization()
                ) != 0) {
            throw StockException.conflict(
                    "Price-capital target symbols do not reconcile to contract"
            );
        }
        for (TargetSymbol target : targets) {
            BigDecimal calculated = target.referencePrice().multiply(
                    BigDecimal.valueOf(target.issuedShares())
            );
            if (calculated.compareTo(target.marketCapitalization()) != 0) {
                throw StockException.conflict(
                        "Target price and issued shares do not reconcile to "
                                + "market capitalization: " + target.symbol()
                );
            }
        }
        return targets;
    }

    private void requireNoMarketBlockers(List<String> symbols) {
        MarketBlockers blockers = namedParameterJdbcTemplate.queryForObject(
                """
                select (
                    select count(*)
                      from stock_order_book_market_config market
                     where market.symbol in (:symbols)
                       and market.market_status <> 'CLOSED'
                ) + (
                    select count(*)
                      from stock_order_book_instrument instrument
                     where instrument.symbol in (:symbols)
                       and not exists (
                           select 1
                             from stock_order_book_market_config market
                            where market.symbol = instrument.symbol
                       )
                ) as non_closed_markets,
                (
                    select count(*)
                      from stock_order stock_order
                     where stock_order.market_type = 'ORDER_BOOK'
                       and stock_order.status in (
                           'PENDING', 'PARTIALLY_FILLED'
                       )
                       and stock_order.symbol in (:symbols)
                ) as open_orders,
                (
                    select count(*)
                      from stock_auto_participant_order_intent intent
                     where intent.status = 'ACTIVE'
                       and intent.symbol in (:symbols)
                ) as active_intents,
                (
                    select count(*)
                      from stock_corporate_action action
                     where (
                           action.status in (
                               'ANNOUNCED', 'EX_RIGHTS_APPLIED'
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
                       and action.symbol in (:symbols)
                ) as pending_actions,
                (
                    select count(*)
                      from stock_holding holding
                     where holding.reserved_quantity > 0
                       and holding.symbol in (:symbols)
                ) as reserved_holdings
                """,
                new MapSqlParameterSource("symbols", symbols),
                (rs, rowNum) -> new MarketBlockers(
                        rs.getLong("non_closed_markets"),
                        rs.getLong("open_orders"),
                        rs.getLong("active_intents"),
                        rs.getLong("pending_actions"),
                        rs.getLong("reserved_holdings")
                )
        );
        if (blockers == null || blockers.total() != 0L) {
            throw StockException.conflict(
                    "Price-capital rebase market blockers are present: "
                            + blockers
            );
        }
    }

    private List<CurrentSymbol> lockAndValidateCurrentSymbols(
            List<TargetSymbol> targets
    ) {
        List<String> symbols = targets.stream()
                .map(TargetSymbol::symbol)
                .toList();
        List<CurrentSymbolSource> sources =
                namedParameterJdbcTemplate.query(
                        """
                        select instrument.symbol, instrument.market,
                               instrument.issued_shares,
                               instrument.tradable_shares,
                               instrument.initial_price,
                               price.current_price, price.previous_close,
                               price.provider, price.price_time
                          from stock_order_book_instrument instrument
                          join stock_price price
                            on price.symbol = instrument.symbol
                         where instrument.symbol in (:symbols)
                         order by instrument.symbol
                         for update
                        """,
                        new MapSqlParameterSource("symbols", symbols),
                        (rs, rowNum) -> new CurrentSymbolSource(
                                rs.getString("symbol"),
                                rs.getString("market"),
                                rs.getLong("issued_shares"),
                                rs.getLong("tradable_shares"),
                                rs.getBigDecimal("initial_price"),
                                rs.getBigDecimal("current_price"),
                                rs.getBigDecimal("previous_close"),
                                rs.getString("provider"),
                                rs.getObject(
                                        "price_time",
                                        LocalDateTime.class
                                )
                        )
                );
        Map<String, TargetSymbol> targetBySymbol = new LinkedHashMap<>();
        targets.forEach(target ->
                targetBySymbol.put(target.symbol(), target)
        );
        if (sources.size() != targets.size()) {
            throw StockException.conflict(
                    "Price-capital rebase instrument or price set is incomplete"
            );
        }
        List<CurrentSymbol> current = new ArrayList<>();
        for (CurrentSymbolSource source : sources) {
            TargetSymbol target = targetBySymbol.get(source.symbol());
            if (target == null
                    || source.issuedShares() != target.issuedShares()
                    || source.tradableShares() != target.tradableShares()
                    || source.currentPrice() == null
                    || source.currentPrice().signum() <= 0
                    || !KoreanStockTickSizePolicy.isValidQuotePrice(
                            source.market(),
                            target.referencePrice()
                    )) {
                throw StockException.conflict(
                        "Price-capital source instrument is not ready: "
                                + source.symbol()
                );
            }
            current.add(new CurrentSymbol(source, target));
        }
        return List.copyOf(current);
    }

    private List<HoldingSource> lockAndValidateHoldings(
            List<TargetSymbol> targets,
            List<CurrentSymbol> currentSymbols
    ) {
        List<String> symbols = targets.stream()
                .map(TargetSymbol::symbol)
                .toList();
        List<HoldingSource> holdings = namedParameterJdbcTemplate.query(
                """
                select holding.account_id, holding.symbol,
                       holding.quantity, holding.reserved_quantity,
                       holding.average_price,
                       account.status as account_status,
                       account.participant_category,
                       case when exists (
                           select 1
                             from stock_market_participant_account mapping
                            where mapping.account_id = holding.account_id
                              and mapping.account_role = 'SYSTEM_CUSTODY'
                              and mapping.desk_code =
                                  concat(
                                      'ISSUANCE_LOCKUP:',
                                      holding.symbol
                                  )
                              and mapping.status = 'ACTIVE'
                       ) then true else false end as locked_bucket
                  from stock_holding holding
                  join stock_account account
                    on account.id = holding.account_id
                 where holding.symbol in (:symbols)
                   and holding.quantity > 0
                 order by holding.symbol, holding.account_id
                 for update
                """,
                new MapSqlParameterSource("symbols", symbols),
                (rs, rowNum) -> new HoldingSource(
                        rs.getLong("account_id"),
                        rs.getString("symbol"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity"),
                        rs.getBigDecimal("average_price"),
                        rs.getString("account_status"),
                        rs.getString("participant_category"),
                        rs.getBoolean("locked_bucket")
                )
        );
        Map<String, CurrentSymbol> currentBySymbol = new LinkedHashMap<>();
        currentSymbols.forEach(symbol ->
                currentBySymbol.put(symbol.symbol(), symbol)
        );
        Map<String, Long> quantityBySymbol = new LinkedHashMap<>();
        Map<String, Long> reservedBySymbol = new LinkedHashMap<>();
        holdings.forEach(holding -> {
            if (!"ACTIVE".equals(holding.accountStatus())
                    && !"DETACHED".equals(holding.accountStatus())) {
                throw StockException.conflict(
                        "Closed account holds a scaled-market target: "
                                + holding.accountId() + "/"
                                + holding.symbol()
                );
            }
            quantityBySymbol.merge(
                    holding.symbol(),
                    holding.quantity(),
                    Math::addExact
            );
            reservedBySymbol.merge(
                    holding.symbol(),
                    holding.reservedQuantity(),
                    Math::addExact
            );
        });
        for (CurrentSymbol symbol : currentSymbols) {
            long holdingQuantity =
                    quantityBySymbol.getOrDefault(symbol.symbol(), 0L);
            long reservedQuantity =
                    reservedBySymbol.getOrDefault(symbol.symbol(), 0L);
            if (holdingQuantity != symbol.issuedShares()
                    || reservedQuantity != 0L) {
                throw StockException.conflict(
                        "Price-capital holdings do not reconcile to issued "
                                + "shares: " + symbol.symbol()
                );
            }
            symbol.setHoldingSummary(
                    holdingQuantity,
                    holdings.stream()
                            .filter(row -> row.symbol().equals(
                                    symbol.symbol()
                            ))
                            .count(),
                    reservedQuantity,
                    holdings.stream()
                            .filter(row -> row.symbol().equals(symbol.symbol()))
                            .filter(row -> "ISSUE_UNDERWRITER".equals(
                                    row.participantCategory()
                            ))
                            .mapToLong(HoldingSource::quantity)
                            .reduce(0L, Math::addExact)
            );
        }
        return List.copyOf(holdings);
    }

    private List<AccountSource> lockCurrentAccounts() {
        return jdbcTemplate.query(
                """
                select id, status, participant_category, cash_balance
                  from stock_account
                 where status in ('ACTIVE', 'DETACHED')
                 order by id
                 for update
                """,
                (rs, rowNum) -> new AccountSource(
                        rs.getLong("id"),
                        rs.getString("status"),
                        rs.getString("participant_category"),
                        rs.getBigDecimal("cash_balance")
                )
        );
    }

    private void validateHoldingAccounts(
            List<HoldingSource> holdings,
            List<AccountSource> accounts
    ) {
        Map<Long, AccountSource> accountById = new LinkedHashMap<>();
        accounts.forEach(account ->
                accountById.put(account.accountId(), account)
        );
        for (HoldingSource holding : holdings) {
            AccountSource account = accountById.get(holding.accountId());
            if (account == null
                    || !account.status().equals(holding.accountStatus())
                    || !account.participantCategory().equals(
                            holding.participantCategory()
                    )) {
                throw StockException.conflict(
                        "Price-capital holding account source is stale: "
                                + holding.accountId()
                );
            }
        }
    }

    private List<BaselineAccount> findAndValidateBaselineAccounts(
            RebaseBaseline rebaseBaseline,
            List<AccountSource> accounts
    ) {
        List<Long> currentAccountIds = accounts.stream()
                .map(AccountSource::accountId)
                .toList();
        if (currentAccountIds.isEmpty()) {
            throw StockException.conflict(
                    "Price-capital rebase contains no current accounts"
            );
        }
        List<BaselineAccount> baseline =
                namedParameterJdbcTemplate.query(
                        """
                        select account_id, account_status,
                               participant_category, post_cancel_cash,
                               holding_market_value, reconciliation_status
                          from stock_close_account_snapshot
                         where close_run_id = :closeRunId
                           and account_id in (:accountIds)
                         order by account_id
                        """,
                        new MapSqlParameterSource()
                                .addValue(
                                        "closeRunId",
                                        rebaseBaseline.closeRunId()
                                )
                                .addValue("accountIds", currentAccountIds),
                        (rs, rowNum) -> new BaselineAccount(
                        rs.getLong("account_id"),
                        rs.getString("account_status"),
                        rs.getString("participant_category"),
                        rs.getBigDecimal("post_cancel_cash"),
                        rs.getBigDecimal("holding_market_value"),
                        rs.getString("reconciliation_status")
                ));
        if (baseline.isEmpty()) {
            throw StockException.conflict(
                    "Price-capital baseline contains no account snapshots"
            );
        }
        Map<Long, AccountSource> currentById = new LinkedHashMap<>();
        accounts.forEach(account ->
                currentById.put(account.accountId(), account)
        );
        for (BaselineAccount snapshot : baseline) {
            AccountSource current = currentById.get(snapshot.accountId());
            if (snapshot.postCancelCash() == null
                    || !"MATCHED".equals(snapshot.reconciliationStatus())
                    || current == null
                    || !snapshot.participantCategory().equals(
                            current.participantCategory()
                    )) {
                throw StockException.conflict(
                        "Price-capital baseline account is incomplete or stale: "
                                + snapshot.accountId()
                );
            }
        }
        return baseline;
    }

    private BigDecimal findBaselineMarketCapitalization(
            RebaseBaseline rebaseBaseline,
            List<String> symbols
    ) {
        BigDecimal value = jdbcClient.sql(
                        """
                        select coalesce(
                                   sum(close_price * issued_shares),
                                   0
                               )
                          from stock_order_book_daily_snapshot
                         where close_run_id = :closeRunId
                           and symbol in (:symbols)
                        """
                )
                .param("closeRunId", rebaseBaseline.closeRunId())
                .param("symbols", symbols)
                .query(BigDecimal.class)
                .single();
        if (value == null || value.signum() <= 0) {
            throw StockException.conflict(
                    "Price-capital baseline market capitalization is missing"
            );
        }
        return money(value);
    }

    private PopulationContract findPopulationContract(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select target_auto_participant_aum,
                               target_auto_participant_aum_rate,
                               capital_basis
                          from stock_auto_participant_population_contract
                         where contract_version = :contractVersion
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new PopulationContract(
                        rs.getBigDecimal("target_auto_participant_aum"),
                        rs.getBigDecimal(
                                "target_auto_participant_aum_rate"
                        ),
                        rs.getString("capital_basis")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Price-capital rebase requires a population contract"
                ));
    }

    private List<HoldingPlan> buildHoldingPlans(
            List<HoldingSource> holdings,
            List<CurrentSymbol> currentSymbols
    ) {
        Map<String, CurrentSymbol> symbolByName = new LinkedHashMap<>();
        currentSymbols.forEach(symbol ->
                symbolByName.put(symbol.symbol(), symbol)
        );
        return holdings.stream()
                .map(source -> {
                    CurrentSymbol symbol = symbolByName.get(source.symbol());
                    BigDecimal targetAveragePrice = money(
                            source.averagePrice()
                                    .multiply(symbol.targetReferencePrice())
                                    .divide(
                                            symbol.sourceReferencePrice(),
                                            10,
                                            RoundingMode.HALF_UP
                                    )
                    );
                    return new HoldingPlan(
                            source.accountId(),
                            source.symbol(),
                            source.lockedBucket()
                                    ? "LOCKED"
                                    : "TRADABLE",
                            source.quantity(),
                            source.quantity(),
                            source.reservedQuantity(),
                            source.averagePrice(),
                            targetAveragePrice
                    );
                })
                .toList();
    }

    private Map<Long, BigDecimal> targetHoldingValueByAccount(
            List<HoldingPlan> holdings,
            List<CurrentSymbol> currentSymbols
    ) {
        Map<String, BigDecimal> targetPriceBySymbol =
                new LinkedHashMap<>();
        currentSymbols.forEach(symbol -> targetPriceBySymbol.put(
                symbol.symbol(),
                symbol.targetReferencePrice()
        ));
        Map<Long, BigDecimal> valueByAccount = new LinkedHashMap<>();
        holdings.forEach(holding -> valueByAccount.merge(
                holding.accountId(),
                targetPriceBySymbol.get(holding.symbol()).multiply(
                        BigDecimal.valueOf(holding.targetQuantity())
                ),
                BigDecimal::add
        ));
        valueByAccount.replaceAll((ignored, value) -> money(value));
        return valueByAccount;
    }

    private List<CohortPlan> buildCohortPlans(
            ContractRow contract,
            PopulationContract population,
            List<AccountSource> accounts,
            List<BaselineAccount> baselineAccounts,
            Map<Long, BigDecimal> targetHoldingValueByAccount,
            BigDecimal baselineMarketCapitalization
    ) {
        Map<Long, BaselineAccount> baselineByAccount =
                new LinkedHashMap<>();
        baselineAccounts.forEach(snapshot ->
                baselineByAccount.put(snapshot.accountId(), snapshot)
        );
        Map<String, List<AccountDraft>> draftsByCategory =
                new LinkedHashMap<>();
        accounts.forEach(account -> {
            BaselineAccount baseline =
                    baselineByAccount.get(account.accountId());
            draftsByCategory.computeIfAbsent(
                    account.participantCategory(),
                    ignored -> new ArrayList<>()
            ).add(new AccountDraft(
                    account,
                    baseline,
                    targetHoldingValueByAccount.getOrDefault(
                            account.accountId(),
                            ZERO_MONEY
                    )
            ));
        });
        List<CohortPlan> cohorts = new ArrayList<>();
        for (Map.Entry<String, List<AccountDraft>> entry
                : draftsByCategory.entrySet()) {
            String category = entry.getKey();
            List<AccountDraft> drafts = entry.getValue();
            BigDecimal sourceCash = sum(
                    drafts,
                    draft -> draft.account().cashBalance()
            );
            BigDecimal baselineCash = sum(
                    drafts,
                    AccountDraft::baselineCash
            );
            BigDecimal baselineHolding = sum(
                    drafts,
                    AccountDraft::baselineHoldingMarketValue
            );
            BigDecimal baselineAum =
                    money(baselineCash.add(baselineHolding));
            BigDecimal targetHolding = sum(
                    drafts,
                    AccountDraft::targetHoldingMarketValue
            );
            String capitalBasis;
            BigDecimal targetAumRate;
            BigDecimal targetAum;
            BigDecimal targetCash;
            if (ACTIVE.equals(contract.status())
                    && MANUAL_PARTICIPANT.equals(category)) {
                capitalBasis = "PRESERVE_BASELINE_AUM";
                targetAumRate = null;
                targetAum = baselineAum;
                targetCash = money(targetAum.subtract(targetHolding));
            } else if (!ECONOMIC_CATEGORIES.contains(category)) {
                capitalBasis = "PRESERVE_SOURCE_CASH";
                targetAumRate = null;
                targetCash = sourceCash;
                targetAum = money(targetHolding.add(targetCash));
            } else if (AUTO_PARTICIPANT.equals(category)) {
                capitalBasis = "CONTRACT_TARGET_AUM";
                targetAum = money(population.targetAum());
                targetAumRate = divide(
                        targetAum,
                        contract.targetMarketCapitalization(),
                        10
                );
                if (!("PRESERVE_BASELINE_AUM_RATE".equals(
                        population.capitalBasis()
                ) || "EXTERNAL_REFERENCE".equals(
                        population.capitalBasis()
                ))
                        || targetAumRate.subtract(
                                population.targetAumRate()
                        ).abs().compareTo(RATE_TOLERANCE) > 0) {
                    throw StockException.conflict(
                            "Auto-participant population capital contract "
                                    + "does not reconcile"
                    );
                }
                targetCash = money(targetAum.subtract(targetHolding));
            } else {
                capitalBasis = "PRESERVE_BASELINE_AUM_RATE";
                targetAumRate = divide(
                        baselineAum,
                        baselineMarketCapitalization,
                        10
                );
                targetAum = money(
                        baselineAum.multiply(
                                contract.targetMarketCapitalization()
                        ).divide(
                                baselineMarketCapitalization,
                                10,
                                RoundingMode.HALF_UP
                        )
                );
                targetCash = money(targetAum.subtract(targetHolding));
            }
            if (targetCash.signum() < 0) {
                throw StockException.conflict(
                        "Target holdings exceed preserved cohort AUM: "
                                + category + ", targetAum=" + targetAum
                                + ", holdings=" + targetHolding
                );
            }
            List<AccountPlan> accountPlans = allocateTargetCash(
                    drafts,
                    targetCash,
                    !ECONOMIC_CATEGORIES.contains(category)
            );
            BigDecimal allocatedCash = sum(
                    accountPlans,
                    AccountPlan::targetCashBalance
            );
            if (allocatedCash.compareTo(targetCash) != 0) {
                throw new IllegalStateException(
                        "Price-capital account cash allocation does not "
                                + "reconcile: " + category
                );
            }
            cohorts.add(new CohortPlan(
                    category,
                    capitalBasis,
                    drafts.size(),
                    drafts.stream()
                            .filter(AccountDraft::baselinePresent)
                            .count(),
                    sourceCash,
                    baselineCash,
                    baselineHolding,
                    baselineAum,
                    baselineMarketCapitalization,
                    targetAumRate,
                    targetAum,
                    targetHolding,
                    targetCash,
                    money(targetCash.subtract(sourceCash)),
                    accountPlans
            ));
        }
        return cohorts.stream()
                .sorted(Comparator.comparing(CohortPlan::participantCategory))
                .toList();
    }

    private List<AccountPlan> allocateTargetCash(
            List<AccountDraft> drafts,
            BigDecimal targetCash,
            boolean preserveSourceCash
    ) {
        if (preserveSourceCash) {
            return drafts.stream()
                    .map(draft -> draft.toPreservedCashPlan())
                    .toList();
        }
        List<WeightedAccountDraft> weighted = drafts.stream()
                .map(draft -> {
                    if (draft.baselineCash().signum() > 0) {
                        return new WeightedAccountDraft(
                                draft,
                                "BASELINE_CASH",
                                draft.baselineCash()
                        );
                    }
                    if (!draft.baselinePresent()
                            && draft.account().cashBalance().signum() > 0) {
                        return new WeightedAccountDraft(
                                draft,
                                "CURRENT_CASH",
                                draft.account().cashBalance()
                        );
                    }
                    return new WeightedAccountDraft(
                            draft,
                            "BASELINE_CASH",
                            ZERO_MONEY
                    );
                })
                .toList();
        BigDecimal totalWeight = weighted.stream()
                .map(WeightedAccountDraft::weight)
                .reduce(ZERO_MONEY, BigDecimal::add);
        if (totalWeight.signum() == 0) {
            weighted = drafts.stream()
                    .map(draft -> new WeightedAccountDraft(
                            draft,
                            "EQUAL",
                            BigDecimal.ONE.setScale(2)
                    ))
                    .toList();
            totalWeight = BigDecimal.valueOf(drafts.size()).setScale(2);
        }
        BigInteger targetCents = cents(targetCash);
        BigInteger denominator = cents(totalWeight);
        List<CashAllocationDraft> allocations = new ArrayList<>();
        for (WeightedAccountDraft item : weighted) {
            BigInteger numerator = targetCents.multiply(
                    cents(item.weight())
            );
            BigInteger[] quotientAndRemainder =
                    numerator.divideAndRemainder(denominator);
            allocations.add(new CashAllocationDraft(
                    item,
                    quotientAndRemainder[0],
                    quotientAndRemainder[1]
            ));
        }
        allocations.sort(Comparator
                .comparing(CashAllocationDraft::remainder)
                .reversed()
                .thenComparingLong(allocation ->
                        allocation.weighted().draft()
                                .account().accountId()
                ));
        BigInteger floorTotal = allocations.stream()
                .map(CashAllocationDraft::floorCents)
                .reduce(BigInteger.ZERO, BigInteger::add);
        int extraCentCount = targetCents.subtract(floorTotal).intValueExact();
        if (extraCentCount < 0
                || extraCentCount > allocations.size()) {
            throw new IllegalStateException(
                    "Price-capital cash remainder count is invalid"
            );
        }
        Map<Long, AccountPlan> planByAccount = new LinkedHashMap<>();
        for (int index = 0; index < allocations.size(); index++) {
            CashAllocationDraft allocation = allocations.get(index);
            BigInteger targetAccountCents =
                    allocation.floorCents().add(
                            index < extraCentCount
                                    ? BigInteger.ONE
                                    : BigInteger.ZERO
                    );
            AccountDraft draft = allocation.weighted().draft();
            planByAccount.put(
                    draft.account().accountId(),
                    draft.toAllocatedPlan(
                            moneyFromCents(targetAccountCents),
                            allocation.weighted().basis(),
                            allocation.weighted().weight(),
                            index + 1L
                    )
            );
        }
        return planByAccount.values().stream()
                .sorted(Comparator.comparingLong(AccountPlan::accountId))
                .toList();
    }

    private long insertPlan(
            ContractRow contract,
            RebaseBaseline baseline,
            long sourceStateVersion,
            BigDecimal targetWeightedPrice,
            String reason,
            String actor,
            LocalDateTime createdAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        PreparedStatementCreator creator = connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    insert into stock_scaled_market_rebase_plan(
                        contract_version, rebase_stage,
                        source_close_run_id, source_business_date,
                        source_state_version, effective_business_date,
                        status, target_numeric_value, target_numeric_unit,
                        change_reason, created_by, created_at,
                        scheduled_at, scheduled_by, applied_at,
                        failed_at, failure_message
                    ) values (
                        ?, 'PRICE_CAPITAL', ?, ?, ?, null,
                        'DRAFT', ?, 'WEIGHTED_PRICE_KRW',
                        ?, ?, ?, null, null, null, null, null
                    )
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            statement.setLong(1, contract.contractVersion());
            statement.setLong(2, baseline.closeRunId());
            statement.setObject(3, baseline.businessDate());
            statement.setLong(4, sourceStateVersion);
            statement.setBigDecimal(5, targetWeightedPrice);
            statement.setString(6, reason);
            statement.setString(7, actor);
            statement.setObject(8, createdAt);
            return statement;
        };
        if (jdbcTemplate.update(creator, keyHolder) != 1
                || keyHolder.getKey() == null) {
            throw new IllegalStateException(
                    "Price-capital rebase draft plan insertion failed"
            );
        }
        return keyHolder.getKey().longValue();
    }

    private void insertSymbolPlans(
            long planId,
            List<CurrentSymbol> symbols,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_rebase_symbol_plan(
                    plan_id, symbol, source_issued_shares,
                    source_tradable_shares, source_reference_price,
                    source_initial_price, source_previous_close,
                    source_price_provider, source_price_time,
                    source_holding_quantity, source_holder_count,
                    source_reserved_quantity, source_underwriter_quantity,
                    target_issued_shares, target_tradable_shares,
                    target_reference_price, target_market_capitalization,
                    issued_share_delta, tradable_share_delta,
                    current_holding_reconciled,
                    current_structure_matches_source, created_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    0, 0, true, true, ?
                )
                """,
                symbols,
                INSERT_BATCH_SIZE,
                (statement, symbol) -> {
                    statement.setLong(1, planId);
                    statement.setString(2, symbol.symbol());
                    statement.setLong(3, symbol.issuedShares());
                    statement.setLong(4, symbol.tradableShares());
                    statement.setBigDecimal(
                            5,
                            symbol.sourceReferencePrice()
                    );
                    statement.setBigDecimal(
                            6,
                            symbol.sourceInitialPrice()
                    );
                    statement.setBigDecimal(
                            7,
                            symbol.sourcePreviousClose()
                    );
                    statement.setString(
                            8,
                            symbol.sourcePriceProvider()
                    );
                    statement.setObject(
                            9,
                            symbol.sourcePriceTime()
                    );
                    statement.setLong(10, symbol.holdingQuantity());
                    statement.setLong(11, symbol.holderCount());
                    statement.setLong(12, symbol.reservedQuantity());
                    statement.setLong(13, symbol.underwriterQuantity());
                    statement.setLong(14, symbol.issuedShares());
                    statement.setLong(15, symbol.tradableShares());
                    statement.setBigDecimal(
                            16,
                            symbol.targetReferencePrice()
                    );
                    statement.setBigDecimal(
                            17,
                            symbol.targetMarketCapitalization()
                    );
                    statement.setObject(18, createdAt);
                }
        );
        requireBatchCount(counts, symbols.size(), "symbol");
    }

    private void insertHoldingPlans(
            long planId,
            List<HoldingPlan> holdings,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_rebase_holding_plan(
                    plan_id, account_id, symbol, allocation_bucket,
                    source_quantity, target_quantity, quantity_delta,
                    source_reserved_quantity, source_average_price,
                    target_average_price, remainder_rank, created_at
                ) values (?, ?, ?, ?, ?, ?, 0, ?, ?, ?, 0, ?)
                """,
                holdings,
                INSERT_BATCH_SIZE,
                (statement, holding) -> {
                    statement.setLong(1, planId);
                    statement.setLong(2, holding.accountId());
                    statement.setString(3, holding.symbol());
                    statement.setString(4, holding.allocationBucket());
                    statement.setLong(5, holding.sourceQuantity());
                    statement.setLong(6, holding.targetQuantity());
                    statement.setLong(
                            7,
                            holding.sourceReservedQuantity()
                    );
                    statement.setBigDecimal(
                            8,
                            holding.sourceAveragePrice()
                    );
                    statement.setBigDecimal(
                            9,
                            holding.targetAveragePrice()
                    );
                    statement.setObject(10, createdAt);
                }
        );
        requireBatchCount(counts, holdings.size(), "holding");
    }

    private void insertCohortPlans(
            long planId,
            List<CohortPlan> cohorts,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_rebase_capital_cohort_plan(
                    plan_id, participant_category, capital_basis,
                    current_account_count, baseline_account_count,
                    source_cash, baseline_cash,
                    baseline_holding_market_value, baseline_aum,
                    baseline_market_capitalization, target_aum_rate,
                    target_aum, target_holding_market_value,
                    target_cash, cash_delta, created_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                cohorts,
                INSERT_BATCH_SIZE,
                (statement, cohort) -> {
                    statement.setLong(1, planId);
                    statement.setString(
                            2,
                            cohort.participantCategory()
                    );
                    statement.setString(3, cohort.capitalBasis());
                    statement.setLong(4, cohort.currentAccountCount());
                    statement.setLong(5, cohort.baselineAccountCount());
                    statement.setBigDecimal(6, cohort.sourceCash());
                    statement.setBigDecimal(7, cohort.baselineCash());
                    statement.setBigDecimal(
                            8,
                            cohort.baselineHoldingMarketValue()
                    );
                    statement.setBigDecimal(9, cohort.baselineAum());
                    statement.setBigDecimal(
                            10,
                            cohort.baselineMarketCapitalization()
                    );
                    statement.setBigDecimal(11, cohort.targetAumRate());
                    statement.setBigDecimal(12, cohort.targetAum());
                    statement.setBigDecimal(
                            13,
                            cohort.targetHoldingMarketValue()
                    );
                    statement.setBigDecimal(14, cohort.targetCash());
                    statement.setBigDecimal(15, cohort.cashDelta());
                    statement.setObject(16, createdAt);
                }
        );
        requireBatchCount(counts, cohorts.size(), "capital cohort");
    }

    private void insertAccountPlans(
            long planId,
            List<AccountPlan> accounts,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_rebase_account_plan(
                    plan_id, account_id, account_status,
                    participant_category, baseline_snapshot_present,
                    source_cash_balance, baseline_cash_balance,
                    baseline_holding_market_value, baseline_aum,
                    target_holding_market_value, target_cash_balance,
                    cash_delta, allocation_basis, allocation_weight,
                    remainder_rank, created_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                accounts,
                INSERT_BATCH_SIZE,
                (statement, account) -> {
                    statement.setLong(1, planId);
                    statement.setLong(2, account.accountId());
                    statement.setString(3, account.accountStatus());
                    statement.setString(
                            4,
                            account.participantCategory()
                    );
                    statement.setBoolean(
                            5,
                            account.baselineSnapshotPresent()
                    );
                    statement.setBigDecimal(
                            6,
                            account.sourceCashBalance()
                    );
                    statement.setBigDecimal(
                            7,
                            account.baselineCashBalance()
                    );
                    statement.setBigDecimal(
                            8,
                            account.baselineHoldingMarketValue()
                    );
                    statement.setBigDecimal(9, account.baselineAum());
                    statement.setBigDecimal(
                            10,
                            account.targetHoldingMarketValue()
                    );
                    statement.setBigDecimal(
                            11,
                            account.targetCashBalance()
                    );
                    statement.setBigDecimal(12, account.cashDelta());
                    statement.setString(13, account.allocationBasis());
                    statement.setBigDecimal(
                            14,
                            account.allocationWeight()
                    );
                    statement.setLong(15, account.remainderRank());
                    statement.setObject(16, createdAt);
                }
        );
        requireBatchCount(counts, accounts.size(), "account");
    }

    private void requirePersistedReconciliation(
            long planId,
            BigDecimal targetMarketCapitalization
    ) {
        PersistedReconciliation reconciliation = jdbcClient.sql(
                        """
                        select (
                            select coalesce(
                                       sum(target_market_capitalization),
                                       0
                                   )
                              from stock_scaled_market_rebase_symbol_plan
                             where plan_id = :planId
                        ) as symbol_market_capitalization,
                        (
                            select coalesce(sum(target_cash), 0)
                              from stock_scaled_market_rebase_capital_cohort_plan
                             where plan_id = :planId
                        ) as cohort_target_cash,
                        (
                            select coalesce(sum(target_cash_balance), 0)
                              from stock_scaled_market_rebase_account_plan
                             where plan_id = :planId
                        ) as account_target_cash
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PersistedReconciliation(
                        rs.getBigDecimal(
                                "symbol_market_capitalization"
                        ),
                        rs.getBigDecimal("cohort_target_cash"),
                        rs.getBigDecimal("account_target_cash")
                ))
                .single();
        if (reconciliation.symbolMarketCapitalization().compareTo(
                targetMarketCapitalization
        ) != 0
                || reconciliation.cohortTargetCash().compareTo(
                        reconciliation.accountTargetCash()
                ) != 0) {
            throw new IllegalStateException(
                    "Persisted price-capital rebase plan does not reconcile"
            );
        }
    }

    private SchedulePlanRow lockDraftPlan(long planId) {
        if (planId <= 0L) {
            throw StockException.badRequest(
                    "Price-capital rebase plan id must be positive"
            );
        }
        return jdbcTemplate.query(
                        """
                        select plan_id, contract_version,
                               source_state_version,
                               source_close_run_id,
                               source_business_date
                          from stock_scaled_market_rebase_plan
                         where plan_id = ?
                           and rebase_stage = 'PRICE_CAPITAL'
                           and status = 'DRAFT'
                         for update
                        """,
                        (rs, rowNum) -> new SchedulePlanRow(
                                rs.getLong("plan_id"),
                                rs.getLong("contract_version"),
                                rs.getLong("source_state_version"),
                                rs.getLong("source_close_run_id"),
                                rs.getObject(
                                        "source_business_date",
                                        LocalDate.class
                                )
                        ),
                        planId
                )
                .stream()
                .findFirst()
                .orElseThrow(() -> StockException.conflict(
                        "Exactly one DRAFT price-capital rebase plan is "
                                + "required: " + planId
                ));
    }

    private void lockAndValidatePlanSources(
            long planId,
            List<CurrentSymbol> currentSymbols,
            List<HoldingSource> holdings,
            List<AccountSource> accounts
    ) {
        List<PlannedSymbolSource> plannedSymbols = jdbcTemplate.query(
                """
                select symbol, source_issued_shares,
                       source_tradable_shares, source_reference_price,
                       source_initial_price, source_previous_close,
                       source_price_provider, source_price_time,
                       target_issued_shares, target_tradable_shares,
                       target_reference_price, target_market_capitalization
                  from stock_scaled_market_rebase_symbol_plan
                 where plan_id = ?
                 order by symbol
                 for update
                """,
                (rs, rowNum) -> new PlannedSymbolSource(
                        rs.getString("symbol"),
                        rs.getLong("source_issued_shares"),
                        rs.getLong("source_tradable_shares"),
                        rs.getBigDecimal("source_reference_price"),
                        rs.getBigDecimal("source_initial_price"),
                        rs.getBigDecimal("source_previous_close"),
                        rs.getString("source_price_provider"),
                        rs.getObject(
                                "source_price_time",
                                LocalDateTime.class
                        ),
                        rs.getLong("target_issued_shares"),
                        rs.getLong("target_tradable_shares"),
                        rs.getBigDecimal("target_reference_price"),
                        rs.getBigDecimal("target_market_capitalization")
                ),
                planId
        );
        Map<String, CurrentSymbol> currentBySymbol = new LinkedHashMap<>();
        currentSymbols.forEach(symbol ->
                currentBySymbol.put(symbol.symbol(), symbol)
        );
        if (plannedSymbols.size() != currentSymbols.size()) {
            throw StockException.conflict(
                    "Price-capital symbol set changed before scheduling"
            );
        }
        for (PlannedSymbolSource planned : plannedSymbols) {
            CurrentSymbol current = currentBySymbol.get(planned.symbol());
            if (current == null
                    || planned.sourceIssuedShares()
                    != current.issuedShares()
                    || planned.sourceTradableShares()
                    != current.tradableShares()
                    || planned.sourceReferencePrice().compareTo(
                            current.sourceReferencePrice()
                    ) != 0
                    || planned.sourceInitialPrice().compareTo(
                            current.sourceInitialPrice()
                    ) != 0
                    || planned.sourcePreviousClose().compareTo(
                            current.sourcePreviousClose()
                    ) != 0
                    || !planned.sourcePriceProvider().equals(
                            current.sourcePriceProvider()
                    )
                    || !planned.sourcePriceTime().equals(
                            current.sourcePriceTime()
                    )
                    || planned.targetIssuedShares()
                    != current.issuedShares()
                    || planned.targetTradableShares()
                    != current.tradableShares()
                    || planned.targetReferencePrice().compareTo(
                            current.targetReferencePrice()
                    ) != 0
                    || planned.targetMarketCapitalization().compareTo(
                            current.targetMarketCapitalization()
                    ) != 0) {
                throw StockException.conflict(
                        "Price-capital symbol source changed before "
                                + "scheduling: " + planned.symbol()
                );
            }
        }
        List<PlannedHoldingSource> plannedHoldings =
                jdbcTemplate.query(
                        """
                        select account_id, symbol, source_quantity,
                               source_reserved_quantity,
                               source_average_price
                          from stock_scaled_market_rebase_holding_plan
                         where plan_id = ?
                         order by symbol, account_id
                         for update
                        """,
                        (rs, rowNum) -> new PlannedHoldingSource(
                                rs.getLong("account_id"),
                                rs.getString("symbol"),
                                rs.getLong("source_quantity"),
                                rs.getLong("source_reserved_quantity"),
                                rs.getBigDecimal("source_average_price")
                        ),
                        planId
                );
        Map<HoldingKey, HoldingSource> currentHoldingByKey =
                new LinkedHashMap<>();
        holdings.forEach(holding -> currentHoldingByKey.put(
                new HoldingKey(
                        holding.accountId(),
                        holding.symbol()
                ),
                holding
        ));
        if (plannedHoldings.size() != holdings.size()) {
            throw StockException.conflict(
                    "Price-capital holding set changed before scheduling"
            );
        }
        for (PlannedHoldingSource planned : plannedHoldings) {
            HoldingSource current = currentHoldingByKey.get(
                    new HoldingKey(
                            planned.accountId(),
                            planned.symbol()
                    )
            );
            if (current == null
                    || planned.sourceQuantity() != current.quantity()
                    || planned.sourceReservedQuantity()
                    != current.reservedQuantity()
                    || planned.sourceAveragePrice().compareTo(
                            current.averagePrice()
                    ) != 0) {
                throw StockException.conflict(
                        "Price-capital holding source changed before "
                                + "scheduling: " + planned.accountId() + "/"
                                + planned.symbol()
                );
            }
        }
        List<PlannedAccountSource> plannedAccounts =
                jdbcTemplate.query(
                        """
                        select account_id, account_status,
                               participant_category, source_cash_balance
                          from stock_scaled_market_rebase_account_plan
                         where plan_id = ?
                         order by account_id
                         for update
                        """,
                        (rs, rowNum) -> new PlannedAccountSource(
                                rs.getLong("account_id"),
                                rs.getString("account_status"),
                                rs.getString("participant_category"),
                                rs.getBigDecimal("source_cash_balance")
                        ),
                        planId
                );
        Map<Long, AccountSource> currentAccountById =
                new LinkedHashMap<>();
        accounts.forEach(account ->
                currentAccountById.put(account.accountId(), account)
        );
        if (plannedAccounts.size() != accounts.size()) {
            throw StockException.conflict(
                    "Price-capital account set changed before scheduling"
            );
        }
        for (PlannedAccountSource planned : plannedAccounts) {
            AccountSource current =
                    currentAccountById.get(planned.accountId());
            if (current == null
                    || !planned.accountStatus().equals(current.status())
                    || !planned.participantCategory().equals(
                            current.participantCategory()
                    )
                    || planned.sourceCashBalance().compareTo(
                            current.cashBalance()
                    ) != 0) {
                throw StockException.conflict(
                        "Price-capital account source changed before "
                                + "scheduling: " + planned.accountId()
                );
            }
        }
    }

    private List<ScaledMarketPriceCapitalRebasePlanResponse.SymbolPlan>
    findResponseSymbols(long planId) {
        return jdbcClient.sql(
                        """
                        select symbol, source_issued_shares,
                               source_tradable_shares,
                               source_reference_price,
                               target_reference_price,
                               target_market_capitalization,
                               source_holder_count,
                               source_holding_quantity,
                               source_reserved_quantity
                          from stock_scaled_market_rebase_symbol_plan
                         where plan_id = :planId
                         order by symbol
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> {
                    long issuedShares =
                            rs.getLong("source_issued_shares");
                    BigDecimal sourcePrice =
                            rs.getBigDecimal("source_reference_price");
                    return new ScaledMarketPriceCapitalRebasePlanResponse
                            .SymbolPlan(
                            rs.getString("symbol"),
                            issuedShares,
                            rs.getLong("source_tradable_shares"),
                            sourcePrice,
                            rs.getBigDecimal("target_reference_price"),
                            sourcePrice.multiply(
                                    BigDecimal.valueOf(issuedShares)
                            ),
                            rs.getBigDecimal(
                                    "target_market_capitalization"
                            ),
                            rs.getLong("source_holder_count"),
                            rs.getLong("source_holding_quantity"),
                            rs.getLong("source_reserved_quantity")
                    );
                })
                .list();
    }

    private List<ScaledMarketPriceCapitalRebasePlanResponse.CohortPlan>
    findResponseCohorts(long planId) {
        return jdbcClient.sql(
                        """
                        select participant_category, capital_basis,
                               current_account_count,
                               baseline_account_count, source_cash,
                               baseline_cash,
                               baseline_holding_market_value,
                               baseline_aum,
                               baseline_market_capitalization,
                               target_aum_rate, target_aum,
                               target_holding_market_value,
                               target_cash, cash_delta
                          from stock_scaled_market_rebase_capital_cohort_plan
                         where plan_id = :planId
                         order by participant_category
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) ->
                        new ScaledMarketPriceCapitalRebasePlanResponse
                                .CohortPlan(
                                rs.getString("participant_category"),
                                rs.getString("capital_basis"),
                                rs.getLong("current_account_count"),
                                rs.getLong("baseline_account_count"),
                                rs.getBigDecimal("source_cash"),
                                rs.getBigDecimal("baseline_cash"),
                                rs.getBigDecimal(
                                        "baseline_holding_market_value"
                                ),
                                rs.getBigDecimal("baseline_aum"),
                                rs.getBigDecimal(
                                        "baseline_market_capitalization"
                                ),
                                rs.getBigDecimal("target_aum_rate"),
                                rs.getBigDecimal("target_aum"),
                                rs.getBigDecimal(
                                        "target_holding_market_value"
                                ),
                                rs.getBigDecimal("target_cash"),
                                rs.getBigDecimal("cash_delta")
                        ))
                .list();
    }

    private PlanSummary findPlanSummary(long planId) {
        return jdbcClient.sql(
                        """
                        select (
                            select count(*)
                              from stock_scaled_market_rebase_holding_plan
                             where plan_id = :planId
                        ) as holding_plan_count,
                        (
                            select count(*)
                              from stock_scaled_market_rebase_account_plan
                             where plan_id = :planId
                        ) as account_plan_count,
                        (
                            select target_market_capitalization
                              from stock_scaled_market_contract contract
                              join stock_scaled_market_rebase_plan plan
                                on plan.contract_version =
                                   contract.contract_version
                             where plan.plan_id = :planId
                        ) as contract_target_market_capitalization,
                        (
                            select coalesce(sum(target_cash_balance), 0)
                              from stock_scaled_market_rebase_account_plan
                             where plan_id = :planId
                        ) as account_target_cash
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PlanSummary(
                        rs.getLong("holding_plan_count"),
                        rs.getLong("account_plan_count"),
                        rs.getBigDecimal(
                                "contract_target_market_capitalization"
                        ),
                        rs.getBigDecimal("account_target_cash")
                ))
                .single();
    }

    private void requireBatchCount(
            int[][] counts,
            int expected,
            String label
    ) {
        int actual = 0;
        for (int[] batch : counts) {
            for (int count : batch) {
                if (count != 1 && count != Statement.SUCCESS_NO_INFO) {
                    throw new IllegalStateException(
                            "Price-capital " + label
                                    + " plan insertion failed"
                    );
                }
                actual++;
            }
        }
        if (actual != expected) {
            throw new IllegalStateException(
                    "Price-capital " + label + " plan count mismatch: "
                            + actual + "/" + expected
            );
        }
    }

    private String normalizeReason(
            ScaledMarketPriceCapitalRebasePlanRequest request
    ) {
        String reason = request == null || request.changeReason() == null
                ? ""
                : request.changeReason().trim();
        if (reason.isEmpty() || reason.length() > 500) {
            throw StockException.badRequest(
                    "Price-capital rebase change reason must be 1 to 500 "
                            + "characters"
            );
        }
        return reason;
    }

    private String normalizeActor(String actor) {
        String normalized = actor == null ? "" : actor.trim();
        if (normalized.isEmpty() || normalized.length() > 64) {
            throw StockException.badRequest(
                    "Price-capital rebase actor must be 1 to 64 characters"
            );
        }
        return normalized;
    }

    private BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal divide(
            BigDecimal numerator,
            BigDecimal denominator,
            int scale
    ) {
        if (denominator.signum() == 0) {
            throw new IllegalStateException(
                    "Price-capital ratio denominator must be positive"
            );
        }
        return numerator.divide(
                denominator,
                scale,
                RoundingMode.HALF_UP
        );
    }

    private <T> BigDecimal sum(
            List<T> values,
            java.util.function.Function<T, BigDecimal> mapper
    ) {
        return money(values.stream()
                .map(mapper)
                .reduce(ZERO_MONEY, BigDecimal::add));
    }

    private BigInteger cents(BigDecimal value) {
        return money(value).movePointRight(2).toBigIntegerExact();
    }

    private BigDecimal moneyFromCents(BigInteger cents) {
        return new BigDecimal(cents, 2);
    }

    private record ContractRow(
            long contractVersion,
            String status,
            Long baselineCloseRunId,
            LocalDate baselineBusinessDate,
            long targetIssuedShares,
            BigDecimal targetMarketCapitalization
    ) {
    }

    private record RebaseBaseline(
            long closeRunId,
            LocalDate businessDate
    ) {
    }

    private record TargetSymbol(
            String symbol,
            long issuedShares,
            long tradableShares,
            BigDecimal referencePrice,
            BigDecimal marketCapitalization
    ) {
    }

    private record CurrentSymbolSource(
            String symbol,
            String market,
            long issuedShares,
            long tradableShares,
            BigDecimal initialPrice,
            BigDecimal currentPrice,
            BigDecimal previousClose,
            String provider,
            LocalDateTime priceTime
    ) {
    }

    private static final class CurrentSymbol {

        private final CurrentSymbolSource source;
        private final TargetSymbol target;
        private long holdingQuantity;
        private long holderCount;
        private long reservedQuantity;
        private long underwriterQuantity;

        private CurrentSymbol(
                CurrentSymbolSource source,
                TargetSymbol target
        ) {
            this.source = source;
            this.target = target;
        }

        private void setHoldingSummary(
                long quantity,
                long holders,
                long reserved,
                long underwriter
        ) {
            this.holdingQuantity = quantity;
            this.holderCount = holders;
            this.reservedQuantity = reserved;
            this.underwriterQuantity = underwriter;
        }

        private String symbol() {
            return source.symbol();
        }

        private long issuedShares() {
            return source.issuedShares();
        }

        private long tradableShares() {
            return source.tradableShares();
        }

        private BigDecimal sourceReferencePrice() {
            return source.currentPrice();
        }

        private BigDecimal sourceInitialPrice() {
            return source.initialPrice();
        }

        private BigDecimal sourcePreviousClose() {
            return source.previousClose();
        }

        private String sourcePriceProvider() {
            return source.provider();
        }

        private LocalDateTime sourcePriceTime() {
            return source.priceTime();
        }

        private BigDecimal targetReferencePrice() {
            return target.referencePrice();
        }

        private BigDecimal targetMarketCapitalization() {
            return target.marketCapitalization();
        }

        private long holdingQuantity() {
            return holdingQuantity;
        }

        private long holderCount() {
            return holderCount;
        }

        private long reservedQuantity() {
            return reservedQuantity;
        }

        private long underwriterQuantity() {
            return underwriterQuantity;
        }
    }

    private record HoldingSource(
            long accountId,
            String symbol,
            long quantity,
            long reservedQuantity,
            BigDecimal averagePrice,
            String accountStatus,
            String participantCategory,
            boolean lockedBucket
    ) {
    }

    private record AccountSource(
            long accountId,
            String status,
            String participantCategory,
            BigDecimal cashBalance
    ) {
    }

    private record BaselineAccount(
            long accountId,
            String accountStatus,
            String participantCategory,
            BigDecimal postCancelCash,
            BigDecimal holdingMarketValue,
            String reconciliationStatus
    ) {
    }

    private record PopulationContract(
            BigDecimal targetAum,
            BigDecimal targetAumRate,
            String capitalBasis
    ) {
    }

    private record HoldingPlan(
            long accountId,
            String symbol,
            String allocationBucket,
            long sourceQuantity,
            long targetQuantity,
            long sourceReservedQuantity,
            BigDecimal sourceAveragePrice,
            BigDecimal targetAveragePrice
    ) {
    }

    private record AccountDraft(
            AccountSource account,
            BaselineAccount baseline,
            BigDecimal targetHoldingMarketValue
    ) {

        private boolean baselinePresent() {
            return baseline != null;
        }

        private BigDecimal baselineCash() {
            return baseline == null
                    ? ZERO_MONEY
                    : baseline.postCancelCash();
        }

        private BigDecimal baselineHoldingMarketValue() {
            return baseline == null
                    ? ZERO_MONEY
                    : baseline.holdingMarketValue();
        }

        private BigDecimal baselineAum() {
            return baselineCash().add(
                    baselineHoldingMarketValue()
            ).setScale(2, RoundingMode.HALF_UP);
        }

        private AccountPlan toPreservedCashPlan() {
            return toAllocatedPlan(
                    account.cashBalance(),
                    "PRESERVE_SOURCE_CASH",
                    ZERO_MONEY,
                    0L
            );
        }

        private AccountPlan toAllocatedPlan(
                BigDecimal targetCash,
                String allocationBasis,
                BigDecimal allocationWeight,
                long remainderRank
        ) {
            return new AccountPlan(
                    account.accountId(),
                    account.status(),
                    account.participantCategory(),
                    baselinePresent(),
                    account.cashBalance(),
                    baselineCash(),
                    baselineHoldingMarketValue(),
                    baselineAum(),
                    targetHoldingMarketValue,
                    targetCash,
                    targetCash.subtract(account.cashBalance())
                            .setScale(2, RoundingMode.HALF_UP),
                    allocationBasis,
                    allocationWeight.setScale(
                            2,
                            RoundingMode.HALF_UP
                    ),
                    remainderRank
            );
        }
    }

    private record WeightedAccountDraft(
            AccountDraft draft,
            String basis,
            BigDecimal weight
    ) {
    }

    private record CashAllocationDraft(
            WeightedAccountDraft weighted,
            BigInteger floorCents,
            BigInteger remainder
    ) {
    }

    private record AccountPlan(
            long accountId,
            String accountStatus,
            String participantCategory,
            boolean baselineSnapshotPresent,
            BigDecimal sourceCashBalance,
            BigDecimal baselineCashBalance,
            BigDecimal baselineHoldingMarketValue,
            BigDecimal baselineAum,
            BigDecimal targetHoldingMarketValue,
            BigDecimal targetCashBalance,
            BigDecimal cashDelta,
            String allocationBasis,
            BigDecimal allocationWeight,
            long remainderRank
    ) {
    }

    private record CohortPlan(
            String participantCategory,
            String capitalBasis,
            long currentAccountCount,
            long baselineAccountCount,
            BigDecimal sourceCash,
            BigDecimal baselineCash,
            BigDecimal baselineHoldingMarketValue,
            BigDecimal baselineAum,
            BigDecimal baselineMarketCapitalization,
            BigDecimal targetAumRate,
            BigDecimal targetAum,
            BigDecimal targetHoldingMarketValue,
            BigDecimal targetCash,
            BigDecimal cashDelta,
            List<AccountPlan> accounts
    ) {
    }

    private record MarketBlockers(
            long nonClosedMarkets,
            long openOrders,
            long activeIntents,
            long pendingActions,
            long reservedHoldings
    ) {

        private long total() {
            return Math.addExact(
                    Math.addExact(
                            Math.addExact(
                                    nonClosedMarkets,
                                    openOrders
                            ),
                            Math.addExact(
                                    activeIntents,
                                    pendingActions
                            )
                    ),
                    reservedHoldings
            );
        }
    }

    private record SchedulePlanRow(
            long planId,
            long contractVersion,
            long sourceStateVersion,
            long sourceCloseRunId,
            LocalDate sourceBusinessDate
    ) {
    }

    private record PlanRow(
            long planId,
            long contractVersion,
            String rebaseStage,
            String status,
            long sourceCloseRunId,
            LocalDate sourceBusinessDate,
            long sourceStateVersion,
            BigDecimal targetNumericValue,
            String targetNumericUnit,
            String changeReason,
            String createdBy,
            LocalDateTime createdAt,
            LocalDate effectiveBusinessDate,
            LocalDateTime scheduledAt,
            String scheduledBy,
            LocalDateTime appliedAt,
            LocalDateTime failedAt,
            String failureMessage
    ) {
    }

    private record PersistedReconciliation(
            BigDecimal symbolMarketCapitalization,
            BigDecimal cohortTargetCash,
            BigDecimal accountTargetCash
    ) {
    }

    private record PlannedSymbolSource(
            String symbol,
            long sourceIssuedShares,
            long sourceTradableShares,
            BigDecimal sourceReferencePrice,
            BigDecimal sourceInitialPrice,
            BigDecimal sourcePreviousClose,
            String sourcePriceProvider,
            LocalDateTime sourcePriceTime,
            long targetIssuedShares,
            long targetTradableShares,
            BigDecimal targetReferencePrice,
            BigDecimal targetMarketCapitalization
    ) {
    }

    private record PlannedHoldingSource(
            long accountId,
            String symbol,
            long sourceQuantity,
            long sourceReservedQuantity,
            BigDecimal sourceAveragePrice
    ) {
    }

    private record HoldingKey(long accountId, String symbol) {
    }

    private record PlannedAccountSource(
            long accountId,
            String accountStatus,
            String participantCategory,
            BigDecimal sourceCashBalance
    ) {
    }

    private record PlanSummary(
            long holdingPlanCount,
            long accountPlanCount,
            BigDecimal contractTargetMarketCapitalization,
            BigDecimal accountTargetCash
    ) {
    }
}
