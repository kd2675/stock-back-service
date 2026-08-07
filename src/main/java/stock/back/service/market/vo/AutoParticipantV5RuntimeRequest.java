package stock.back.service.market.vo;

public record AutoParticipantV5RuntimeRequest(
        boolean runtimeEnabled,
        String changeReason
) {
}
