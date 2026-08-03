package stock.back.service.market.vo;

import java.time.LocalDate;

public record ScaledMarketShareRebaseScheduleRequest(
        LocalDate effectiveBusinessDate,
        long expectedSourceStateVersion
) {
}
