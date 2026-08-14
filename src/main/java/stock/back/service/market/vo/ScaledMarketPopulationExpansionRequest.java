package stock.back.service.market.vo;

import java.math.BigDecimal;

public record ScaledMarketPopulationExpansionRequest(
        int targetAutoParticipantCount,
        int targetInstitutionPortfolioCount,
        BigDecimal targetAutoParticipantAum,
        String changeReason
) {

    public ScaledMarketPopulationExpansionRequest(
            int targetAutoParticipantCount,
            int targetInstitutionPortfolioCount,
            String changeReason
    ) {
        this(
                targetAutoParticipantCount,
                targetInstitutionPortfolioCount,
                null,
                changeReason
        );
    }
}
