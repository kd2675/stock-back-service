package stock.back.service.market.vo;

import java.time.LocalDate;

public record ScaledMarketRoleRedistributionScheduleRequest(
        LocalDate effectiveBusinessDate,
        long expectedSourceStateVersion
) {
}
