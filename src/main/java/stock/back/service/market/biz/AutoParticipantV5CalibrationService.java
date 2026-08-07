package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import stock.back.service.market.vo.AutoParticipantV5OperationsResponse;

@Service
public class AutoParticipantV5CalibrationService {

    private static final int MAX_SYMBOL_SNAPSHOTS = 1_000;
    private static final BigDecimal ZERO = BigDecimal.ZERO;

    private final JdbcClient jdbcClient;

    public AutoParticipantV5CalibrationService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public AutoParticipantV5OperationsResponse.CalibrationReadiness evaluate(
            LocalDate tradeDate,
            Long activePolicyVersion,
            LocalDate policyEffectiveDate,
            boolean runtimeEnabled
    ) {
        ActiveContract contract = findActiveContract(tradeDate);
        List<String> blockers = new ArrayList<>();
        if (contract == null) {
            blockers.add("SCALED_MARKET_CONTRACT_INACTIVE");
            return response(null, activePolicyVersion, null, blockers, List.of());
        }
        if (activePolicyVersion == null || activePolicyVersion <= 0L) {
            blockers.add("V5_ACTIVE_POLICY_MISSING");
            return response(contract, activePolicyVersion, null, blockers, List.of());
        }
        if (!runtimeEnabled) {
            blockers.add("V5_RUNTIME_DISABLED");
        }
        LocalDate observationStart = laterOf(
                contract.effectiveBusinessDate(),
                policyEffectiveDate
        );
        Snapshot snapshot = findLatestSnapshot(
                contract.contractVersion(),
                activePolicyVersion,
                observationStart,
                tradeDate
        );
        if (snapshot == null) {
            blockers.add("V5_COMPLETED_CALIBRATION_SNAPSHOT_MISSING");
            return response(contract, activePolicyVersion, null, blockers, List.of());
        }
        blockers.addAll(parseBlockers(snapshot.blockerCodes()));
        if (snapshot.engineParticipantCount() != contract.participantCount()) {
            blockers.add("V5_PARTICIPANT_CONTRACT_MISMATCH");
        }
        if (snapshot.targetDailyVolume() != contract.targetDailyVolume()) {
            blockers.add("V5_DAILY_VOLUME_CONTRACT_MISMATCH");
        }
        if (snapshot.targetAutoSubmittedOrderCount()
                != contract.targetAutoSubmittedOrderCount()) {
            blockers.add("V5_ORDER_COUNT_CONTRACT_MISMATCH");
        }
        List<AutoParticipantV5OperationsResponse.SymbolCalibrationOutcome> symbols =
                findSymbolSnapshots(snapshot.closeRunId());
        if (symbols.size() != snapshot.observedSymbolCount()) {
            blockers.add("V5_SYMBOL_SNAPSHOT_COUNT_MISMATCH");
        }
        return response(
                contract,
                activePolicyVersion,
                snapshot,
                blockers.stream().distinct().toList(),
                symbols
        );
    }

    private ActiveContract findActiveContract(LocalDate tradeDate) {
        List<ActiveContract> contracts = jdbcClient.sql(
                        """
                        select contract.contract_version,
                               contract.effective_business_date,
                               contract.target_mature_symbol_count,
                               contract.target_daily_volume,
                               contract.target_daily_turnover_lower,
                               contract.target_daily_turnover_upper,
                               population.engine_participant_count,
                               population.target_auto_submitted_order_count,
                               coalesce(
                                   role_plan.target_institution_gross_participation_rate,
                                   0.200000
                               ) as target_institution_gross_participation_rate,
                               coalesce(
                                   role_plan.minimum_institution_buy_participation_rate,
                                   0.050000
                               ) as minimum_institution_buy_participation_rate,
                               coalesce(
                                   role_plan.minimum_institution_sell_participation_rate,
                                   0.050000
                               ) as minimum_institution_sell_participation_rate
                          from stock_scaled_market_contract contract
                          join stock_auto_participant_population_contract population
                            on population.contract_version = contract.contract_version
                          left join stock_scaled_market_role_capacity_plan role_plan
                            on role_plan.plan_id = contract.role_capacity_plan_id
                         where contract.status = 'ACTIVE'
                           and contract.effective_business_date <= :tradeDate
                         order by contract.contract_version desc
                         limit 2
                        """
                )
                .param("tradeDate", tradeDate)
                .query((rs, rowNum) -> new ActiveContract(
                        rs.getLong("contract_version"),
                        rs.getObject("effective_business_date", LocalDate.class),
                        rs.getInt("target_mature_symbol_count"),
                        rs.getInt("engine_participant_count"),
                        rs.getLong("target_daily_volume"),
                        rs.getLong("target_auto_submitted_order_count"),
                        rs.getBigDecimal("target_daily_turnover_lower"),
                        rs.getBigDecimal("target_daily_turnover_upper"),
                        rs.getBigDecimal("target_institution_gross_participation_rate"),
                        rs.getBigDecimal("minimum_institution_buy_participation_rate"),
                        rs.getBigDecimal("minimum_institution_sell_participation_rate")
                ))
                .list();
        if (contracts.size() > 1) {
            throw new IllegalStateException(
                    "Exactly one active scaled-market contract is allowed"
            );
        }
        return contracts.isEmpty() ? null : contracts.getFirst();
    }

