package stock.back.service.market.vo;

import java.time.LocalDate;

public record ScaledMarketPriceCapitalRebaseScheduleRequest(
        LocalDate effectiveBusinessDate,
        long expectedSourceStateVersion
) {
}
