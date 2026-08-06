package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Resolves the capacity volume used by market-role provisioning.
 *
 * <p>The latest completed day remains the observed value. When an active
 * scaled-market contract exists, its external symbol target is the capacity
 * denominator so a low simulated day cannot recursively shrink LP and
 * institutional limits. Float is used only before either value exists.</p>
 */
@Component
public class MarketReferenceVolumeResolver {

    public static final BigDecimal FALLBACK_FLOAT_RATE = new BigDecimal("0.030000");
    public static final BigDecimal MIN_FLOAT_RATE = new BigDecimal("0.005000");
    public static final BigDecimal MAX_FLOAT_RATE = new BigDecimal("2.000000");

    private final JdbcClient jdbcClient;

    public MarketReferenceVolumeResolver(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Map<String, Resolution> resolve(Collection<SymbolFloat> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> tradableSharesBySymbol = symbols.stream()
                .collect(Collectors.toMap(
                        SymbolFloat::symbol,
                        SymbolFloat::tradableShares,
                        (left, right) -> left,
                        LinkedHashMap::new
                ));
        tradableSharesBySymbol.forEach((symbol, tradableShares) -> {
            if (symbol == null || symbol.isBlank()) {
                throw new IllegalArgumentException("Reference-volume symbol must be non-blank");
            }
            if (tradableShares <= 0L) {
                throw new IllegalArgumentException(
                        "Tradable shares must be positive for " + symbol
                );
            }
        });

        Map<String, Long> completedDailyVolumes = latestCompletedDailyVolumes(
                tradableSharesBySymbol.keySet()
        );
        Map<String, TargetVolume> targetVolumes = targetVolumes(
                tradableSharesBySymbol.keySet()
        );
        Map<String, Resolution> resolutions = new LinkedHashMap<>();
        tradableSharesBySymbol.forEach((symbol, tradableShares) -> {
            Long observedVolume = completedDailyVolumes.get(symbol);
            TargetVolume targetVolume = targetVolumes.get(symbol);
            BigDecimal rawVolume = observedVolume == null
                    ? BigDecimal.valueOf(tradableShares).multiply(FALLBACK_FLOAT_RATE)
                    : BigDecimal.valueOf(observedVolume);
            long minimum = scaledQuantity(tradableShares, MIN_FLOAT_RATE);
            long maximum = scaledQuantity(tradableShares, MAX_FLOAT_RATE);
            long observedCapacity = Math.clamp(
                    positiveLong(rawVolume),
                    minimum,
                    maximum
            );
            long resolved = targetVolume == null
                    ? observedCapacity
                    : targetVolume.targetDailyVolume();
            BigDecimal rate = BigDecimal.valueOf(resolved)
                    .divide(
                            BigDecimal.valueOf(tradableShares),
                            6,
                            RoundingMode.HALF_UP
                    );
            resolutions.put(
                    symbol,
                    new Resolution(
                            resolved,
                            rate,
                            observedVolume == null ? 0 : 1,
                            targetVolume != null
                                    ? "EXTERNAL_SCALED_TARGET"
                                    : observedVolume == null
                                            ? "NEW_LISTING_BOOTSTRAP"
                                            : "LATEST_COMPLETED_DAY"
                    )
            );
        });
        return Map.copyOf(resolutions);
    }

    private Map<String, Long> latestCompletedDailyVolumes(Set<String> symbols) {
        List<DailyVolume> rows = jdbcClient.sql(
                        """
                        select latest.symbol,
                               latest.execution_quantity
                          from (
                                select snapshot.symbol,
                                       snapshot.simulation_trade_date,
                                       snapshot.execution_quantity,
                                       row_number() over (
                                           partition by snapshot.symbol
                                           order by snapshot.simulation_trade_date desc,
                                                    snapshot.close_run_id desc,
                                                    snapshot.id desc
                                       ) as latest_rank
                                  from stock_order_book_daily_snapshot snapshot
                                  join stock_market_close_run close_run
                                    on close_run.id = snapshot.close_run_id
                                   and close_run.symbol is null
                                   and close_run.status = 'COMPLETED'
                                 where snapshot.symbol in (:symbols)
                               ) latest
                         where latest.latest_rank = 1
                         order by latest.symbol
                        """
                )
                .param("symbols", symbols)
                .query((rs, rowNum) -> new DailyVolume(
                        rs.getString("symbol"),
                        Math.max(0L, rs.getLong("execution_quantity"))
                ))
                .list();
        Map<String, Long> volumes = new LinkedHashMap<>();
        for (DailyVolume row : rows) {
            volumes.put(row.symbol(), row.volume());
        }
        return Map.copyOf(volumes);
    }

    private Map<String, TargetVolume> targetVolumes(Set<String> symbols) {
        List<Long> activeContracts = jdbcClient.sql(
                        """
                        select contract.contract_version
                          from stock_scaled_market_contract contract
                          join stock_market_business_state business_state
                            on business_state.state_id = 'DEFAULT'
                           and contract.effective_business_date
                               <= business_state.active_business_date
                         where contract.status = 'ACTIVE'
                         order by contract.contract_version desc
                         limit 2
                        """
                )
                .query(Long.class)
                .list();
        if (activeContracts.size() > 1) {
            throw new IllegalStateException(
                    "Exactly one effective ACTIVE scaled-market contract is allowed"
            );
        }
        if (activeContracts.isEmpty()) {
            return Map.of();
        }
        long contractVersion = activeContracts.getFirst();
        return jdbcClient.sql(
                        """
                        select symbol, target_daily_volume
                          from stock_scaled_market_symbol_target
                         where contract_version = :contractVersion
                           and symbol in (:symbols)
                           and lifecycle_status in ('MATURE', 'STRESS')
                         order by symbol
                        """
                )
                .param("contractVersion", contractVersion)
                .param("symbols", symbols)
                .query((rs, rowNum) -> new TargetVolume(
                        rs.getString("symbol"),
                        rs.getLong("target_daily_volume")
                ))
                .list()
                .stream()
                .collect(Collectors.toUnmodifiableMap(
                        TargetVolume::symbol,
                        target -> target
                ));
    }

    private long scaledQuantity(long base, BigDecimal rate) {
        return positiveLong(
                BigDecimal.valueOf(base)
                        .multiply(rate)
                        .setScale(0, RoundingMode.CEILING)
        );
    }

    private long positiveLong(BigDecimal value) {
        return Math.max(
                1L,
                value.setScale(0, RoundingMode.HALF_UP).longValueExact()
        );
    }

    public record SymbolFloat(String symbol, long tradableShares) {
    }

    public record Resolution(
            long referenceDailyVolume,
            BigDecimal referenceDailyVolumeRate,
            int completedHistoryDays,
            String source
    ) {
    }

    private record DailyVolume(
            String symbol,
            long volume
    ) {
    }

    private record TargetVolume(
            String symbol,
            long targetDailyVolume
    ) {
    }
}
