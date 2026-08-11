package stock.back.service.market.vo;

public record ScaledMarketPopulationExpansionRequest(
        int targetAutoParticipantCount,
        int targetInstitutionPortfolioCount,
        String changeReason
) {
}
