package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.market.vo.AdminMarketIndexResponse;
import stock.back.service.market.vo.AdminMarketFlowSourceStatus;

@Service
public class AdminMarketIndexQueryService {

    private static final BigDecimal BASE_INDEX_VALUE = new BigDecimal("1000.0000");
    private static final String CALCULATION_METHOD =
            "CONTRACT_FIXED_SHARE_MARKET_CAP_WEIGHTED";
    private static final String REPORT_READY_PHASES = """
            'REPORTS_AGGREGATED', 'PREOPEN_SECURITY_TRANSFORMS_APPLIED',
            'MARKET_DATA_PREPARED', 'AUTO_MARKET_PREPARED',
            'READY_TO_OPEN', 'COMPLETED'
            """;

    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final AdminMarketFlowPriceSourceResolver priceSourceResolver;

    public AdminMarketIndexQueryService(
            JdbcClient jdbcClient,
            SimulationClockService simulationClockService,
            AdminMarketFlowPriceSourceResolver priceSourceResolver
    ) {
        this.jdbcClient = jdbcClient;
        this.simulationClockService = simulationClockService;
        this.priceSourceResolver = priceSourceResolver;
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminMarketIndexResponse getMarketIndex(int historyDays) {
        AdminMarketFlowWindow window = AdminMarketFlowWindow.current(
                simulationClockService.currentSnapshot()
        );
        IndexContract contract = findActiveContract();
        if (contract == null) {
            return null;
        }
        List<IndexTarget> targets = findMatureTargets(contract.contractVersion());
        if (targets.isEmpty()) {
            return null;
        }

        AdminMarketFlowPriceSource priceSource = priceSourceResolver.resolveCurrent(window);
        IndexCalculation current = calculateIndex(
                targets,
                loadCurrentPrices(priceSource)
        );
        if (current == null) {
            return null;
        }

        int normalizedHistoryDays = Math.clamp(historyDays, 1, 14);
        List<AdminMarketIndexResponse.HistoryPoint> history = loadHistoryPrices(
                contract,
                window.simulationTradeDate(),
                normalizedHistoryDays
        ).entrySet().stream()
                .map(entry -> toHistoryPoint(
                        entry.getKey(),
                        targets,
                        entry.getValue()
                ))
                .filter(java.util.Objects::nonNull)
                .toList();

        return new AdminMarketIndexResponse(
                "ZEROQ 전체 장 지수",
                CALCULATION_METHOD,
                contract.contractVersion(),
                contract.referenceMarket(),
                contract.referenceDate(),
                window.simulationTradeDate(),
                window.rangeEnd(),
                priceSource.status(),
                priceSource.sourceUpdatedAt(),
                current.constituentCount(),
                targets.size(),
                current.constituentCount() == targets.size(),
                BASE_INDEX_VALUE,
                current.previousCloseValue(),
                current.currentValue(),
                current.changeValue(),
                current.changeRate(),
                current.referenceMarketCapitalization(),
                current.previousCloseMarketCapitalization(),
                current.currentMarketCapitalization(),
                current.contributions(),
                history
        );
    }

    private IndexContract findActiveContract() {
        return jdbcClient.sql(
                        """
                        select contract_version, reference_market, reference_date,
                               effective_business_date
                          from stock_scaled_market_contract
                         where status = 'ACTIVE'
                         order by contract_version desc
                         limit 1
                        """
                )
                .query((rs, rowNum) -> new IndexContract(
                        rs.getLong("contract_version"),
                        rs.getString("reference_market"),
                        rs.getObject("reference_date", LocalDate.class),
                        rs.getObject("effective_business_date", LocalDate.class)
                ))
                .optional()
                .orElse(null);
    }

    private List<IndexTarget> findMatureTargets(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select target.symbol,
                               coalesce(instrument.name, target.symbol) as name,
                               target.target_issued_shares,
                               target.target_market_capitalization
                          from stock_scaled_market_symbol_target target
                          left join stock_order_book_instrument instrument
                            on instrument.symbol = target.symbol
                         where target.contract_version = ?
                           and target.lifecycle_status = 'MATURE'
                         order by target.symbol
                        """
                )
                .param(contractVersion)
                .query((rs, rowNum) -> new IndexTarget(
                        rs.getString("symbol"),
                        rs.getString("name"),
                        rs.getLong("target_issued_shares"),
                        rs.getBigDecimal("target_market_capitalization")
                ))
                .list();
    }

    private Map<String, IndexPrice> loadCurrentPrices(
            AdminMarketFlowPriceSource source
    ) {
        JdbcClient.StatementSpec statement;
        if (source.closeRunId() != null
                && source.status() == AdminMarketFlowSourceStatus.CLOSED_SNAPSHOT) {
            statement = jdbcClient.sql(
                            """
                            select symbol, close_price as current_price, previous_close
                              from stock_order_book_daily_snapshot
                             where close_run_id = ?
                            """
                    )
                    .param(source.closeRunId());
        } else if (source.closeCycleId() != null) {
            statement = jdbcClient.sql(
                            """
                            select symbol, close_price as current_price, previous_close
                              from stock_close_price_snapshot
                             where close_cycle_id = ?
                            """
                    )
                    .param(source.closeCycleId());
        } else {
            statement = jdbcClient.sql(
                    """
                    select symbol, current_price, previous_close
                      from stock_price
                    """
            );
        }
        return statement.query((rs, rowNum) -> new IndexPrice(
                        rs.getString("symbol"),
                        rs.getBigDecimal("current_price"),
                        rs.getBigDecimal("previous_close")
                ))
                .list()
                .stream()
                .collect(Collectors.toUnmodifiableMap(
                        IndexPrice::symbol,
                        Function.identity()
                ));
    }

    private Map<LocalDate, Map<String, IndexPrice>> loadHistoryPrices(
            IndexContract contract,
            LocalDate currentSimulationTradeDate,
            int historyDays
    ) {
        LocalDate historyStart = contract.effectiveBusinessDate() != null
                ? contract.effectiveBusinessDate()
                : currentSimulationTradeDate.minusDays(historyDays + 14L);
        List<DatedIndexPrice> prices = jdbcClient.sql(
                        """
                        select snapshot.simulation_trade_date,
                               snapshot.symbol,
                               snapshot.close_price as current_price,
                               snapshot.previous_close
                          from stock_order_book_daily_snapshot snapshot
                          join (
                               select cycle.business_date,
                                      max(cycle.close_run_id) as close_run_id
                                 from stock_post_close_cycle cycle
                                 join stock_market_close_run close_run
                                   on close_run.id = cycle.close_run_id
                                  and close_run.symbol is null
                                  and close_run.status = 'COMPLETED'
                                where cycle.scope_type = 'FULL_MARKET'
                                  and cycle.scope_key = 'ALL'
                                  and cycle.cycle_kind = 'TRADING'
                                  and cycle.phase in (%s)
                                  and cycle.business_date >= ?
                                  and cycle.business_date < ?
                                group by cycle.business_date
                                order by cycle.business_date desc
                                limit ?
                          ) latest
                            on latest.business_date = snapshot.simulation_trade_date
                           and latest.close_run_id = snapshot.close_run_id
                         order by snapshot.simulation_trade_date, snapshot.symbol
                        """.formatted(REPORT_READY_PHASES)
                )
                .param(historyStart)
                .param(currentSimulationTradeDate)
                .param(historyDays)
                .query((rs, rowNum) -> new DatedIndexPrice(
                        rs.getObject("simulation_trade_date", LocalDate.class),
                        new IndexPrice(
                                rs.getString("symbol"),
                                rs.getBigDecimal("current_price"),
                                rs.getBigDecimal("previous_close")
                        )
                ))
                .list();
        Map<LocalDate, Map<String, IndexPrice>> byDate = new LinkedHashMap<>();
        prices.forEach(price -> byDate
                .computeIfAbsent(price.simulationTradeDate(), ignored -> new LinkedHashMap<>())
                .put(price.price().symbol(), price.price()));
        return byDate;
    }

    private AdminMarketIndexResponse.HistoryPoint toHistoryPoint(
            LocalDate simulationTradeDate,
            List<IndexTarget> targets,
            Map<String, IndexPrice> prices
    ) {
        IndexCalculation calculation = calculateIndex(targets, prices);
        if (calculation == null) {
            return null;
        }
        return new AdminMarketIndexResponse.HistoryPoint(
                simulationTradeDate,
                calculation.previousCloseValue(),
                calculation.currentValue(),
                calculation.changeValue(),
                calculation.changeRate(),
                calculation.constituentCount(),
                calculation.constituentCount() == targets.size()
        );
    }

    private IndexCalculation calculateIndex(
            List<IndexTarget> targets,
            Map<String, IndexPrice> prices
    ) {
        List<MatchedIndexTarget> matchedTargets = new ArrayList<>();
        BigDecimal referenceMarketCapitalization = targets.stream()
                .map(IndexTarget::targetMarketCapitalization)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal previousCloseMarketCapitalization = BigDecimal.ZERO;
        BigDecimal currentMarketCapitalization = BigDecimal.ZERO;
        for (IndexTarget target : targets) {
            IndexPrice price = prices.get(target.symbol());
            if (price == null
                    || price.currentPrice() == null
                    || price.previousClose() == null
                    || price.currentPrice().signum() <= 0
                    || price.previousClose().signum() <= 0) {
                continue;
            }
            BigDecimal fixedShares = BigDecimal.valueOf(target.targetIssuedShares());
            BigDecimal previousCapitalization = price.previousClose().multiply(fixedShares);
            BigDecimal currentCapitalization = price.currentPrice().multiply(fixedShares);
            previousCloseMarketCapitalization = previousCloseMarketCapitalization.add(
                    previousCapitalization
            );
            currentMarketCapitalization = currentMarketCapitalization.add(
                    currentCapitalization
            );
            matchedTargets.add(new MatchedIndexTarget(
                    target,
                    price,
                    previousCapitalization,
                    currentCapitalization
            ));
        }
        if (matchedTargets.isEmpty()
                || referenceMarketCapitalization.signum() <= 0
                || previousCloseMarketCapitalization.signum() <= 0) {
            return null;
        }

        BigDecimal previousCloseValue = indexValue(
                previousCloseMarketCapitalization,
                referenceMarketCapitalization
        );
        BigDecimal currentValue = indexValue(
                currentMarketCapitalization,
                referenceMarketCapitalization
        );
        BigDecimal changeValue = currentValue.subtract(previousCloseValue)
                .setScale(4, RoundingMode.HALF_UP);
        BigDecimal changeRate = currentMarketCapitalization
                .divide(previousCloseMarketCapitalization, 8, RoundingMode.HALF_UP)
                .subtract(BigDecimal.ONE);

        BigDecimal finalReferenceMarketCapitalization = referenceMarketCapitalization;
        BigDecimal finalPreviousCloseMarketCapitalization = previousCloseMarketCapitalization;
        List<AdminMarketIndexResponse.Contribution> contributions = matchedTargets.stream()
                .map(matched -> toContribution(
                        matched,
                        finalReferenceMarketCapitalization,
                        finalPreviousCloseMarketCapitalization
                ))
                .sorted(Comparator
                        .comparing(
                                (AdminMarketIndexResponse.Contribution contribution) ->
                                        contribution.indexPointContribution().abs()
                        )
                        .reversed()
                        .thenComparing(AdminMarketIndexResponse.Contribution::symbol))
                .toList();

        return new IndexCalculation(
                matchedTargets.size(),
                referenceMarketCapitalization.setScale(2, RoundingMode.HALF_UP),
                previousCloseMarketCapitalization.setScale(2, RoundingMode.HALF_UP),
                currentMarketCapitalization.setScale(2, RoundingMode.HALF_UP),
                previousCloseValue,
                currentValue,
                changeValue,
                changeRate,
                contributions
        );
    }

    private AdminMarketIndexResponse.Contribution toContribution(
            MatchedIndexTarget matched,
            BigDecimal referenceMarketCapitalization,
            BigDecimal previousCloseMarketCapitalization
    ) {
        BigDecimal capitalizationChange = matched.currentMarketCapitalization()
                .subtract(matched.previousCloseMarketCapitalization());
        return new AdminMarketIndexResponse.Contribution(
                matched.target().symbol(),
                matched.target().name(),
                matched.target().targetMarketCapitalization().divide(
                        referenceMarketCapitalization,
                        8,
                        RoundingMode.HALF_UP
                ),
                matched.price().previousClose(),
                matched.price().currentPrice(),
                matched.price().currentPrice()
                        .divide(matched.price().previousClose(), 8, RoundingMode.HALF_UP)
                        .subtract(BigDecimal.ONE),
                capitalizationChange.multiply(BASE_INDEX_VALUE).divide(
                        referenceMarketCapitalization,
                        4,
                        RoundingMode.HALF_UP
                ),
                capitalizationChange.divide(
                        previousCloseMarketCapitalization,
                        8,
                        RoundingMode.HALF_UP
                )
        );
    }

    private BigDecimal indexValue(
            BigDecimal marketCapitalization,
            BigDecimal referenceMarketCapitalization
    ) {
        return marketCapitalization.multiply(BASE_INDEX_VALUE).divide(
                referenceMarketCapitalization,
                4,
                RoundingMode.HALF_UP
        );
    }

    private record IndexContract(
            long contractVersion,
            String referenceMarket,
            LocalDate referenceDate,
            LocalDate effectiveBusinessDate
    ) {
    }

    private record IndexTarget(
            String symbol,
            String name,
            long targetIssuedShares,
            BigDecimal targetMarketCapitalization
    ) {
    }

    private record IndexPrice(
            String symbol,
            BigDecimal currentPrice,
            BigDecimal previousClose
    ) {
    }

    private record DatedIndexPrice(
            LocalDate simulationTradeDate,
            IndexPrice price
    ) {
    }

    private record MatchedIndexTarget(
            IndexTarget target,
            IndexPrice price,
            BigDecimal previousCloseMarketCapitalization,
            BigDecimal currentMarketCapitalization
    ) {
    }

    private record IndexCalculation(
            int constituentCount,
            BigDecimal referenceMarketCapitalization,
            BigDecimal previousCloseMarketCapitalization,
            BigDecimal currentMarketCapitalization,
            BigDecimal previousCloseValue,
            BigDecimal currentValue,
            BigDecimal changeValue,
            BigDecimal changeRate,
            List<AdminMarketIndexResponse.Contribution> contributions
    ) {
    }
}
