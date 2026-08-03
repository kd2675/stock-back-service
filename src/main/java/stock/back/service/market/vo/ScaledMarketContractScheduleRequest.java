package stock.back.service.market.vo;

import java.time.LocalDate;

public record ScaledMarketContractScheduleRequest(
        LocalDate effectiveBusinessDate,
        long shareRebasePlanId,
        long priceCapitalRebasePlanId,
        long roleCapacityPlanId,
        String changeReason
) {
}
