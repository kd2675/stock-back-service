package stock.back.service.market.vo;

public record AutoMarketDistributionBiasResponse(
        int pricePressure,
        int assetPreferencePressure,
        int volatilityPressure,
        int liquidityPressure,
        int executionAggressionPressure,
        int newsActivityPressure
) {
    public AutoMarketDistributionBiasResponse(
            int pricePressure,
            int assetPreferencePressure,
            int volatilityPressure,
            int liquidityPressure,
            int executionAggressionPressure
    ) {
        this(
                pricePressure,
                assetPreferencePressure,
                volatilityPressure,
                liquidityPressure,
                executionAggressionPressure,
                0
        );
    }
}
