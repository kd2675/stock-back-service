package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

public record AutoProfilePopulationContractResponse(
        long contractVersion,
        long representedPopulationCount,
        int executionAccountCount,
        BigDecimal targetScaledHouseholdEquityAum,
        BigDecimal manualParticipantAumSnapshot,
        BigDecimal targetAutoParticipantAum,
        String modelContract,
        LocalDate effectiveBusinessDate,
        LocalDateTime updatedAt
) {
}
