package stock.back.service.market.act;

import auth.common.core.constant.UserRole;
import auth.common.core.context.RequirePrincipalRole;
import auth.common.core.context.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import stock.back.service.market.biz.AdminFlowQueryService;
import stock.back.service.market.biz.AdminMarketIndexQueryService;
import stock.back.service.market.biz.ScaledMarketContractScheduleService;
import stock.back.service.market.biz.ScaledMarketContractQueryService;
import stock.back.service.market.biz.ScaledMarketLiquidityDistributionPlanService;
import stock.back.service.market.biz.ScaledMarketPriceCapitalRebasePlanService;
import stock.back.service.market.biz.ScaledMarketPopulationExpansionService;
import stock.back.service.market.biz.ScaledMarketRebasePreviewService;
import stock.back.service.market.biz.ScaledMarketRoleCapacityPlanService;
import stock.back.service.market.biz.ScaledMarketRoleRedistributionPlanService;
import stock.back.service.market.biz.ScaledMarketShareRebasePlanService;
import stock.back.service.market.biz.ScaledMarketSymbolMaturityService;
import stock.back.service.market.vo.AdminCashFlowPageResponse;
import stock.back.service.market.vo.AdminFlowOverviewResponse;
import stock.back.service.market.vo.AdminFundFlowBreakdownResponse;
import stock.back.service.market.vo.AdminFundFlowScope;
import stock.back.service.market.vo.AdminInvestorFlowHistoryResponse;
import stock.back.service.market.vo.AdminInvestorFlowSummaryResponse;
import stock.back.service.market.vo.AdminMarketIndexResponse;
import stock.back.service.market.vo.AdminParticipantScope;
import stock.back.service.market.vo.AdminSymbolFlowListResponse;
import stock.back.service.market.vo.AdminTotalAssetHistoryPageResponse;
import stock.back.service.market.vo.ScaledMarketOverviewResponse;
import stock.back.service.market.vo.ScaledMarketContractScheduleRequest;
import stock.back.service.market.vo.ScaledMarketContractScheduleResponse;
import stock.back.service.market.vo.ScaledMarketLiquidityDistributionPlanRequest;
import stock.back.service.market.vo.ScaledMarketLiquidityDistributionPlanResponse;
import stock.back.service.market.vo.ScaledMarketLiquidityDistributionScheduleRequest;
import stock.back.service.market.vo.ScaledMarketPriceCapitalRebasePlanRequest;
import stock.back.service.market.vo.ScaledMarketPriceCapitalRebasePlanResponse;
import stock.back.service.market.vo.ScaledMarketPriceCapitalRebaseScheduleRequest;
import stock.back.service.market.vo.ScaledMarketPopulationExpansionRequest;
import stock.back.service.market.vo.ScaledMarketPopulationExpansionResponse;
import stock.back.service.market.vo.ScaledMarketRebasePreviewResponse;
import stock.back.service.market.vo.ScaledMarketRoleCapacityPlanRequest;
import stock.back.service.market.vo.ScaledMarketRoleCapacityPlanResponse;
import stock.back.service.market.vo.ScaledMarketRoleCapacityScheduleRequest;
import stock.back.service.market.vo.ScaledMarketRoleRedistributionPlanRequest;
import stock.back.service.market.vo.ScaledMarketRoleRedistributionPlanResponse;
import stock.back.service.market.vo.ScaledMarketRoleRedistributionScheduleRequest;
import stock.back.service.market.vo.ScaledMarketShareRebasePlanRequest;
import stock.back.service.market.vo.ScaledMarketShareRebasePlanResponse;
import stock.back.service.market.vo.ScaledMarketShareRebaseScheduleRequest;
import stock.back.service.market.vo.ScaledMarketSymbolMaturityRequest;
import stock.back.service.market.vo.ScaledMarketSymbolMaturityResponse;
import web.common.core.response.base.dto.ResponseDataDTO;

@RestController
@RequestMapping("/api/stock/v1/markets")
@RequiredArgsConstructor
@RequirePrincipalRole(anyOf = {UserRole.ADMIN})
public class MarketAdminController {