    private Snapshot findLatestSnapshot(
            long contractVersion,
            long policyVersion,
            LocalDate observationStart,
            LocalDate throughDate
    ) {
        return jdbcClient.sql(
                        """
                        select close_run_id, simulation_trade_date,
                               contract_version, policy_version,
                               target_symbol_count, observed_symbol_count,
                               engine_participant_count,
                               observed_participant_state_count,
                               active_participant_count,
                               participant_identity_mismatch_count,
                               target_daily_volume, observed_daily_volume,
                               daily_volume_gap, volume_attainment_rate,
                               target_daily_turnover_lower,
                               target_daily_turnover_upper,
                               observed_daily_turnover, turnover_band_status,
                               market_execution_count,
                               market_submitted_order_count,
                               market_cancelled_order_count,
                               session_close_cancelled_order_count,
                               auto_submitted_order_count,
                               auto_cancelled_order_count,
                               auto_quantity_target_lower,
                               auto_quantity_target_upper,
                               auto_submitted_quantity,
                               auto_submission_band_status,
                               auto_executed_buy_quantity,
                               auto_executed_sell_quantity,
                               auto_executed_gross_quantity,
                               auto_execution_band_status,
                               target_auto_submitted_order_count,
                               auto_submitted_order_count_lower,
                               auto_submitted_order_count_upper,
                               auto_order_count_band_status,
                               auto_submitting_participant_count,
                               auto_cancelled_remaining_quantity,
                               basis_order_contract_violation_count,
                               target_institution_gross_participation_rate,
                               minimum_institution_buy_participation_rate,
                               minimum_institution_sell_participation_rate,
                               institution_buy_quantity,
                               institution_sell_quantity,
                               institution_buy_participation_rate,
                               institution_sell_participation_rate,
                               institution_gross_participation_rate,
                               institution_account_side_share_rate,
                               institution_gross_attainment_rate,
                               institution_gross_target_attained,
                               institution_buy_minimum_attained,
                               institution_sell_minimum_attained,
                               institution_participation_observed,
                               next_revision_allowed, blocker_codes
                          from stock_auto_participant_v5_calibration_snapshot
                         where contract_version = :contractVersion
                           and policy_version = :policyVersion
                           and simulation_trade_date >= :observationStart
                           and simulation_trade_date <= :throughDate
                         order by simulation_trade_date desc, close_run_id desc
                         limit 1
                        """
                )
                .param("contractVersion", contractVersion)
                .param("policyVersion", policyVersion)
                .param("observationStart", observationStart)
                .param("throughDate", throughDate)
                .query((rs, rowNum) -> new Snapshot(
                        rs.getLong("close_run_id"),
                        rs.getObject("simulation_trade_date", LocalDate.class),
                        rs.getLong("policy_version"),
                        rs.getInt("target_symbol_count"),
                        rs.getInt("observed_symbol_count"),
                        rs.getInt("engine_participant_count"),
                        rs.getInt("observed_participant_state_count"),
                        rs.getInt("active_participant_count"),
                        rs.getInt("participant_identity_mismatch_count"),
                        rs.getLong("target_daily_volume"),
                        rs.getLong("observed_daily_volume"),
                        rs.getLong("daily_volume_gap"),
                        rs.getBigDecimal("volume_attainment_rate"),
                        rs.getBigDecimal("target_daily_turnover_lower"),
                        rs.getBigDecimal("target_daily_turnover_upper"),
                        rs.getBigDecimal("observed_daily_turnover"),
                        rs.getString("turnover_band_status"),
                        rs.getLong("market_execution_count"),
                        rs.getLong("market_submitted_order_count"),
                        rs.getLong("market_cancelled_order_count"),
                        rs.getLong("session_close_cancelled_order_count"),
                        rs.getLong("auto_submitted_order_count"),
                        rs.getLong("auto_cancelled_order_count"),
                        rs.getLong("auto_quantity_target_lower"),
                        rs.getLong("auto_quantity_target_upper"),
                        rs.getLong("auto_submitted_quantity"),
                        rs.getString("auto_submission_band_status"),
                        rs.getLong("auto_executed_buy_quantity"),
                        rs.getLong("auto_executed_sell_quantity"),
                        rs.getLong("auto_executed_gross_quantity"),
                        rs.getString("auto_execution_band_status"),
                        rs.getLong("target_auto_submitted_order_count"),
                        rs.getLong("auto_submitted_order_count_lower"),
                        rs.getLong("auto_submitted_order_count_upper"),
                        rs.getString("auto_order_count_band_status"),
                        rs.getInt("auto_submitting_participant_count"),
                        rs.getLong("auto_cancelled_remaining_quantity"),
                        rs.getLong("basis_order_contract_violation_count"),
                        rs.getBigDecimal("target_institution_gross_participation_rate"),
                        rs.getBigDecimal("minimum_institution_buy_participation_rate"),
                        rs.getBigDecimal("minimum_institution_sell_participation_rate"),
                        rs.getLong("institution_buy_quantity"),
                        rs.getLong("institution_sell_quantity"),
                        rs.getBigDecimal("institution_buy_participation_rate"),
                        rs.getBigDecimal("institution_sell_participation_rate"),
                        rs.getBigDecimal("institution_gross_participation_rate"),
                        rs.getBigDecimal("institution_account_side_share_rate"),
                        rs.getBigDecimal("institution_gross_attainment_rate"),
                        rs.getBoolean("institution_gross_target_attained"),
                        rs.getBoolean("institution_buy_minimum_attained"),
                        rs.getBoolean("institution_sell_minimum_attained"),
                        rs.getBoolean("institution_participation_observed"),
                        rs.getBoolean("next_revision_allowed"),
                        rs.getString("blocker_codes")
                ))
                .optional()
                .orElse(null);
    }

