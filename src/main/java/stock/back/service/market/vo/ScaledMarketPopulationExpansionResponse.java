package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record ScaledMarketPopulationExpansionResponse(
        long expansionId,
        long contractVersion,
        int sourceAutoParticipantCount,
        int targetAutoParticipantCount,
        int sourceInstitutionPortfolioCount,
        int targetInstitutionPortfolioCount,
        BigDecimal autoCashAmount,
        long autoHoldingQuantity,
        BigDecimal autoHoldingCostAmount,
        BigDecimal institutionCashAmount,
        long institutionHoldingQuantity,
        BigDecimal institutionHoldingCostAmount,
        LocalDate effectiveBusinessDate,
        String status,
        String changeReason,
        String createdBy,
        LocalDateTime createdAt,
        LocalDateTime completedAt
) {
}
