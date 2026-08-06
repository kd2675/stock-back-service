package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import stock.back.service.market.vo.AutoParticipantV4OperationsResponse;

/**
 * Reads the immutable completed-day V4 calibration basis.
 *
 * <p>The post-close batch owns all heavy aggregation. This service is used by
 * the frequently polled admin endpoint and policy scheduling, so it reads only
 * the bounded header and per-symbol snapshots. Population weight remains an
 * audit/display contract and never multiplies an order quantity.</p>
 */
@Service
public class AutoParticipantV4CalibrationService {

    private static final int MAX_ACTIVE_CONTRACTS = 2;
    private static final int MAX_SYMBOL_SNAPSHOTS = 1_000;
    private static final BigDecimal ZERO_AMOUNT = BigDecimal.ZERO.setScale(2);

    private final JdbcClient jdbcClient;

    public AutoParticipantV4CalibrationService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public AutoParticipantV4OperationsResponse.CalibrationReadiness evaluate(
            LocalDate simulationTradeDate,
            Long activePolicyVersion,
            LocalDate activePolicyEffectiveTradeDate,
            boolean activePolicyRuntimeEnabled
    ) {
        if (simulationTradeDate == null) {
            throw new IllegalArgumentException(
                    "V4 calibration simulation trade date is required"
            );
        }

        List<String> blockers = new ArrayList<>();
        List<ActiveContract> contracts = findActiveContracts(
                simulationTradeDate
        );
        if (contracts.size() > 1) {
            blockers.add("MULTIPLE_ACTIVE_SCALED_MARKET_CONTRACTS");
            return emptyReadiness(
                    activePolicyVersion,
                    false,
                    null,
                    blockers
            );
        }
        if (contracts.isEmpty()) {
            blockers.add("SCALED_MARKET_CONTRACT_NOT_ACTIVE");
            return emptyReadiness(
                    activePolicyVersion,
                    false,
                    null,
                    blockers
            );
        }

        ActiveContract contract = contracts.getFirst();
        if (activePolicyVersion == null || activePolicyVersion <= 0L) {
            blockers.add("ACTIVE_V4_POLICY_NOT_FOUND");
        }
        if (activePolicyEffectiveTradeDate == null) {
            blockers.add("ACTIVE_V4_POLICY_EFFECTIVE_DATE_MISSING");
        }
        if (!activePolicyRuntimeEnabled) {
            blockers.add("ACTIVE_V4_RUNTIME_DISABLED");
        }
        if (activePolicyEffectiveTradeDate != null
                && activePolicyEffectiveTradeDate.isAfter(simulationTradeDate)) {
            blockers.add("ACTIVE_V4_POLICY_NOT_EFFECTIVE");
        }

        if (activePolicyVersion == null
                || activePolicyVersion <= 0L
                || activePolicyEffectiveTradeDate == null
                || activePolicyEffectiveTradeDate.isAfter(simulationTradeDate)) {
            return readinessWithoutSnapshot(
                    contract,
                    activePolicyVersion,
                    blockers
            );
        }

        LocalDate observationStart = contract.effectiveBusinessDate();
        if (activePolicyEffectiveTradeDate.isAfter(observationStart)) {
            observationStart = activePolicyEffectiveTradeDate;
        }
        CalibrationSnapshot snapshot = findLatestSnapshot(
                contract.contractVersion(),
                activePolicyVersion,
                observationStart,
                simulationTradeDate
        );
        if (snapshot == null) {
            blockers.add("COMPLETED_CALIBRATION_SNAPSHOT_NOT_FOUND");
            return readinessWithoutSnapshot(
                    contract,
                    activePolicyVersion,
                    blockers
            );
        }

        blockers.addAll(parseBlockers(snapshot.blockerCodes()));
        List<AutoParticipantV4OperationsResponse.SymbolCalibrationOutcome>
                symbols = findSymbolSnapshots(snapshot.closeRunId());
        if (symbols.size() != snapshot.targetSymbolCount()) {
            blockers.add("CALIBRATION_SYMBOL_SNAPSHOT_INCOMPLETE");
        }
        if (!snapshot.nextRevisionAllowed()
                && parseBlockers(snapshot.blockerCodes()).isEmpty()) {
            blockers.add("CALIBRATION_SNAPSHOT_NOT_REVISION_READY");
        }
        List<String> distinctBlockers = blockers.stream().distinct().toList();
        boolean nextRevisionAllowed = snapshot.nextRevisionAllowed()
                && activePolicyRuntimeEnabled
                && distinctBlockers.isEmpty();

        return new AutoParticipantV4OperationsResponse.CalibrationReadiness(
                true,
                contract.contractVersion(),
                activePolicyVersion,
                snapshot.closeRunId(),
                snapshot.businessDate(),
                snapshot.targetSymbolCount(),
                snapshot.observedSymbolCount(),
                snapshot.engineParticipantCount(),
                snapshot.representedParticipantCount(),
                snapshot.populationWeight(),
                snapshot.observedParticipantStateCount(),
                snapshot.activeParticipantCount(),
                snapshot.participantIdentityMismatchCount(),
                snapshot.policyVersion(),
                snapshot.targetDailyVolume(),
                snapshot.observedDailyVolume(),
                snapshot.dailyVolumeGap(),
                snapshot.volumeAttainmentRate(),
                snapshot.targetDailyTurnoverLower(),
                snapshot.targetDailyTurnoverUpper(),
                snapshot.observedDailyTurnover(),
                snapshot.turnoverBandStatus(),
                snapshot.marketExecutionCount(),
                snapshot.marketSubmittedOrderCount(),
                snapshot.marketCancelledOrderCount(),
                snapshot.sessionCloseCancelledOrderCount(),
                snapshot.autoSubmittedOrderCount(),
                snapshot.autoCancelledOrderCount(),
                snapshot.basisOrderContractViolationCount(),
                snapshot.targetInstitutionGrossParticipationRate(),
                snapshot.minimumInstitutionBuyParticipationRate(),
                snapshot.minimumInstitutionSellParticipationRate(),
                snapshot.institutionBuyQuantity(),
                snapshot.institutionSellQuantity(),
                snapshot.institutionBuyParticipationRate(),
                snapshot.institutionSellParticipationRate(),
                snapshot.institutionGrossParticipationRate(),
                snapshot.institutionAccountSideShareRate(),
                snapshot.institutionGrossAttainmentRate(),
                snapshot.institutionGrossTargetAttained(),
                snapshot.institutionBuyMinimumAttained(),
                snapshot.institutionSellMinimumAttained(),
                snapshot.institutionParticipationObserved(),
                nextRevisionAllowed,
                distinctBlockers,
                symbols
        );
    }

