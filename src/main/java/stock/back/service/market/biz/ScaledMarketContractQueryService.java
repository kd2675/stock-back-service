package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.market.vo.ScaledMarketOverviewResponse;

@Service
public class ScaledMarketContractQueryService {

    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final BigDecimal BASE_INDEX_VALUE = new BigDecimal("1000.0000");
    private static final BigDecimal WEIGHT_TOLERANCE = new BigDecimal("0.00000001");

    private final JdbcClient jdbcClient;

    public ScaledMarketContractQueryService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Transactional(
            readOnly = true,
            timeout = 10,
            transactionManager = "pubJdbcTransactionManager"
    )
    public ScaledMarketOverviewResponse getOverview() {
        LocalDate activeBusinessDate = jdbcClient.sql(
                        """
                        select active_business_date
                          from stock_market_business_state
                         where state_id = 'DEFAULT'
                        """
                )
                .query(LocalDate.class)
                .single();
        List<ContractRow> activeRows = findActiveContracts(activeBusinessDate);
        if (activeRows.size() > 1) {
            throw new IllegalStateException(
                    "Exactly one effective ACTIVE scaled-market contract is allowed"
            );
        }
        ScaledMarketOverviewResponse.Contract activeContract = activeRows.isEmpty()
                ? null
                : toContract(activeRows.getFirst());
        ScaledMarketOverviewResponse.ObservedMarket observedMarket =
                findLatestObservedMarket();
        List<ScaledMarketOverviewResponse.Contract> draftContracts =
                findDraftContracts().stream()
                        .map(this::toContract)
                        .toList();
        List<ScaledMarketOverviewResponse.Contract> scheduledContracts =
                findScheduledContracts(activeBusinessDate).stream()
                        .map(this::toContract)
                        .toList();
        return new ScaledMarketOverviewResponse(
                activeBusinessDate,
                observedMarket,
                calculateMarketIndex(activeContract, observedMarket),
                activeContract,
                draftContracts,
                scheduledContracts
        );
    }

    private List<ContractRow> findDraftContracts() {
        return jdbcClient.sql(
                        """
                        select contract_version, reference_market, reference_date,
                               baseline_close_run_id, baseline_business_date,
                               market_scale_rate, target_mature_symbol_count,
                               target_issued_shares, target_market_capitalization,
                               target_daily_volume, target_daily_turnover_lower,
                               target_daily_turnover_upper, effective_business_date,
                               share_rebase_plan_id,
                               price_capital_rebase_plan_id,
                               role_capacity_plan_id,
                               status, change_reason, created_by, created_at,
                               schedule_reason, scheduled_by, scheduled_at,
                               activated_at
                          from stock_scaled_market_contract
                         where status = 'DRAFT'
                         order by contract_version desc
                         limit 10
                        """
                )
                .query(this::mapContract)
                .list();
    }

    private List<ContractRow> findActiveContracts(LocalDate activeBusinessDate) {
        return jdbcClient.sql(
                        """
                        select contract_version, reference_market, reference_date,
                               baseline_close_run_id, baseline_business_date,
                               market_scale_rate, target_mature_symbol_count,
                               target_issued_shares, target_market_capitalization,
                               target_daily_volume, target_daily_turnover_lower,
                               target_daily_turnover_upper, effective_business_date,
                               share_rebase_plan_id,
                               price_capital_rebase_plan_id,
                               role_capacity_plan_id,
                               status, change_reason, created_by, created_at,
                               schedule_reason, scheduled_by, scheduled_at,
                               activated_at
                          from stock_scaled_market_contract
                         where status = 'ACTIVE'
                           and effective_business_date <= :activeBusinessDate
                         order by contract_version desc
                         limit 2
                        """
                )
                .param("activeBusinessDate", activeBusinessDate)
                .query(this::mapContract)
                .list();
    }

