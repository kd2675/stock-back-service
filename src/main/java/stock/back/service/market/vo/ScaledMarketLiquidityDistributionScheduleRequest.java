package stock.back.service.market.vo;

import java.time.LocalDate;

public record ScaledMarketLiquidityDistributionScheduleRequest(
        LocalDate effectiveBusinessDate
) {
}