    private List<AutoParticipantV5OperationsResponse.SymbolCalibrationOutcome>
    findSymbolSnapshots(long closeRunId) {
        List<AutoParticipantV5OperationsResponse.SymbolCalibrationOutcome> rows =
                jdbcClient.sql(
                                """
                                select calibration_priority, symbol,
                                       target_issued_shares,
                                       observed_issued_shares,
                                       target_tradable_shares,
                                       observed_tradable_shares,
                                       target_daily_volume,
                                       observed_daily_volume,
                                       daily_volume_gap,
                                       target_daily_volume_rate,
                                       observed_daily_volume_rate,
                                       volume_attainment_rate,
                                       target_reference_price,
                                       observed_close_price,
                                       target_daily_turnover,
                                       observed_daily_turnover,
                                       execution_count,
                                       reference_capacity_matched,
                                       share_structure_matched
                                  from stock_auto_participant_v5_calibration_symbol_snapshot
                                 where close_run_id = :closeRunId
                                 order by calibration_priority, symbol
                                 limit :limit
                                """
                        )
                        .param("closeRunId", closeRunId)
                        .param("limit", MAX_SYMBOL_SNAPSHOTS + 1)
                        .query((rs, rowNum) ->
                                new AutoParticipantV5OperationsResponse
                                        .SymbolCalibrationOutcome(
                                        rs.getInt("calibration_priority"),
                                        rs.getString("symbol"),
                                        rs.getLong("target_issued_shares"),
                                        rs.getLong("observed_issued_shares"),
                                        rs.getLong("target_tradable_shares"),
                                        rs.getLong("observed_tradable_shares"),
                                        rs.getLong("target_daily_volume"),
                                        rs.getLong("observed_daily_volume"),
                                        rs.getLong("daily_volume_gap"),
                                        rs.getBigDecimal("target_daily_volume_rate"),
                                        rs.getBigDecimal("observed_daily_volume_rate"),
                                        rs.getBigDecimal("volume_attainment_rate"),
                                        rs.getBigDecimal("target_reference_price"),
                                        rs.getBigDecimal("observed_close_price"),
                                        rs.getBigDecimal("target_daily_turnover"),
                                        rs.getBigDecimal("observed_daily_turnover"),
                                        rs.getLong("execution_count"),
                                        rs.getBoolean("reference_capacity_matched"),
                                        rs.getBoolean("share_structure_matched")
                                ))
                        .list();
        if (rows.size() > MAX_SYMBOL_SNAPSHOTS) {
            throw new IllegalStateException("V5 calibration symbol snapshot limit exceeded");
        }
        return rows;
    }

