package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record ScaledMarketLiquidityDistributionPlanResponse(
        long planId,
        long contractVersion,
        String symbol,
        long sourceAccountId,
        String sourceParticipantCategory,
        long targetAccountId,
        long targetLiquidityMandateId,
        long targetParticipantId,
        long fundingSourceAccountId,
        String status,
        long targetQuantity,
        long referenceDailyVolume,
        long dailyQuantityLimit,
        long maxOrderQuantity,
        long sourceOpeningQuantity,
        long sourceOpeningReservedQuantity,
        long targetOpeningQuantity,
        BigDecimal targetOpeningCash,
        BigDecimal fundingSourceOpeningCash,
        long submittedQuantity,
        long filledQuantity,
        long remainingQuantity,
        BigDecimal filledAmount,
        BigDecimal transferredCashAmount,
        int estimatedTradingDays,
        LocalDate sourceBusinessDate,
        LocalDate effectiveBusinessDate,
        String stateReason,
        String changeReason,
        String createdBy,
        LocalDateTime createdAt,
        String scheduledBy,
        LocalDateTime scheduledAt,
        LocalDateTime activatedAt,
        LocalDateTime completedAt,
        LocalDateTime failedAt,
        String failureMessage,
        LocalDateTime updatedAt
) {
}
