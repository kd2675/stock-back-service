package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketRebasePreviewResponse;

@Service
public class ScaledMarketRebasePreviewService {

    private static final BigDecimal ZERO_MONEY = BigDecimal.ZERO.setScale(2);

    private final JdbcClient jdbcClient;

    public ScaledMarketRebasePreviewService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Transactional(
            readOnly = true,
            timeout = 10,
            transactionManager = "pubJdbcTransactionManager"
    )
    public ScaledMarketRebasePreviewResponse getPreview(long contractVersion) {
        if (contractVersion <= 0L) {
            throw StockException.badRequest(
                    "Scaled-market contract version must be positive"
            );
        }
        ContractRow contract = findContract(contractVersion);
        List<TargetRow> targets = findTargets(contractVersion);
        if (targets.isEmpty()) {
            throw StockException.conflict(
                    "Scaled-market contract has no symbol targets: " + contractVersion
            );
        }
        List<String> symbols = targets.stream().map(TargetRow::symbol).toList();
        Map<String, BaselineRow> baselineBySymbol =
                findBaselineBySymbol(contract, symbols);
        Map<String, CurrentRow> currentBySymbol = findCurrentBySymbol(symbols);
        Map<String, Long> underwriterBySymbol =
                findUnderwriterQuantityBySymbol(symbols);
        BaselineRun baselineRun = findBaselineRun(contract.baselineCloseRunId());
        LocalDate activeBusinessDate = findActiveBusinessDate();

        List<ScaledMarketRebasePreviewResponse.SymbolGap> gaps = targets.stream()
                .map(target -> toGap(
                        target,
                        baselineBySymbol.get(target.symbol()),
                        currentBySymbol.get(target.symbol()),
                        underwriterBySymbol.getOrDefault(target.symbol(), 0L)
                ))
                .toList();

        ScaledMarketRebasePreviewResponse.AggregateGap aggregateGap =
                aggregate(contract, gaps);
        ScaledMarketRebasePreviewResponse.Preconditions preconditions =
                preconditions(
                        contract,
                        baselineRun,
                        targets,
                        gaps,
                        currentBySymbol,
                        symbols
                );
        return new ScaledMarketRebasePreviewResponse(
                contract.contractVersion(),
                contract.status(),
                contract.baselineCloseRunId(),
                contract.baselineBusinessDate(),
                activeBusinessDate,
                aggregateGap,
                preconditions,
                gaps
        );
    }