    private List<ContractRow> findScheduledContracts(LocalDate activeBusinessDate) {
        return jdbcClient.sql(
                        """
                        select contract_version, reference_market, reference_date,
                               baseline_close_run_id, baseline_business_date,
                               market_scale_rate, target_mature_symbol_count,
                               target_issued_shares, target_market_capitalization,
                               target_daily_volume, target_daily_turnover_lower,
                               target_daily_turnover_upper, effective_business_date,
                               share_rebase_plan_id,
                               price_capital_rebase_plan_id,
                               role_capacity_plan_id,
                               status, change_reason, created_by, created_at,
                               schedule_reason, scheduled_by, scheduled_at,
                               activated_at
                          from stock_scaled_market_contract
                         where status = 'SCHEDULED'
                           and effective_business_date > :activeBusinessDate
                         order by effective_business_date, contract_version
                        """
                )
                .param("activeBusinessDate", activeBusinessDate)
                .query(this::mapContract)
                .list();
    }

    private ContractRow mapContract(java.sql.ResultSet rs, int rowNum)
            throws java.sql.SQLException {
        return new ContractRow(
                rs.getLong("contract_version"),
                rs.getString("reference_market"),
                rs.getObject("reference_date", LocalDate.class),
                rs.getObject("baseline_close_run_id", Long.class),
                rs.getObject("baseline_business_date", LocalDate.class),
                rs.getBigDecimal("market_scale_rate"),
                rs.getInt("target_mature_symbol_count"),
                rs.getLong("target_issued_shares"),
                rs.getBigDecimal("target_market_capitalization"),
                rs.getLong("target_daily_volume"),
                rs.getBigDecimal("target_daily_turnover_lower"),
                rs.getBigDecimal("target_daily_turnover_upper"),
                rs.getObject("effective_business_date", LocalDate.class),
                rs.getObject("share_rebase_plan_id", Long.class),
                rs.getObject("price_capital_rebase_plan_id", Long.class),
                rs.getObject("role_capacity_plan_id", Long.class),
                rs.getString("status"),
                rs.getString("change_reason"),
                rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getString("schedule_reason"),
                rs.getString("scheduled_by"),
                rs.getObject("scheduled_at", LocalDateTime.class),
                rs.getObject("activated_at", LocalDateTime.class)
        );
    }

    private ScaledMarketOverviewResponse.Contract toContract(ContractRow contract) {
        List<ScaledMarketOverviewResponse.SymbolTarget> targets = jdbcClient.sql(
                        """
                        select symbol, target_issued_share_weight,
                               target_market_cap_weight, target_issued_shares,
                               target_tradable_shares, target_reference_price,
                               target_market_capitalization, target_daily_volume,
                               pre_rebase_issued_shares,
                               pre_rebase_tradable_shares,
                               pre_rebase_reference_price,
                               distributed_tradable_share_rate, lifecycle_status,
                               activation_business_date
                          from stock_scaled_market_symbol_target
                         where contract_version = :contractVersion
                         order by symbol
                        """
                )
                .param("contractVersion", contract.contractVersion())
                .query((rs, rowNum) -> new ScaledMarketOverviewResponse.SymbolTarget(
                        rs.getString("symbol"),
                        rs.getBigDecimal("target_issued_share_weight"),
                        rs.getBigDecimal("target_market_cap_weight"),
                        rs.getLong("target_issued_shares"),
                        rs.getLong("target_tradable_shares"),
                        rs.getBigDecimal("target_reference_price"),
                        rs.getBigDecimal("target_market_capitalization"),
                        rs.getLong("target_daily_volume"),
                        rs.getObject("pre_rebase_issued_shares", Long.class),
                        rs.getObject("pre_rebase_tradable_shares", Long.class),
                        rs.getBigDecimal("pre_rebase_reference_price"),
                        rs.getBigDecimal("distributed_tradable_share_rate"),
                        rs.getString("lifecycle_status"),
                        rs.getObject("activation_business_date", LocalDate.class)
                ))
                .list();
        ScaledMarketOverviewResponse.Population population = jdbcClient.sql(
                        """
                        select engine_participant_count,
                               represented_participant_count, population_weight,
                               target_auto_participant_aum,
                               target_auto_participant_aum_rate, capital_basis
                          from stock_auto_participant_population_contract
                         where contract_version = :contractVersion
                        """
                )
                .param("contractVersion", contract.contractVersion())
                .query((rs, rowNum) -> new ScaledMarketOverviewResponse.Population(
                        rs.getInt("engine_participant_count"),
                        rs.getLong("represented_participant_count"),
                        rs.getBigDecimal("population_weight"),
                        rs.getBigDecimal("target_auto_participant_aum"),
                        rs.getBigDecimal("target_auto_participant_aum_rate"),
                        rs.getString("capital_basis")
                ))
                .optional()
                .orElse(null);
        return new ScaledMarketOverviewResponse.Contract(
                contract.contractVersion(),
                contract.referenceMarket(),
                contract.referenceDate(),
                contract.baselineCloseRunId(),
                contract.baselineBusinessDate(),
                contract.marketScaleRate(),
                contract.targetMatureSymbolCount(),
                contract.targetIssuedShares(),
                contract.targetMarketCapitalization(),
                contract.targetDailyVolume(),
                contract.targetDailyTurnoverLower(),
                contract.targetDailyTurnoverUpper(),
                contract.effectiveBusinessDate(),
                contract.shareRebasePlanId(),
                contract.priceCapitalRebasePlanId(),
                contract.roleCapacityPlanId(),
                contract.status(),
                contract.changeReason(),
                contract.createdBy(),
                contract.createdAt(),
                contract.scheduleReason(),
                contract.scheduledBy(),
                contract.scheduledAt(),
                contract.activatedAt(),
                population,
                targets,
                reconcile(contract, targets, population)
        );
    }

