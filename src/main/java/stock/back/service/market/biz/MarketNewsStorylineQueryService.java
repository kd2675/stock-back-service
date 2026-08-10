package stock.back.service.market.biz;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import stock.back.service.market.vo.MarketNewsStorylineResponse;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class MarketNewsStorylineQueryService {

    private static final int ROW_LIMIT = 500;

    private final JdbcTemplate jdbcTemplate;

    @Transactional(readOnly = true)
    public List<MarketNewsStorylineResponse> getStates() {
        return jdbcTemplate.query(
                """
                select symbol, storyline_sequence, storyline_key, status,
                       pattern_type, direction, stage_no, revision_no,
                       initial_materiality, remaining_materiality,
                       follow_up_probability, reversal_probability,
                       started_at, planned_end_at, next_event_at, cooldown_until,
                       last_evaluated_at, generator_version, generator_seed,
                       optimistic_version, updated_at
                  from stock_market_news_storyline_state
                 order by symbol asc
                 limit ?
                """,
                (rs, rowNum) -> new MarketNewsStorylineResponse(
                        rs.getString("symbol"),
                        rs.getLong("storyline_sequence"),
                        rs.getString("storyline_key"),
                        rs.getString("status"),
                        rs.getString("pattern_type"),
                        rs.getString("direction"),
                        rs.getInt("stage_no"),
                        rs.getInt("revision_no"),
                        rs.getDouble("initial_materiality"),
                        rs.getDouble("remaining_materiality"),
                        rs.getDouble("follow_up_probability"),
                        rs.getDouble("reversal_probability"),
                        rs.getObject("started_at", LocalDateTime.class),
                        rs.getObject("planned_end_at", LocalDateTime.class),
                        rs.getObject("next_event_at", LocalDateTime.class),
                        rs.getObject("cooldown_until", LocalDateTime.class),
                        rs.getObject("last_evaluated_at", LocalDateTime.class),
                        rs.getString("generator_version"),
                        Long.toString(rs.getLong("generator_seed")),
                        rs.getLong("optimistic_version"),
                        rs.getObject("updated_at", LocalDateTime.class)
                ),
                ROW_LIMIT
        );
    }
}
