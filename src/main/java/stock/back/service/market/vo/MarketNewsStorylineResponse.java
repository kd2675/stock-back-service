package stock.back.service.market.vo;

import java.time.LocalDateTime;

public record MarketNewsStorylineResponse(
        String symbol,
        long storylineSequence,
        String storylineKey,
        String status,
        String patternType,
        String direction,
        int stageNo,
        int revisionNo,
        double initialMateriality,
        double remainingMateriality,
        double followUpProbability,
        double reversalProbability,
        LocalDateTime startedAt,
        LocalDateTime plannedEndAt,
        LocalDateTime nextEventAt,
        LocalDateTime cooldownUntil,
        LocalDateTime lastEvaluatedAt,
        String generatorVersion,
        String generatorSeed,
        long optimisticVersion,
        LocalDateTime updatedAt
) {
}
