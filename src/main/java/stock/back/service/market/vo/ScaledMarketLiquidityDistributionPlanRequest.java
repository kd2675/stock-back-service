package stock.back.service.market.vo;

public record ScaledMarketLiquidityDistributionPlanRequest(
        Long sourceAccountId,
        Long targetLiquidityMandateId,
        Long fundingSourceAccountId,
        Long targetQuantity,
        String changeReason
) {
}