    private ContractRow findContract(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select contract_version, status,
                               baseline_close_run_id, baseline_business_date,
                               target_mature_symbol_count, target_issued_shares,
                               target_market_capitalization, target_daily_volume
                          from stock_scaled_market_contract
                         where contract_version = :contractVersion
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new ContractRow(
                        rs.getLong("contract_version"),
                        rs.getString("status"),
                        rs.getObject("baseline_close_run_id", Long.class),
                        rs.getObject("baseline_business_date", LocalDate.class),
                        rs.getInt("target_mature_symbol_count"),
                        rs.getLong("target_issued_shares"),
                        rs.getBigDecimal("target_market_capitalization"),
                        rs.getLong("target_daily_volume")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Scaled-market contract not found: " + contractVersion
                ));
    }

    private List<TargetRow> findTargets(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select symbol, target_issued_shares,
                               target_tradable_shares, target_reference_price,
                               target_market_capitalization, target_daily_volume,
                               pre_rebase_issued_shares,
                               pre_rebase_tradable_shares,
                               pre_rebase_reference_price
                          from stock_scaled_market_symbol_target
                         where contract_version = :contractVersion
                         order by symbol
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new TargetRow(
                        rs.getString("symbol"),
                        rs.getLong("target_issued_shares"),
                        rs.getLong("target_tradable_shares"),
                        rs.getBigDecimal("target_reference_price"),
                        rs.getBigDecimal("target_market_capitalization"),
                        rs.getLong("target_daily_volume"),
                        rs.getObject("pre_rebase_issued_shares", Long.class),
                        rs.getObject("pre_rebase_tradable_shares", Long.class),
                        rs.getBigDecimal("pre_rebase_reference_price")
                ))
                .list();
    }

    private Map<String, BaselineRow> findBaselineBySymbol(
            ContractRow contract,
            List<String> symbols
    ) {
        if (contract.baselineCloseRunId() == null) {
            return Map.of();
        }
        List<BaselineRow> rows = jdbcClient.sql(
                        """
                        select symbol, issued_shares, tradable_shares,
                               close_price, execution_quantity, turnover_amount,
                               holder_count, holding_quantity
                          from stock_order_book_daily_snapshot
                         where close_run_id = :closeRunId
                           and symbol in (:symbols)
                         order by symbol
                        """
                )
                .param("closeRunId", contract.baselineCloseRunId())
                .param("symbols", symbols)
                .query((rs, rowNum) -> new BaselineRow(
                        rs.getString("symbol"),
                        rs.getLong("issued_shares"),
                        rs.getLong("tradable_shares"),
                        rs.getBigDecimal("close_price"),
                        rs.getLong("execution_quantity"),
                        rs.getBigDecimal("turnover_amount"),
                        rs.getLong("holder_count"),
                        rs.getLong("holding_quantity")
                ))
                .list();
        return index(rows, BaselineRow::symbol);
    }

    private Map<String, CurrentRow> findCurrentBySymbol(List<String> symbols) {
        List<CurrentRow> rows = jdbcClient.sql(
                        """
                        select instrument.symbol, instrument.initial_price,
                               instrument.issued_shares,
                               instrument.tradable_shares,
                               coalesce(price.current_price, 0) as current_price,
                               coalesce(holding.holder_count, 0) as holder_count,
                               coalesce(holding.holding_quantity, 0)
                                   as holding_quantity,
                               coalesce(holding.reserved_quantity, 0)
                                   as reserved_quantity,
                               case when market.symbol is null then false else true end
                                   as market_config_present,
                               coalesce(market.enabled, false) as market_enabled,
                               market.market_status
                          from stock_order_book_instrument instrument
                          left join stock_price price
                            on price.symbol = instrument.symbol
                          left join stock_order_book_market_config market
                            on market.symbol = instrument.symbol
                          left join (
                              select symbol,
                                     sum(case when quantity > 0 then 1 else 0 end)
                                         as holder_count,
                                     coalesce(sum(quantity), 0) as holding_quantity,
                                     coalesce(sum(reserved_quantity), 0)
                                         as reserved_quantity
                                from stock_holding
                               where symbol in (:holdingSymbols)
                               group by symbol
                          ) holding
                            on holding.symbol = instrument.symbol
                         where instrument.symbol in (:instrumentSymbols)
                         order by instrument.symbol
                        """
                )
                .param("holdingSymbols", symbols)
                .param("instrumentSymbols", symbols)
                .query((rs, rowNum) -> new CurrentRow(
                        rs.getString("symbol"),
                        rs.getBigDecimal("initial_price"),
                        rs.getLong("issued_shares"),
                        rs.getLong("tradable_shares"),
                        rs.getBigDecimal("current_price"),
                        rs.getLong("holder_count"),
                        rs.getLong("holding_quantity"),
                        rs.getLong("reserved_quantity"),
                        rs.getBoolean("market_config_present"),
                        rs.getBoolean("market_enabled"),
                        rs.getString("market_status")
                ))
                .list();
        return index(rows, CurrentRow::symbol);
    }

    private Map<String, Long> findUnderwriterQuantityBySymbol(
            List<String> symbols
    ) {
        List<Map.Entry<String, Long>> rows = jdbcClient.sql(
                        """
                        select holding.symbol,
                               coalesce(sum(holding.quantity), 0) as quantity
                          from stock_holding holding
                          join stock_market_participant_account participant_account
                            on participant_account.account_id = holding.account_id
                           and participant_account.account_role = 'ISSUE_UNDERWRITER'
                           and participant_account.status = 'ACTIVE'
                         where holding.symbol in (:symbols)
                         group by holding.symbol
                         order by holding.symbol
                        """
                )
                .param("symbols", symbols)
                .query((rs, rowNum) -> Map.entry(
                        rs.getString("symbol"),
                        rs.getLong("quantity")
                ))
                .list();
        Map<String, Long> indexed = new LinkedHashMap<>();
        rows.forEach(row -> indexed.put(row.getKey(), row.getValue()));
        return indexed;
    }

    private BaselineRun findBaselineRun(Long closeRunId) {
        if (closeRunId == null) {
            return null;
        }
        return jdbcClient.sql(
                        """
                        select id, business_date, status
                          from stock_market_close_run
                         where id = :closeRunId
                           and symbol is null
                        """
                )
                .param("closeRunId", closeRunId)
                .query((rs, rowNum) -> new BaselineRun(
                        rs.getLong("id"),
                        rs.getObject("business_date", LocalDate.class),
                        rs.getString("status")
                ))
                .optional()
                .orElse(null);
    }

    private LocalDate findActiveBusinessDate() {
        return jdbcClient.sql(
                        """
                        select active_business_date
                          from stock_market_business_state
                         where state_id = 'DEFAULT'
                        """
                )
                .query(LocalDate.class)
                .single();
    }

    private ScaledMarketRebasePreviewResponse.SymbolGap toGap(
            TargetRow target,
            BaselineRow baseline,
            CurrentRow current,
            long underwriterQuantity
    ) {
        long baselineIssued = baseline == null ? 0L : baseline.issuedShares();
        long baselineTradable = baseline == null ? 0L : baseline.tradableShares();
        BigDecimal baselinePrice =
                baseline == null ? ZERO_MONEY : baseline.closePrice();
        BigDecimal baselineCap = baselinePrice.multiply(
                BigDecimal.valueOf(baselineIssued)
        );
        long currentIssued = current == null ? 0L : current.issuedShares();
        long currentTradable = current == null ? 0L : current.tradableShares();
        BigDecimal currentPrice =
                current == null ? ZERO_MONEY : current.currentPrice();
        BigDecimal currentCap = currentPrice.multiply(
                BigDecimal.valueOf(currentIssued)
        );
        boolean currentMatchesExpectedSource = current != null
                && (baseline != null
                ? current.issuedShares() == baseline.issuedShares()
                && current.tradableShares() == baseline.tradableShares()
                : target.preRebaseIssuedShares() != null
                        && target.preRebaseTradableShares() != null
                        && target.preRebaseReferencePrice() != null
                        && current.issuedShares()
                        == target.preRebaseIssuedShares()
                        && current.tradableShares()
                        == target.preRebaseTradableShares()
                        && current.initialPrice().compareTo(
                        target.preRebaseReferencePrice()
                ) == 0
        );
        boolean currentMatchesTarget = current != null
                && current.issuedShares() == target.targetIssuedShares()
                && current.tradableShares() == target.targetTradableShares()
                && current.initialPrice().compareTo(
                target.targetReferencePrice()
        ) == 0;
        boolean currentHoldingReconciled = current != null
                && current.holdingQuantity() == current.issuedShares();
        return new ScaledMarketRebasePreviewResponse.SymbolGap(
                target.symbol(),
                baseline != null,
                current != null,
                target.preRebaseIssuedShares(),
                target.preRebaseTradableShares(),
                target.preRebaseReferencePrice(),
                baselineIssued,
                currentIssued,
                target.targetIssuedShares(),
                Math.subtractExact(target.targetIssuedShares(), baselineIssued),
                Math.subtractExact(target.targetIssuedShares(), currentIssued),
                baselineTradable,
                currentTradable,
                target.targetTradableShares(),
                Math.subtractExact(target.targetTradableShares(), baselineTradable),
                Math.subtractExact(target.targetTradableShares(), currentTradable),
                baselinePrice,
                current == null ? ZERO_MONEY : current.initialPrice(),
                currentPrice,
                target.targetReferencePrice(),
                baselineCap,
                currentCap,
                target.targetMarketCapitalization(),
                baseline == null ? 0L : baseline.dailyVolume(),
                target.targetDailyVolume(),
                baseline == null ? 0L : baseline.holderCount(),
                current == null ? 0L : current.holderCount(),
                current == null ? 0L : current.holdingQuantity(),
                current == null ? 0L : current.reservedQuantity(),
                underwriterQuantity,
                ratio(target.targetIssuedShares(), baselineIssued),
                ratio(target.targetIssuedShares(), currentIssued),
                ratio(target.targetReferencePrice(), baselinePrice),
                ratio(target.targetReferencePrice(), currentPrice),
                ratio(target.targetMarketCapitalization(), baselineCap),
                ratio(target.targetMarketCapitalization(), currentCap),
                ratio(
                        BigDecimal.valueOf(target.targetDailyVolume()),
                        BigDecimal.valueOf(baseline == null ? 0L : baseline.dailyVolume())
                ),
                currentMatchesExpectedSource,
                currentMatchesTarget,
                currentHoldingReconciled,
                underwriterQuantity == 0L,
                baseline == null
        );
    }

    private ScaledMarketRebasePreviewResponse.AggregateGap aggregate(
            ContractRow contract,
            List<ScaledMarketRebasePreviewResponse.SymbolGap> gaps
    ) {
        long baselineIssued = sumLong(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::baselineIssuedShares
        );
        long currentIssued = sumLong(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::currentIssuedShares
        );
        long baselineTradable = sumLong(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::baselineTradableShares
        );
        long currentTradable = sumLong(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::currentTradableShares
        );
        long targetTradable = sumLong(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::targetTradableShares
        );
        BigDecimal baselineCap = sumMoney(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::baselineMarketCapitalization
        );
        BigDecimal currentCap = sumMoney(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::currentMarketCapitalization
        );
        long baselineVolume = sumLong(
                gaps,
                ScaledMarketRebasePreviewResponse.SymbolGap::baselineDailyVolume
        );
        BigDecimal baselineWeightedPrice = divide(
                baselineCap,
                BigDecimal.valueOf(baselineIssued)
        );
        BigDecimal targetWeightedPrice = divide(
                contract.targetMarketCapitalization(),
                BigDecimal.valueOf(contract.targetIssuedShares())
        );
        BigDecimal currentWeightedPrice = divide(
                currentCap,
                BigDecimal.valueOf(currentIssued)
        );
        return new ScaledMarketRebasePreviewResponse.AggregateGap(
                Math.toIntExact(gaps.stream()
                        .filter(ScaledMarketRebasePreviewResponse.SymbolGap::baselinePresent)
                        .count()),
                Math.toIntExact(gaps.stream()
                        .filter(ScaledMarketRebasePreviewResponse.SymbolGap::currentInstrumentPresent)
                        .count()),
                gaps.size(),
                baselineIssued,
                currentIssued,
                contract.targetIssuedShares(),
                Math.subtractExact(contract.targetIssuedShares(), baselineIssued),
                Math.subtractExact(contract.targetIssuedShares(), currentIssued),
                baselineTradable,
                currentTradable,
                targetTradable,
                Math.subtractExact(targetTradable, baselineTradable),
                Math.subtractExact(targetTradable, currentTradable),
                baselineCap,
                currentCap,
                contract.targetMarketCapitalization(),
                contract.targetMarketCapitalization().subtract(baselineCap),
                contract.targetMarketCapitalization().subtract(currentCap),
                baselineVolume,
                contract.targetDailyVolume(),
                Math.subtractExact(contract.targetDailyVolume(), baselineVolume),
                ratio(contract.targetIssuedShares(), baselineIssued),
                ratio(contract.targetIssuedShares(), currentIssued),
                ratio(targetWeightedPrice, baselineWeightedPrice),
                ratio(targetWeightedPrice, currentWeightedPrice),
                ratio(contract.targetMarketCapitalization(), baselineCap),
                ratio(contract.targetMarketCapitalization(), currentCap),
                ratio(contract.targetDailyVolume(), baselineVolume)
        );
    }

    private ScaledMarketRebasePreviewResponse.Preconditions preconditions(
            ContractRow contract,
            BaselineRun baselineRun,
            List<TargetRow> targets,
            List<ScaledMarketRebasePreviewResponse.SymbolGap> gaps,
            Map<String, CurrentRow> currentBySymbol,
            List<String> symbols
    ) {
        boolean draft = "DRAFT".equals(contract.status());
        boolean baselinePinned = contract.baselineCloseRunId() != null
                && contract.baselineBusinessDate() != null;
        boolean baselineRunCompleted = baselineRun != null
                && "COMPLETED".equals(baselineRun.status());
        boolean baselineDateMatched = baselineRun != null
                && baselineRun.businessDate().equals(contract.baselineBusinessDate());
        long targetIssued = targets.stream()
                .mapToLong(TargetRow::targetIssuedShares)
                .reduce(0L, Math::addExact);
        BigDecimal targetCap = targets.stream()
                .map(TargetRow::targetMarketCapitalization)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long targetVolume = targets.stream()
                .mapToLong(TargetRow::targetDailyVolume)
                .reduce(0L, Math::addExact);
        boolean targetReconciled =
                targets.size() == contract.targetMatureSymbolCount()
                && targetIssued == contract.targetIssuedShares()
                && targetCap.compareTo(contract.targetMarketCapitalization()) == 0
                && targetVolume == contract.targetDailyVolume();
        boolean instrumentsPresent = gaps.stream()
                .allMatch(ScaledMarketRebasePreviewResponse.SymbolGap::currentInstrumentPresent);
        boolean preRebaseSourceContractComplete = gaps.stream()
                .allMatch(gap -> gap.baselinePresent()
                        || gap.preRebaseIssuedShares() != null
                        && gap.preRebaseTradableShares() != null
                        && gap.preRebaseReferencePrice() != null);
        boolean structureMatches = gaps.stream()
                .allMatch(ScaledMarketRebasePreviewResponse.SymbolGap
                        ::currentMatchesExpectedSourceStructure);
        boolean holdingsReconciled = gaps.stream()
                .filter(ScaledMarketRebasePreviewResponse.SymbolGap::currentInstrumentPresent)
                .allMatch(ScaledMarketRebasePreviewResponse.SymbolGap::currentHoldingReconciled);
        long underwriterResidual = gaps.stream()
                .mapToLong(ScaledMarketRebasePreviewResponse.SymbolGap::underwriterResidualQuantity)
                .reduce(0L, Math::addExact);
        boolean underwriterCleared = underwriterResidual == 0L;
        boolean marketsClosed = gaps.stream()
                .filter(ScaledMarketRebasePreviewResponse.SymbolGap::currentInstrumentPresent)
                .allMatch(gap -> {
                    CurrentRow current = currentBySymbol.get(gap.symbol());
                    return current != null
                            && current.marketConfigPresent()
                            && "CLOSED".equals(current.marketStatus());
                });
        long openOrders = count(
                """
                select count(*)
                  from stock_order
                 where market_type = 'ORDER_BOOK'
                   and status in ('PENDING', 'PARTIALLY_FILLED')
                   and symbol in (:symbols)
                """,
                symbols
        );
        long activeIntents = count(
                """
                select count(*)
                  from stock_auto_participant_order_intent
                 where status = 'ACTIVE'
                   and symbol in (:symbols)
                """,
                symbols
        );
        long pendingActions = count(
                """
                select count(*)
                  from stock_corporate_action
                 where (
                       status in ('ANNOUNCED', 'EX_RIGHTS_APPLIED')
                       or (
                           status = 'PAID'
                           and action_type in (
                               'PAID_IN_CAPITAL_INCREASE',
                               'BONUS_ISSUE',
                               'STOCK_DIVIDEND'
                           )
                       )
                   )
                   and symbol in (:symbols)
                """,
                symbols
        );
        long reservedHoldings = count(
                """
                select count(*)
                  from stock_holding
                 where reserved_quantity > 0
                   and symbol in (:symbols)
                """,
                symbols
        );
        boolean ready = draft
                && baselinePinned
                && baselineRunCompleted
                && baselineDateMatched
                && targetReconciled
                && instrumentsPresent
                && preRebaseSourceContractComplete
                && structureMatches
                && holdingsReconciled
                && underwriterCleared
                && marketsClosed
                && openOrders == 0L
                && activeIntents == 0L
                && pendingActions == 0L
                && reservedHoldings == 0L;
        return new ScaledMarketRebasePreviewResponse.Preconditions(
                draft,
                baselinePinned,
                baselineRunCompleted,
                baselineDateMatched,
                targetReconciled,
                instrumentsPresent,
                preRebaseSourceContractComplete,
                structureMatches,
                holdingsReconciled,
                underwriterCleared,
                marketsClosed,
                openOrders,
                activeIntents,
                pendingActions,
                reservedHoldings,
                underwriterResidual,
                ready
        );
    }

    private long count(String sql, List<String> symbols) {
        Long count = jdbcClient.sql(sql)
                .param("symbols", symbols)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private <T> Map<String, T> index(
            List<T> rows,
            java.util.function.Function<T, String> key
    ) {
        Map<String, T> indexed = new LinkedHashMap<>();
        rows.forEach(row -> indexed.put(key.apply(row), row));
        return indexed;
    }

    private <T> long sumLong(
            List<T> rows,
            java.util.function.ToLongFunction<T> mapper
    ) {
        return rows.stream().mapToLong(mapper).reduce(0L, Math::addExact);
    }

    private <T> BigDecimal sumMoney(
            List<T> rows,
            java.util.function.Function<T, BigDecimal> mapper
    ) {
        return rows.stream().map(mapper).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal ratio(long numerator, long denominator) {
        return ratio(BigDecimal.valueOf(numerator), BigDecimal.valueOf(denominator));
    }

    private BigDecimal ratio(BigDecimal numerator, BigDecimal denominator) {
        if (denominator == null || denominator.signum() == 0) {
            return null;
        }
        return numerator.divide(denominator, 8, RoundingMode.HALF_UP);
    }

    private BigDecimal divide(BigDecimal numerator, BigDecimal denominator) {
        if (denominator.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return numerator.divide(denominator, 8, RoundingMode.HALF_UP);
    }

    private record ContractRow(
            long contractVersion,
            String status,
            Long baselineCloseRunId,
            LocalDate baselineBusinessDate,
            int targetMatureSymbolCount,
            long targetIssuedShares,
            BigDecimal targetMarketCapitalization,
            long targetDailyVolume
    ) {
    }

    private record TargetRow(
            String symbol,
            long targetIssuedShares,
            long targetTradableShares,
            BigDecimal targetReferencePrice,
            BigDecimal targetMarketCapitalization,
            long targetDailyVolume,
            Long preRebaseIssuedShares,
            Long preRebaseTradableShares,
            BigDecimal preRebaseReferencePrice
    ) {
    }

    private record BaselineRow(
            String symbol,
            long issuedShares,
            long tradableShares,
            BigDecimal closePrice,
            long dailyVolume,
            BigDecimal dailyTurnover,
            long holderCount,
            long holdingQuantity
    ) {
    }

    private record CurrentRow(
            String symbol,
            BigDecimal initialPrice,
            long issuedShares,
            long tradableShares,
            BigDecimal currentPrice,
            long holderCount,
            long holdingQuantity,
            long reservedQuantity,
            boolean marketConfigPresent,
            boolean marketEnabled,
            String marketStatus
    ) {
    }

    private record BaselineRun(
            long closeRunId,
            LocalDate businessDate,
            String status
    ) {
    }
}
