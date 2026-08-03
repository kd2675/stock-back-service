package stock.back.service.market.biz;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;

import stock.back.service.common.exception.StockException;

final class MarketRoleParticipantResolver {

    private final JdbcClient jdbcClient;

    MarketRoleParticipantResolver(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    ResolvedParticipant requireUniqueActiveRole(
            String canonicalParticipantCode,
            String participantType,
            String canonicalSelfTradeGroupId
    ) {
        ResolvedParticipant canonical = jdbcClient.sql(
                        """
                        select id, participant_code, participant_type,
                               status, self_trade_group_id
                          from stock_market_participant
                         where participant_code = ?
                         for update
                        """
                )
                .param(canonicalParticipantCode)
                .query(MarketRoleParticipantResolver::mapParticipant)
                .optional()
                .orElse(null);
        if (canonical != null) {
            if (participantType.equals(canonical.participantType())
                    && "ACTIVE".equals(canonical.status())
                    && canonicalSelfTradeGroupId.equals(
                            canonical.selfTradeGroupId()
                    )) {
                return canonical;
            }
            throw StockException.conflict(
                    "Canonical market-role participant is inconsistent: "
                            + canonicalParticipantCode
            );
        }

        List<ResolvedParticipant> activeRoleParticipants = jdbcClient.sql(
                        """
                        select id, participant_code, participant_type,
                               status, self_trade_group_id
                          from stock_market_participant
                         where participant_type = ?
                           and status = 'ACTIVE'
                           and self_trade_group_id is not null
                           and self_trade_group_id <> ''
                         order by id
                         for update
                        """
                )
                .param(participantType)
                .query(MarketRoleParticipantResolver::mapParticipant)
                .list();
        if (activeRoleParticipants.size() == 1) {
            return activeRoleParticipants.getFirst();
        }
        throw StockException.conflict(
                "Exactly one active market-role participant is required when "
                        + canonicalParticipantCode + " is unavailable: type="
                        + participantType + ", count="
                        + activeRoleParticipants.size()
        );
    }

    private static ResolvedParticipant mapParticipant(
            java.sql.ResultSet rs,
            int rowNum
    ) throws java.sql.SQLException {
        return new ResolvedParticipant(
                rs.getLong("id"),
                rs.getString("participant_code"),
                rs.getString("participant_type"),
                rs.getString("status"),
                rs.getString("self_trade_group_id")
        );
    }

    record ResolvedParticipant(
            long id,
            String participantCode,
            String participantType,
            String status,
            String selfTradeGroupId
    ) {
    }
}
