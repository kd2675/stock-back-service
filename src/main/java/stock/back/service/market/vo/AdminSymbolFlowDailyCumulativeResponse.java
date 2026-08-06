package stock.back.service.market.vo;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record AdminSymbolFlowDailyCumulativeResponse(
        LocalDate simulationTradeDate,
        LocalDateTime rangeStart,
        LocalDateTime rangeEnd,
        AdminMarketFlowSourceStatus sourceStatus,
        LocalDateTime sourceUpdatedAt,
        long totalCount,
        List<AdminSymbolFlowResponse> symbolFlows
) {
}
