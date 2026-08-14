package stock.back.service.market.act;

import java.time.LocalDate;
import java.util.List;

import auth.common.core.constant.UserRole;
import auth.common.core.context.RequirePrincipalRole;
import auth.common.core.context.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import stock.back.service.market.biz.AutoMarketConfigService;
import stock.back.service.market.biz.AutoMarketRegimeHistoryQueryService;
import stock.back.service.market.biz.AutoParticipantOverviewCacheService;
import stock.back.service.market.biz.AutoProfileCohortQueryService;
import stock.back.service.market.biz.AutoParticipantProfileConfigService;
import stock.back.service.market.biz.AutoParticipantV5OperationsService;
import stock.back.service.market.biz.InstitutionEmergencyStopService;
import stock.back.service.market.biz.InstitutionPortfolioCashAdjustmentService;
import stock.back.service.market.biz.InstitutionPortfolioPolicyControlService;
import stock.back.service.market.biz.InstitutionPortfolioQueryService;
import stock.back.service.market.biz.InstitutionPortfolioProvisionService;
import stock.back.service.market.biz.InstitutionPortfolioRecommendationService;
import stock.back.service.market.biz.LiquidityProviderControlService;
import stock.back.service.market.biz.LiquidityProviderCashAdjustmentService;
import stock.back.service.market.biz.LiquidityProviderMandateQueryService;
import stock.back.service.market.biz.LiquidityProviderRecommendationService;
import stock.back.service.market.biz.LiquidityProviderTransitionService;
import stock.back.service.market.biz.SystemCustodyQueryService;
import stock.back.service.market.biz.UnderwritingContractQueryService;
import stock.back.service.market.biz.UnderwritingContractProvisionService;
import stock.back.service.market.biz.UnderwritingContractRecommendationService;
import stock.back.service.market.biz.UnderwritingSupplyTransitionService;
import stock.back.service.market.vo.AutoMarketConfigResponse;
import stock.back.service.market.vo.AutoMarketConfigUpdateRequest;
import stock.back.service.market.vo.AutoMarketRegimeHistoryRangeResponse;
import stock.back.service.market.vo.AutoMarketRegimeHistoryResponse;
import stock.back.service.market.vo.AutoParticipantActivityScope;
import stock.back.service.market.vo.AutoProfileCohortResponse;
import stock.back.service.market.vo.AutoProfilePopulationContractResponse;
import stock.back.service.market.vo.AutoParticipantProfileConfigRequest;
import stock.back.service.market.vo.AutoParticipantProfileConfigResponse;
import stock.back.service.market.vo.AutoParticipantProfileOverviewResponse;
import stock.back.service.market.vo.AutoParticipantV5OperationsResponse;
import stock.back.service.market.vo.InstitutionPortfolioCashAdjustmentRequest;
import stock.back.service.market.vo.InstitutionPortfolioResponse;
import stock.back.service.market.vo.InstitutionPortfolioCreateRequest;
import stock.back.service.market.vo.InstitutionPortfolioPolicyUpdateRequest;
import stock.back.service.market.vo.InstitutionPortfolioRecommendationResponse;
import stock.back.service.market.vo.InstitutionSuspensionRequest;
import stock.back.service.market.vo.LiquidityProviderMandateResponse;
import stock.back.service.market.vo.LiquidityProviderCashAdjustmentRequest;
import stock.back.service.market.vo.LiquidityProviderPolicyUpdateRequest;
import stock.back.service.market.vo.LiquidityProviderRecommendationResponse;
import stock.back.service.market.vo.LiquidityProviderProvisionRequest;
import stock.back.service.market.vo.LiquidityProviderStatusChangeRequest;
import stock.back.service.market.vo.SystemCustodyOverviewResponse;
import stock.back.service.market.vo.UnderwritingContractResponse;
import stock.back.service.market.vo.UnderwritingContractCreateRequest;
import stock.back.service.market.vo.UnderwritingContractRecommendationResponse;
import stock.back.service.market.vo.UnderwritingSupplyActivationRequest;
import stock.back.service.market.vo.UnderwritingSupplySuspensionRequest;
import web.common.core.response.base.dto.ResponseDataDTO;

@RestController
@RequestMapping("/api/stock/v1/markets")
@RequiredArgsConstructor
@RequirePrincipalRole(anyOf = {UserRole.ADMIN})
public class AutoMarketAdminController {

