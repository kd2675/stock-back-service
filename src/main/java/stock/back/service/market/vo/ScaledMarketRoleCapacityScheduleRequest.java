package stock.back.service.market.vo;

import java.time.LocalDate;

public record ScaledMarketRoleCapacityScheduleRequest(
        LocalDate effectiveBusinessDate,
        long expectedSourceStateVersion
) {
}
