package stock.back.service.market.vo;

public record ScaledMarketRoleCapacityPlanRequest(
        long priceCapitalRebasePlanId,
        String changeReason
) {
}
