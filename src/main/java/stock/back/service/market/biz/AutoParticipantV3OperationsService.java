package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.AutoParticipantV3OperationsResponse;
import stock.back.service.market.vo.AutoParticipantV3PolicyScheduleRequest;
import stock.back.service.market.vo.AutoParticipantV3RuntimeRequest;
import web.common.core.simulation.SimulationClockSnapshot;

@Service
@Slf4j
public class AutoParticipantV3OperationsService {

    private static final int ACCOUNT_STATE_LIMIT = 1_000;

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AutoParticipantV3OperationsService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.simulationClockService = simulationClockService;
    }

    @Transactional(readOnly = true, transactionManager = "pubJdbcTransactionManager")
    public AutoParticipantV3OperationsResponse getOperations() {
        LocalDate tradeDate = simulationClockService.currentSnapshot().simulationDate();
        List<AutoParticipantV3OperationsResponse.PolicyRevision> policies =
                jdbcClient.sql(
                                """
                                select policy_version, status, effective_trade_date,
                                       runtime_enabled, policy_json, created_by,
                                       created_at, activated_at, retired_at,
                                       runtime_change_reason, runtime_changed_by,
                                       runtime_changed_at
                                  from stock_auto_participant_policy_revision
                                 where status in ('ACTIVE', 'SCHEDULED')
                                 order by case status when 'ACTIVE' then 0 else 1 end,
                                          effective_trade_date,
                                          policy_version
                                """
                        )
                        .query((rs, rowNum) ->
                                new AutoParticipantV3OperationsResponse.PolicyRevision(
                                        rs.getLong("policy_version"),
                                        rs.getString("status"),
                                        rs.getObject("effective_trade_date", LocalDate.class),
                                        rs.getBoolean("runtime_enabled"),
                                        rs.getString("policy_json"),
                                        rs.getString("created_by"),
                                        rs.getObject("created_at", LocalDateTime.class),
                                        rs.getObject("activated_at", LocalDateTime.class),
                                        rs.getObject("retired_at", LocalDateTime.class),
                                        rs.getString("runtime_change_reason"),
                                        rs.getString("runtime_changed_by"),
                                        rs.getObject("runtime_changed_at", LocalDateTime.class)
                                ))
                        .list();
        List<AutoParticipantV3OperationsResponse.DailyAccountState> states =
                findDailyStates(tradeDate);
        AutoParticipantV3OperationsResponse.DailySummary summary = summarize(states);
        long profileOrderContractViolationCount = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_order stock_order
                          join stock_account account
                            on account.id = stock_order.account_id
                          join stock_auto_participant participant
                            on participant.user_key = account.user_key
                         where stock_order.market_type = 'ORDER_BOOK'
                           and stock_order.created_at >= :fromDateTime
                           and stock_order.created_at < :toDateTime
                           and (
                               stock_order.origin_type is null
                               or stock_order.origin_type <> 'AUTO_PARTICIPANT'
                               or stock_order.auto_profile_type is null
                               or stock_order.auto_profile_type <> participant.profile_type
                               or stock_order.auto_behavior_model_version is null
                               or stock_order.auto_behavior_model_version <> 'V3'
                               or stock_order.auto_policy_version is null
                               or stock_order.auto_behavior_event_sequence is null
                               or stock_order.decision_urgency is null
                           )
                        """
                )
                .param("fromDateTime", tradeDate.atStartOfDay())
                .param("toDateTime", tradeDate.plusDays(1).atStartOfDay())
                .query(Long.class)
                .single();
        return new AutoParticipantV3OperationsResponse(
                tradeDate,
                policies,
                summary,
                states,
                profileOrderContractViolationCount
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void updateRuntime(
            AutoParticipantV3RuntimeRequest request,
            String changedBy
    ) {
        if (request == null) {
            throw StockException.badRequest("V3 runtime update is required");
        }
        String reason = request.changeReason() == null
                ? ""
                : request.changeReason().trim();
        if (reason.isEmpty() || reason.length() > 200) {
            throw StockException.badRequest(
                    "V3 runtime change reason must contain 1 to 200 characters"
            );
        }
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        String actor = normalizeActor(changedBy);
        int updated = jdbcTemplate.update(
                """
                update stock_auto_participant_policy_revision
                   set runtime_enabled = ?,
                       runtime_change_reason = ?,
                       runtime_changed_by = ?,
                       runtime_changed_at = ?
                 where status = 'ACTIVE'
                """,
                request.runtimeEnabled(),
                reason,
                actor,
                clock.simulationDateTime()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Exactly one active V3 policy is required for runtime control"
            );
        }
        log.warn(
                "Auto participant V3 runtime changed: enabled={}, changedBy={}, reason={}, simulationAt={}",
                request.runtimeEnabled(),
                actor,
                reason,
                clock.simulationDateTime()
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void schedulePolicy(
            AutoParticipantV3PolicyScheduleRequest request,
            String changedBy
    ) {
        if (request == null || request.effectiveTradeDate() == null) {
            throw StockException.badRequest(
                    "V3 policy and effective trade date are required"
            );
        }
        String reason = normalizeReason(request.changeReason());
        validatePolicy(request);
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        if (!request.effectiveTradeDate().isAfter(clock.simulationDate())) {
            throw StockException.badRequest(
                    "V3 policy must be scheduled for a future simulation trade date"
            );
        }
        List<Long> activePolicies = jdbcTemplate.query(
                """
                select policy_version
                  from stock_auto_participant_policy_revision
                 where status = 'ACTIVE'
                 order by policy_version
                 for update
                """,
                (resultSet, rowNumber) -> resultSet.getLong(1)
        );
        if (activePolicies.size() != 1) {
            throw StockException.conflict(
                    "Exactly one active V3 policy is required before scheduling"
            );
        }
        List<Long> scheduledPolicies = jdbcTemplate.query(
                """
                select policy_version
                  from stock_auto_participant_policy_revision
                 where status = 'SCHEDULED'
                 order by policy_version
                 for update
                """,
                (resultSet, rowNumber) -> resultSet.getLong(1)
        );
        if (!scheduledPolicies.isEmpty()) {
            throw StockException.conflict(
                    "A scheduled V3 policy already exists; retire or activate it before scheduling another"
            );
        }

        String policyJson = serializePolicy(request, reason);
        int inserted = jdbcTemplate.update(
                """
                insert into stock_auto_participant_policy_revision(
                    status, effective_trade_date, runtime_enabled,
                    policy_json, created_by, created_at,
                    activated_at, retired_at
                ) values ('SCHEDULED', ?, true, ?, ?, ?, null, null)
                """,
                request.effectiveTradeDate(),
                policyJson,
                normalizeActor(changedBy),
                clock.simulationDateTime()
        );
        if (inserted != 1) {
            throw StockException.conflict(
                    "Scheduled V3 policy could not be created"
            );
        }
        log.info(
                "Auto participant V3 policy scheduled: effectiveTradeDate={}, stage={}, changedBy={}, reason={}",
                request.effectiveTradeDate(),
                request.flowCalibrationStage(),
                normalizeActor(changedBy),
                reason
        );
    }

    private List<AutoParticipantV3OperationsResponse.DailyAccountState> findDailyStates(
            LocalDate tradeDate
    ) {
        return jdbcClient.sql(
                        """
                        select state.account_id, state.user_key, state.profile_type,
                               state.policy_version, state.activity_state,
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
                          from stock_auto_participant_daily_behavior_state state
                          left join stock_auto_participant_order_schedule schedule
                            on schedule.account_id = state.account_id
                           and schedule.simulation_trade_date =
                               state.simulation_trade_date
                          left join stock_execution_account_day_summary execution
                            on execution.account_id = state.account_id
                           and execution.simulation_trade_date =
                               state.simulation_trade_date
                         where state.simulation_trade_date = :tradeDate
                         order by state.account_id
                         limit :limit
                        """
                )
                .param("tradeDate", tradeDate)
                .param("limit", ACCOUNT_STATE_LIMIT)
                .query((rs, rowNum) ->
                        new AutoParticipantV3OperationsResponse.DailyAccountState(
                                rs.getLong("account_id"),
                                rs.getString("user_key"),
                                rs.getString("profile_type"),
                                rs.getLong("policy_version"),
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

    private AutoParticipantV3OperationsResponse.DailySummary summarize(
            List<AutoParticipantV3OperationsResponse.DailyAccountState> states
    ) {
        long offlineCount = states.stream()
                .filter(state -> "OFFLINE".equals(state.activityState()))
                .count();
        long submittedCount = states.stream()
                .mapToLong(AutoParticipantV3OperationsResponse.DailyAccountState::submittedOrderCount)
                .sum();
        BigDecimal submittedNotional = states.stream()
                .map(AutoParticipantV3OperationsResponse.DailyAccountState::submittedNotional)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long executionCount = states.stream()
                .mapToLong(AutoParticipantV3OperationsResponse.DailyAccountState::observedExecutionCount)
                .sum();
        long executionBuyQuantity = states.stream()
                .mapToLong(AutoParticipantV3OperationsResponse.DailyAccountState::observedExecutionBuyQuantity)
                .sum();
        long executionSellQuantity = states.stream()
                .mapToLong(AutoParticipantV3OperationsResponse.DailyAccountState::observedExecutionSellQuantity)
                .sum();
        BigDecimal executionNotional = states.stream()
                .map(AutoParticipantV3OperationsResponse.DailyAccountState::observedExecutionNotional)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long cancelCount = states.stream()
                .mapToLong(AutoParticipantV3OperationsResponse.DailyAccountState::observedCancelCount)
                .sum();
        BigDecimal fatigueTotal = states.stream()
                .map(AutoParticipantV3OperationsResponse.DailyAccountState::fatigueScore)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal averageFatigue = states.isEmpty()
                ? BigDecimal.ZERO.setScale(6)
                : fatigueTotal.divide(
                        BigDecimal.valueOf(states.size()),
                        6,
                        RoundingMode.HALF_UP
                );
        return new AutoParticipantV3OperationsResponse.DailySummary(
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

    private String normalizeActor(String changedBy) {
        return changedBy == null || changedBy.isBlank()
                ? "UNKNOWN_ADMIN"
                : changedBy.trim();
    }

    private String normalizeReason(String changeReason) {
        String reason = changeReason == null ? "" : changeReason.trim();
        if (reason.isEmpty() || reason.length() > 200) {
            throw StockException.badRequest(
                    "V3 policy change reason must contain 1 to 200 characters"
            );
        }
        return reason;
    }

    private void validatePolicy(AutoParticipantV3PolicyScheduleRequest request) {
        if (request.executionIntercept() == null
                || request.signalSensitivity() == null
                || request.fatigueSensitivity() == null
                || request.fatigueHalfLifeSeconds() == null
                || request.reentryTauSeconds() == null
                || request.ordinaryQuantityGamma() == null
                || request.rareLargeOrderProbability() == null
                || request.flowCalibrationStage() == null
                || request.voluntaryAttentionScale() == null
                || request.executionInterceptOffset() == null
                || request.profileFollowThroughScale() == null
                || request.ordinaryChildNotionalRate() == null
                || request.rareChildNotionalRate() == null
                || request.maxAttentionEventsPerSession() == null) {
            throw StockException.badRequest(
                    "All V3 probabilistic policy fields are required"
            );
        }
        requireFinite(request.executionIntercept(), "executionIntercept");
        requireFinite(request.signalSensitivity(), "signalSensitivity");
        requireFinite(request.fatigueSensitivity(), "fatigueSensitivity");
        requirePositive(request.fatigueHalfLifeSeconds(), "fatigueHalfLifeSeconds");
        requirePositive(request.reentryTauSeconds(), "reentryTauSeconds");
        requirePositive(request.ordinaryQuantityGamma(), "ordinaryQuantityGamma");
        requireRange(
                request.rareLargeOrderProbability(),
                0.0,
                1.0,
                "rareLargeOrderProbability"
        );
        if (request.flowCalibrationStage() < 1
                || request.flowCalibrationStage() > 4) {
            throw StockException.badRequest(
                    "flowCalibrationStage must be between 1 and 4"
            );
        }
        requireRange(
                request.voluntaryAttentionScale(),
                0.1,
                4.0,
                "voluntaryAttentionScale"
        );
        requireRange(
                request.executionInterceptOffset(),
                -4.0,
                4.0,
                "executionInterceptOffset"
        );
        requireRange(
                request.profileFollowThroughScale(),
                0.1,
                3.0,
                "profileFollowThroughScale"
        );
        requireRange(
                request.ordinaryChildNotionalRate(),
                0.001,
                0.020,
                "ordinaryChildNotionalRate"
        );
        requireRange(
                request.rareChildNotionalRate(),
                request.ordinaryChildNotionalRate(),
                0.050,
                "rareChildNotionalRate"
        );
        requireRange(
                request.maxAttentionEventsPerSession(),
                1.0,
                200.0,
                "maxAttentionEventsPerSession"
        );
    }

    private String serializePolicy(
            AutoParticipantV3PolicyScheduleRequest request,
            String reason
    ) {
        LinkedHashMap<String, Object> policy = new LinkedHashMap<>();
        policy.put("model", "V3");
        policy.put("executionIntercept", request.executionIntercept());
        policy.put("signalSensitivity", request.signalSensitivity());
        policy.put("fatigueSensitivity", request.fatigueSensitivity());
        policy.put("fatigueHalfLifeSeconds", request.fatigueHalfLifeSeconds());
        policy.put("reentryTauSeconds", request.reentryTauSeconds());
        policy.put("ordinaryQuantityGamma", request.ordinaryQuantityGamma());
        policy.put("rareLargeOrderProbability", request.rareLargeOrderProbability());
        policy.put("flowCalibrationStage", request.flowCalibrationStage());
        policy.put("voluntaryAttentionScale", request.voluntaryAttentionScale());
        policy.put("executionInterceptOffset", request.executionInterceptOffset());
        policy.put("profileFollowThroughScale", request.profileFollowThroughScale());
        policy.put("ordinaryChildNotionalRate", request.ordinaryChildNotionalRate());
        policy.put("rareChildNotionalRate", request.rareChildNotionalRate());
        policy.put(
                "maxAttentionEventsPerSession",
                request.maxAttentionEventsPerSession()
        );
        policy.put("changeReason", reason);
        try {
            return objectMapper.writeValueAsString(policy);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                    "V3 policy snapshot serialization failed",
                    exception
            );
        }
    }

    private void requireFinite(double value, String field) {
        if (!Double.isFinite(value)) {
            throw StockException.badRequest(field + " must be finite");
        }
    }

    private void requirePositive(double value, String field) {
        if (!Double.isFinite(value) || value <= 0.0) {
            throw StockException.badRequest(field + " must be positive");
        }
    }

    private void requireRange(
            double value,
            double minimum,
            double maximum,
            String field
    ) {
        if (!Double.isFinite(value) || value < minimum || value > maximum) {
            throw StockException.badRequest(
                    field + " must be between " + minimum + " and " + maximum
            );
        }
    }
}