    private final AdminFlowQueryService adminFlowQueryService;
    private final AdminMarketIndexQueryService adminMarketIndexQueryService;
    private final ScaledMarketContractQueryService scaledMarketContractQueryService;
    private final ScaledMarketContractScheduleService
            scaledMarketContractScheduleService;
    private final ScaledMarketRebasePreviewService scaledMarketRebasePreviewService;
    private final ScaledMarketLiquidityDistributionPlanService
            scaledMarketLiquidityDistributionPlanService;
    private final ScaledMarketShareRebasePlanService scaledMarketShareRebasePlanService;
    private final ScaledMarketPriceCapitalRebasePlanService
            scaledMarketPriceCapitalRebasePlanService;
    private final ScaledMarketPopulationExpansionService
            scaledMarketPopulationExpansionService;
    private final ScaledMarketRoleCapacityPlanService
            scaledMarketRoleCapacityPlanService;
    private final ScaledMarketRoleRedistributionPlanService
            scaledMarketRoleRedistributionPlanService;
    private final ScaledMarketSymbolMaturityService
            scaledMarketSymbolMaturityService;

    @GetMapping("/admin/scaled-market/overview")
    public ResponseDataDTO<ScaledMarketOverviewResponse> getScaledMarketOverview() {
        return ResponseDataDTO.of(scaledMarketContractQueryService.getOverview());
    }