    private AutoParticipantV5OperationsResponse.CalibrationReadiness response(
            ActiveContract contract,
            Long activePolicyVersion,
            Snapshot snapshot,
            List<String> blockers,
            List<AutoParticipantV5OperationsResponse.SymbolCalibrationOutcome> symbols
    ) {
        boolean available = snapshot != null;
        List<String> distinctBlockers = blockers.stream().distinct().toList();
        return new AutoParticipantV5OperationsResponse.CalibrationReadiness(
                contract != null,
                contract == null ? null : contract.contractVersion(),
                activePolicyVersion,
                available ? snapshot.closeRunId() : null,
                available ? snapshot.businessDate() : null,
                available ? snapshot.targetSymbolCount() : contract == null ? 0 : contract.targetSymbolCount(),
                available ? snapshot.observedSymbolCount() : 0,
                available ? snapshot.engineParticipantCount() : contract == null ? 0 : contract.participantCount(),
                available ? snapshot.observedParticipantStateCount() : 0,
                available ? snapshot.activeParticipantCount() : 0,
                available ? snapshot.participantIdentityMismatchCount() : 0,
                available ? snapshot.policyVersion() : null,
                available ? snapshot.targetDailyVolume() : contract == null ? 0L : contract.targetDailyVolume(),
                available ? snapshot.observedDailyVolume() : 0L,
                available ? snapshot.dailyVolumeGap() : contract == null ? 0L : contract.targetDailyVolume(),
                available ? snapshot.volumeAttainmentRate() : ZERO,
                available ? snapshot.targetDailyTurnoverLower() : contract == null ? ZERO : contract.turnoverLower(),
                available ? snapshot.targetDailyTurnoverUpper() : contract == null ? ZERO : contract.turnoverUpper(),
                available ? snapshot.observedDailyTurnover() : ZERO,
                available ? snapshot.turnoverBandStatus() : "UNAVAILABLE",
                available ? snapshot.marketExecutionCount() : 0L,
                available ? snapshot.marketSubmittedOrderCount() : 0L,
                available ? snapshot.marketCancelledOrderCount() : 0L,
                available ? snapshot.sessionCloseCancelledOrderCount() : 0L,
                available ? snapshot.autoSubmittedOrderCount() : 0L,
                available ? snapshot.autoCancelledOrderCount() : 0L,
                available ? snapshot.autoQuantityTargetLower() : contract == null ? 0L : halfUp(contract.targetDailyVolume()),
                available ? snapshot.autoQuantityTargetUpper() : contract == null ? 0L : Math.multiplyExact(contract.targetDailyVolume(), 2L),
                available ? snapshot.autoSubmittedQuantity() : 0L,
                available ? snapshot.autoSubmissionBandStatus() : "UNAVAILABLE",
                available ? snapshot.autoExecutedBuyQuantity() : 0L,
                available ? snapshot.autoExecutedSellQuantity() : 0L,
                available ? snapshot.autoExecutedGrossQuantity() : 0L,
                available ? snapshot.autoExecutionBandStatus() : "UNAVAILABLE",
                available ? snapshot.targetAutoSubmittedOrderCount() : contract == null ? 0L : contract.targetAutoSubmittedOrderCount(),
                available ? snapshot.autoSubmittedOrderCountLower() : contract == null ? 0L : halfUp(contract.targetAutoSubmittedOrderCount()),
                available ? snapshot.autoSubmittedOrderCountUpper() : contract == null ? 0L : Math.multiplyExact(contract.targetAutoSubmittedOrderCount(), 2L),
                available ? snapshot.autoOrderCountBandStatus() : "UNAVAILABLE",
                available ? snapshot.autoSubmittingParticipantCount() : 0,
                available ? snapshot.autoCancelledRemainingQuantity() : 0L,
                available ? snapshot.basisOrderContractViolationCount() : 0L,
                available ? snapshot.targetInstitutionGrossParticipationRate() : contract == null ? ZERO : contract.targetInstitutionGrossParticipationRate(),
                available ? snapshot.minimumInstitutionBuyParticipationRate() : contract == null ? ZERO : contract.minimumInstitutionBuyParticipationRate(),
                available ? snapshot.minimumInstitutionSellParticipationRate() : contract == null ? ZERO : contract.minimumInstitutionSellParticipationRate(),
                available ? snapshot.institutionBuyQuantity() : 0L,
                available ? snapshot.institutionSellQuantity() : 0L,
                available ? snapshot.institutionBuyParticipationRate() : ZERO,
                available ? snapshot.institutionSellParticipationRate() : ZERO,
                available ? snapshot.institutionGrossParticipationRate() : ZERO,
                available ? snapshot.institutionAccountSideShareRate() : ZERO,
                available ? snapshot.institutionGrossAttainmentRate() : ZERO,
                available && snapshot.institutionGrossTargetAttained(),
                available && snapshot.institutionBuyMinimumAttained(),
                available && snapshot.institutionSellMinimumAttained(),
                available && snapshot.institutionParticipationObserved(),
                available && snapshot.nextRevisionAllowed() && distinctBlockers.isEmpty(),
                distinctBlockers,
                List.copyOf(symbols)
        );
    }