    private List<ActiveContract> findActiveContracts(LocalDate tradeDate) {
        return jdbcClient.sql(
                        """
                        select contract.contract_version,
                               contract.effective_business_date,
                               contract.target_mature_symbol_count,
                               contract.target_daily_volume,
                               contract.target_daily_turnover_lower,
                               contract.target_daily_turnover_upper,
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
                               ) as minimum_institution_sell_participation_rate,
                               coalesce(population.engine_participant_count, 0)
                                   as engine_participant_count,
                               coalesce(
                                   population.represented_participant_count,
                                   0
                               ) as represented_participant_count,
                               coalesce(population.population_weight, 0)
                                   as population_weight
                          from stock_scaled_market_contract contract
                          left join stock_auto_participant_population_contract
                            population
                            on population.contract_version =
                               contract.contract_version
                          left join stock_scaled_market_role_capacity_plan role_plan
                            on role_plan.plan_id = contract.role_capacity_plan_id
                         where contract.status = 'ACTIVE'
                           and contract.effective_business_date <= :tradeDate
                         order by contract.contract_version desc
                         limit :limit
                        """
                )
                .param("tradeDate", tradeDate)
                .param("limit", MAX_ACTIVE_CONTRACTS)
                .query((rs, rowNum) -> new ActiveContract(
                        rs.getLong("contract_version"),
                        rs.getObject(
                                "effective_business_date",
                                LocalDate.class
                        ),
                        rs.getInt("target_mature_symbol_count"),
                        rs.getLong("target_daily_volume"),
                        rs.getBigDecimal("target_daily_turnover_lower"),
                        rs.getBigDecimal("target_daily_turnover_upper"),
                        rs.getBigDecimal(
                                "target_institution_gross_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "minimum_institution_buy_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "minimum_institution_sell_participation_rate"
                        ),
                        rs.getInt("engine_participant_count"),
                        rs.getLong("represented_participant_count"),
                        rs.getBigDecimal("population_weight")
                ))
                .list();
    }

