package stock.back.service.market.biz;

import java.time.LocalDate;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.market.vo.AutoParticipantV5OperationsResponse;

/** Read-only operations view for the single code-defined V5 behavior model. */
@Service
public class AutoParticipantV5OperationsService {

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
        AutoParticipantV5OperationsResponse.DailySummary summary = summarize(tradeDate);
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
                List.of(),
                calibration.basisOrderContractViolationCount(),
                calibration
        );
    }

    private AutoParticipantV5OperationsResponse.DailySummary summarize(
            LocalDate tradeDate
    ) {
        return jdbcClient.sql(
                        """
                        select count(*) as account_count,
                               coalesce(sum(case when state.activity_state = 'OFFLINE' then 1 else 0 end), 0)
                                   as offline_account_count,
                               coalesce(sum(state.submitted_order_count), 0) as submitted_order_count,
                               coalesce(sum(state.submitted_notional), 0) as submitted_notional,
                               coalesce(sum(state.observed_execution_count), 0) as observed_execution_count,
                               coalesce(sum(execution.buy_quantity), 0) as observed_execution_buy_quantity,
                               coalesce(sum(execution.sell_quantity), 0) as observed_execution_sell_quantity,
                               coalesce(sum(state.observed_execution_notional), 0) as observed_execution_notional,
                               coalesce(sum(state.observed_cancel_count), 0) as observed_cancel_count,
                               coalesce(avg(state.fatigue_score), 0) as average_fatigue_score
                          from stock_auto_participant_v5_daily_state state
                          left join stock_execution_account_day_summary execution
                            on execution.account_id = state.account_id
                           and execution.simulation_trade_date = state.simulation_trade_date
                         where state.simulation_trade_date = :tradeDate
                        """
                )
                .param("tradeDate", tradeDate)
                .query((rs, rowNum) -> new AutoParticipantV5OperationsResponse.DailySummary(
                        rs.getLong("account_count"),
                        rs.getLong("offline_account_count"),
                        rs.getLong("submitted_order_count"),
                        rs.getBigDecimal("submitted_notional"),
                        rs.getLong("observed_execution_count"),
                        rs.getLong("observed_execution_buy_quantity"),
                        rs.getLong("observed_execution_sell_quantity"),
                        rs.getBigDecimal("observed_execution_notional"),
                        rs.getLong("observed_cancel_count"),
                        rs.getBigDecimal("average_fatigue_score")
                        ))
                .single();
    }
}
