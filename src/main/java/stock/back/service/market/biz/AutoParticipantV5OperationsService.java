package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.market.vo.AutoParticipantV5OperationsResponse;

/** Read-only operations view for the single code-defined V5 behavior model. */
@Service
public class AutoParticipantV5OperationsService {

    private static final int ACCOUNT_STATE_LIMIT = 1_000;
    private static final long MODEL_VERSION_NUMBER = 5L;

    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final AutoParticipantV5CalibrationService calibrationService;

    public AutoParticipantV5OperationsService(
            JdbcClient jdbcClient,
            SimulationClockService simulationClockService,
            AutoParticipantV5CalibrationService calibrationService
    ) {
        this.jdbcClient = jdbcClient;
        this.simulationClockService = simulationClockService;
        this.calibrationService = calibrationService;
    }

    @Transactional(readOnly = true, transactionManager = "pubJdbcTransactionManager")
    public AutoParticipantV5OperationsResponse getOperations() {
        LocalDate tradeDate = simulationClockService.currentSnapshot().simulationDate();
        List<AutoParticipantV5OperationsResponse.DailyAccountState> states =
                findDailyStates(tradeDate);
        AutoParticipantV5OperationsResponse.DailySummary summary = summarize(states);
        AutoParticipantV5OperationsResponse.CalibrationReadiness calibration =
                calibrationService.evaluate(tradeDate, MODEL_VERSION_NUMBER);
        return new AutoParticipantV5OperationsResponse(
                tradeDate,
                new AutoParticipantV5OperationsResponse.CodeModel(
                        "V5",
                        MODEL_VERSION_NUMBER,
                        "CODE"
                ),
                summary,
                states,
                calibration.basisOrderContractViolationCount(),
                calibration
        );
    }

    private List<AutoParticipantV5OperationsResponse.DailyAccountState> findDailyStates(
            LocalDate tradeDate
    ) {
        return jdbcClient.sql(
                        """
                        select state.account_id, state.user_key, state.profile_type,
                               state.model_version, state.activity_state,
                               state.activity_session, state.event_sequence,
                               state.fatigue_score, state.submitted_order_count,
                               state.submitted_notional,
                               state.observed_execution_count,
                               coalesce(execution.buy_quantity, 0)
                                   as observed_execution_buy_quantity,
                               coalesce(execution.sell_quantity, 0)
                                   as observed_execution_sell_quantity,
                               state.observed_execution_notional,
                               state.observed_cancel_count,
                               state.last_result_reason, state.last_hold_reason,
                               schedule.next_attention_at,
                               schedule.next_profile_evaluation_at,
                               schedule.next_execution_retry_at,
                               schedule.next_run_at,
                               state.updated_at
                          from stock_auto_participant_v5_daily_state state
                          left join stock_auto_participant_v5_order_schedule schedule
                            on schedule.account_id = state.account_id
                           and schedule.simulation_trade_date = state.simulation_trade_date
                           and schedule.behavior_model_version = 'V5'
                          left join stock_execution_account_day_summary execution
                            on execution.account_id = state.account_id
                           and execution.simulation_trade_date = state.simulation_trade_date
                         where state.simulation_trade_date = :tradeDate
                         order by state.account_id
                         limit :limit
                        """
                )
                .param("tradeDate", tradeDate)
                .param("limit", ACCOUNT_STATE_LIMIT)
                .query((rs, rowNum) ->
                        new AutoParticipantV5OperationsResponse.DailyAccountState(
                                rs.getLong("account_id"),
                                rs.getString("user_key"),
                                rs.getString("profile_type"),
                                rs.getLong("model_version"),
                                rs.getString("activity_state"),
                                rs.getString("activity_session"),
                                rs.getLong("event_sequence"),
                                rs.getBigDecimal("fatigue_score"),
                                rs.getLong("submitted_order_count"),
                                rs.getBigDecimal("submitted_notional"),
                                rs.getLong("observed_execution_count"),
                                rs.getLong("observed_execution_buy_quantity"),
                                rs.getLong("observed_execution_sell_quantity"),
                                rs.getBigDecimal("observed_execution_notional"),
                                rs.getLong("observed_cancel_count"),
                                rs.getString("last_result_reason"),
                                rs.getString("last_hold_reason"),
                                rs.getObject("next_attention_at", LocalDateTime.class),
                                rs.getObject("next_profile_evaluation_at", LocalDateTime.class),
                                rs.getObject("next_execution_retry_at", LocalDateTime.class),
                                rs.getObject("next_run_at", LocalDateTime.class),
                                rs.getObject("updated_at", LocalDateTime.class)
                        ))
                .list();
    }

    private AutoParticipantV5OperationsResponse.DailySummary summarize(
            List<AutoParticipantV5OperationsResponse.DailyAccountState> states
    ) {
        long offlineCount = states.stream()
                .filter(state -> "OFFLINE".equals(state.activityState()))
                .count();
        long submittedCount = states.stream()
                .mapToLong(AutoParticipantV5OperationsResponse.DailyAccountState::submittedOrderCount)
                .sum();
        BigDecimal submittedNotional = states.stream()
                .map(AutoParticipantV5OperationsResponse.DailyAccountState::submittedNotional)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long executionCount = states.stream()
                .mapToLong(AutoParticipantV5OperationsResponse.DailyAccountState::observedExecutionCount)
                .sum();
        long executionBuyQuantity = states.stream()
                .mapToLong(AutoParticipantV5OperationsResponse.DailyAccountState::observedExecutionBuyQuantity)
                .sum();
        long executionSellQuantity = states.stream()
                .mapToLong(AutoParticipantV5OperationsResponse.DailyAccountState::observedExecutionSellQuantity)
                .sum();
        BigDecimal executionNotional = states.stream()
                .map(AutoParticipantV5OperationsResponse.DailyAccountState::observedExecutionNotional)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long cancelCount = states.stream()
                .mapToLong(AutoParticipantV5OperationsResponse.DailyAccountState::observedCancelCount)
                .sum();
        BigDecimal fatigueTotal = states.stream()
                .map(AutoParticipantV5OperationsResponse.DailyAccountState::fatigueScore)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal averageFatigue = states.isEmpty()
                ? BigDecimal.ZERO.setScale(6)
                : fatigueTotal.divide(
                        BigDecimal.valueOf(states.size()),
                        6,
                        RoundingMode.HALF_UP
                );
        return new AutoParticipantV5OperationsResponse.DailySummary(
                states.size(),
                offlineCount,
                submittedCount,
                submittedNotional,
                executionCount,
                executionBuyQuantity,
                executionSellQuantity,
                executionNotional,
                cancelCount,
                averageFatigue
        );
    }
}
