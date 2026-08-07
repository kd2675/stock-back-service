package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.AutoParticipantV5OperationsResponse;
import stock.back.service.market.vo.AutoParticipantV5PolicyScheduleRequest;
import stock.back.service.market.vo.AutoParticipantV5RuntimeRequest;
import web.common.core.simulation.SimulationClockSnapshot;

@Service
@Slf4j
public class AutoParticipantV5OperationsService {

    private static final int ACCOUNT_STATE_LIMIT = 1_000;
    private static final String ALGORITHM_REVISION = "V5-FRESH-1";

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final AutoParticipantV5CalibrationService calibrationService;
    private final ObjectMapper objectMapper;

    public AutoParticipantV5OperationsService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            AutoParticipantV5CalibrationService calibrationService,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.calibrationService = calibrationService;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true, transactionManager = "pubJdbcTransactionManager")
    public AutoParticipantV5OperationsResponse getOperations() {
        LocalDate tradeDate = simulationClockService.currentSnapshot().simulationDate();
        List<AutoParticipantV5OperationsResponse.PolicyRevision> policies =
                findLivePolicies();
        List<AutoParticipantV5OperationsResponse.DailyAccountState> states =
                findDailyStates(tradeDate);
        AutoParticipantV5OperationsResponse.DailySummary summary = summarize(states);
        List<AutoParticipantV5OperationsResponse.PolicyRevision> activePolicies =
                policies.stream()
                        .filter(policy -> "ACTIVE".equals(policy.status()))
                        .toList();
        AutoParticipantV5OperationsResponse.CalibrationReadiness calibration =
                activePolicies.size() == 1
                        ? calibrationService.evaluate(
                                tradeDate,
                                activePolicies.getFirst().policyVersion(),
                                activePolicies.getFirst().effectiveTradeDate(),
                                activePolicies.getFirst().runtimeEnabled()
                        )
                        : calibrationService.evaluate(tradeDate, null, null, false);
        return new AutoParticipantV5OperationsResponse(
                tradeDate,
                policies,
                summary,
                states,
                calibration.basisOrderContractViolationCount(),
                calibration
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void updateRuntime(
            AutoParticipantV5RuntimeRequest request,
            String changedBy
    ) {
        if (request == null) {
            throw StockException.badRequest("V5 runtime update is required");
        }
        String reason = normalizeReason(request.changeReason());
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
                   and behavior_model_version = 'V5'
                """,
                request.runtimeEnabled(),
                reason,
                actor,
                clock.simulationDateTime()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Exactly one active V5 policy is required for runtime control"
            );
        }
        log.warn(
                "Auto participant V5 runtime changed: enabled={}, changedBy={}, reason={}, simulationAt={}",
                request.runtimeEnabled(),
                actor,
                reason,
                clock.simulationDateTime()
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void schedulePolicy(
            AutoParticipantV5PolicyScheduleRequest request,
            String changedBy
    ) {
        validatePolicy(request);
        String reason = normalizeReason(request.changeReason());
        lockPolicyCommissioningGate();
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        if (!request.effectiveTradeDate().isAfter(clock.simulationDate())) {
            throw StockException.badRequest(
                    "V5 policy must be scheduled for a future simulation trade date"
            );
        }

        List<ActivePolicyRow> activePolicies = lockActivePolicies();
        if (activePolicies.size() > 1) {
            throw StockException.conflict("At most one active V5 policy is allowed");
        }
        if (lockScheduledPolicyCount() != 0) {
            throw StockException.conflict(
                    "A scheduled V5 policy already exists"
            );
        }

        PolicySnapshot requested = PolicySnapshot.from(request);
        List<String> changedFields;
        boolean runtimeEnabled;
        if (activePolicies.isEmpty()) {
            requireNoCalibrationBasis(request);
            changedFields = List.of("INITIAL_V5_POLICY");
            runtimeEnabled = false;
        } else {
            ActivePolicyRow active = activePolicies.getFirst();
            requireCompletedCalibrationBasis(request, active, clock.simulationDate());
            changedFields = parsePolicy(active).changedFields(requested);
            if (changedFields.size() != 1) {
                throw StockException.badRequest(
                        "Exactly one V5 policy field must change after activation: changed="
                                + changedFields
                );
            }
            runtimeEnabled = active.runtimeEnabled();
        }

        String actor = normalizeActor(changedBy);
        String policyJson = serializePolicy(requested, request, reason, changedFields);
        int inserted = jdbcTemplate.update(
                """
                insert into stock_auto_participant_policy_revision(
                    behavior_model_version, status, effective_trade_date,
                    runtime_enabled, runtime_change_reason,
                    runtime_changed_by, runtime_changed_at,
                    policy_json, created_by, created_at,
                    activated_at, retired_at
                ) values ('V5', 'SCHEDULED', ?, ?, ?, ?, ?, ?, ?, ?, null, null)
                """,
                request.effectiveTradeDate(),
                runtimeEnabled,
                runtimeEnabled ? null : reason,
                runtimeEnabled ? null : actor,
                runtimeEnabled ? null : clock.simulationDateTime(),
                policyJson,
                actor,
                clock.simulationDateTime()
        );
        if (inserted != 1) {
            throw StockException.conflict("Scheduled V5 policy could not be created");
        }
        log.info(
                "Auto participant V5 policy scheduled: effectiveTradeDate={}, changedBy={}, changedFields={}, runtimeEnabled={}",
                request.effectiveTradeDate(),
                actor,
                changedFields,
                runtimeEnabled
        );
    }

    private List<AutoParticipantV5OperationsResponse.PolicyRevision> findLivePolicies() {
        return jdbcClient.sql(
                        """
                        select policy_version, behavior_model_version,
                               status, effective_trade_date,
                               runtime_enabled, policy_json, created_by,
                               created_at, activated_at, retired_at,
                               runtime_change_reason, runtime_changed_by,
                               runtime_changed_at
                          from stock_auto_participant_policy_revision
                         where behavior_model_version = 'V5'
                           and status in ('ACTIVE', 'SCHEDULED')
                         order by case status when 'ACTIVE' then 0 else 1 end,
                                  effective_trade_date, policy_version
                        """
                )
                .query((rs, rowNum) ->
                        new AutoParticipantV5OperationsResponse.PolicyRevision(
                                rs.getLong("policy_version"),
                                rs.getString("behavior_model_version"),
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
    }

    private List<ActivePolicyRow> lockActivePolicies() {
        return jdbcTemplate.query(
                """
                select policy_version, policy_json,
                       effective_trade_date, runtime_enabled
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V5'
                   and status = 'ACTIVE'
                 order by policy_version
                 for update
                """,
                (rs, rowNum) -> new ActivePolicyRow(
                        rs.getLong("policy_version"),
                        rs.getString("policy_json"),
                        rs.getObject("effective_trade_date", LocalDate.class),
                        rs.getBoolean("runtime_enabled")
                )
        );
    }

    private void lockPolicyCommissioningGate() {
        List<String> clockIds = jdbcTemplate.query(
                """
                select clock_id
                  from stock_simulation_clock
                 where clock_id = 'DEFAULT'
                 for update
                """,
                (rs, rowNum) -> rs.getString("clock_id")
        );
        if (clockIds.size() != 1) {
            throw StockException.conflict(
                    "V5 policy commissioning requires exactly one DEFAULT simulation clock"
            );
        }
    }

    private int lockScheduledPolicyCount() {
        return jdbcTemplate.query(
                """
                select policy_version
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V5'
                   and status = 'SCHEDULED'
                 order by policy_version
                 for update
                """,
                (rs, rowNum) -> rs.getLong(1)
        ).size();
    }

    private List<AutoParticipantV5OperationsResponse.DailyAccountState> findDailyStates(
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
                          from stock_auto_participant_v5_daily_state state
                          join stock_auto_participant_policy_revision policy
                            on policy.policy_version = state.policy_version
                           and policy.behavior_model_version = 'V5'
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

    private void validatePolicy(AutoParticipantV5PolicyScheduleRequest request) {
        if (request == null || request.effectiveTradeDate() == null) {
            throw StockException.badRequest(
                    "V5 policy and effective trade date are required"
            );
        }
        if (request.attentionRateScale() == null
                || request.decisionThresholdOffset() == null
                || request.quantityScale() == null
                || request.surpriseRateScale() == null
                || request.cancellationThresholdOffset() == null
                || request.maxOrdersPerParticipantPerDay() == null
                || request.maxOpenOrdersPerParticipant() == null
                || request.maxChildNotionalRate() == null) {
            throw StockException.badRequest("All V5 policy fields are required");
        }
        requireRange(request.attentionRateScale(), 0.25, 3.0, "attentionRateScale");
        requireRange(request.decisionThresholdOffset(), -0.25, 0.25, "decisionThresholdOffset");
        requireRange(request.quantityScale(), 0.25, 2.0, "quantityScale");
        requireRange(request.surpriseRateScale(), 0.0, 2.0, "surpriseRateScale");
        requireRange(request.cancellationThresholdOffset(), -0.25, 0.25, "cancellationThresholdOffset");
        requireRange(request.maxOrdersPerParticipantPerDay(), 1, 500, "maxOrdersPerParticipantPerDay");
        requireRange(request.maxOpenOrdersPerParticipant(), 1, 10, "maxOpenOrdersPerParticipant");
        requireRange(request.maxChildNotionalRate(), 0.001, 0.25, "maxChildNotionalRate");
    }

    private void requireNoCalibrationBasis(AutoParticipantV5PolicyScheduleRequest request) {
        if (request.basisCloseRunId() != null
                || request.basisBusinessDate() != null
                || request.basisContractVersion() != null
                || request.basisPolicyVersion() != null) {
            throw StockException.badRequest(
                    "The first V5 policy must not inherit a calibration basis"
            );
        }
    }

    private void requireCompletedCalibrationBasis(
            AutoParticipantV5PolicyScheduleRequest request,
            ActivePolicyRow activePolicy,
            LocalDate simulationTradeDate
    ) {
        AutoParticipantV5OperationsResponse.CalibrationReadiness readiness =
                calibrationService.evaluate(
                        simulationTradeDate,
                        activePolicy.policyVersion(),
                        activePolicy.effectiveTradeDate(),
                        activePolicy.runtimeEnabled()
                );
        if (!readiness.nextRevisionAllowed()) {
            throw StockException.conflict(
                    "V5 policy revision requires a complete reconciled day; blockers="
                            + readiness.blockers()
            );
        }
        if (request.basisCloseRunId() == null
                || request.basisBusinessDate() == null
                || request.basisContractVersion() == null
                || request.basisPolicyVersion() == null) {
            throw StockException.badRequest(
                    "V5 calibration basis close run, business date, contract, and policy are required"
            );
        }
        if (!request.basisCloseRunId().equals(readiness.basisCloseRunId())
                || !request.basisBusinessDate().equals(readiness.basisBusinessDate())
                || !request.basisContractVersion().equals(readiness.contractVersion())
                || !request.basisPolicyVersion().equals(readiness.activePolicyVersion())) {
            throw StockException.conflict("V5 calibration basis is stale");
        }
    }

    private PolicySnapshot parsePolicy(ActivePolicyRow row) {
        try {
            JsonNode root = objectMapper.readTree(row.policyJson());
            if (!"V5".equals(root.path("model").asText())
                    || !ALGORITHM_REVISION.equals(root.path("algorithmRevision").asText())) {
                throw StockException.conflict(
                        "Active V5 policy algorithm revision is incompatible: version="
                                + row.policyVersion()
                );
            }
            return new PolicySnapshot(
                    requiredDouble(root, "attentionRateScale", row.policyVersion()),
                    requiredDouble(root, "decisionThresholdOffset", row.policyVersion()),
                    requiredDouble(root, "quantityScale", row.policyVersion()),
                    requiredDouble(root, "surpriseRateScale", row.policyVersion()),
                    requiredDouble(root, "cancellationThresholdOffset", row.policyVersion()),
                    requiredInt(root, "maxOrdersPerParticipantPerDay", row.policyVersion()),
                    requiredInt(root, "maxOpenOrdersPerParticipant", row.policyVersion()),
                    requiredDouble(root, "maxChildNotionalRate", row.policyVersion())
            );
        } catch (JsonProcessingException exception) {
            throw StockException.conflict(
                    "V5 policy JSON is invalid: version=" + row.policyVersion()
            );
        }
    }

    private String serializePolicy(
            PolicySnapshot snapshot,
            AutoParticipantV5PolicyScheduleRequest request,
            String reason,
            List<String> changedFields
    ) {
        Map<String, Object> policy = new LinkedHashMap<>();
        policy.put("model", "V5");
        policy.put("algorithmRevision", ALGORITHM_REVISION);
        policy.put("attentionRateScale", snapshot.attentionRateScale());
        policy.put("decisionThresholdOffset", snapshot.decisionThresholdOffset());
        policy.put("quantityScale", snapshot.quantityScale());
        policy.put("surpriseRateScale", snapshot.surpriseRateScale());
        policy.put("cancellationThresholdOffset", snapshot.cancellationThresholdOffset());
        policy.put("maxOrdersPerParticipantPerDay", snapshot.maxOrdersPerParticipantPerDay());
        policy.put("maxOpenOrdersPerParticipant", snapshot.maxOpenOrdersPerParticipant());
        policy.put("maxChildNotionalRate", snapshot.maxChildNotionalRate());
        policy.put("changedCalibrationFields", changedFields);
        policy.put("basisCloseRunId", request.basisCloseRunId());
        policy.put("basisBusinessDate", request.basisBusinessDate());
        policy.put("basisContractVersion", request.basisContractVersion());
        policy.put("basisPolicyVersion", request.basisPolicyVersion());
        policy.put("changeReason", reason);
        try {
            return objectMapper.writeValueAsString(policy);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("V5 policy serialization failed", exception);
        }
    }

    private double requiredDouble(JsonNode root, String field, long policyVersion) {
        JsonNode value = root.get(field);
        if (value == null || !value.isNumber()) {
            throw StockException.conflict(
                    "Active V5 policy field is missing: version="
                            + policyVersion + ", field=" + field
            );
        }
        return value.doubleValue();
    }

    private int requiredInt(JsonNode root, String field, long policyVersion) {
        JsonNode value = root.get(field);
        if (value == null || !value.canConvertToInt()) {
            throw StockException.conflict(
                    "Active V5 policy field is missing: version="
                            + policyVersion + ", field=" + field
            );
        }
        return value.intValue();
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
                    "V5 policy change reason must contain 1 to 200 characters"
            );
        }
        return reason;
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

    private void requireRange(int value, int minimum, int maximum, String field) {
        if (value < minimum || value > maximum) {
            throw StockException.badRequest(
                    field + " must be between " + minimum + " and " + maximum
            );
        }
    }

    private record ActivePolicyRow(
            long policyVersion,
            String policyJson,
            LocalDate effectiveTradeDate,
            boolean runtimeEnabled
    ) {
    }

    private record PolicySnapshot(
            double attentionRateScale,
            double decisionThresholdOffset,
            double quantityScale,
            double surpriseRateScale,
            double cancellationThresholdOffset,
            int maxOrdersPerParticipantPerDay,
            int maxOpenOrdersPerParticipant,
            double maxChildNotionalRate
    ) {
        private static PolicySnapshot from(AutoParticipantV5PolicyScheduleRequest request) {
            return new PolicySnapshot(
                    request.attentionRateScale(),
                    request.decisionThresholdOffset(),
                    request.quantityScale(),
                    request.surpriseRateScale(),
                    request.cancellationThresholdOffset(),
                    request.maxOrdersPerParticipantPerDay(),
                    request.maxOpenOrdersPerParticipant(),
                    request.maxChildNotionalRate()
            );
        }

        private List<String> changedFields(PolicySnapshot other) {
            List<String> changed = new ArrayList<>();
            addIfChanged(changed, "attentionRateScale", attentionRateScale, other.attentionRateScale);
            addIfChanged(changed, "decisionThresholdOffset", decisionThresholdOffset, other.decisionThresholdOffset);
            addIfChanged(changed, "quantityScale", quantityScale, other.quantityScale);
            addIfChanged(changed, "surpriseRateScale", surpriseRateScale, other.surpriseRateScale);
            addIfChanged(changed, "cancellationThresholdOffset", cancellationThresholdOffset, other.cancellationThresholdOffset);
            if (maxOrdersPerParticipantPerDay != other.maxOrdersPerParticipantPerDay) {
                changed.add("maxOrdersPerParticipantPerDay");
            }
            if (maxOpenOrdersPerParticipant != other.maxOpenOrdersPerParticipant) {
                changed.add("maxOpenOrdersPerParticipant");
            }
            addIfChanged(changed, "maxChildNotionalRate", maxChildNotionalRate, other.maxChildNotionalRate);
            return List.copyOf(changed);
        }

        private static void addIfChanged(
                List<String> changed,
                String field,
                double left,
                double right
        ) {
            if (BigDecimal.valueOf(left).compareTo(BigDecimal.valueOf(right)) != 0) {
                changed.add(field);
            }
        }
    }
}
