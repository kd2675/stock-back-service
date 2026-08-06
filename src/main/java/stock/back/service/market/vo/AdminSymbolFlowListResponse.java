package stock.back.service.market.vo;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record AdminSymbolFlowListResponse(
        LocalDate simulationTradeDate,
        LocalDateTime rangeStart,
        LocalDateTime rangeEnd,
        AdminMarketFlowSourceStatus sourceStatus,
        LocalDateTime sourceUpdatedAt,
        long totalCount,
        List<AdminSymbolFlowResponse> symbolFlows,
        List<AdminSymbolFlowDailyCumulativeResponse> dailyCumulativeFlows
) {
    public AdminSymbolFlowListResponse(long totalCount, List<AdminSymbolFlowResponse> symbolFlows) {
        this(null, null, null, null, null, totalCount, symbolFlows, List.of());
    }
}
