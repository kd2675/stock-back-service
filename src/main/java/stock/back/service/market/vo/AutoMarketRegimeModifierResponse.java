package stock.back.service.market.vo;

import java.time.LocalDateTime;

public record AutoMarketRegimeModifierResponse(
        LocalDateTime modifierWindowStartAt,
        int pricePressure,
        int assetPreferencePressure,
        int volatilityPressure,
        int liquidityPressure,
        int executionAggressionPressure,
        int newsActivityPressure,
        String seed,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public AutoMarketRegimeModifierResponse(
            LocalDateTime modifierWindowStartAt,
            int pricePressure,
            int assetPreferencePressure,
            int volatilityPressure,
            int liquidityPressure,
            int executionAggressionPressure,
            String seed,
            LocalDateTime createdAt,
            LocalDateTime updatedAt
    ) {
        this(
                modifierWindowStartAt,
                pricePressure,
                assetPreferencePressure,
                volatilityPressure,
                liquidityPressure,
                executionAggressionPressure,
                0,
                seed,
                createdAt,
                updatedAt
        );
    }
}