    @PostMapping("/admin/scaled-market/population-expansions")
    public ResponseDataDTO<ScaledMarketPopulationExpansionResponse>
    expandScaledMarketPopulation(
            @RequestBody ScaledMarketPopulationExpansionRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketPopulationExpansionService.expand(
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping("/admin/scaled-market/population-expansions/{expansionId}")
    public ResponseDataDTO<ScaledMarketPopulationExpansionResponse>
    getScaledMarketPopulationExpansion(@PathVariable long expansionId) {
        return ResponseDataDTO.of(
                scaledMarketPopulationExpansionService.get(expansionId)
        );
    }

    @PostMapping(
            "/admin/scaled-market/contracts/{contractVersion}/schedule"
    )
    public ResponseDataDTO<ScaledMarketContractScheduleResponse>
    scheduleScaledMarketContract(
            @PathVariable long contractVersion,
            @RequestBody ScaledMarketContractScheduleRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketContractScheduleService.schedule(
                        contractVersion,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping("/admin/scaled-market/contracts/{contractVersion}/rebase-preview")
    public ResponseDataDTO<ScaledMarketRebasePreviewResponse>
    getScaledMarketRebasePreview(@PathVariable long contractVersion) {
        return ResponseDataDTO.of(
                scaledMarketRebasePreviewService.getPreview(contractVersion)
        );
    }

    @PostMapping(
            "/admin/scaled-market/contracts/{contractVersion}"
                    + "/symbols/{symbol}/promote-mature"
    )
    public ResponseDataDTO<ScaledMarketSymbolMaturityResponse>
    promoteScaledMarketSymbolMature(
            @PathVariable long contractVersion,
            @PathVariable String symbol,
            @RequestBody ScaledMarketSymbolMaturityRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketSymbolMaturityService.promote(
                        contractVersion,
                        symbol,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @PostMapping(
            "/admin/scaled-market/contracts/{contractVersion}"
                    + "/symbols/{symbol}/liquidity-distribution-plans"
    )
    public ResponseDataDTO<ScaledMarketLiquidityDistributionPlanResponse>
    createScaledMarketLiquidityDistributionPlan(
            @PathVariable long contractVersion,
            @PathVariable String symbol,
            @RequestBody ScaledMarketLiquidityDistributionPlanRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketLiquidityDistributionPlanService.createDraft(
                        contractVersion,
                        symbol,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping(
            "/admin/scaled-market/liquidity-distribution-plans/{planId}"
    )
    public ResponseDataDTO<ScaledMarketLiquidityDistributionPlanResponse>
    getScaledMarketLiquidityDistributionPlan(@PathVariable long planId) {
        return ResponseDataDTO.of(
                scaledMarketLiquidityDistributionPlanService.getPlan(planId)
        );
    }

    @PostMapping(
            "/admin/scaled-market/liquidity-distribution-plans/{planId}/schedule"
    )
    public ResponseDataDTO<ScaledMarketLiquidityDistributionPlanResponse>
    scheduleScaledMarketLiquidityDistributionPlan(
            @PathVariable long planId,
            @RequestBody
            ScaledMarketLiquidityDistributionScheduleRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketLiquidityDistributionPlanService.schedule(
                        planId,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @PostMapping(
            "/admin/scaled-market/contracts/{contractVersion}/share-rebase-plans"
    )
    public ResponseDataDTO<ScaledMarketShareRebasePlanResponse>
    createScaledMarketShareRebasePlan(
            @PathVariable long contractVersion,
            @RequestBody ScaledMarketShareRebasePlanRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketShareRebasePlanService.createDraft(
                        contractVersion,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping("/admin/scaled-market/share-rebase-plans/{planId}")
    public ResponseDataDTO<ScaledMarketShareRebasePlanResponse>
    getScaledMarketShareRebasePlan(@PathVariable long planId) {
        return ResponseDataDTO.of(
                scaledMarketShareRebasePlanService.getPlan(planId)
        );
    }

    @PostMapping("/admin/scaled-market/share-rebase-plans/{planId}/schedule")
    public ResponseDataDTO<ScaledMarketShareRebasePlanResponse>
    scheduleScaledMarketShareRebasePlan(
            @PathVariable long planId,
            @RequestBody ScaledMarketShareRebaseScheduleRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketShareRebasePlanService.schedule(
                        planId,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @PostMapping(
            "/admin/scaled-market/contracts/{contractVersion}"
                    + "/price-capital-rebase-plans"
    )
    public ResponseDataDTO<ScaledMarketPriceCapitalRebasePlanResponse>
    createScaledMarketPriceCapitalRebasePlan(
            @PathVariable long contractVersion,
            @RequestBody ScaledMarketPriceCapitalRebasePlanRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketPriceCapitalRebasePlanService.createDraft(
                        contractVersion,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @PostMapping(
            "/admin/scaled-market/contracts/{contractVersion}"
                    + "/role-capacity-plans"
    )
    public ResponseDataDTO<ScaledMarketRoleCapacityPlanResponse>
    createScaledMarketRoleCapacityPlan(
            @PathVariable long contractVersion,
            @RequestBody ScaledMarketRoleCapacityPlanRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketRoleCapacityPlanService.createDraft(
                        contractVersion,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping(
            "/admin/scaled-market/role-capacity-plans/{planId}"
    )
    public ResponseDataDTO<ScaledMarketRoleCapacityPlanResponse>
    getScaledMarketRoleCapacityPlan(@PathVariable long planId) {
        return ResponseDataDTO.of(
                scaledMarketRoleCapacityPlanService.getPlan(planId)
        );
    }

    @PostMapping(
            "/admin/scaled-market/role-capacity-plans/{planId}/schedule"
    )
    public ResponseDataDTO<ScaledMarketRoleCapacityPlanResponse>
    scheduleScaledMarketRoleCapacityPlan(
            @PathVariable long planId,
            @RequestBody ScaledMarketRoleCapacityScheduleRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketRoleCapacityPlanService.schedule(
                        planId,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @PostMapping(
            "/admin/scaled-market/contracts/{contractVersion}"
                    + "/role-redistribution-plans"
    )
    public ResponseDataDTO<ScaledMarketRoleRedistributionPlanResponse>
    createScaledMarketRoleRedistributionPlan(
            @PathVariable long contractVersion,
            @RequestBody
            ScaledMarketRoleRedistributionPlanRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketRoleRedistributionPlanService.createDraft(
                        contractVersion,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping(
            "/admin/scaled-market/role-redistribution-plans/{planId}"
    )
    public ResponseDataDTO<ScaledMarketRoleRedistributionPlanResponse>
    getScaledMarketRoleRedistributionPlan(@PathVariable long planId) {
        return ResponseDataDTO.of(
                scaledMarketRoleRedistributionPlanService.getPlan(
                        planId
                )
        );
    }

    @PostMapping(
            "/admin/scaled-market/role-redistribution-plans/{planId}"
                    + "/schedule"
    )
    public ResponseDataDTO<ScaledMarketRoleRedistributionPlanResponse>
    scheduleScaledMarketRoleRedistributionPlan(
            @PathVariable long planId,
            @RequestBody
            ScaledMarketRoleRedistributionScheduleRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketRoleRedistributionPlanService.schedule(
                        planId,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping(
            "/admin/scaled-market/price-capital-rebase-plans/{planId}"
    )
    public ResponseDataDTO<ScaledMarketPriceCapitalRebasePlanResponse>
    getScaledMarketPriceCapitalRebasePlan(@PathVariable long planId) {
        return ResponseDataDTO.of(
                scaledMarketPriceCapitalRebasePlanService.getPlan(planId)
        );
    }

    @PostMapping(
            "/admin/scaled-market/price-capital-rebase-plans/{planId}"
                    + "/schedule"
    )
    public ResponseDataDTO<ScaledMarketPriceCapitalRebasePlanResponse>
    scheduleScaledMarketPriceCapitalRebasePlan(
            @PathVariable long planId,
            @RequestBody
            ScaledMarketPriceCapitalRebaseScheduleRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(
                scaledMarketPriceCapitalRebasePlanService.schedule(
                        planId,
                        request,
                        userContext.getUserKey()
                )
        );
    }

    @GetMapping("/admin/flow-overview")
    public ResponseDataDTO<AdminFlowOverviewResponse> getAdminFlowOverview(
            @RequestParam(defaultValue = "0") int symbolFlowLimit,
            @RequestParam(defaultValue = "true") boolean includeFundFlow,
            @RequestParam(defaultValue = "true") boolean includeSymbolFlows,
            @RequestParam(defaultValue = "RECENT_SIMULATION_DAY") AdminFundFlowScope fundFlowScope,
            @RequestParam(defaultValue = "RECENT_SIMULATION_DAY") AdminFundFlowScope symbolFlowScope
    ) {
        return ResponseDataDTO.of(adminFlowQueryService.getAdminFlowOverview(
                symbolFlowLimit,
                includeFundFlow,
                includeSymbolFlows,
                fundFlowScope,
                symbolFlowScope
        ));
    }

    @GetMapping("/admin/market-index")
    public ResponseDataDTO<AdminMarketIndexResponse> getAdminMarketIndex(
            @RequestParam(defaultValue = "7") int historyDays
    ) {
        return ResponseDataDTO.of(
                adminMarketIndexQueryService.getMarketIndex(historyDays)
        );
    }

    @GetMapping("/admin/fund-flow-breakdown")
    public ResponseDataDTO<AdminFundFlowBreakdownResponse> getAdminFundFlowBreakdown(
            @RequestParam(defaultValue = "RECENT_SIMULATION_DAY") AdminFundFlowScope scope
    ) {
        return ResponseDataDTO.of(adminFlowQueryService.getAdminFundFlowBreakdown(scope));
    }

    @GetMapping("/admin/investor-flow-summary")
    public ResponseDataDTO<AdminInvestorFlowSummaryResponse> getAdminInvestorFlowSummary() {
        return ResponseDataDTO.of(adminFlowQueryService.getAdminInvestorFlowSummary());
    }

    @GetMapping("/admin/investor-flow-history")
    public ResponseDataDTO<AdminInvestorFlowHistoryResponse> getAdminInvestorFlowHistory(
            @RequestParam(defaultValue = "7") int days
    ) {
        return ResponseDataDTO.of(adminFlowQueryService.getAdminInvestorFlowHistory(days));
    }

    @GetMapping("/admin/total-asset-history")
    public ResponseDataDTO<AdminTotalAssetHistoryPageResponse> getAdminTotalAssetHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "ALL") AdminParticipantScope participantScope
    ) {
        return ResponseDataDTO.of(adminFlowQueryService.getAdminTotalAssetHistory(page, participantScope));
    }

    @GetMapping("/admin/symbol-flows")
    public ResponseDataDTO<AdminSymbolFlowListResponse> getAdminSymbolFlows(
            @RequestParam(defaultValue = "0") int limit,
            @RequestParam(defaultValue = "RECENT_SIMULATION_DAY") AdminFundFlowScope scope,
            @RequestParam(defaultValue = "false") boolean includeDailyCumulative,
            @RequestParam(defaultValue = "7") int dailyCumulativeDays,
            @RequestParam(defaultValue = "0") int dailyCumulativeDayOffset
    ) {
        return ResponseDataDTO.of(adminFlowQueryService.getAdminSymbolFlows(
                limit,
                scope,
                includeDailyCumulative,
                dailyCumulativeDays,
                dailyCumulativeDayOffset
        ));
    }

    @GetMapping("/admin/cash-flows")
    public ResponseDataDTO<AdminCashFlowPageResponse> getAdminCashFlows(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        return ResponseDataDTO.of(adminFlowQueryService.getAdminCashFlows(page, size));
    }
}
