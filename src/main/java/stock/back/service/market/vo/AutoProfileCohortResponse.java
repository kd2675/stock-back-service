package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record AutoProfileCohortResponse(
        String profileType,
        long representedPopulationCount,
        int executionAccountCount,
        BigDecimal targetAum,
        int targetPartitionCount,
        BigDecimal attentionScale,
        long policyVersion,
        long activeAccountCount,
        BigDecimal cashAmount,
        BigDecimal holdingMarketValue,
        BigDecimal actualAum,
        LocalDateTime lastEvaluatedAt,
        LocalDateTime lastOrderAt,
        LocalDateTime lastRouterEvaluatedAt,
        LocalDateTime lastSelectedAt,
        BigDecimal lastActivationScore,
        String lastActivationReason,
        String lastMarketFingerprint,
        long activationCount,
        boolean enabled,
        LocalDateTime updatedAt
) {
}
