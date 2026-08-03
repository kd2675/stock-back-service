package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record ScaledMarketContractScheduleResponse(
        long contractVersion,
        String status,
        LocalDate effectiveBusinessDate,
        long shareRebasePlanId,
        String shareRebasePlanStatus,
        long priceCapitalRebasePlanId,
        String priceCapitalRebasePlanStatus,
        long roleCapacityPlanId,
        String roleCapacityPlanStatus,
        int targetSymbolCount,
        int matureSymbolCount,
        long targetIssuedShares,
        BigDecimal targetMarketCapitalization,
        long targetDailyVolume,
        int engineParticipantCount,
        long representedParticipantCount,
        BigDecimal populationWeight,
        String scheduleReason,
        String scheduledBy,
        LocalDateTime scheduledAt
) {
}
