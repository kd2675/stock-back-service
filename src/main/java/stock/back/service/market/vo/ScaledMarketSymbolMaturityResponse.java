package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record ScaledMarketSymbolMaturityResponse(
        long changeId,
        long contractVersion,
        String symbol,
        String sourceLifecycleStatus,
        String targetLifecycleStatus,
        BigDecimal sourceContractDistributedShareRate,
        BigDecimal observedDistributedShareRate,
        long sourceIssuedShares,
        long sourceTradableShares,
        long sourceUnderwriterQuantity,
        long sourceCloseRunId,
        LocalDate sourceBusinessDate,
        LocalDate effectiveBusinessDate,
        String changeReason,
        String changedBy,
        LocalDateTime createdAt
) {
}
