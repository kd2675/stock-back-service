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
import stock.back.service.market.vo.ScaledMarketRebasePreviewResponse;
import stock.back.service.market.vo.ScaledMarketShareRebasePlanRequest;
import stock.back.service.market.vo.ScaledMarketShareRebasePlanResponse;
import stock.back.service.market.vo.ScaledMarketShareRebaseScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

@Service
public class ScaledMarketShareRebasePlanService {

    private static final String SHARE_STRUCTURE = "SHARE_STRUCTURE";
    private static final String DRAFT = "DRAFT";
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
    private final ScaledMarketRebasePreviewService previewService;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;

    public ScaledMarketShareRebasePlanService(
            JdbcTemplate jdbcTemplate,
            ScaledMarketRebasePreviewService previewService,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.namedParameterJdbcTemplate =
                new NamedParameterJdbcTemplate(jdbcTemplate);
        this.previewService = previewService;
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketShareRebasePlanResponse createDraft(
            long contractVersion,
            ScaledMarketShareRebasePlanRequest request,
            String createdBy
    ) {
        String reason = normalizeReason(request);
        String actor = normalizeActor(createdBy);
        marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                "scaled-market share rebase draft"
        );
        lockContract(contractVersion);
        requireNoOpenPlan();

        ScaledMarketRebasePreviewResponse preview =
                previewService.getPreview(contractVersion);
        if (!preview.preconditions().shareRebaseReady()) {
            throw StockException.conflict(
                    "Share rebase preconditions are not satisfied: "
                            + preview.preconditions()
            );
        }
        long stateVersion = lockAndReadStateVersion();
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        LocalDateTime createdAt = clock.simulationDateTime();
        List<String> symbols = preview.symbols().stream()
                .map(ScaledMarketRebasePreviewResponse.SymbolGap::symbol)
                .toList();
        Map<String, List<HoldingSource>> holdingsBySymbol =
                findHoldingSourcesForUpdate(symbols);
        List<HoldingPlan> holdingPlans = buildHoldingPlans(
                preview.symbols(),
                holdingsBySymbol
        );
        List<CapitalCapacityPlan> capitalCapacityPlans =
                buildCapitalCapacityPlans(
                        contractVersion,
                        preview.baselineCloseRunId(),
                        preview.symbols(),
                        holdingPlans.stream()
                                .map(holding -> new ProjectedHolding(
                                        holding.accountId(),
                                        holding.symbol(),
                                        holding.targetQuantity()
                                ))
                                .toList()
                );

        long planId = insertPlan(
                contractVersion,
                preview.baselineCloseRunId(),
                preview.baselineBusinessDate(),
                stateVersion,
                BigDecimal.valueOf(
                        preview.aggregateGap().targetIssuedShares()
                ),
                reason,
                actor,
                createdAt
        );
        insertSymbolPlans(planId, preview.symbols(), createdAt);
        insertHoldingPlans(planId, holdingPlans, createdAt);
        insertCapitalCapacityPlans(
                planId,
                capitalCapacityPlans,
                createdAt
        );
        requirePersistedReconciliation(
                planId,
                preview.aggregateGap().targetIssuedShares(),
                capitalCapacityPlans.size()
        );
        return getPlan(planId);
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketShareRebasePlanResponse schedule(
            long planId,
            ScaledMarketShareRebaseScheduleRequest request,
            String scheduledBy
    ) {
        if (request == null || request.effectiveBusinessDate() == null) {
            throw StockException.badRequest(
                    "Share rebase effective business date is required"
            );
        }
        String actor = normalizeActor(scheduledBy);
        LocalDate permittedBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "scaled-market share rebase schedule"
                );
        if (!request.effectiveBusinessDate().equals(permittedBusinessDate)) {
            throw StockException.conflict(
                    "Share rebase must be scheduled for the prepared business date: "
                            + permittedBusinessDate
            );
        }
        SchedulePlanRow plan = lockDraftPlan(planId);
        if (request.expectedSourceStateVersion() != plan.sourceStateVersion()) {
            throw StockException.conflict(
                    "Share rebase source state version is stale: expected="
                            + request.expectedSourceStateVersion()
                            + ", actual=" + plan.sourceStateVersion()
            );
        }
        long currentStateVersion = lockAndReadStateVersion();
        if (currentStateVersion != plan.sourceStateVersion()) {
            throw StockException.conflict(
                    "Market business state changed after share rebase draft creation: "
                            + currentStateVersion + "/" + plan.sourceStateVersion()
            );
        }
        ScaledMarketRebasePreviewResponse preview =
                previewService.getPreview(plan.contractVersion());
        if (!preview.preconditions().shareRebaseReady()) {
            throw StockException.conflict(
                    "Share rebase preconditions changed before scheduling: "
                            + preview.preconditions()
            );
        }
        lockAndValidateSourceSnapshot(planId, preview);
        requireCapitalCapacitySnapshotUnchanged(
                planId,
                buildCapitalCapacityPlans(
                        plan.contractVersion(),
                        preview.baselineCloseRunId(),
                        preview.symbols(),
                        findProjectedHoldingTargets(planId)
                )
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
                   and rebase_stage = 'SHARE_STRUCTURE'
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
                    "Share rebase plan could not be scheduled: " + planId
            );
        }
        return getPlan(planId);
    }

    @Transactional(
            readOnly = true,
            timeout = 10,
            transactionManager = "pubJdbcTransactionManager"
    )
    public ScaledMarketShareRebasePlanResponse getPlan(long planId) {
        if (planId <= 0L) {
            throw StockException.badRequest("Share rebase plan id must be positive");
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
                        rs.getObject("effective_business_date", LocalDate.class),
                        rs.getObject("scheduled_at", LocalDateTime.class),
                        rs.getString("scheduled_by"),
                        rs.getObject("applied_at", LocalDateTime.class),
                        rs.getObject("failed_at", LocalDateTime.class),
                        rs.getString("failure_message")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Share rebase plan not found: " + planId
                ));
        if (!SHARE_STRUCTURE.equals(plan.rebaseStage())) {
            throw StockException.conflict(
                    "Rebase plan is not a share-structure plan: " + planId
            );
        }
        List<ScaledMarketShareRebasePlanResponse.SymbolPlan> symbols =
                jdbcClient.sql(
                                """
                                select symbol, source_issued_shares,
                                       source_tradable_shares,
                                       source_reference_price,
                                       source_holding_quantity,
                                       source_holder_count,
                                       source_reserved_quantity,
                                       source_underwriter_quantity,
                                       target_issued_shares,
                                       target_tradable_shares,
                                       target_reference_price,
                                       target_market_capitalization,
                                       issued_share_delta,
                                       tradable_share_delta,
                                       current_holding_reconciled,
                                       current_structure_matches_source
                                  from stock_scaled_market_rebase_symbol_plan
                                 where plan_id = :planId
                                 order by symbol
                                """
                        )
                        .param("planId", planId)
                        .query((rs, rowNum) ->
                                new ScaledMarketShareRebasePlanResponse.SymbolPlan(
                                        rs.getString("symbol"),
                                        rs.getLong("source_issued_shares"),
                                        rs.getLong("source_tradable_shares"),
                                        rs.getBigDecimal("source_reference_price"),
                                        rs.getLong("source_holding_quantity"),
                                        rs.getLong("source_holder_count"),
                                        rs.getLong("source_reserved_quantity"),
                                        rs.getLong("source_underwriter_quantity"),
                                        rs.getLong("target_issued_shares"),
                                        rs.getLong("target_tradable_shares"),
                                        rs.getBigDecimal("target_reference_price"),
                                        rs.getBigDecimal(
                                                "target_market_capitalization"
                                        ),
                                        rs.getLong("issued_share_delta"),
                                        rs.getLong("tradable_share_delta"),
                                        rs.getBoolean(
                                                "current_holding_reconciled"
                                        ),
                                        rs.getBoolean(
                                                "current_structure_matches_source"
                                        )
                                ))
                        .list();
        HoldingPlanSummary summary = jdbcClient.sql(
                        """
                        select count(*) as holding_plan_count,
                               coalesce(sum(source_quantity), 0)
                                   as source_quantity,
                               coalesce(sum(target_quantity), 0)
                                   as target_quantity
                          from stock_scaled_market_rebase_holding_plan
                         where plan_id = :planId
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new HoldingPlanSummary(
                        rs.getLong("holding_plan_count"),
                        rs.getLong("source_quantity"),
                        rs.getLong("target_quantity")
                ))
                .single();
        List<ScaledMarketShareRebasePlanResponse.CapitalCapacityPlan>
                capitalCapacity = jdbcClient.sql(
                        """
                        select participant_category, capital_basis,
                               current_account_count,
                               baseline_account_count, source_cash,
                               baseline_aum, target_aum_rate, target_aum,
                               target_holding_market_value, target_cash,
                               cash_delta
                          from stock_scaled_market_rebase_capital_cohort_plan
                         where plan_id = :planId
                         order by participant_category
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) ->
                        new ScaledMarketShareRebasePlanResponse
                                .CapitalCapacityPlan(
                                rs.getString("participant_category"),
                                rs.getString("capital_basis"),
                                rs.getLong("current_account_count"),
                                rs.getLong("baseline_account_count"),
                                rs.getBigDecimal("source_cash"),
                                rs.getBigDecimal("baseline_aum"),
                                rs.getBigDecimal("target_aum_rate"),
                                rs.getBigDecimal("target_aum"),
                                rs.getBigDecimal(
                                        "target_holding_market_value"
                                ),
                                rs.getBigDecimal("target_cash"),
                                rs.getBigDecimal("cash_delta")
                        ))
                .list();
        BigDecimal projectedTargetAum = capitalCapacity.stream()
                .map(ScaledMarketShareRebasePlanResponse
                        .CapitalCapacityPlan::targetAum)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal projectedTargetHolding = capitalCapacity.stream()
                .map(ScaledMarketShareRebasePlanResponse
                        .CapitalCapacityPlan
                        ::projectedTargetHoldingMarketValue)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal projectedCashHeadroom = capitalCapacity.stream()
                .map(ScaledMarketShareRebasePlanResponse
                        .CapitalCapacityPlan::projectedCashHeadroom)
                .reduce(ZERO_MONEY, BigDecimal::add);
        boolean projectedCapitalCapacityReconciled =
                !capitalCapacity.isEmpty()
                && capitalCapacity.stream().allMatch(capacity ->
                capacity.targetAum().compareTo(
                        capacity.projectedTargetHoldingMarketValue().add(
                                capacity.projectedCashHeadroom()
                        )
                ) == 0
                        && capacity.projectedCashHeadroom().signum() >= 0
        );
        long targetIssuedShares = plan.targetNumericValue().longValueExact();
        return new ScaledMarketShareRebasePlanResponse(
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
                summary.sourceQuantity(),
                summary.targetQuantity(),
                summary.targetQuantity() == targetIssuedShares,
                capitalCapacity.size(),
                projectedTargetAum,
                projectedTargetHolding,
                projectedCashHeadroom,
                projectedCapitalCapacityReconciled,
                capitalCapacity,
                symbols
        );
    }

    private void lockContract(long contractVersion) {
        List<Long> rows = jdbcTemplate.query(
                """
                select contract_version
                  from stock_scaled_market_contract
                 where contract_version = ?
                   and status = 'DRAFT'
                 for update
                """,
                (rs, rowNum) -> rs.getLong(1),
                contractVersion
        );
        if (rows.size() != 1) {
            throw StockException.conflict(
                    "Exactly one DRAFT scaled-market contract is required: "
                            + contractVersion
            );
        }
    }

    private void requireNoOpenPlan() {
        List<Long> rows = jdbcTemplate.query(
                """
                select plan_id
                  from stock_scaled_market_rebase_plan
                 where rebase_stage = 'SHARE_STRUCTURE'
                   and status in ('DRAFT', 'SCHEDULED', 'APPLYING')
                 order by plan_id
                 for update
                """,
                (rs, rowNum) -> rs.getLong(1)
        );
        if (!rows.isEmpty()) {
            throw StockException.conflict(
                    "An open share-rebase plan already exists: " + rows.getFirst()
            );
        }
    }

    private SchedulePlanRow lockDraftPlan(long planId) {
        if (planId <= 0L) {
            throw StockException.badRequest(
                    "Share rebase plan id must be positive"
            );
        }
        return jdbcTemplate.query(
                        """
                        select plan_id, contract_version, source_state_version
                          from stock_scaled_market_rebase_plan
                         where plan_id = ?
                           and rebase_stage = 'SHARE_STRUCTURE'
                           and status = 'DRAFT'
                         for update
                        """,
                        (rs, rowNum) -> new SchedulePlanRow(
                                rs.getLong("plan_id"),
                                rs.getLong("contract_version"),
                                rs.getLong("source_state_version")
                        ),
                        planId
                )
                .stream()
                .findFirst()
                .orElseThrow(() -> StockException.conflict(
                        "Exactly one DRAFT share-rebase plan is required: "
                                + planId
                ));
    }

    private void lockAndValidateSourceSnapshot(
            long planId,
            ScaledMarketRebasePreviewResponse preview
    ) {
        List<PlannedSymbolSnapshot> plannedSymbols = jdbcTemplate.query(
                """
                select symbol, source_issued_shares, source_tradable_shares,
                       target_issued_shares, target_tradable_shares
                  from stock_scaled_market_rebase_symbol_plan
                 where plan_id = ?
                 order by symbol
                 for update
                """,
                (rs, rowNum) -> new PlannedSymbolSnapshot(
                        rs.getString("symbol"),
                        rs.getLong("source_issued_shares"),
                        rs.getLong("source_tradable_shares"),
                        rs.getLong("target_issued_shares"),
                        rs.getLong("target_tradable_shares")
                ),
                planId
        );
        if (plannedSymbols.size() != preview.symbols().size()) {
            throw StockException.conflict(
                    "Share rebase symbol plan no longer matches the target contract"
            );
        }
        Map<String, ScaledMarketRebasePreviewResponse.SymbolGap> gapBySymbol =
                new LinkedHashMap<>();
        preview.symbols().forEach(gap -> gapBySymbol.put(gap.symbol(), gap));
        for (PlannedSymbolSnapshot planned : plannedSymbols) {
            ScaledMarketRebasePreviewResponse.SymbolGap gap =
                    gapBySymbol.get(planned.symbol());
            if (gap == null
                    || planned.sourceIssuedShares()
                    != gap.currentIssuedShares()
                    || planned.sourceTradableShares()
                    != gap.currentTradableShares()
                    || planned.targetIssuedShares()
                    != gap.targetIssuedShares()
                    || planned.targetTradableShares()
                    != gap.targetTradableShares()) {
                throw StockException.conflict(
                        "Share rebase symbol snapshot changed before scheduling: "
                                + planned.symbol()
                );
            }
        }

        List<String> symbols = plannedSymbols.stream()
                .map(PlannedSymbolSnapshot::symbol)
                .toList();
        Map<String, List<HoldingSource>> currentBySymbol =
                findHoldingSourcesForUpdate(symbols);
        List<PlannedHoldingSource> plannedHoldings = jdbcTemplate.query(
                """
                select account_id, symbol, allocation_bucket,
                       source_quantity, source_reserved_quantity,
                       source_average_price
                  from stock_scaled_market_rebase_holding_plan
                 where plan_id = ?
                 order by symbol, account_id
                 for update
                """,
                (rs, rowNum) -> new PlannedHoldingSource(
                        rs.getLong("account_id"),
                        rs.getString("symbol"),
                        rs.getString("allocation_bucket"),
                        rs.getLong("source_quantity"),
                        rs.getLong("source_reserved_quantity"),
                        rs.getBigDecimal("source_average_price")
                ),
                planId
        );
        Map<HoldingKey, PlannedHoldingSource> plannedByKey =
                new LinkedHashMap<>();
        plannedHoldings.forEach(planned -> plannedByKey.put(
                new HoldingKey(planned.accountId(), planned.symbol()),
                planned
        ));
        long currentHoldingCount = currentBySymbol.values().stream()
                .mapToLong(List::size)
                .sum();
        if (plannedByKey.size() != plannedHoldings.size()
                || currentHoldingCount != plannedHoldings.size()) {
            throw StockException.conflict(
                    "Share rebase holder set changed before scheduling"
            );
        }
        currentBySymbol.values().stream()
                .flatMap(List::stream)
                .forEach(current -> {
                    PlannedHoldingSource planned = plannedByKey.get(
                            new HoldingKey(
                                    current.accountId(),
                                    current.symbol()
                            )
                    );
                    String currentBucket = current.lockedBucket()
                            ? "LOCKED"
                            : "TRADABLE";
                    boolean bucketMatched = planned != null
                            && ("UNCHANGED_NEW_LISTING".equals(
                                    planned.allocationBucket()
                            ) || currentBucket.equals(
                                    planned.allocationBucket()
                            ));
                    if (planned == null
                            || planned.sourceQuantity() != current.quantity()
                            || planned.sourceReservedQuantity()
                            != current.reservedQuantity()
                            || planned.sourceAveragePrice().compareTo(
                                    current.averagePrice()
                            ) != 0
                            || !bucketMatched) {
                        throw StockException.conflict(
                                "Share rebase holding snapshot changed before scheduling: "
                                        + current.symbol() + "/"
                                        + current.accountId()
                        );
                    }
                });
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

    private Map<String, List<HoldingSource>> findHoldingSourcesForUpdate(
            List<String> symbols
    ) {
        List<HoldingSource> rows = namedParameterJdbcTemplate.query(
                """
                select holding.account_id, holding.symbol, holding.quantity,
                       holding.reserved_quantity, holding.average_price,
                       case when exists (
                           select 1
                             from stock_market_participant_account participant_account
                            where participant_account.account_id = holding.account_id
                              and participant_account.account_role = 'SYSTEM_CUSTODY'
                              and participant_account.desk_code =
                                  concat('ISSUANCE_LOCKUP:', holding.symbol)
                              and participant_account.status = 'ACTIVE'
                       ) then true else false end as locked_bucket
                  from stock_holding holding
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
                        rs.getBoolean("locked_bucket")
                )
        );
        Map<String, List<HoldingSource>> grouped = new LinkedHashMap<>();
        symbols.forEach(symbol -> grouped.put(symbol, new ArrayList<>()));
        rows.forEach(row -> grouped.get(row.symbol()).add(row));
        return grouped;
    }

    private List<HoldingPlan> buildHoldingPlans(
            List<ScaledMarketRebasePreviewResponse.SymbolGap> gaps,
            Map<String, List<HoldingSource>> holdingsBySymbol
    ) {
        List<HoldingPlan> plans = new ArrayList<>();
        for (ScaledMarketRebasePreviewResponse.SymbolGap gap : gaps) {
            List<HoldingSource> sources = holdingsBySymbol.getOrDefault(
                    gap.symbol(),
                    List.of()
            );
            long sourceTotal = sources.stream()
                    .mapToLong(HoldingSource::quantity)
                    .reduce(0L, Math::addExact);
            if (sourceTotal != gap.currentIssuedShares()) {
                throw StockException.conflict(
                        "Current holdings do not reconcile before share rebase: "
                                + gap.symbol()
                );
            }
            List<HoldingSource> locked = sources.stream()
                    .filter(HoldingSource::lockedBucket)
                    .toList();
            List<HoldingSource> tradable = sources.stream()
                    .filter(source -> !source.lockedBucket())
                    .toList();
            long sourceLocked = sumQuantity(locked);
            long sourceTradable = sumQuantity(tradable);
            if (sourceTradable != gap.currentTradableShares()
                    || sourceLocked
                    != gap.currentIssuedShares() - gap.currentTradableShares()) {
                throw StockException.conflict(
                        "Holding role buckets do not reconcile to instrument shares: "
                                + gap.symbol()
                );
            }
            long targetLocked =
                    gap.targetIssuedShares() - gap.targetTradableShares();
            plans.addAll(allocateBucket(
                    gap.symbol(),
                    "TRADABLE",
                    tradable,
                    sourceTradable,
                    gap.targetTradableShares()
            ));
            plans.addAll(allocateBucket(
                    gap.symbol(),
                    "LOCKED",
                    locked,
                    sourceLocked,
                    targetLocked
            ));
        }
        long targetTotal = plans.stream()
                .mapToLong(HoldingPlan::targetQuantity)
                .reduce(0L, Math::addExact);
        long expectedTotal = gaps.stream()
                .mapToLong(ScaledMarketRebasePreviewResponse.SymbolGap::targetIssuedShares)
                .reduce(0L, Math::addExact);
        if (targetTotal != expectedTotal) {
            throw new IllegalStateException(
                    "Share-rebase holding allocation does not match target issued shares"
            );
        }
        return plans;
    }

    private List<HoldingPlan> allocateBucket(
            String symbol,
            String bucket,
            List<HoldingSource> sources,
            long sourceTotal,
            long targetTotal
    ) {
        if (targetTotal == 0L) {
            if (sourceTotal != 0L) {
                throw StockException.conflict(
                        "Share-rebase target removes a non-empty allocation bucket: "
                                + symbol + ":" + bucket
                );
            }
            return List.of();
        }
        if (sourceTotal <= 0L || sources.isEmpty()) {
            throw StockException.conflict(
                    "Share-rebase target has no source holders for allocation bucket: "
                            + symbol + ":" + bucket
            );
        }
        BigInteger denominator = BigInteger.valueOf(sourceTotal);
        List<AllocationDraft> drafts = sources.stream()
                .map(source -> {
                    BigInteger numerator = BigInteger.valueOf(source.quantity())
                            .multiply(BigInteger.valueOf(targetTotal));
                    BigInteger[] quotientAndRemainder =
                            numerator.divideAndRemainder(denominator);
                    return new AllocationDraft(
                            source,
                            quotientAndRemainder[0].longValueExact(),
                            quotientAndRemainder[1]
                    );
                })
                .sorted(Comparator
                        .comparing(AllocationDraft::remainder)
                        .reversed()
                        .thenComparingLong(draft -> draft.source().accountId()))
                .toList();
        long floorTotal = drafts.stream()
                .mapToLong(AllocationDraft::floorTarget)
                .reduce(0L, Math::addExact);
        long extraCount = Math.subtractExact(targetTotal, floorTotal);
        if (extraCount < 0L || extraCount > drafts.size()) {
            throw new IllegalStateException(
                    "Largest-remainder allocation count is invalid: "
                            + symbol + ":" + bucket
            );
        }
        Map<Long, HoldingPlan> byAccount = new LinkedHashMap<>();
        for (int index = 0; index < drafts.size(); index++) {
            AllocationDraft draft = drafts.get(index);
            long target = draft.floorTarget() + (index < extraCount ? 1L : 0L);
            byAccount.put(
                    draft.source().accountId(),
                    HoldingPlan.allocated(
                            draft.source(),
                            bucket,
                            target,
                            index + 1L
                    )
            );
        }
        return byAccount.values().stream()
                .sorted(Comparator.comparingLong(HoldingPlan::accountId))
                .toList();
    }

    private List<CapitalCapacityPlan> buildCapitalCapacityPlans(
            long contractVersion,
            Long baselineCloseRunId,
            List<ScaledMarketRebasePreviewResponse.SymbolGap> gaps,
            List<ProjectedHolding> projectedHoldings
    ) {
        if (baselineCloseRunId == null) {
            throw StockException.conflict(
                    "Share-rebase capital capacity requires a pinned baseline"
            );
        }
        Map<String, BigDecimal> targetPriceBySymbol =
                new LinkedHashMap<>();
        gaps.forEach(gap -> targetPriceBySymbol.put(
                gap.symbol(),
                gap.targetReferencePrice()
        ));
        BigDecimal targetMarketCapitalization = gaps.stream()
                .map(ScaledMarketRebasePreviewResponse.SymbolGap
                        ::targetMarketCapitalization)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal baselineMarketCapitalization = jdbcClient.sql(
                        """
                        select coalesce(sum(close_price * issued_shares), 0)
                          from stock_order_book_daily_snapshot
                         where close_run_id = :closeRunId
                           and symbol in (:symbols)
                        """
                )
                .param("closeRunId", baselineCloseRunId)
                .param("symbols", targetPriceBySymbol.keySet())
                .query(BigDecimal.class)
                .single();
        if (baselineMarketCapitalization == null
                || baselineMarketCapitalization.signum() <= 0) {
            throw StockException.conflict(
                    "Share-rebase baseline market capitalization is missing"
            );
        }
        baselineMarketCapitalization =
                money(baselineMarketCapitalization);

        List<AccountCapitalSource> accounts = jdbcTemplate.query(
                """
                select id, participant_category, cash_balance
                  from stock_account
                 where status in ('ACTIVE', 'DETACHED')
                 order by id
                 for update
                """,
                (rs, rowNum) -> new AccountCapitalSource(
                        rs.getLong("id"),
                        rs.getString("participant_category"),
                        rs.getBigDecimal("cash_balance")
                )
        );
        if (accounts.isEmpty()) {
            throw StockException.conflict(
                    "Share-rebase capital capacity contains no current accounts"
            );
        }
        Map<Long, AccountCapitalSource> accountById =
                new LinkedHashMap<>();
        accounts.forEach(account ->
                accountById.put(account.accountId(), account)
        );

        Map<Long, BigDecimal> targetHoldingByAccount =
                new LinkedHashMap<>();
        for (ProjectedHolding holding : projectedHoldings) {
            AccountCapitalSource account =
                    accountById.get(holding.accountId());
            BigDecimal targetPrice =
                    targetPriceBySymbol.get(holding.symbol());
            if (account == null || targetPrice == null) {
                throw StockException.conflict(
                        "Share-rebase projected holding account or symbol "
                                + "is outside the capital contract: "
                                + holding.accountId() + "/"
                                + holding.symbol()
                );
            }
            targetHoldingByAccount.merge(
                    holding.accountId(),
                    targetPrice.multiply(
                            BigDecimal.valueOf(holding.targetQuantity())
                    ),
                    BigDecimal::add
            );
        }
        targetHoldingByAccount.replaceAll(
                (ignored, value) -> money(value)
        );

        List<BaselineCapitalSource> baselineAccounts =
                namedParameterJdbcTemplate.query(
                        """
                        select account_id, participant_category,
                               post_cancel_cash, holding_market_value,
                               reconciliation_status
                          from stock_close_account_snapshot
                         where close_run_id = :closeRunId
                           and account_id in (:accountIds)
                         order by account_id
                        """,
                        new MapSqlParameterSource()
                                .addValue(
                                        "closeRunId",
                                        baselineCloseRunId
                                )
                                .addValue(
                                        "accountIds",
                                        accountById.keySet()
                                ),
                        (rs, rowNum) -> new BaselineCapitalSource(
                                rs.getLong("account_id"),
                                rs.getString("participant_category"),
                                rs.getBigDecimal("post_cancel_cash"),
                                rs.getBigDecimal("holding_market_value"),
                                rs.getString("reconciliation_status")
                        )
                );
        Map<Long, BaselineCapitalSource> baselineByAccount =
                new LinkedHashMap<>();
        for (BaselineCapitalSource baseline : baselineAccounts) {
            AccountCapitalSource account =
                    accountById.get(baseline.accountId());
            if (account == null
                    || baseline.postCancelCash() == null
                    || baseline.holdingMarketValue() == null
                    || !"MATCHED".equals(
                            baseline.reconciliationStatus()
                    )
                    || !account.participantCategory().equals(
                            baseline.participantCategory()
                    )
                    || baselineByAccount.put(
                            baseline.accountId(),
                            baseline
                    ) != null) {
                throw StockException.conflict(
                        "Share-rebase baseline capital account is incomplete "
                                + "or stale: " + baseline.accountId()
                );
            }
        }

        PopulationCapitalContract population = jdbcClient.sql(
                        """
                        select target_auto_participant_aum,
                               target_auto_participant_aum_rate,
                               capital_basis
                          from stock_auto_participant_population_contract
                         where contract_version = :contractVersion
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new PopulationCapitalContract(
                        rs.getBigDecimal(
                                "target_auto_participant_aum"
                        ),
                        rs.getBigDecimal(
                                "target_auto_participant_aum_rate"
                        ),
                        rs.getString("capital_basis")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Share-rebase capital capacity requires a population "
                                + "contract"
                ));

        Map<String, List<AccountCapitalSource>> accountsByCategory =
                new LinkedHashMap<>();
        accounts.forEach(account -> accountsByCategory.computeIfAbsent(
                account.participantCategory(),
                ignored -> new ArrayList<>()
        ).add(account));
        List<CapitalCapacityPlan> plans = new ArrayList<>();
        for (Map.Entry<String, List<AccountCapitalSource>> entry
                : accountsByCategory.entrySet()) {
            String category = entry.getKey();
            List<AccountCapitalSource> categoryAccounts =
                    entry.getValue();
            BigDecimal sourceCash = sumMoney(
                    categoryAccounts.stream()
                            .map(AccountCapitalSource::cashBalance)
                            .toList()
            );
            List<BaselineCapitalSource> categoryBaseline =
                    categoryAccounts.stream()
                            .map(account ->
                                    baselineByAccount.get(
                                            account.accountId()
                                    ))
                            .filter(java.util.Objects::nonNull)
                            .toList();
            BigDecimal baselineCash = sumMoney(
                    categoryBaseline.stream()
                            .map(BaselineCapitalSource::postCancelCash)
                            .toList()
            );
            BigDecimal baselineHolding = sumMoney(
                    categoryBaseline.stream()
                            .map(BaselineCapitalSource
                                    ::holdingMarketValue)
                            .toList()
            );
            BigDecimal baselineAum =
                    money(baselineCash.add(baselineHolding));
            BigDecimal targetHolding = sumMoney(
                    categoryAccounts.stream()
                            .map(account ->
                                    targetHoldingByAccount.getOrDefault(
                                            account.accountId(),
                                            ZERO_MONEY
                                    ))
                            .toList()
            );

            String capitalBasis;
            BigDecimal targetAumRate;
            BigDecimal targetAum;
            if (!ECONOMIC_CATEGORIES.contains(category)) {
                capitalBasis = "PRESERVE_SOURCE_CASH";
                targetAumRate = null;
                targetAum = money(targetHolding.add(sourceCash));
            } else if (AUTO_PARTICIPANT.equals(category)) {
                capitalBasis = "CONTRACT_TARGET_AUM";
                targetAum = money(population.targetAum());
                targetAumRate = divide(
                        targetAum,
                        targetMarketCapitalization,
                        10
                );
                if (!"PRESERVE_BASELINE_AUM_RATE".equals(
                        population.capitalBasis()
                )
                        || targetAumRate.subtract(
                                population.targetAumRate()
                        ).abs().compareTo(RATE_TOLERANCE) > 0) {
                    throw StockException.conflict(
                            "Share-rebase auto-participant capital contract "
                                    + "does not reconcile"
                    );
                }
            } else {
                capitalBasis = "PRESERVE_BASELINE_AUM_RATE";
                targetAumRate = divide(
                        baselineAum,
                        baselineMarketCapitalization,
                        10
                );
                targetAum = money(
                        baselineAum.multiply(
                                targetMarketCapitalization
                        ).divide(
                                baselineMarketCapitalization,
                                10,
                                RoundingMode.HALF_UP
                        )
                );
            }
            BigDecimal targetCash =
                    money(targetAum.subtract(targetHolding));
            if (targetCash.signum() < 0) {
                throw StockException.conflict(
                        "Projected holdings exceed cohort target AUM before "
                                + "share rebase: " + category
                                + ", targetAum=" + targetAum
                                + ", holdings=" + targetHolding
                                + ", shortfall=" + targetCash.abs()
                );
            }
            plans.add(new CapitalCapacityPlan(
                    category,
                    capitalBasis,
                    categoryAccounts.size(),
                    categoryBaseline.size(),
                    sourceCash,
                    baselineCash,
                    baselineHolding,
                    baselineAum,
                    baselineMarketCapitalization,
                    targetAumRate,
                    targetAum,
                    targetHolding,
                    targetCash,
                    money(targetCash.subtract(sourceCash))
            ));
        }
        return plans.stream()
                .sorted(Comparator.comparing(
                        CapitalCapacityPlan::participantCategory
                ))
                .toList();
    }

    private List<ProjectedHolding> findProjectedHoldingTargets(long planId) {
        return jdbcTemplate.query(
                """
                select account_id, symbol, target_quantity
                  from stock_scaled_market_rebase_holding_plan
                 where plan_id = ?
                 order by symbol, account_id
                 for update
                """,
                (rs, rowNum) -> new ProjectedHolding(
                        rs.getLong("account_id"),
                        rs.getString("symbol"),
                        rs.getLong("target_quantity")
                ),
                planId
        );
    }

    private void requireCapitalCapacitySnapshotUnchanged(
            long planId,
            List<CapitalCapacityPlan> current
    ) {
        List<CapitalCapacityPlan> planned = jdbcTemplate.query(
                """
                select participant_category, capital_basis,
                       current_account_count, baseline_account_count,
                       source_cash, baseline_cash,
                       baseline_holding_market_value, baseline_aum,
                       baseline_market_capitalization, target_aum_rate,
                       target_aum, target_holding_market_value,
                       target_cash, cash_delta
                  from stock_scaled_market_rebase_capital_cohort_plan
                 where plan_id = ?
                 order by participant_category
                 for update
                """,
                (rs, rowNum) -> new CapitalCapacityPlan(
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
                ),
                planId
        );
        if (planned.size() != current.size()) {
            throw StockException.conflict(
                    "Share-rebase capital capacity cohort set changed "
                            + "before scheduling"
            );
        }
        for (int index = 0; index < planned.size(); index++) {
            if (!planned.get(index).sameValues(current.get(index))) {
                throw StockException.conflict(
                        "Share-rebase capital capacity changed before "
                                + "scheduling: "
                                + current.get(index).participantCategory()
                );
            }
        }
    }

    private long insertPlan(
            long contractVersion,
            Long sourceCloseRunId,
            LocalDate sourceBusinessDate,
            long sourceStateVersion,
            BigDecimal targetIssuedShares,
            String reason,
            String actor,
            LocalDateTime createdAt
    ) {
        if (sourceCloseRunId == null || sourceBusinessDate == null) {
            throw StockException.conflict(
                    "Share rebase requires a pinned completed baseline"
            );
        }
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
                        scheduled_at, applied_at, failed_at, failure_message
                    ) values (
                        ?, 'SHARE_STRUCTURE', ?, ?, ?, null,
                        'DRAFT', ?, 'SHARES', ?, ?, ?,
                        null, null, null, null
                    )
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            statement.setLong(1, contractVersion);
            statement.setLong(2, sourceCloseRunId);
            statement.setObject(3, sourceBusinessDate);
            statement.setLong(4, sourceStateVersion);
            statement.setBigDecimal(5, targetIssuedShares);
            statement.setString(6, reason);
            statement.setString(7, actor);
            statement.setObject(8, createdAt);
            return statement;
        };
        if (jdbcTemplate.update(creator, keyHolder) != 1
                || keyHolder.getKey() == null) {
            throw new IllegalStateException(
                    "Share-rebase draft plan insertion failed"
            );
        }
        return keyHolder.getKey().longValue();
    }

    private void insertSymbolPlans(
            long planId,
            List<ScaledMarketRebasePreviewResponse.SymbolGap> gaps,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_rebase_symbol_plan(
                    plan_id, symbol, source_issued_shares,
                    source_tradable_shares, source_reference_price,
                    source_holding_quantity, source_holder_count,
                    source_reserved_quantity, source_underwriter_quantity,
                    target_issued_shares, target_tradable_shares,
                    target_reference_price, target_market_capitalization,
                    issued_share_delta, tradable_share_delta,
                    current_holding_reconciled,
                    current_structure_matches_source, created_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                )
                """,
                gaps,
                INSERT_BATCH_SIZE,
                (statement, gap) -> {
                    statement.setLong(1, planId);
                    statement.setString(2, gap.symbol());
                    statement.setLong(3, gap.currentIssuedShares());
                    statement.setLong(4, gap.currentTradableShares());
                    statement.setBigDecimal(5, gap.currentPrice());
                    statement.setLong(6, gap.currentHoldingQuantity());
                    statement.setLong(7, gap.currentHolderCount());
                    statement.setLong(8, gap.currentReservedQuantity());
                    statement.setLong(9, gap.underwriterResidualQuantity());
                    statement.setLong(10, gap.targetIssuedShares());
                    statement.setLong(11, gap.targetTradableShares());
                    statement.setBigDecimal(12, gap.targetReferencePrice());
                    statement.setBigDecimal(
                            13,
                            gap.targetMarketCapitalization()
                    );
                    statement.setLong(
                            14,
                            Math.subtractExact(
                                    gap.targetIssuedShares(),
                                    gap.currentIssuedShares()
                            )
                    );
                    statement.setLong(
                            15,
                            Math.subtractExact(
                                    gap.targetTradableShares(),
                                    gap.currentTradableShares()
                            )
                    );
                    statement.setBoolean(16, gap.currentHoldingReconciled());
                    statement.setBoolean(
                            17,
                            gap.currentMatchesExpectedSourceStructure()
                    );
                    statement.setObject(18, createdAt);
                }
        );
        requireBatchCount(counts, gaps.size(), "symbol");
    }

    private void insertHoldingPlans(
            long planId,
            List<HoldingPlan> plans,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_rebase_holding_plan(
                    plan_id, account_id, symbol, allocation_bucket,
                    source_quantity, target_quantity, quantity_delta,
                    source_reserved_quantity, source_average_price,
                    target_average_price, remainder_rank, created_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                plans,
                INSERT_BATCH_SIZE,
                (statement, plan) -> {
                    statement.setLong(1, planId);
                    statement.setLong(2, plan.accountId());
                    statement.setString(3, plan.symbol());
                    statement.setString(4, plan.allocationBucket());
                    statement.setLong(5, plan.sourceQuantity());
                    statement.setLong(6, plan.targetQuantity());
                    statement.setLong(7, plan.quantityDelta());
                    statement.setLong(8, plan.sourceReservedQuantity());
                    statement.setBigDecimal(9, plan.sourceAveragePrice());
                    statement.setBigDecimal(10, plan.targetAveragePrice());
                    statement.setLong(11, plan.remainderRank());
                    statement.setObject(12, createdAt);
                }
        );
        requireBatchCount(counts, plans.size(), "holding");
    }

    private void insertCapitalCapacityPlans(
            long planId,
            List<CapitalCapacityPlan> plans,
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
                plans,
                INSERT_BATCH_SIZE,
                (statement, plan) -> {
                    statement.setLong(1, planId);
                    statement.setString(
                            2,
                            plan.participantCategory()
                    );
                    statement.setString(3, plan.capitalBasis());
                    statement.setLong(4, plan.currentAccountCount());
                    statement.setLong(5, plan.baselineAccountCount());
                    statement.setBigDecimal(6, plan.sourceCash());
                    statement.setBigDecimal(7, plan.baselineCash());
                    statement.setBigDecimal(
                            8,
                            plan.baselineHoldingMarketValue()
                    );
                    statement.setBigDecimal(9, plan.baselineAum());
                    statement.setBigDecimal(
                            10,
                            plan.baselineMarketCapitalization()
                    );
                    statement.setBigDecimal(11, plan.targetAumRate());
                    statement.setBigDecimal(12, plan.targetAum());
                    statement.setBigDecimal(
                            13,
                            plan.targetHoldingMarketValue()
                    );
                    statement.setBigDecimal(14, plan.targetCash());
                    statement.setBigDecimal(15, plan.cashDelta());
                    statement.setObject(16, createdAt);
                }
        );
        requireBatchCount(counts, plans.size(), "capital capacity");
    }

    private void requireBatchCount(
            int[][] counts,
            int expected,
            String planType
    ) {
        long actual = 0L;
        for (int[] batch : counts) {
            for (int count : batch) {
                if (count == Statement.SUCCESS_NO_INFO) {
                    actual++;
                } else if (count > 0) {
                    actual += count;
                }
            }
        }
        if (actual != expected) {
            throw new IllegalStateException(
                    "Share-rebase " + planType + " plan insert count mismatch: "
                            + actual + "/" + expected
            );
        }
    }

    private void requirePersistedReconciliation(
            long planId,
            long targetIssuedShares,
            int expectedCapitalCapacityCount
    ) {
        PersistedPlanSummary summary = jdbcClient.sql(
                        """
                        select (
                            select coalesce(sum(target_quantity), 0)
                              from stock_scaled_market_rebase_holding_plan
                             where plan_id = :planId
                        ) as target_quantity,
                        (
                            select count(*)
                              from stock_scaled_market_rebase_capital_cohort_plan
                             where plan_id = :planId
                        ) as capital_capacity_count,
                        (
                            select count(*)
                              from stock_scaled_market_rebase_capital_cohort_plan
                             where plan_id = :planId
                               and target_aum
                                   < target_holding_market_value
                        ) as infeasible_capacity_count
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PersistedPlanSummary(
                        rs.getLong("target_quantity"),
                        rs.getLong("capital_capacity_count"),
                        rs.getLong("infeasible_capacity_count")
                ))
                .single();
        if (summary.targetQuantity() != targetIssuedShares
                || summary.capitalCapacityCount()
                != expectedCapitalCapacityCount
                || summary.infeasibleCapacityCount() != 0L) {
            throw new IllegalStateException(
                    "Persisted share-rebase holdings or capital capacity "
                            + "do not reconcile"
            );
        }
    }

    private BigDecimal sumMoney(List<BigDecimal> values) {
        return values.stream()
                .reduce(ZERO_MONEY, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal divide(
            BigDecimal numerator,
            BigDecimal denominator,
            int scale
    ) {
        if (denominator == null || denominator.signum() == 0) {
            return BigDecimal.ZERO.setScale(scale);
        }
        return numerator.divide(
                denominator,
                scale,
                RoundingMode.HALF_UP
        );
    }

    private long sumQuantity(List<HoldingSource> sources) {
        return sources.stream()
                .mapToLong(HoldingSource::quantity)
                .reduce(0L, Math::addExact);
    }

    private String normalizeReason(ScaledMarketShareRebasePlanRequest request) {
        String reason = request == null || request.changeReason() == null
                ? ""
                : request.changeReason().trim();
        if (reason.isEmpty() || reason.length() > 500) {
            throw StockException.badRequest(
                    "Share rebase change reason must contain 1 to 500 characters"
            );
        }
        return reason;
    }

    private String normalizeActor(String actor) {
        String normalized = actor == null || actor.isBlank()
                ? "UNKNOWN_ADMIN"
                : actor.trim();
        if (normalized.length() > 64) {
            throw StockException.badRequest(
                    "Share rebase actor must contain at most 64 characters"
            );
        }
        return normalized;
    }

    private record HoldingSource(
            long accountId,
            String symbol,
            long quantity,
            long reservedQuantity,
            BigDecimal averagePrice,
            boolean lockedBucket
    ) {
    }

    private record AllocationDraft(
            HoldingSource source,
            long floorTarget,
            BigInteger remainder
    ) {
    }

    private record HoldingPlan(
            long accountId,
            String symbol,
            String allocationBucket,
            long sourceQuantity,
            long targetQuantity,
            long quantityDelta,
            long sourceReservedQuantity,
            BigDecimal sourceAveragePrice,
            BigDecimal targetAveragePrice,
            long remainderRank
    ) {
        private static HoldingPlan allocated(
                HoldingSource source,
                String bucket,
                long targetQuantity,
                long remainderRank
        ) {
            return new HoldingPlan(
                    source.accountId(),
                    source.symbol(),
                    bucket,
                    source.quantity(),
                    targetQuantity,
                    Math.subtractExact(targetQuantity, source.quantity()),
                    source.reservedQuantity(),
                    source.averagePrice(),
                    source.averagePrice(),
                    remainderRank
            );
        }

        private static HoldingPlan unchanged(HoldingSource source) {
            return new HoldingPlan(
                    source.accountId(),
                    source.symbol(),
                    "UNCHANGED_NEW_LISTING",
                    source.quantity(),
                    source.quantity(),
                    0L,
                    source.reservedQuantity(),
                    source.averagePrice(),
                    source.averagePrice(),
                    0L
            );
        }
    }

    private record ProjectedHolding(
            long accountId,
            String symbol,
            long targetQuantity
    ) {
    }

    private record AccountCapitalSource(
            long accountId,
            String participantCategory,
            BigDecimal cashBalance
    ) {
    }

    private record BaselineCapitalSource(
            long accountId,
            String participantCategory,
            BigDecimal postCancelCash,
            BigDecimal holdingMarketValue,
            String reconciliationStatus
    ) {
    }

    private record PopulationCapitalContract(
            BigDecimal targetAum,
            BigDecimal targetAumRate,
            String capitalBasis
    ) {
    }

    private record CapitalCapacityPlan(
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
            BigDecimal cashDelta
    ) {

        private boolean sameValues(CapitalCapacityPlan other) {
            return other != null
                    && participantCategory.equals(
                            other.participantCategory
                    )
                    && capitalBasis.equals(other.capitalBasis)
                    && currentAccountCount == other.currentAccountCount
                    && baselineAccountCount == other.baselineAccountCount
                    && same(sourceCash, other.sourceCash)
                    && same(baselineCash, other.baselineCash)
                    && same(
                            baselineHoldingMarketValue,
                            other.baselineHoldingMarketValue
                    )
                    && same(baselineAum, other.baselineAum)
                    && same(
                            baselineMarketCapitalization,
                            other.baselineMarketCapitalization
                    )
                    && sameNullable(
                            targetAumRate,
                            other.targetAumRate
                    )
                    && same(targetAum, other.targetAum)
                    && same(
                            targetHoldingMarketValue,
                            other.targetHoldingMarketValue
                    )
                    && same(targetCash, other.targetCash)
                    && same(cashDelta, other.cashDelta);
        }

        private static boolean same(
                BigDecimal first,
                BigDecimal second
        ) {
            return first != null
                    && second != null
                    && first.compareTo(second) == 0;
        }

        private static boolean sameNullable(
                BigDecimal first,
                BigDecimal second
        ) {
            return first == null
                    ? second == null
                    : second != null && first.compareTo(second) == 0;
        }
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

    private record SchedulePlanRow(
            long planId,
            long contractVersion,
            long sourceStateVersion
    ) {
    }

    private record PlannedSymbolSnapshot(
            String symbol,
            long sourceIssuedShares,
            long sourceTradableShares,
            long targetIssuedShares,
            long targetTradableShares
    ) {
    }

    private record PlannedHoldingSource(
            long accountId,
            String symbol,
            String allocationBucket,
            long sourceQuantity,
            long sourceReservedQuantity,
            BigDecimal sourceAveragePrice
    ) {
    }

    private record HoldingKey(long accountId, String symbol) {
    }

    private record HoldingPlanSummary(
            long holdingPlanCount,
            long sourceQuantity,
            long targetQuantity
    ) {
    }

    private record PersistedPlanSummary(
            long targetQuantity,
            long capitalCapacityCount,
            long infeasibleCapacityCount
    ) {
    }
}
