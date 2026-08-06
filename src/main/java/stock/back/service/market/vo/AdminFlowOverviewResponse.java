package stock.back.service.market.vo;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public record AdminFlowOverviewResponse(
        LocalDate simulationTradeDate,
        LocalDateTime rangeStart,
        LocalDateTime rangeEnd,
        AdminMarketFlowSourceStatus symbolFlowSourceStatus,
        LocalDateTime symbolFlowSourceUpdatedAt,
        AdminFundFlowBreakdownResponse fundFlow,
        AdminOrderFlowSummaryResponse orderFlow,
        AdminCorporateActionFlowSummaryResponse corporateActionFlow,
        AdminInvestorFlowSummaryResponse investorFlow,
        long symbolFlowTotalCount,
        List<AdminSymbolFlowResponse> symbolFlows,
        List<AdminRecentCashFlowResponse> recentCashFlows,
        LocalDateTime generatedAt
) {
}