    private final AutoParticipantOverviewCacheService autoParticipantOverviewCacheService;
    private final AutoParticipantProfileConfigService autoParticipantProfileConfigService;
    private final AutoProfileCohortQueryService autoProfileCohortQueryService;
    private final AutoMarketConfigService autoMarketConfigService;
    private final AutoMarketRegimeHistoryQueryService autoMarketRegimeHistoryQueryService;
    private final AutoParticipantV5OperationsService autoParticipantV5OperationsService;
    private final InstitutionPortfolioQueryService institutionPortfolioQueryService;
    private final InstitutionPortfolioProvisionService institutionPortfolioProvisionService;
    private final InstitutionPortfolioCashAdjustmentService
            institutionPortfolioCashAdjustmentService;
    private final InstitutionPortfolioPolicyControlService institutionPortfolioPolicyControlService;
    private final InstitutionPortfolioRecommendationService
            institutionPortfolioRecommendationService;
    private final InstitutionEmergencyStopService institutionEmergencyStopService;
    private final LiquidityProviderCashAdjustmentService
            liquidityProviderCashAdjustmentService;
    private final LiquidityProviderControlService liquidityProviderControlService;
    private final LiquidityProviderMandateQueryService liquidityProviderMandateQueryService;
    private final LiquidityProviderRecommendationService liquidityProviderRecommendationService;
    private final LiquidityProviderTransitionService liquidityProviderTransitionService;
    private final SystemCustodyQueryService systemCustodyQueryService;
    private final UnderwritingContractQueryService underwritingContractQueryService;
    private final UnderwritingContractProvisionService underwritingContractProvisionService;
    private final UnderwritingContractRecommendationService
            underwritingContractRecommendationService;
    private final UnderwritingSupplyTransitionService underwritingSupplyTransitionService;

    @GetMapping("/system-custody")
    public ResponseDataDTO<SystemCustodyOverviewResponse> getSystemCustodyOverview() {
        return ResponseDataDTO.of(systemCustodyQueryService.getOverview());
    }

    @GetMapping("/underwriting-contracts")
    public ResponseDataDTO<List<UnderwritingContractResponse>> getUnderwritingContracts() {
        return ResponseDataDTO.of(underwritingContractQueryService.getContracts());
    }

    @GetMapping("/underwriting-contracts/recommendations")
    public ResponseDataDTO<UnderwritingContractRecommendationResponse>
    getUnderwritingContractRecommendations() {
        return ResponseDataDTO.of(
                underwritingContractRecommendationService.getRecommendation()
        );
    }

