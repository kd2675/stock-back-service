package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.AutoParticipantV4OperationsResponse;
import stock.back.service.market.vo.AutoParticipantV4NeutralCutoverRequest;
import stock.back.service.market.vo.AutoParticipantV4PolicyScheduleRequest;
import stock.back.service.market.vo.AutoParticipantV4RuntimeRequest;
import web.common.core.simulation.SimulationClockSnapshot;
import web.common.core.simulation.SimulationMarketSession;

@Service
@Slf4j
public class AutoParticipantV4OperationsService {

    private static final int ACCOUNT_STATE_LIMIT = 1_000;
    private static final PolicySnapshot NEUTRAL_POLICY = new PolicySnapshot(
            -0.35,
            1.70,
            1.15,
            2_700.0,
            180.0,
            3.0,
            0.025,
            1.0,
            0.0,
            1.0,
            0.0,
            0.0,
            0.0,
            0.0
    );

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final SimulationMarketSessionService simulationMarketSessionService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;
    private final AutoParticipantV4CalibrationService calibrationService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AutoParticipantV4OperationsService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            SimulationMarketSessionService simulationMarketSessionService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard,
            AutoParticipantV4CalibrationService calibrationService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.simulationMarketSessionService = simulationMarketSessionService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
        this.calibrationService = calibrationService;
    }

    @Transactional(readOnly = true, transactionManager = "pubJdbcTransactionManager")
    public AutoParticipantV4OperationsResponse getOperations() {
        LocalDate tradeDate = simulationClockService.currentSnapshot().simulationDate();
        List<AutoParticipantV4OperationsResponse.PolicyRevision> policies =
                jdbcClient.sql(
                                """
                                select policy_version, behavior_model_version,
                                       status, effective_trade_date,
                                       runtime_enabled, policy_json, created_by,
                                       created_at, activated_at, retired_at,
                                       runtime_change_reason, runtime_changed_by,
                                       runtime_changed_at
                                  from stock_auto_participant_policy_revision
                                 where behavior_model_version = 'V4'
                                   and status in ('ACTIVE', 'SCHEDULED')
                                 order by case status when 'ACTIVE' then 0 else 1 end,
                                          effective_trade_date,
                                          policy_version
                                """
                        )
                        .query((rs, rowNum) ->
                                new AutoParticipantV4OperationsResponse.PolicyRevision(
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
        List<AutoParticipantV4OperationsResponse.DailyAccountState> states =
                findDailyStates(tradeDate);
        AutoParticipantV4OperationsResponse.DailySummary summary = summarize(states);
        List<AutoParticipantV4OperationsResponse.PolicyRevision> activePolicies =
                policies.stream()
                        .filter(policy -> "ACTIVE".equals(policy.status()))
                        .toList();
        AutoParticipantV4OperationsResponse.CalibrationReadiness calibrationReadiness =
                activePolicies.size() == 1
                        ? calibrationService.evaluate(
                                tradeDate,
                                activePolicies.getFirst().policyVersion(),
                                activePolicies.getFirst().effectiveTradeDate(),
                                activePolicies.getFirst().runtimeEnabled()
                        )
                        : calibrationService.evaluate(
                                tradeDate,
                                null,
                                null,
                                false
                        );
        return new AutoParticipantV4OperationsResponse(
                tradeDate,
                policies,
                summary,
                states,
                calibrationReadiness.basisOrderContractViolationCount(),
                calibrationReadiness
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void updateRuntime(
            AutoParticipantV4RuntimeRequest request,
            String changedBy
    ) {
        if (request == null) {
            throw StockException.badRequest("V4 runtime update is required");
        }
        String reason = request.changeReason() == null
                ? ""
                : request.changeReason().trim();
        if (reason.isEmpty() || reason.length() > 200) {
            throw StockException.badRequest(
                    "V4 runtime change reason must contain 1 to 200 characters"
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
                   and behavior_model_version = 'V4'
                """,
                request.runtimeEnabled(),
                reason,
                actor,
                clock.simulationDateTime()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Exactly one active V4 policy is required for runtime control"
            );
        }
        log.warn(
                "Auto participant V4 runtime changed: enabled={}, changedBy={}, reason={}, simulationAt={}",
                request.runtimeEnabled(),
                actor,
                reason,
                clock.simulationDateTime()
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void schedulePolicy(
            AutoParticipantV4PolicyScheduleRequest request,
            String changedBy
    ) {
        if (request == null || request.effectiveTradeDate() == null) {
            throw StockException.badRequest(
                    "V4 policy and effective trade date are required"
            );
        }
        String reason = normalizeReason(request.changeReason());
        validatePolicy(request);
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        if (!request.effectiveTradeDate().isAfter(clock.simulationDate())) {
            throw StockException.badRequest(
                    "V4 policy must be scheduled for a future simulation trade date"
            );
        }
        List<ActivePolicyRow> activePolicies = jdbcTemplate.query(
                """
                select policy_version, policy_json,
                       effective_trade_date, runtime_enabled
                 from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'ACTIVE'
                 order by policy_version
                 for update
                """,
                (resultSet, rowNumber) -> new ActivePolicyRow(
                        resultSet.getLong("policy_version"),
                        resultSet.getString("policy_json"),
                        resultSet.getObject("effective_trade_date", LocalDate.class),
                        resultSet.getBoolean("runtime_enabled")
                )
        );
        if (activePolicies.size() > 1) {
            throw StockException.conflict(
                    "At most one active V4 policy may exist before scheduling"
            );
        }
        List<Long> scheduledPolicies = jdbcTemplate.query(
                """
                select policy_version
                 from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'SCHEDULED'
                 order by policy_version
                 for update
                """,
                (resultSet, rowNumber) -> resultSet.getLong(1)
        );
        if (!scheduledPolicies.isEmpty()) {
            throw StockException.conflict(
                    "A scheduled V4 policy already exists; retire or activate it before scheduling another"
            );
        }
        List<String> changedCalibrationFields =
                validatePolicyChanges(request, activePolicies);
        if (!activePolicies.isEmpty()) {
            requireCompletedCalibrationBasis(
                    request,
                    activePolicies.getFirst(),
                    clock.simulationDate()
            );
        }

        String policyJson = serializePolicy(
                request,
                reason,
                changedCalibrationFields
        );
        int inserted = jdbcTemplate.update(
                """
                insert into stock_auto_participant_policy_revision(
                    behavior_model_version, status, effective_trade_date, runtime_enabled,
                    policy_json, created_by, created_at,
                    activated_at, retired_at
                ) values ('V4', 'SCHEDULED', ?, true, ?, ?, ?, null, null)
                """,
                request.effectiveTradeDate(),
                policyJson,
                normalizeActor(changedBy),
                clock.simulationDateTime()
        );
        if (inserted != 1) {
            throw StockException.conflict(
                    "Scheduled V4 policy could not be created"
            );
        }
        log.info(
                "Auto participant V4 policy scheduled: effectiveTradeDate={}, changedBy={}, reason={}",
                request.effectiveTradeDate(),
                normalizeActor(changedBy),
                reason
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void scheduleNeutralCutover(
            AutoParticipantV4NeutralCutoverRequest request,
            String changedBy
    ) {
        if (request == null || request.effectiveTradeDate() == null) {
            throw StockException.badRequest(
                    "V4 neutral cutover and effective trade date are required"
            );
        }
        String reason = normalizeReason(request.changeReason());
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        if (simulationMarketSessionService.currentSession()
                != SimulationMarketSession.PRE_OPEN) {
            throw StockException.conflict(
                    "V4 neutral cutover is allowed only during PRE_OPEN"
            );
        }
        LocalDate preOpenBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "V4 neutral policy cutover"
                );
        if (!request.effectiveTradeDate().equals(clock.simulationDate())
                || !request.effectiveTradeDate().equals(preOpenBusinessDate)) {
            throw StockException.conflict(
                    "V4 neutral cutover date must equal the current prepared PRE_OPEN "
                            + "business date: simulationDate="
                            + clock.simulationDate()
                            + ", preparedDate="
                            + preOpenBusinessDate
            );
        }

        List<Long> livePolicies = jdbcTemplate.query(
                """
                select policy_version
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status in ('ACTIVE', 'SCHEDULED')
                 order by policy_version
                 for update
                """,
                (resultSet, rowNumber) -> resultSet.getLong(1)
        );
        if (!livePolicies.isEmpty()) {
            throw StockException.conflict(
                    "V4 neutral cutover requires zero ACTIVE or SCHEDULED V4 policies"
            );
        }
        Integer liveV3Count = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V3'
                   and status <> 'RETIRED'
                """,
                Integer.class
        );
        if (liveV3Count == null || liveV3Count != 0) {
            throw StockException.conflict(
                    "V4 neutral cutover requires every historical V3 policy to be RETIRED"
            );
        }
        Integer dailyStateCount = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_auto_participant_daily_behavior_state
                 where simulation_trade_date = ?
                """,
                Integer.class,
                request.effectiveTradeDate()
        );
        if (dailyStateCount == null || dailyStateCount != 0) {
            throw StockException.conflict(
                    "V4 neutral cutover cannot run after daily behavior state creation"
            );
        }
        Integer preparingFenceCount = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_market_session_fence
                 where business_date = ?
                   and session_state = 'PREPARING'
                """,
                Integer.class,
                request.effectiveTradeDate()
        );
        Integer nonPreparingFenceCount = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_market_session_fence
                 where business_date = ?
                   and session_state <> 'PREPARING'
                """,
                Integer.class,
                request.effectiveTradeDate()
        );
        if (preparingFenceCount == null
                || preparingFenceCount == 0
                || nonPreparingFenceCount == null
                || nonPreparingFenceCount != 0) {
            throw StockException.conflict(
                    "V4 neutral cutover requires only PREPARING session fences "
                            + "for the effective trade date"
            );
        }

        List<DraftPolicyRow> drafts = jdbcTemplate.query(
                """
                select policy_version, policy_json, runtime_enabled
                  from stock_auto_participant_policy_revision
                 where behavior_model_version = 'V4'
                   and status = 'DRAFT'
                 order by policy_version
                 for update
                """,
                (resultSet, rowNumber) -> new DraftPolicyRow(
                        resultSet.getLong("policy_version"),
                        resultSet.getString("policy_json"),
                        resultSet.getBoolean("runtime_enabled")
                )
        );
        if (drafts.size() != 1 || drafts.getFirst().runtimeEnabled()) {
            throw StockException.conflict(
                    "V4 neutral cutover requires exactly one disabled V4 DRAFT policy"
            );
        }
        DraftPolicyRow draft = drafts.getFirst();
        PolicySnapshot draftSnapshot = parsePolicy(
                draft.policyVersion(),
                draft.policyJson()
        );
        if (!NEUTRAL_POLICY.equalsNumerically(draftSnapshot)) {
            throw StockException.conflict(
                    "V4 neutral cutover DRAFT does not match the immutable neutral snapshot"
            );
        }

        String actor = normalizeActor(changedBy);
        String policyJson = serializeNeutralCutoverPolicy(
                draft.policyVersion(),
                draft.policyJson(),
                reason
        );
        int updated = jdbcTemplate.update(
                """
                update stock_auto_participant_policy_revision
                   set status = 'SCHEDULED',
                       effective_trade_date = ?,
                       runtime_enabled = true,
                       policy_json = ?,
                       created_by = ?,
                       created_at = ?,
                       runtime_change_reason = ?,
                       runtime_changed_by = ?,
                       runtime_changed_at = ?
                 where policy_version = ?
                   and behavior_model_version = 'V4'
                   and status = 'DRAFT'
                   and runtime_enabled = false
                """,
                request.effectiveTradeDate(),
                policyJson,
                actor,
                clock.simulationDateTime(),
                reason,
                actor,
                clock.simulationDateTime(),
                draft.policyVersion()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "V4 neutral cutover DRAFT could not be scheduled"
            );
        }
        log.warn(
                "Auto participant V4 neutral cutover scheduled: policyVersion={}, "
                        + "effectiveTradeDate={}, changedBy={}, reason={}",
                draft.policyVersion(),
                request.effectiveTradeDate(),
                actor,
                reason
        );
    }

    private List<AutoParticipantV4OperationsResponse.DailyAccountState> findDailyStates(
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
                          join stock_auto_participant_policy_revision policy
                            on policy.policy_version = state.policy_version
                           and policy.behavior_model_version = 'V4'
                          left join stock_auto_participant_order_schedule schedule
                            on schedule.account_id = state.account_id
                           and schedule.simulation_trade_date =
                               state.simulation_trade_date
                           and schedule.behavior_model_version = 'V4'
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
                        new AutoParticipantV4OperationsResponse.DailyAccountState(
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

    private AutoParticipantV4OperationsResponse.DailySummary summarize(
            List<AutoParticipantV4OperationsResponse.DailyAccountState> states
    ) {
        long offlineCount = states.stream()
                .filter(state -> "OFFLINE".equals(state.activityState()))
                .count();
        long submittedCount = states.stream()
                .mapToLong(AutoParticipantV4OperationsResponse.DailyAccountState::submittedOrderCount)
                .sum();
        BigDecimal submittedNotional = states.stream()
                .map(AutoParticipantV4OperationsResponse.DailyAccountState::submittedNotional)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long executionCount = states.stream()
                .mapToLong(AutoParticipantV4OperationsResponse.DailyAccountState::observedExecutionCount)
                .sum();
        long executionBuyQuantity = states.stream()
                .mapToLong(AutoParticipantV4OperationsResponse.DailyAccountState::observedExecutionBuyQuantity)
                .sum();
        long executionSellQuantity = states.stream()
                .mapToLong(AutoParticipantV4OperationsResponse.DailyAccountState::observedExecutionSellQuantity)
                .sum();
        BigDecimal executionNotional = states.stream()
                .map(AutoParticipantV4OperationsResponse.DailyAccountState::observedExecutionNotional)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        long cancelCount = states.stream()
                .mapToLong(AutoParticipantV4OperationsResponse.DailyAccountState::observedCancelCount)
                .sum();
        BigDecimal fatigueTotal = states.stream()
                .map(AutoParticipantV4OperationsResponse.DailyAccountState::fatigueScore)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal averageFatigue = states.isEmpty()
                ? BigDecimal.ZERO.setScale(6)
                : fatigueTotal.divide(
                        BigDecimal.valueOf(states.size()),
                        6,
                        RoundingMode.HALF_UP
                );
        return new AutoParticipantV4OperationsResponse.DailySummary(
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
                    "V4 policy change reason must contain 1 to 200 characters"
            );
        }
        return reason;
    }

    private void validatePolicy(AutoParticipantV4PolicyScheduleRequest request) {
        if (request.executionIntercept() == null
                || request.signalSensitivity() == null
                || request.fatigueSensitivity() == null
                || request.fatigueHalfLifeSeconds() == null
                || request.reentryTauSeconds() == null
                || request.ordinaryQuantityGamma() == null
                || request.rareOrderProbability() == null
                || request.attentionScale() == null
                || request.executionInterceptOffset() == null
                || request.followThroughScale() == null
                || request.ordinaryChildNotionalRate() == null
                || request.rareChildNotionalRate() == null
                || request.directionalUrgencyScale() == null
                || request.maxAttentionEventsPerSession() == null) {
            throw StockException.badRequest(
                    "All V4 probabilistic policy fields are required"
            );
        }
        requireFinite(request.executionIntercept(), "executionIntercept");
        requireFinite(request.signalSensitivity(), "signalSensitivity");
        requireFinite(request.fatigueSensitivity(), "fatigueSensitivity");
        requirePositive(request.fatigueHalfLifeSeconds(), "fatigueHalfLifeSeconds");
        requirePositive(request.reentryTauSeconds(), "reentryTauSeconds");
        requirePositive(request.ordinaryQuantityGamma(), "ordinaryQuantityGamma");
        requireRange(
                request.rareOrderProbability(),
                0.0,
                1.0,
                "rareOrderProbability"
        );
        requireRange(
                request.attentionScale(),
                0.1,
                4.0,
                "attentionScale"
        );
        requireRange(
                request.executionInterceptOffset(),
                -4.0,
                4.0,
                "executionInterceptOffset"
        );
        requireRange(
                request.followThroughScale(),
                0.1,
                3.0,
                "followThroughScale"
        );
        requireRange(
                request.ordinaryChildNotionalRate(),
                0.0,
                0.020,
                "ordinaryChildNotionalRate"
        );
        requireRange(
                request.rareChildNotionalRate(),
                0.0,
                0.050,
                "rareChildNotionalRate"
        );
        if (request.rareChildNotionalRate() > 0.0
                && request.ordinaryChildNotionalRate() == 0.0) {
            throw StockException.badRequest(
                    "ordinaryChildNotionalRate must be enabled before rareChildNotionalRate"
            );
        }
        if (request.rareChildNotionalRate() > 0.0
                && request.rareChildNotionalRate()
                < request.ordinaryChildNotionalRate()) {
            throw StockException.badRequest(
                    "rareChildNotionalRate must be at least ordinaryChildNotionalRate"
            );
        }
        requireRange(
                request.directionalUrgencyScale(),
                0.0,
                2.0,
                "directionalUrgencyScale"
        );
        if (request.maxAttentionEventsPerSession() != 0.0) {
            requireRange(
                    request.maxAttentionEventsPerSession(),
                    1.0,
                    200.0,
                    "maxAttentionEventsPerSession"
            );
        }
    }

    private List<String> validatePolicyChanges(
            AutoParticipantV4PolicyScheduleRequest request,
            List<ActivePolicyRow> activePolicies
    ) {
        PolicySnapshot requested = PolicySnapshot.from(request);
        if (activePolicies.isEmpty()) {
            if (!NEUTRAL_POLICY.equalsNumerically(requested)) {
                throw StockException.badRequest(
                        "The first scheduled V4 policy must use the neutral V4 snapshot"
                );
            }
            return List.of("INITIAL_NEUTRAL");
        }

        PolicySnapshot active = parsePolicy(activePolicies.getFirst());
        List<String> coreChanges = active.changedCoreFields(requested);
        if (!coreChanges.isEmpty()) {
            throw StockException.badRequest(
                    "V4 kernel fields are immutable during staged calibration: "
                            + String.join(", ", coreChanges)
            );
        }
        List<String> calibrationChanges =
                active.changedCalibrationFields(requested);
        if (calibrationChanges.isEmpty()) {
            throw StockException.badRequest(
                    "At least one V4 calibration field must change per policy revision"
            );
        }
        return List.copyOf(calibrationChanges);
    }

    private void requireCompletedCalibrationBasis(
            AutoParticipantV4PolicyScheduleRequest request,
            ActivePolicyRow activePolicy,
            LocalDate simulationTradeDate
    ) {
        AutoParticipantV4OperationsResponse.CalibrationReadiness readiness =
                calibrationService.evaluate(
                        simulationTradeDate,
                        activePolicy.policyVersion(),
                        activePolicy.effectiveTradeDate(),
                        activePolicy.runtimeEnabled()
                );
        if (!readiness.nextRevisionAllowed()) {
            throw StockException.conflict(
                    "V4 calibration requires one complete reconciled day for the active "
                            + "scaled-market contract and policy; blockers="
                            + readiness.blockers()
            );
        }
        if (request.basisCloseRunId() == null
                || request.basisBusinessDate() == null
                || request.basisContractVersion() == null
                || request.basisPolicyVersion() == null) {
            throw StockException.badRequest(
                    "V4 calibration basis close run, business date, contract version, "
                            + "and policy version are required"
            );
        }
        if (!request.basisCloseRunId().equals(readiness.basisCloseRunId())
                || !request.basisBusinessDate().equals(readiness.basisBusinessDate())
                || !request.basisContractVersion().equals(readiness.contractVersion())
                || !request.basisPolicyVersion().equals(readiness.activePolicyVersion())) {
            throw StockException.conflict(
                    "V4 calibration basis is stale; requested closeRun/date/contract/policy="
                            + request.basisCloseRunId()
                            + "/"
                            + request.basisBusinessDate()
                            + "/"
                            + request.basisContractVersion()
                            + "/"
                            + request.basisPolicyVersion()
                            + ", current="
                            + readiness.basisCloseRunId()
                            + "/"
                            + readiness.basisBusinessDate()
                            + "/"
                            + readiness.contractVersion()
                            + "/"
                            + readiness.activePolicyVersion()
            );
        }
    }

    private PolicySnapshot parsePolicy(ActivePolicyRow row) {
        return parsePolicy(row.policyVersion(), row.policyJson());
    }

    private PolicySnapshot parsePolicy(long policyVersion, String policyJson) {
        try {
            JsonNode root = objectMapper.readTree(policyJson);
            if (!"V4".equals(root.path("model").asText())) {
                throw StockException.conflict(
                        "V4 policy has an invalid model snapshot: version="
                                + policyVersion
                );
            }
            return new PolicySnapshot(
                    requiredPolicyDouble(root, "executionIntercept", policyVersion),
                    requiredPolicyDouble(root, "signalSensitivity", policyVersion),
                    requiredPolicyDouble(root, "fatigueSensitivity", policyVersion),
                    requiredPolicyDouble(root, "fatigueHalfLifeSeconds", policyVersion),
                    requiredPolicyDouble(root, "reentryTauSeconds", policyVersion),
                    requiredPolicyDouble(root, "ordinaryQuantityGamma", policyVersion),
                    requiredPolicyDouble(root, "rareOrderProbability", policyVersion),
                    requiredPolicyDouble(root, "attentionScale", policyVersion),
                    requiredPolicyDouble(root, "executionInterceptOffset", policyVersion),
                    requiredPolicyDouble(root, "followThroughScale", policyVersion),
                    requiredPolicyDouble(root, "ordinaryChildNotionalRate", policyVersion),
                    requiredPolicyDouble(root, "rareChildNotionalRate", policyVersion),
                    requiredPolicyDouble(root, "directionalUrgencyScale", policyVersion),
                    requiredPolicyDouble(root, "maxAttentionEventsPerSession", policyVersion)
            );
        } catch (JsonProcessingException exception) {
            throw StockException.conflict(
                    "V4 policy JSON is invalid: version=" + policyVersion
            );
        }
    }

    private double requiredPolicyDouble(
            JsonNode root,
            String field,
            long policyVersion
    ) {
        JsonNode value = root.get(field);
        if (value == null || !value.isNumber()) {
            throw StockException.conflict(
                    "Active V4 policy field is missing: version="
                            + policyVersion
                            + ", field="
                            + field
            );
        }
        return value.doubleValue();
    }

    private String serializePolicy(
            AutoParticipantV4PolicyScheduleRequest request,
            String reason,
            List<String> changedCalibrationFields
    ) {
        LinkedHashMap<String, Object> policy = new LinkedHashMap<>();
        policy.put("model", "V4");
        policy.put("executionIntercept", request.executionIntercept());
        policy.put("signalSensitivity", request.signalSensitivity());
        policy.put("fatigueSensitivity", request.fatigueSensitivity());
        policy.put("fatigueHalfLifeSeconds", request.fatigueHalfLifeSeconds());
        policy.put("reentryTauSeconds", request.reentryTauSeconds());
        policy.put("ordinaryQuantityGamma", request.ordinaryQuantityGamma());
        policy.put("rareOrderProbability", request.rareOrderProbability());
        policy.put("attentionScale", request.attentionScale());
        policy.put("executionInterceptOffset", request.executionInterceptOffset());
        policy.put("followThroughScale", request.followThroughScale());
        policy.put("ordinaryChildNotionalRate", request.ordinaryChildNotionalRate());
        policy.put("rareChildNotionalRate", request.rareChildNotionalRate());
        policy.put("directionalUrgencyScale", request.directionalUrgencyScale());
        policy.put(
                "maxAttentionEventsPerSession",
                request.maxAttentionEventsPerSession()
        );
        policy.put("changedCalibrationFields", changedCalibrationFields);
        if (changedCalibrationFields.size() == 1) {
            policy.put("changedCalibrationField", changedCalibrationFields.getFirst());
        }
        policy.put("basisCloseRunId", request.basisCloseRunId());
        policy.put(
                "basisBusinessDate",
                request.basisBusinessDate() == null
                        ? null
                        : request.basisBusinessDate().toString()
        );
        policy.put("basisContractVersion", request.basisContractVersion());
        policy.put("basisPolicyVersion", request.basisPolicyVersion());
        policy.put("changeReason", reason);
        try {
            return objectMapper.writeValueAsString(policy);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                    "V4 policy snapshot serialization failed",
                    exception
            );
        }
    }

    private String serializeNeutralCutoverPolicy(
            long policyVersion,
            String draftPolicyJson,
            String reason
    ) {
        try {
            JsonNode parsed = objectMapper.readTree(draftPolicyJson);
            if (!(parsed instanceof ObjectNode policy)) {
                throw StockException.conflict(
                        "V4 neutral cutover DRAFT must be a JSON object: version="
                                + policyVersion
                );
            }
            policy.put("changedCalibrationField", "INITIAL_NEUTRAL");
            policy.set(
                    "changedCalibrationFields",
                    objectMapper.valueToTree(List.of("INITIAL_NEUTRAL"))
            );
            policy.putNull("basisCloseRunId");
            policy.putNull("basisBusinessDate");
            policy.putNull("basisContractVersion");
            policy.putNull("basisPolicyVersion");
            policy.put("changeReason", reason);
            return objectMapper.writeValueAsString(policy);
        } catch (JsonProcessingException exception) {
            throw StockException.conflict(
                    "V4 neutral cutover DRAFT JSON is invalid: version="
                            + policyVersion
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

    private record ActivePolicyRow(
            long policyVersion,
            String policyJson,
            LocalDate effectiveTradeDate,
            boolean runtimeEnabled
    ) {
    }

    private record DraftPolicyRow(
            long policyVersion,
            String policyJson,
            boolean runtimeEnabled
    ) {
    }

    private record PolicySnapshot(
            double executionIntercept,
            double signalSensitivity,
            double fatigueSensitivity,
            double fatigueHalfLifeSeconds,
            double reentryTauSeconds,
            double ordinaryQuantityGamma,
            double rareOrderProbability,
            double attentionScale,
            double executionInterceptOffset,
            double followThroughScale,
            double ordinaryChildNotionalRate,
            double rareChildNotionalRate,
            double directionalUrgencyScale,
            double maxAttentionEventsPerSession
    ) {
        private static PolicySnapshot from(
                AutoParticipantV4PolicyScheduleRequest request
        ) {
            return new PolicySnapshot(
                    request.executionIntercept(),
                    request.signalSensitivity(),
                    request.fatigueSensitivity(),
                    request.fatigueHalfLifeSeconds(),
                    request.reentryTauSeconds(),
                    request.ordinaryQuantityGamma(),
                    request.rareOrderProbability(),
                    request.attentionScale(),
                    request.executionInterceptOffset(),
                    request.followThroughScale(),
                    request.ordinaryChildNotionalRate(),
                    request.rareChildNotionalRate(),
                    request.directionalUrgencyScale(),
                    request.maxAttentionEventsPerSession()
            );
        }

        private boolean equalsNumerically(PolicySnapshot other) {
            return changedCoreFields(other).isEmpty()
                    && changedCalibrationFields(other).isEmpty();
        }

        private List<String> changedCoreFields(PolicySnapshot other) {
            List<String> changed = new ArrayList<>();
            addIfChanged(changed, "executionIntercept",
                    executionIntercept, other.executionIntercept);
            addIfChanged(changed, "signalSensitivity",
                    signalSensitivity, other.signalSensitivity);
            addIfChanged(changed, "fatigueSensitivity",
                    fatigueSensitivity, other.fatigueSensitivity);
            addIfChanged(changed, "fatigueHalfLifeSeconds",
                    fatigueHalfLifeSeconds, other.fatigueHalfLifeSeconds);
            addIfChanged(changed, "reentryTauSeconds",
                    reentryTauSeconds, other.reentryTauSeconds);
            addIfChanged(changed, "ordinaryQuantityGamma",
                    ordinaryQuantityGamma, other.ordinaryQuantityGamma);
            return changed;
        }

        private List<String> changedCalibrationFields(PolicySnapshot other) {
            List<String> changed = new ArrayList<>();
            addIfChanged(changed, "rareOrderProbability",
                    rareOrderProbability, other.rareOrderProbability);
            addIfChanged(changed, "attentionScale",
                    attentionScale, other.attentionScale);
            addIfChanged(changed, "executionInterceptOffset",
                    executionInterceptOffset, other.executionInterceptOffset);
            addIfChanged(changed, "followThroughScale",
                    followThroughScale, other.followThroughScale);
            addIfChanged(changed, "ordinaryChildNotionalRate",
                    ordinaryChildNotionalRate, other.ordinaryChildNotionalRate);
            addIfChanged(changed, "rareChildNotionalRate",
                    rareChildNotionalRate, other.rareChildNotionalRate);
            addIfChanged(changed, "directionalUrgencyScale",
                    directionalUrgencyScale, other.directionalUrgencyScale);
            addIfChanged(changed, "maxAttentionEventsPerSession",
                    maxAttentionEventsPerSession, other.maxAttentionEventsPerSession);
            return changed;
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