    private ScaledMarketOverviewResponse.Reconciliation reconcile(
            ContractRow contract,
            List<ScaledMarketOverviewResponse.SymbolTarget> targets,
            ScaledMarketOverviewResponse.Population population
    ) {
        int matureSymbolCount = Math.toIntExact(targets.stream()
                .filter(target -> "MATURE".equals(target.lifecycleStatus()))
                .count());
        BigDecimal issuedWeight = targets.stream()
                .map(ScaledMarketOverviewResponse.SymbolTarget::targetIssuedShareWeight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal capWeight = targets.stream()
                .map(ScaledMarketOverviewResponse.SymbolTarget::targetMarketCapWeight)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long issuedShares = targets.stream()
                .mapToLong(ScaledMarketOverviewResponse.SymbolTarget::targetIssuedShares)
                .reduce(0L, Math::addExact);
        BigDecimal marketCap = targets.stream()
                .map(ScaledMarketOverviewResponse.SymbolTarget::targetMarketCapitalization)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long dailyVolume = targets.stream()
                .mapToLong(ScaledMarketOverviewResponse.SymbolTarget::targetDailyVolume)
                .reduce(0L, Math::addExact);
        boolean matureCountMatched =
                matureSymbolCount == contract.targetMatureSymbolCount();
        boolean issuedWeightMatched = withinWeightTolerance(issuedWeight);
        boolean capWeightMatched = withinWeightTolerance(capWeight);
        boolean issuedSharesMatched = issuedShares == contract.targetIssuedShares();
        boolean marketCapMatched =
                marketCap.compareTo(contract.targetMarketCapitalization()) == 0;
        boolean dailyVolumeMatched = dailyVolume == contract.targetDailyVolume();
        boolean preRebaseSourceContractComplete = targets.stream()
                .filter(target -> "PREPARING".equals(
                        target.lifecycleStatus()
                ))
                .allMatch(target ->
                        target.preRebaseIssuedShares() != null
                                && target.preRebaseTradableShares() != null
                                && target.preRebaseReferencePrice() != null
                );
        boolean populationPresent = population != null;
        boolean populationCountsMatched = populationPresent
                && BigDecimal.valueOf(population.engineParticipantCount())
                        .multiply(population.populationWeight())
                        .compareTo(BigDecimal.valueOf(
                                population.representedParticipantCount()
                        )) == 0;
        boolean reconciled = matureCountMatched
                && issuedWeightMatched
                && capWeightMatched
                && issuedSharesMatched
                && marketCapMatched
                && dailyVolumeMatched
                && preRebaseSourceContractComplete
                && populationCountsMatched;
        return new ScaledMarketOverviewResponse.Reconciliation(
                targets.size(),
                matureSymbolCount,
                issuedWeight,
                capWeight,
                issuedShares,
                marketCap,
                dailyVolume,
                matureCountMatched,
                issuedWeightMatched,
                capWeightMatched,
                issuedSharesMatched,
                marketCapMatched,
                dailyVolumeMatched,
                preRebaseSourceContractComplete,
                populationPresent,
                populationCountsMatched,
                reconciled
        );
    }

    private boolean withinWeightTolerance(BigDecimal value) {
        return value.subtract(ONE).abs().compareTo(WEIGHT_TOLERANCE) <= 0;
    }

    private ScaledMarketOverviewResponse.MarketIndex calculateMarketIndex(
            ScaledMarketOverviewResponse.Contract activeContract,
            ScaledMarketOverviewResponse.ObservedMarket observedMarket
    ) {
        if (activeContract == null || observedMarket.businessDate() == null) {
            return null;
        }
        List<ScaledMarketOverviewResponse.SymbolTarget> matureTargets =
                activeContract.symbolTargets().stream()
                        .filter(target -> "MATURE".equals(target.lifecycleStatus()))
                        .toList();
        if (matureTargets.isEmpty()) {
            return null;
        }
        Map<String, ScaledMarketOverviewResponse.ObservedSymbol> observedBySymbol =
                observedMarket.symbols().stream()
                        .collect(Collectors.toMap(
                                ScaledMarketOverviewResponse.ObservedSymbol::symbol,
                                Function.identity()
                        ));
        BigDecimal referenceMarketCapitalization = matureTargets.stream()
                .map(ScaledMarketOverviewResponse.SymbolTarget::targetMarketCapitalization)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal previousCloseMarketCapitalization = BigDecimal.ZERO;
        BigDecimal currentMarketCapitalization = BigDecimal.ZERO;
        int constituentCount = 0;
        for (ScaledMarketOverviewResponse.SymbolTarget target : matureTargets) {
            ScaledMarketOverviewResponse.ObservedSymbol observed =
                    observedBySymbol.get(target.symbol());
            if (observed == null
                    || observed.closePrice().signum() <= 0
                    || observed.previousClose().signum() <= 0) {
                continue;
            }
            BigDecimal fixedShares = BigDecimal.valueOf(target.targetIssuedShares());
            previousCloseMarketCapitalization = previousCloseMarketCapitalization.add(
                    observed.previousClose().multiply(fixedShares)
            );
            currentMarketCapitalization = currentMarketCapitalization.add(
                    observed.closePrice().multiply(fixedShares)
            );
            constituentCount++;
        }
        if (constituentCount == 0
                || referenceMarketCapitalization.signum() <= 0
                || previousCloseMarketCapitalization.signum() <= 0) {
            return null;
        }
        BigDecimal previousCloseValue = previousCloseMarketCapitalization
                .multiply(BASE_INDEX_VALUE)
                .divide(referenceMarketCapitalization, 4, RoundingMode.HALF_UP);
        BigDecimal currentValue = currentMarketCapitalization
                .multiply(BASE_INDEX_VALUE)
                .divide(referenceMarketCapitalization, 4, RoundingMode.HALF_UP);
        BigDecimal changeValue = currentValue.subtract(previousCloseValue)
                .setScale(4, RoundingMode.HALF_UP);
        BigDecimal changeRate = currentMarketCapitalization
                .divide(previousCloseMarketCapitalization, 8, RoundingMode.HALF_UP)
                .subtract(BigDecimal.ONE);
        return new ScaledMarketOverviewResponse.MarketIndex(
                "ZEROQ 전체 장 지수",
                "CONTRACT_FIXED_SHARE_MARKET_CAP_WEIGHTED",
                activeContract.contractVersion(),
                activeContract.referenceMarket(),
                activeContract.referenceDate(),
                observedMarket.businessDate(),
                constituentCount,
                matureTargets.size(),
                constituentCount == matureTargets.size(),
                BASE_INDEX_VALUE,
                previousCloseValue,
                currentValue,
                changeValue,
                changeRate,
                referenceMarketCapitalization.setScale(2, RoundingMode.HALF_UP),
                previousCloseMarketCapitalization.setScale(2, RoundingMode.HALF_UP),
                currentMarketCapitalization.setScale(2, RoundingMode.HALF_UP)
        );
    }

    private ScaledMarketOverviewResponse.ObservedMarket findLatestObservedMarket() {
        CompletedRun run = jdbcClient.sql(
                        """
                        select id, business_date, completed_at
                          from stock_market_close_run
                         where symbol is null
                           and status = 'COMPLETED'
                         order by business_date desc, id desc
                         limit 1
                        """
                )
                .query((rs, rowNum) -> new CompletedRun(
                        rs.getLong("id"),
                        rs.getObject("business_date", LocalDate.class),
                        rs.getObject("completed_at", LocalDateTime.class)
                ))
                .optional()
                .orElse(null);
        if (run == null) {
            return new ScaledMarketOverviewResponse.ObservedMarket(
                    null,
                    null,
                    null,
                    0,
                    0L,
                    0L,
                    BigDecimal.ZERO,
                    0L,
                    BigDecimal.ZERO,
                    List.of()
            );
        }
        List<ScaledMarketOverviewResponse.ObservedSymbol> symbols =
                jdbcClient.sql(
                                """
                                select symbol, issued_shares, tradable_shares,
                                       close_price, previous_close,
                                       execution_quantity, turnover_amount
                                  from stock_order_book_daily_snapshot
                                 where close_run_id = :closeRunId
                                 order by symbol
                                """
                        )
                        .param("closeRunId", run.closeRunId())
                        .query((rs, rowNum) -> {
                            long issuedShares = rs.getLong("issued_shares");
                            BigDecimal closePrice = rs.getBigDecimal("close_price");
                            BigDecimal previousClose = rs.getBigDecimal("previous_close");
                            return new ScaledMarketOverviewResponse.ObservedSymbol(
                                    rs.getString("symbol"),
                                    issuedShares,
                                    rs.getLong("tradable_shares"),
                                    closePrice,
                                    previousClose,
                                    closePrice.multiply(BigDecimal.valueOf(
                                            issuedShares
                                    )),
                                    previousClose.multiply(BigDecimal.valueOf(
                                            issuedShares
                                    )),
                                    rs.getLong("execution_quantity"),
                                    rs.getBigDecimal("turnover_amount")
                            );
                        })
                        .list();
        long issuedShares = symbols.stream()
                .mapToLong(ScaledMarketOverviewResponse.ObservedSymbol::issuedShares)
                .reduce(0L, Math::addExact);
        long tradableShares = symbols.stream()
                .mapToLong(ScaledMarketOverviewResponse.ObservedSymbol::tradableShares)
                .reduce(0L, Math::addExact);
        BigDecimal marketCap = symbols.stream()
                .map(ScaledMarketOverviewResponse.ObservedSymbol::marketCapitalization)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long dailyVolume = symbols.stream()
                .mapToLong(ScaledMarketOverviewResponse.ObservedSymbol::dailyVolume)
                .reduce(0L, Math::addExact);
        BigDecimal dailyTurnover = symbols.stream()
                .map(ScaledMarketOverviewResponse.ObservedSymbol::dailyTurnover)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new ScaledMarketOverviewResponse.ObservedMarket(
                run.closeRunId(),
                run.businessDate(),
                run.completedAt(),
                symbols.size(),
                issuedShares,
                tradableShares,
                marketCap,
                dailyVolume,
                dailyTurnover,
                symbols
        );
    }

    private record ContractRow(
            long contractVersion,
            String referenceMarket,
            LocalDate referenceDate,
            Long baselineCloseRunId,
            LocalDate baselineBusinessDate,
            BigDecimal marketScaleRate,
            int targetMatureSymbolCount,
            long targetIssuedShares,
            BigDecimal targetMarketCapitalization,
            long targetDailyVolume,
            BigDecimal targetDailyTurnoverLower,
            BigDecimal targetDailyTurnoverUpper,
            LocalDate effectiveBusinessDate,
            Long shareRebasePlanId,
            Long priceCapitalRebasePlanId,
            Long roleCapacityPlanId,
            String status,
            String changeReason,
            String createdBy,
            LocalDateTime createdAt,
            String scheduleReason,
            String scheduledBy,
            LocalDateTime scheduledAt,
            LocalDateTime activatedAt
    ) {
    }

    private record CompletedRun(
            long closeRunId,
            LocalDate businessDate,
            LocalDateTime completedAt
    ) {
    }
}
