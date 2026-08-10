package stock.back.service.database.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Getter
@Entity
@Table(name = "stock_auto_market_config")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StockAutoMarketConfig {

    @Id
    @Column(name = "symbol", nullable = false, length = 20)
    private String symbol;

    @Column(name = "enabled", nullable = false)
    private Boolean enabled;

    @Column(name = "primary_regime_count_1_weight", nullable = false)
    private Integer primaryRegimeCount1Weight;

    @Column(name = "primary_regime_count_2_weight", nullable = false)
    private Integer primaryRegimeCount2Weight;

    @Column(name = "primary_regime_count_3_weight", nullable = false)
    private Integer primaryRegimeCount3Weight;

    @Column(name = "primary_regime_count_4_weight", nullable = false)
    private Integer primaryRegimeCount4Weight;

    @Column(name = "primary_price_pressure_bias", nullable = false)
    private Integer primaryPricePressureBias;

    @Column(name = "primary_asset_preference_pressure_bias", nullable = false)
    private Integer primaryAssetPreferencePressureBias;

    @Column(name = "primary_volatility_pressure_bias", nullable = false)
    private Integer primaryVolatilityPressureBias;

    @Column(name = "primary_liquidity_pressure_bias", nullable = false)
    private Integer primaryLiquidityPressureBias;

    @Column(name = "primary_execution_aggression_pressure_bias", nullable = false)
    private Integer primaryExecutionAggressionPressureBias;

    @Column(name = "primary_news_activity_pressure_bias", nullable = false)
    private Integer primaryNewsActivityPressureBias;

    @Column(name = "secondary_price_pressure_bias", nullable = false)
    private Integer secondaryPricePressureBias;

    @Column(name = "secondary_asset_preference_pressure_bias", nullable = false)
    private Integer secondaryAssetPreferencePressureBias;

    @Column(name = "secondary_volatility_pressure_bias", nullable = false)
    private Integer secondaryVolatilityPressureBias;

    @Column(name = "secondary_liquidity_pressure_bias", nullable = false)
    private Integer secondaryLiquidityPressureBias;

    @Column(name = "secondary_execution_aggression_pressure_bias", nullable = false)
    private Integer secondaryExecutionAggressionPressureBias;

    @Column(name = "secondary_news_activity_pressure_bias", nullable = false)
    private Integer secondaryNewsActivityPressureBias;

    @Column(name = "max_order_quantity", nullable = false)
    private Integer maxOrderQuantity;

    @Column(name = "order_ttl_seconds", nullable = false)
    private Integer orderTtlSeconds;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    public static StockAutoMarketConfig defaults(String symbol, int maxOrderQuantity) {
        return defaults(symbol, maxOrderQuantity, LocalDateTime.now());
    }

    public static StockAutoMarketConfig defaults(
            String symbol,
            int maxOrderQuantity,
            LocalDateTime updatedAt
    ) {
        if (maxOrderQuantity <= 0) {
            throw new IllegalArgumentException("Max order quantity must be positive");
        }
        StockAutoMarketConfig config = new StockAutoMarketConfig();
        config.symbol = symbol;
        config.enabled = true;
        config.primaryRegimeCount1Weight = 0;
        config.primaryRegimeCount2Weight = 0;
        config.primaryRegimeCount3Weight = 0;
        config.primaryRegimeCount4Weight = 100;
        config.primaryPricePressureBias = 0;
        config.primaryAssetPreferencePressureBias = 0;
        config.primaryVolatilityPressureBias = 0;
        config.primaryLiquidityPressureBias = 0;
        config.primaryExecutionAggressionPressureBias = 0;
        config.primaryNewsActivityPressureBias = 0;
        config.secondaryPricePressureBias = 0;
        config.secondaryAssetPreferencePressureBias = 0;
        config.secondaryVolatilityPressureBias = 0;
        config.secondaryLiquidityPressureBias = 0;
        config.secondaryExecutionAggressionPressureBias = 0;
        config.secondaryNewsActivityPressureBias = 0;
        config.maxOrderQuantity = maxOrderQuantity;
        config.orderTtlSeconds = 3_000;
        config.updatedAt = updatedAt == null ? LocalDateTime.now() : updatedAt;
        return config;
    }

    public void update(Boolean enabled, Integer maxOrderQuantity, Integer orderTtlSeconds) {
        if (enabled != null) {
            this.enabled = enabled;
        }
        if (maxOrderQuantity != null) {
            this.maxOrderQuantity = maxOrderQuantity;
        }
        if (orderTtlSeconds != null) {
            this.orderTtlSeconds = orderTtlSeconds;
        }
        this.updatedAt = LocalDateTime.now();
    }

    public void updatePrimaryDistributionBias(
            Integer price,
            Integer assetPreference,
            Integer volatility,
            Integer liquidity,
            Integer executionAggression,
            Integer newsActivity
    ) {
        primaryPricePressureBias = valueOrCurrent(price, primaryPricePressureBias);
        primaryAssetPreferencePressureBias = valueOrCurrent(assetPreference, primaryAssetPreferencePressureBias);
        primaryVolatilityPressureBias = valueOrCurrent(volatility, primaryVolatilityPressureBias);
        primaryLiquidityPressureBias = valueOrCurrent(liquidity, primaryLiquidityPressureBias);
        primaryExecutionAggressionPressureBias = valueOrCurrent(executionAggression, primaryExecutionAggressionPressureBias);
        primaryNewsActivityPressureBias = valueOrCurrent(newsActivity, primaryNewsActivityPressureBias);
    }

    public void updatePrimaryRegimeCountWeights(
            Integer oneTime,
            Integer twoTimes,
            Integer threeTimes,
            Integer fourTimes
    ) {
        primaryRegimeCount1Weight = valueOrCurrent(oneTime, primaryRegimeCount1Weight);
        primaryRegimeCount2Weight = valueOrCurrent(twoTimes, primaryRegimeCount2Weight);
        primaryRegimeCount3Weight = valueOrCurrent(threeTimes, primaryRegimeCount3Weight);
        primaryRegimeCount4Weight = valueOrCurrent(fourTimes, primaryRegimeCount4Weight);
        updatedAt = LocalDateTime.now();
    }

    public void updateSecondaryDistributionBias(
            Integer price,
            Integer assetPreference,
            Integer volatility,
            Integer liquidity,
            Integer executionAggression,
            Integer newsActivity
    ) {
        secondaryPricePressureBias = valueOrCurrent(price, secondaryPricePressureBias);
        secondaryAssetPreferencePressureBias = valueOrCurrent(assetPreference, secondaryAssetPreferencePressureBias);
        secondaryVolatilityPressureBias = valueOrCurrent(volatility, secondaryVolatilityPressureBias);
        secondaryLiquidityPressureBias = valueOrCurrent(liquidity, secondaryLiquidityPressureBias);
        secondaryExecutionAggressionPressureBias = valueOrCurrent(executionAggression, secondaryExecutionAggressionPressureBias);
        secondaryNewsActivityPressureBias = valueOrCurrent(newsActivity, secondaryNewsActivityPressureBias);
    }

    private int valueOrCurrent(Integer value, Integer current) {
        return value == null ? (current == null ? 0 : current) : value;
    }
}
