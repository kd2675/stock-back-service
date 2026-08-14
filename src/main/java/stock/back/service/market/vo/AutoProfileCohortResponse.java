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
        boolean enabled,
        LocalDateTime updatedAt
) {
}
