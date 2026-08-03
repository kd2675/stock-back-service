package stock.back.service.market.vo;

public record AutoParticipantV4RuntimeRequest(
        boolean runtimeEnabled,
        String changeReason
) {
}