    private CalibrationSnapshot findLatestSnapshot(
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
                               represented_participant_count,
                               population_weight,
                               observed_participant_state_count,
                               active_participant_count,
                               participant_identity_mismatch_count,
                               target_daily_volume, observed_daily_volume,
                               daily_volume_gap, volume_attainment_rate,
                               target_daily_turnover_lower,
                               target_daily_turnover_upper,
                               observed_daily_turnover,
                               turnover_band_status,
                               market_execution_count,
                               market_submitted_order_count,
                               market_cancelled_order_count,
                               session_close_cancelled_order_count,
                               auto_submitted_order_count,
                               auto_cancelled_order_count,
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
                          from stock_auto_participant_v4_calibration_snapshot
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
                .query((rs, rowNum) -> new CalibrationSnapshot(
                        rs.getLong("close_run_id"),
                        rs.getObject(
                                "simulation_trade_date",
                                LocalDate.class
                        ),
                        rs.getLong("contract_version"),
                        rs.getLong("policy_version"),
                        rs.getInt("target_symbol_count"),
                        rs.getInt("observed_symbol_count"),
                        rs.getInt("engine_participant_count"),
                        rs.getLong("represented_participant_count"),
                        rs.getBigDecimal("population_weight"),
                        rs.getInt("observed_participant_state_count"),
                        rs.getInt("active_participant_count"),
                        rs.getInt(
                                "participant_identity_mismatch_count"
                        ),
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
                        rs.getLong("basis_order_contract_violation_count"),
                        rs.getBigDecimal(
                                "target_institution_gross_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "minimum_institution_buy_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "minimum_institution_sell_participation_rate"
                        ),
                        rs.getLong("institution_buy_quantity"),
                        rs.getLong("institution_sell_quantity"),
                        rs.getBigDecimal(
                                "institution_buy_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "institution_sell_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "institution_gross_participation_rate"
                        ),
                        rs.getBigDecimal(
                                "institution_account_side_share_rate"
                        ),
                        rs.getBigDecimal(
                                "institution_gross_attainment_rate"
                        ),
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

    private List<AutoParticipantV4OperationsResponse.SymbolCalibrationOutcome>
    findSymbolSnapshots(long closeRunId) {
        return jdbcClient.sql(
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
                          from stock_auto_participant_v4_calibration_symbol_snapshot
                         where close_run_id = :closeRunId
                         order by calibration_priority, symbol
                         limit :limit
                        """
                )
                .param("closeRunId", closeRunId)
                .param("limit", MAX_SYMBOL_SNAPSHOTS + 1)
                .query((rs, rowNum) ->
                        new AutoParticipantV4OperationsResponse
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
    }

    private AutoParticipantV4OperationsResponse.CalibrationReadiness
    emptyReadiness(
            Long activePolicyVersion,
            boolean contractActive,
            Long contractVersion,
            List<String> blockers
    ) {
        return new AutoParticipantV4OperationsResponse.CalibrationReadiness(
                contractActive,
                contractVersion,
                activePolicyVersion,
                null,
                null,
                0,
                0,
                0,
                0,
                BigDecimal.ZERO.setScale(4),
                0,
                0,
                0,
                null,
                0L,
                0L,
                0L,
                BigDecimal.ZERO.setScale(8),
                ZERO_AMOUNT,
                ZERO_AMOUNT,
                ZERO_AMOUNT,
                "NOT_AVAILABLE",
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                0L,
                0L,
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                false,
                false,
                false,
                false,
                false,
                blockers.stream().distinct().toList(),
                List.of()
        );
    }

    private AutoParticipantV4OperationsResponse.CalibrationReadiness
    readinessWithoutSnapshot(
            ActiveContract contract,
            Long activePolicyVersion,
            List<String> blockers
    ) {
        if (contract.engineParticipantCount() <= 0
                || contract.representedParticipantCount() <= 0L
                || contract.populationWeight() == null
                || contract.populationWeight().signum() <= 0) {
            blockers.add("POPULATION_CONTRACT_MISSING");
        }
        return new AutoParticipantV4OperationsResponse.CalibrationReadiness(
                true,
                contract.contractVersion(),
                activePolicyVersion,
                null,
                null,
                contract.targetMatureSymbolCount(),
                0,
                contract.engineParticipantCount(),
                contract.representedParticipantCount(),
                contract.populationWeight(),
                0,
                0,
                0,
                null,
                contract.targetDailyVolume(),
                0L,
                contract.targetDailyVolume(),
                BigDecimal.ZERO.setScale(8),
                contract.targetDailyTurnoverLower(),
                contract.targetDailyTurnoverUpper(),
                ZERO_AMOUNT,
                "NOT_AVAILABLE",
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                0L,
                contract.targetInstitutionGrossParticipationRate(),
                contract.minimumInstitutionBuyParticipationRate(),
                contract.minimumInstitutionSellParticipationRate(),
                0L,
                0L,
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                BigDecimal.ZERO.setScale(8),
                false,
                false,
                false,
                false,
                false,
                blockers.stream().distinct().toList(),
                List.of()
        );
    }

    private List<String> parseBlockers(String blockerCodes) {
        if (blockerCodes == null || blockerCodes.isBlank()) {
            return List.of();
        }
        return Arrays.stream(blockerCodes.split(","))
                .map(String::trim)
                .filter(code -> !code.isEmpty())
                .distinct()
                .toList();
    }

    private record ActiveContract(
            long contractVersion,
            LocalDate effectiveBusinessDate,
            int targetMatureSymbolCount,
            long targetDailyVolume,
            BigDecimal targetDailyTurnoverLower,
            BigDecimal targetDailyTurnoverUpper,
            BigDecimal targetInstitutionGrossParticipationRate,
            BigDecimal minimumInstitutionBuyParticipationRate,
            BigDecimal minimumInstitutionSellParticipationRate,
            int engineParticipantCount,
            long representedParticipantCount,
            BigDecimal populationWeight
    ) {
    }

    private record CalibrationSnapshot(
            long closeRunId,
            LocalDate businessDate,
            long contractVersion,
            long policyVersion,
            int targetSymbolCount,
            int observedSymbolCount,
            int engineParticipantCount,
            long representedParticipantCount,
            BigDecimal populationWeight,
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