    @PostMapping("/underwriting-contracts/{symbol}")
    public ResponseDataDTO<UnderwritingContractResponse> createUnderwritingContract(
            @PathVariable String symbol,
            @RequestBody(required = false) UnderwritingContractCreateRequest request,
            UserContext userContext
    ) {
        long contractId = underwritingContractProvisionService.createContract(
                symbol,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(
                underwritingContractQueryService.getContract(contractId)
        );
    }

    @PostMapping("/underwriting-contracts/{contractId}/supply/activate")
    public ResponseDataDTO<UnderwritingContractResponse> activateUnderwritingSupply(
            @PathVariable long contractId,
            @RequestBody(required = false) UnderwritingSupplyActivationRequest request,
            UserContext userContext
    ) {
        underwritingSupplyTransitionService.activate(
                contractId,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(underwritingContractQueryService.getContract(contractId));
    }

    @PostMapping("/underwriting-contracts/{contractId}/supply/suspend")
    public ResponseDataDTO<UnderwritingContractResponse> suspendUnderwritingSupply(
            @PathVariable long contractId,
            @RequestBody(required = false) UnderwritingSupplySuspensionRequest request,
            UserContext userContext
    ) {
        underwritingSupplyTransitionService.suspend(
                contractId,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(underwritingContractQueryService.getContract(contractId));
    }

    @GetMapping("/liquidity-mandates")
    public ResponseDataDTO<List<LiquidityProviderMandateResponse>> getLiquidityMandates() {
        return ResponseDataDTO.of(liquidityProviderMandateQueryService.getMandates());
    }

    @GetMapping("/liquidity-mandates/recommendations")
    public ResponseDataDTO<LiquidityProviderRecommendationResponse>
    getLiquidityMandateRecommendations() {
        return ResponseDataDTO.of(
                liquidityProviderRecommendationService.getRecommendation()
        );
    }

    @PostMapping("/liquidity-mandates/{symbol}")
    public ResponseDataDTO<LiquidityProviderMandateResponse> createLiquidityProviderLive(
            @PathVariable String symbol,
            @RequestBody(required = false) LiquidityProviderProvisionRequest request,
            UserContext userContext
    ) {
        liquidityProviderTransitionService.provisionLive(
                symbol,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(liquidityProviderMandateQueryService.getMandate(symbol));
    }

    @PatchMapping("/liquidity-mandates/{symbol}/policy")
    public ResponseDataDTO<LiquidityProviderMandateResponse> updateLiquidityProviderPolicy(
            @PathVariable String symbol,
            @RequestBody LiquidityProviderPolicyUpdateRequest request,
            UserContext userContext
    ) {
        liquidityProviderControlService.updatePolicy(
                symbol,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(liquidityProviderMandateQueryService.getMandate(symbol));
    }

    @PostMapping("/liquidity-mandates/{symbol}/cash-adjustments")
    public ResponseDataDTO<LiquidityProviderMandateResponse>
    adjustLiquidityProviderCash(
            @PathVariable String symbol,
            @RequestBody LiquidityProviderCashAdjustmentRequest request,
            UserContext userContext
    ) {
        liquidityProviderCashAdjustmentService.adjustCash(
                symbol,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(
                liquidityProviderMandateQueryService.getMandate(symbol)
        );
    }

    @PostMapping("/liquidity-mandates/{symbol}/suspend")
    public ResponseDataDTO<LiquidityProviderMandateResponse> suspendLiquidityProvider(
            @PathVariable String symbol,
            @RequestBody(required = false) LiquidityProviderStatusChangeRequest request,
            UserContext userContext
    ) {
        liquidityProviderControlService.suspend(
                symbol,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(liquidityProviderMandateQueryService.getMandate(symbol));
    }

    @PostMapping("/liquidity-mandates/{symbol}/resume")
    public ResponseDataDTO<LiquidityProviderMandateResponse> resumeLiquidityProvider(
            @PathVariable String symbol,
            @RequestBody(required = false) LiquidityProviderStatusChangeRequest request,
            UserContext userContext
    ) {
        liquidityProviderControlService.resume(
                symbol,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(liquidityProviderMandateQueryService.getMandate(symbol));
    }

    @GetMapping("/institution-portfolios")
    public ResponseDataDTO<List<InstitutionPortfolioResponse>> getInstitutionPortfolios() {
        return ResponseDataDTO.of(institutionPortfolioQueryService.getPortfolios());
    }

    @GetMapping("/institution-portfolios/recommendations")
    public ResponseDataDTO<InstitutionPortfolioRecommendationResponse>
    getInstitutionPortfolioRecommendations() {
        return ResponseDataDTO.of(
                institutionPortfolioRecommendationService.getRecommendation()
        );
    }

    @PostMapping("/institution-portfolios")
    public ResponseDataDTO<InstitutionPortfolioResponse> createInstitutionPortfolio(
            @RequestBody InstitutionPortfolioCreateRequest request,
            UserContext userContext
    ) {
        long portfolioId = institutionPortfolioProvisionService.createPortfolio(
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(
                institutionPortfolioQueryService.getPortfolio(portfolioId)
        );
    }

    @PatchMapping("/institution-portfolios/{portfolioId}/policy")
    public ResponseDataDTO<InstitutionPortfolioResponse> updateInstitutionPortfolioPolicy(
            @PathVariable long portfolioId,
            @RequestBody InstitutionPortfolioPolicyUpdateRequest request,
            UserContext userContext
    ) {
        institutionPortfolioPolicyControlService.schedulePolicy(
                portfolioId,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(institutionPortfolioQueryService.getPortfolio(portfolioId));
    }

    @PostMapping("/institution-portfolios/{portfolioId}/cash-adjustments")
    public ResponseDataDTO<InstitutionPortfolioResponse> adjustInstitutionPortfolioCash(
            @PathVariable long portfolioId,
            @RequestBody InstitutionPortfolioCashAdjustmentRequest request,
            UserContext userContext
    ) {
        institutionPortfolioCashAdjustmentService.adjustCash(
                portfolioId,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(institutionPortfolioQueryService.getPortfolio(portfolioId));
    }

    @PostMapping("/institution-portfolios/{portfolioId}/suspend")
    public ResponseDataDTO<List<InstitutionPortfolioResponse>> suspendInstitution(
            @PathVariable long portfolioId,
            @RequestBody(required = false) InstitutionSuspensionRequest request,
            UserContext userContext
    ) {
        institutionEmergencyStopService.suspend(
                portfolioId,
                request,
                userContext.getUserKey()
        );
        return ResponseDataDTO.of(institutionPortfolioQueryService.getPortfolios());
    }

    @GetMapping("/auto-market/profile-overviews")
    public ResponseDataDTO<List<AutoParticipantProfileOverviewResponse>> getAutoParticipantProfileOverviews(
            @RequestParam(defaultValue = "RECENT_SIMULATION_DAY") AutoParticipantActivityScope activityScope,
            @RequestParam(defaultValue = "") List<String> profileTypes
    ) {
        return ResponseDataDTO.of(autoParticipantOverviewCacheService.getAutoParticipantProfileOverviews(activityScope, profileTypes));
    }

    @GetMapping("/auto-market/profile-cohorts")
    public ResponseDataDTO<List<AutoProfileCohortResponse>> getAutoProfileCohorts() {
        return ResponseDataDTO.of(autoProfileCohortQueryService.getCohorts());
    }

    @GetMapping("/auto-market/profile-population-contract")
    public ResponseDataDTO<AutoProfilePopulationContractResponse>
    getAutoProfilePopulationContract() {
        return ResponseDataDTO.of(
                autoProfileCohortQueryService.getActivePopulationContract()
        );
    }

    @PatchMapping("/auto-market/profile-configs/{profileType}")
    public ResponseDataDTO<AutoParticipantProfileConfigResponse> updateAutoParticipantProfileConfig(
            @PathVariable String profileType,
            @RequestBody AutoParticipantProfileConfigRequest request
    ) {
        return ResponseDataDTO.of(autoParticipantProfileConfigService.updateAutoParticipantProfileConfig(profileType, request));
    }

    @GetMapping("/auto-market/v5/operations")
    public ResponseDataDTO<AutoParticipantV5OperationsResponse>
    getAutoParticipantV5Operations() {
        return ResponseDataDTO.of(autoParticipantV5OperationsService.getOperations());
    }

    @PatchMapping("/auto-market/configs/{symbol}")
    public ResponseDataDTO<AutoMarketConfigResponse> updateAutoMarketConfig(
            @PathVariable String symbol,
            @RequestBody AutoMarketConfigUpdateRequest request
    ) {
        return ResponseDataDTO.of(autoMarketConfigService.updateAutoMarketConfig(symbol, request));
    }

    @PostMapping("/auto-market/configs/{symbol}/daily-regime/regenerate")
    public ResponseDataDTO<AutoMarketConfigResponse> regenerateAutoMarketDailyRegime(@PathVariable String symbol) {
        return ResponseDataDTO.of(autoMarketConfigService.regenerateDailyRegime(symbol));
    }

    @PostMapping("/auto-market/configs/{symbol}/regime-modifier/regenerate")
    public ResponseDataDTO<AutoMarketConfigResponse> regenerateAutoMarketRegimeModifier(@PathVariable String symbol) {
        return ResponseDataDTO.of(autoMarketConfigService.regenerateRegimeModifier(symbol));
    }

    @GetMapping("/auto-market/configs/{symbol}/regime-history")
    public ResponseDataDTO<AutoMarketRegimeHistoryResponse> getAutoMarketRegimeHistory(
            @PathVariable String symbol,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate tradeDate
    ) {
        return ResponseDataDTO.of(autoMarketRegimeHistoryQueryService.getHistory(symbol, tradeDate));
    }

    @GetMapping("/auto-market/configs/{symbol}/regime-history/range")
    public ResponseDataDTO<AutoMarketRegimeHistoryRangeResponse> getAutoMarketRegimeHistoryRange(
            @PathVariable String symbol,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate
    ) {
        return ResponseDataDTO.of(autoMarketRegimeHistoryQueryService.getHistoryRange(symbol, endDate));
    }

}