    private List<String> parseBlockers(String blockerCodes) {
        if (blockerCodes == null || blockerCodes.isBlank()) {
            return List.of();
        }
        return Arrays.stream(blockerCodes.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .distinct()
                .toList();
    }

    private LocalDate laterOf(LocalDate left, LocalDate right) {
        if (left == null) {
            return right == null ? LocalDate.of(1970, 1, 1) : right;
        }
        return right == null || left.isAfter(right) ? left : right;
    }

    private long halfUp(long value) {
        return value <= 0L ? 0L : value / 2L + value % 2L;
    }

    private record ActiveContract(
            long contractVersion,
            LocalDate effectiveBusinessDate,
            int targetSymbolCount,
            int participantCount,
            long targetDailyVolume,
            long targetAutoSubmittedOrderCount,
            BigDecimal turnoverLower,
            BigDecimal turnoverUpper,
            BigDecimal targetInstitutionGrossParticipationRate,
            BigDecimal minimumInstitutionBuyParticipationRate,
            BigDecimal minimumInstitutionSellParticipationRate
    ) {
    }

    private record Snapshot(
            long closeRunId,
            LocalDate businessDate,
            long policyVersion,
            int targetSymbolCount,
            int observedSymbolCount,
            int engineParticipantCount,
            int observedParticipantStateCount,
            int activeParticipantCount,
            int participantIdentityMismatchCount,
            long targetDailyVolume,
            long observedDailyVolume,
            long dailyVolumeGap,
            BigDecimal volumeAttainmentRate,
            BigDecimal targetDailyTurnoverLower,
            BigDecimal targetDailyTurnoverUpper,
            BigDecimal observedDailyTurnover,
            String turnoverBandStatus,
            long marketExecutionCount,
            long marketSubmittedOrderCount,
            long marketCancelledOrderCount,
            long sessionCloseCancelledOrderCount,
            long autoSubmittedOrderCount,
            long autoCancelledOrderCount,
            long autoQuantityTargetLower,
            long autoQuantityTargetUpper,
            long autoSubmittedQuantity,
            String autoSubmissionBandStatus,
            long autoExecutedBuyQuantity,
            long autoExecutedSellQuantity,
            long autoExecutedGrossQuantity,
            String autoExecutionBandStatus,
            long targetAutoSubmittedOrderCount,
            long autoSubmittedOrderCountLower,
            long autoSubmittedOrderCountUpper,
            String autoOrderCountBandStatus,
            int autoSubmittingParticipantCount,
            long autoCancelledRemainingQuantity,
            long basisOrderContractViolationCount,
            BigDecimal targetInstitutionGrossParticipationRate,
            BigDecimal minimumInstitutionBuyParticipationRate,
            BigDecimal minimumInstitutionSellParticipationRate,
            long institutionBuyQuantity,
            long institutionSellQuantity,
            BigDecimal institutionBuyParticipationRate,
            BigDecimal institutionSellParticipationRate,
            BigDecimal institutionGrossParticipationRate,
            BigDecimal institutionAccountSideShareRate,
            BigDecimal institutionGrossAttainmentRate,
            boolean institutionGrossTargetAttained,
            boolean institutionBuyMinimumAttained,
            boolean institutionSellMinimumAttained,
            boolean institutionParticipationObserved,
            boolean nextRevisionAllowed,
            String blockerCodes
    ) {
    }
}
