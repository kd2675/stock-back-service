package stock.back.service.market.vo;

import java.util.List;

public enum AdminParticipantScope {
    ALL(List.of(AdminParticipantCategory.values())),
    MANUAL_PARTICIPANT(List.of(AdminParticipantCategory.MANUAL_PARTICIPANT)),
    AUTO_PARTICIPANT(List.of(AdminParticipantCategory.AUTO_PARTICIPANT)),
    INSTITUTIONAL(List.of(
            AdminParticipantCategory.INSTITUTIONAL_INVESTOR,
            AdminParticipantCategory.LIQUIDITY_PROVIDER,
            AdminParticipantCategory.ISSUE_UNDERWRITER
    )),
    INSTITUTIONAL_INVESTOR(List.of(AdminParticipantCategory.INSTITUTIONAL_INVESTOR)),
    LIQUIDITY_PROVIDER(List.of(AdminParticipantCategory.LIQUIDITY_PROVIDER)),
    ISSUE_UNDERWRITER(List.of(AdminParticipantCategory.ISSUE_UNDERWRITER)),
    OTHER(List.of(AdminParticipantCategory.SYSTEM_CUSTODY)),
    SYSTEM_CUSTODY(List.of(AdminParticipantCategory.SYSTEM_CUSTODY));

    private final List<AdminParticipantCategory> participantCategories;

    AdminParticipantScope(List<AdminParticipantCategory> participantCategories) {
        this.participantCategories = participantCategories;
    }

    public List<AdminParticipantCategory> participantCategories() {
        return participantCategories;
    }
}
