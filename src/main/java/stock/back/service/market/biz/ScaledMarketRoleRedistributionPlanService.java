package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketRoleRedistributionPlanRequest;
import stock.back.service.market.vo.ScaledMarketRoleRedistributionPlanResponse;
import stock.back.service.market.vo.ScaledMarketRoleRedistributionScheduleRequest;

@Service
public class ScaledMarketRoleRedistributionPlanService {

    private static final String DRAFT = "DRAFT";
    private static final String AUTO_PARTICIPANT = "AUTO_PARTICIPANT";
    private static final String INSTITUTIONAL_INVESTOR =
            "INSTITUTIONAL_INVESTOR";
    private static final BigDecimal ZERO_MONEY =
            BigDecimal.ZERO.setScale(2);
    private static final int INSERT_BATCH_SIZE = 500;

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;

    public ScaledMarketRoleRedistributionPlanService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.namedParameterJdbcTemplate =
                new NamedParameterJdbcTemplate(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketRoleRedistributionPlanResponse createDraft(
            long contractVersion,
            ScaledMarketRoleRedistributionPlanRequest request,
            String createdBy
    ) {
        if (contractVersion <= 0L || request == null) {
            throw StockException.badRequest(
                    "Scaled-market contract and role redistribution request are required"
            );
        }
        String reason = normalizeReason(request.changeReason());
        String actor = normalizeActor(createdBy);
        LocalDate sourceBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "scaled-market role-redistribution draft"
                );
        Contract contract = lockDraftContract(contractVersion);
        requireNoOpenPlan();
        RoleCapacityPlan rolePlan =
                lockAppliedRoleCapacityPlan(contractVersion);
        long sourceStateVersion = lockAndReadStateVersion();
        RecipientExpectations expectations =
                lockRecipientExpectations(contractVersion);
        List<SourceLiquidityProvider> sources =
                lockAndValidateLiquidityProviderSources(
                        contract,
                        rolePlan,
                        sourceBusinessDate
                );
        List<RecipientSource> recipients =
                lockAndValidateRecipients(
                        contract,
                        expectations,
                        sourceBusinessDate,
                        sources
                );
        requireNoOpenOrders(
                sources,
                recipients,
                contractVersion
        );

        long targetTransferQuantity = sources.stream()
                .mapToLong(SourceLiquidityProvider::transferQuantity)
                .reduce(0L, Math::addExact);
        BigDecimal targetTransferAmount = money(sources.stream()
                .map(SourceLiquidityProvider::transferAmount)
                .reduce(ZERO_MONEY, BigDecimal::add));
        if (targetTransferQuantity <= 0L
                || targetTransferAmount.signum() <= 0) {
            throw StockException.conflict(
                    "Liquidity-provider inventory is already inside every target band"
            );
        }

        BigDecimal recipientOpeningCash = sum(
                recipients,
                RecipientSource::cash
        );
        BigDecimal recipientOpeningAum = sum(
                recipients,
                RecipientSource::aum
        );
        BigDecimal targetCashBuffer =
                money(contract.targetDailyTurnoverUpper());
        BigDecimal sourceOpeningCash = sum(
                sources,
                SourceLiquidityProvider::openingCash
        );
        BigDecimal sourceCapitalCapacity = money(
                sourceOpeningCash
                        .subtract(targetCashBuffer)
                        .max(ZERO_MONEY)
        );
        List<RecipientBudgetDraft> budgetDrafts =
                buildRecipientBudgets(
                        recipients,
                        targetCashBuffer,
                        targetTransferAmount,
                        sourceCapitalCapacity
                );
        List<AllocationPlan> allocations = buildAllocationPlans(
                sources,
                budgetDrafts
        );
        List<RecipientPlan> recipientPlans =
                finalizeRecipientPlans(
                        budgetDrafts,
                        allocations
                );
        BigDecimal plannedCapitalTransfer = sum(
                recipientPlans,
                RecipientPlan::targetCapitalTransfer
        );
        BigDecimal theoreticalMinimumCapitalTransfer = money(
                targetTransferAmount
                        .add(targetCashBuffer)
                        .subtract(recipientOpeningCash)
                        .max(ZERO_MONEY)
        );
        if (plannedCapitalTransfer.compareTo(
                theoreticalMinimumCapitalTransfer
        ) < 0) {
            throw new IllegalStateException(
                    "Role redistribution capital plan is below its mathematical minimum"
            );
        }
        BigDecimal capitalRoundingExcess = money(
                plannedCapitalTransfer.subtract(
                        theoreticalMinimumCapitalTransfer
                )
        );
        List<SourcePlan> sourcePlans = buildSourcePlans(
                sources,
                plannedCapitalTransfer
        );
        if (sourceOpeningCash.compareTo(plannedCapitalTransfer) < 0) {
            throw StockException.conflict(
                    "Liquidity-provider cash cannot fund the minimum role redistribution capital"
            );
        }
        BigDecimal sourceTargetCash = sum(
                sourcePlans,
                SourcePlan::targetCash
        );
        if (sourceTargetCash.compareTo(targetCashBuffer) < 0) {
            throw StockException.conflict(
                    "Liquidity-provider reconstruction cash buffer is underfunded"
            );
        }

        LocalDateTime createdAt = simulationClockService
                .currentSnapshot()
                .simulationDateTime();
        long planId = insertPlan(
                contract,
                rolePlan,
                sourceBusinessDate,
                sourceStateVersion,
                targetCashBuffer,
                targetTransferQuantity,
                targetTransferAmount,
                sourcePlans,
                sourceOpeningCash,
                recipients,
                recipientOpeningCash,
                recipientOpeningAum,
                theoreticalMinimumCapitalTransfer,
                plannedCapitalTransfer,
                capitalRoundingExcess,
                reason,
                actor,
                createdAt
        );
        insertSymbolPlans(planId, sourcePlans, createdAt);
        insertRecipientPlans(planId, recipientPlans, createdAt);
        insertRecipientHoldingPlans(planId, recipients, createdAt);
        insertAllocationPlans(planId, allocations, createdAt);
        requirePersistedReconciliation(planId);
        return getPlan(planId);
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketRoleRedistributionPlanResponse schedule(
            long planId,
            ScaledMarketRoleRedistributionScheduleRequest request,
            String scheduledBy
    ) {
        if (planId <= 0L
                || request == null
                || request.effectiveBusinessDate() == null) {
            throw StockException.badRequest(
                    "Role redistribution plan id and effective business date are required"
            );
        }
        String actor = normalizeActor(scheduledBy);
        LocalDate permittedBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "scaled-market role-redistribution schedule"
                );
        if (!permittedBusinessDate.equals(
                request.effectiveBusinessDate()
        )) {
            throw StockException.conflict(
                    "Role redistribution plan must be scheduled for the prepared business date: "
                            + permittedBusinessDate
            );
        }

        SchedulePlan plan = lockDraftSchedulePlan(planId);
        if (plan.sourceStateVersion()
                != request.expectedSourceStateVersion()) {
            throw StockException.conflict(
                    "Role redistribution source state version is stale"
            );
        }
        if (!permittedBusinessDate.equals(
                plan.sourceBusinessDate()
        )) {
            throw StockException.conflict(
                    "Role redistribution draft belongs to a different prepared business date"
            );
        }
        if (lockAndReadStateVersion() != plan.sourceStateVersion()) {
            throw StockException.conflict(
                    "Market business state changed after role redistribution draft creation"
            );
        }

        Contract contract = lockDraftContract(
                plan.contractVersion()
        );
        RoleCapacityPlan rolePlan =
                lockAppliedRoleCapacityPlan(
                        plan.contractVersion()
                );
        if (rolePlan.planId() != plan.roleCapacityPlanId()) {
            throw StockException.conflict(
                    "Applied role-capacity plan changed after role redistribution draft creation"
            );
        }
        RecipientExpectations expectations =
                lockRecipientExpectations(
                        plan.contractVersion()
                );
        List<SourceLiquidityProvider> sources =
                lockAndValidateLiquidityProviderSources(
                        contract,
                        rolePlan,
                        permittedBusinessDate
                );
        List<RecipientSource> recipients =
                lockAndValidateRecipients(
                        contract,
                        expectations,
                        permittedBusinessDate,
                        sources
                );
        requireNoOpenOrders(
                sources,
                recipients,
                plan.contractVersion()
        );
        requireScheduleSnapshotsMatch(
                plan.planId(),
                sources,
                recipients
        );
        requirePersistedReconciliation(plan.planId());

        LocalDateTime scheduledAt = simulationClockService
                .currentSnapshot()
                .simulationDateTime();
        int updated = jdbcTemplate.update(
                """
                update stock_scaled_market_role_redistribution_plan
                   set status = 'SCHEDULED',
                       effective_business_date = ?,
                       state_reason = 'CAPITAL_TRANSFER_SCHEDULED',
                       scheduled_by = ?,
                       scheduled_at = ?,
                       updated_at = ?
                 where plan_id = ?
                   and status = 'DRAFT'
                   and source_state_version = ?
                """,
                permittedBusinessDate,
                actor,
                scheduledAt,
                scheduledAt,
                plan.planId(),
                plan.sourceStateVersion()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Role redistribution plan could not be scheduled: "
                            + plan.planId()
            );
        }
        return getPlan(plan.planId());
    }

    @Transactional(
            readOnly = true,
            timeout = 10,
            transactionManager = "pubJdbcTransactionManager"
    )
    public ScaledMarketRoleRedistributionPlanResponse getPlan(long planId) {
        if (planId <= 0L) {
            throw StockException.badRequest(
                    "Role redistribution plan id must be positive"
            );
        }
        PlanRow plan = jdbcClient.sql(
                        """
                        select plan_id, contract_version,
                               role_capacity_plan_id, status,
                               source_business_date, source_state_version,
                               target_cash_buffer, target_transfer_quantity,
                               target_transfer_amount,
                               source_lp_account_count,
                               source_lp_opening_cash,
                               source_lp_capital_withdrawal,
                               recipient_account_count,
                               recipient_opening_cash,
                               recipient_opening_aum,
                               theoretical_minimum_capital_transfer,
                               planned_capital_transfer,
                               capital_rounding_excess,
                               effective_business_date, state_reason,
                               change_reason, created_by, created_at,
                               scheduled_by, scheduled_at, activated_at,
                               completed_at, failed_at, failure_message
                          from stock_scaled_market_role_redistribution_plan
                         where plan_id = :planId
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PlanRow(
                        rs.getLong("plan_id"),
                        rs.getLong("contract_version"),
                        rs.getLong("role_capacity_plan_id"),
                        rs.getString("status"),
                        rs.getObject(
                                "source_business_date",
                                LocalDate.class
                        ),
                        rs.getLong("source_state_version"),
                        rs.getBigDecimal("target_cash_buffer"),
                        rs.getLong("target_transfer_quantity"),
                        rs.getBigDecimal("target_transfer_amount"),
                        rs.getInt("source_lp_account_count"),
                        rs.getBigDecimal("source_lp_opening_cash"),
                        rs.getBigDecimal(
                                "source_lp_capital_withdrawal"
                        ),
                        rs.getInt("recipient_account_count"),
                        rs.getBigDecimal("recipient_opening_cash"),
                        rs.getBigDecimal("recipient_opening_aum"),
                        rs.getBigDecimal(
                                "theoretical_minimum_capital_transfer"
                        ),
                        rs.getBigDecimal("planned_capital_transfer"),
                        rs.getBigDecimal("capital_rounding_excess"),
                        rs.getObject(
                                "effective_business_date",
                                LocalDate.class
                        ),
                        rs.getString("state_reason"),
                        rs.getString("change_reason"),
                        rs.getString("created_by"),
                        rs.getObject("created_at", LocalDateTime.class),
                        rs.getString("scheduled_by"),
                        rs.getObject("scheduled_at", LocalDateTime.class),
                        rs.getObject("activated_at", LocalDateTime.class),
                        rs.getObject("completed_at", LocalDateTime.class),
                        rs.getObject("failed_at", LocalDateTime.class),
                        rs.getString("failure_message")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Role redistribution plan not found"
                ));
        List<ScaledMarketRoleRedistributionPlanResponse.SymbolPlan> symbols =
                jdbcClient.sql(
                                """
                                select symbol, source_lp_account_id,
                                       source_lp_participant_id,
                                       source_lp_mandate_id,
                                       source_lp_policy_version,
                                       source_holding_quantity,
                                       source_reserved_quantity,
                                       target_inventory_quantity,
                                       target_inventory_band_quantity,
                                       target_final_quantity,
                                       target_transfer_quantity,
                                       reference_price,
                                       target_transfer_amount,
                                       source_opening_cash,
                                       source_capital_withdrawal,
                                       source_target_cash
                                  from stock_scaled_market_role_redistribution_symbol_plan
                                 where plan_id = :planId
                                 order by symbol
                                """
                        )
                        .param("planId", planId)
                        .query((rs, rowNum) ->
                                new ScaledMarketRoleRedistributionPlanResponse.SymbolPlan(
                                        rs.getString("symbol"),
                                        rs.getLong(
                                                "source_lp_account_id"
                                        ),
                                        rs.getLong(
                                                "source_lp_participant_id"
                                        ),
                                        rs.getLong(
                                                "source_lp_mandate_id"
                                        ),
                                        rs.getLong(
                                                "source_lp_policy_version"
                                        ),
                                        rs.getLong(
                                                "source_holding_quantity"
                                        ),
                                        rs.getLong(
                                                "source_reserved_quantity"
                                        ),
                                        rs.getLong(
                                                "target_inventory_quantity"
                                        ),
                                        rs.getLong(
                                                "target_inventory_band_quantity"
                                        ),
                                        rs.getLong(
                                                "target_final_quantity"
                                        ),
                                        rs.getLong(
                                                "target_transfer_quantity"
                                        ),
                                        rs.getBigDecimal(
                                                "reference_price"
                                        ),
                                        rs.getBigDecimal(
                                                "target_transfer_amount"
                                        ),
                                        rs.getBigDecimal(
                                                "source_opening_cash"
                                        ),
                                        rs.getBigDecimal(
                                                "source_capital_withdrawal"
                                        ),
                                        rs.getBigDecimal(
                                                "source_target_cash"
                                        )
                                ))
                        .list();
        Map<String, Integer> allocationCounts =
                jdbcClient.sql(
                                """
                                select recipient.participant_category,
                                       count(*) as allocation_count
                                  from stock_scaled_market_role_redistribution_allocation_plan allocation
                                  join stock_scaled_market_role_redistribution_recipient_plan recipient
                                    on recipient.plan_id = allocation.plan_id
                                   and recipient.account_id =
                                       allocation.target_account_id
                                 where allocation.plan_id = :planId
                                 group by recipient.participant_category
                                """
                        )
                        .param("planId", planId)
                        .query((rs, rowNum) -> new CategoryCount(
                                rs.getString("participant_category"),
                                rs.getInt("allocation_count")
                        ))
                        .list()
                        .stream()
                        .collect(Collectors.toMap(
                                CategoryCount::category,
                                CategoryCount::count
                        ));
        List<ScaledMarketRoleRedistributionPlanResponse.RecipientCohort>
                cohorts = jdbcClient.sql(
                                """
                                select participant_category,
                                       count(*) as account_count,
                                       sum(source_cash) as source_cash,
                                       sum(source_holding_market_value)
                                           as source_holding_market_value,
                                       sum(source_aum) as source_aum,
                                       sum(target_cash_buffer)
                                           as target_cash_buffer,
                                       sum(target_purchase_amount)
                                           as target_purchase_amount,
                                       sum(target_capital_transfer)
                                           as target_capital_transfer,
                                       sum(target_final_cash)
                                           as target_final_cash
                                  from stock_scaled_market_role_redistribution_recipient_plan
                                 where plan_id = :planId
                                 group by participant_category
                                 order by participant_category
                                """
                        )
                        .param("planId", planId)
                        .query((rs, rowNum) ->
                                new ScaledMarketRoleRedistributionPlanResponse.RecipientCohort(
                                        rs.getString(
                                                "participant_category"
                                        ),
                                        rs.getInt("account_count"),
                                        rs.getBigDecimal("source_cash"),
                                        rs.getBigDecimal(
                                                "source_holding_market_value"
                                        ),
                                        rs.getBigDecimal("source_aum"),
                                        rs.getBigDecimal(
                                                "target_cash_buffer"
                                        ),
                                        rs.getBigDecimal(
                                                "target_purchase_amount"
                                        ),
                                        rs.getBigDecimal(
                                                "target_capital_transfer"
                                        ),
                                        rs.getBigDecimal(
                                                "target_final_cash"
                                        ),
                                        allocationCounts.getOrDefault(
                                                rs.getString(
                                                        "participant_category"
                                                ),
                                                0
                                        )
                                ))
                        .list();
        return new ScaledMarketRoleRedistributionPlanResponse(
                plan.planId(),
                plan.contractVersion(),
                plan.roleCapacityPlanId(),
                plan.status(),
                plan.sourceBusinessDate(),
                plan.sourceStateVersion(),
                plan.targetCashBuffer(),
                plan.targetTransferQuantity(),
                plan.targetTransferAmount(),
                plan.sourceLpAccountCount(),
                plan.sourceLpOpeningCash(),
                plan.sourceLpCapitalWithdrawal(),
                plan.recipientAccountCount(),
                plan.recipientOpeningCash(),
                plan.recipientOpeningAum(),
                plan.theoreticalMinimumCapitalTransfer(),
                plan.plannedCapitalTransfer(),
                plan.capitalRoundingExcess(),
                plan.effectiveBusinessDate(),
                plan.stateReason(),
                plan.changeReason(),
                plan.createdBy(),
                plan.createdAt(),
                plan.scheduledBy(),
                plan.scheduledAt(),
                plan.activatedAt(),
                plan.completedAt(),
                plan.failedAt(),
                plan.failureMessage(),
                symbols,
                cohorts
        );
    }

    private SchedulePlan lockDraftSchedulePlan(long planId) {
        return jdbcClient.sql(
                        """
                        select plan_id, contract_version,
                               role_capacity_plan_id,
                               source_business_date,
                               source_state_version
                          from stock_scaled_market_role_redistribution_plan
                         where plan_id = :planId
                           and status = 'DRAFT'
                         for update
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new SchedulePlan(
                        rs.getLong("plan_id"),
                        rs.getLong("contract_version"),
                        rs.getLong("role_capacity_plan_id"),
                        rs.getObject(
                                "source_business_date",
                                LocalDate.class
                        ),
                        rs.getLong("source_state_version")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Role redistribution plan is not DRAFT: "
                                + planId
                ));
    }

    private Contract lockDraftContract(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select contract_version,
                               target_mature_symbol_count,
                               target_daily_turnover_upper
                          from stock_scaled_market_contract
                         where contract_version = :contractVersion
                           and status = 'DRAFT'
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new Contract(
                        rs.getLong("contract_version"),
                        rs.getInt("target_mature_symbol_count"),
                        rs.getBigDecimal(
                                "target_daily_turnover_upper"
                        )
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Role redistribution requires a DRAFT scaled-market contract"
                ));
    }

    private void requireScheduleSnapshotsMatch(
            long planId,
            List<SourceLiquidityProvider> currentSources,
            List<RecipientSource> currentRecipients
    ) {
        Map<String, PersistedSourceSnapshot> persistedSources =
                jdbcClient.sql(
                                """
                                select symbol, source_lp_account_id,
                                       source_lp_participant_id,
                                       source_lp_mandate_id,
                                       source_lp_policy_version,
                                       source_lp_self_trade_group_id,
                                       source_holding_quantity,
                                       source_reserved_quantity,
                                       target_inventory_quantity,
                                       target_inventory_band_quantity,
                                       target_final_quantity,
                                       target_transfer_quantity,
                                       reference_price,
                                       target_transfer_amount,
                                       source_opening_cash
                                  from stock_scaled_market_role_redistribution_symbol_plan
                                 where plan_id = :planId
                                 order by symbol
                                 for update
                                """
                        )
                        .param("planId", planId)
                        .query((rs, rowNum) ->
                                new PersistedSourceSnapshot(
                                        rs.getString("symbol"),
                                        rs.getLong(
                                                "source_lp_account_id"
                                        ),
                                        rs.getLong(
                                                "source_lp_participant_id"
                                        ),
                                        rs.getLong(
                                                "source_lp_mandate_id"
                                        ),
                                        rs.getLong(
                                                "source_lp_policy_version"
                                        ),
                                        rs.getString(
                                                "source_lp_self_trade_group_id"
                                        ),
                                        rs.getLong(
                                                "source_holding_quantity"
                                        ),
                                        rs.getLong(
                                                "source_reserved_quantity"
                                        ),
                                        rs.getLong(
                                                "target_inventory_quantity"
                                        ),
                                        rs.getLong(
                                                "target_inventory_band_quantity"
                                        ),
                                        rs.getLong(
                                                "target_final_quantity"
                                        ),
                                        rs.getLong(
                                                "target_transfer_quantity"
                                        ),
                                        rs.getBigDecimal(
                                                "reference_price"
                                        ),
                                        rs.getBigDecimal(
                                                "target_transfer_amount"
                                        ),
                                        rs.getBigDecimal(
                                                "source_opening_cash"
                                        )
                                ))
                        .list()
                        .stream()
                        .collect(Collectors.toMap(
                                PersistedSourceSnapshot::symbol,
                                Function.identity(),
                                (left, right) -> {
                                    throw new IllegalStateException(
                                            "Duplicate persisted role redistribution source"
                                    );
                                },
                                LinkedHashMap::new
                        ));
        if (persistedSources.size() != currentSources.size()) {
            throw StockException.conflict(
                    "Role redistribution liquidity-provider source set changed"
            );
        }
        for (SourceLiquidityProvider current : currentSources) {
            PersistedSourceSnapshot persisted =
                    persistedSources.get(current.symbol());
            if (persisted == null
                    || persisted.accountId() != current.accountId()
                    || persisted.participantId()
                    != current.participantId()
                    || persisted.mandateId() != current.mandateId()
                    || persisted.policyVersion()
                    != current.policyVersion()
                    || !persisted.selfTradeGroupId().equals(
                            current.accountSelfTradeGroupId()
                    )
                    || persisted.sourceHoldingQuantity()
                    != current.currentHoldingQuantity()
                    || persisted.sourceReservedQuantity()
                    != current.currentReservedQuantity()
                    || persisted.targetInventoryQuantity()
                    != current.targetInventoryQuantity()
                    || persisted.targetInventoryBandQuantity()
                    != current.targetInventoryBandQuantity()
                    || persisted.targetFinalQuantity()
                    != current.targetFinalQuantity()
                    || persisted.targetTransferQuantity()
                    != current.transferQuantity()
                    || persisted.referencePrice().compareTo(
                            current.referencePrice()
                    ) != 0
                    || persisted.targetTransferAmount().compareTo(
                            current.transferAmount()
                    ) != 0
                    || persisted.sourceOpeningCash().compareTo(
                            current.openingCash()
                    ) != 0) {
                throw StockException.conflict(
                        "Role redistribution liquidity-provider snapshot changed: "
                                + current.symbol()
                );
            }
        }

        Map<Long, PersistedRecipientSnapshot> persistedRecipients =
                jdbcClient.sql(
                                """
                                select account_id, participant_category,
                                       source_self_trade_group_id,
                                       source_institution_policy_version,
                                       source_base_stock_allocation_rate,
                                       source_max_stock_allocation_rate,
                                       source_cash,
                                       source_holding_market_value,
                                       source_aum
                                  from stock_scaled_market_role_redistribution_recipient_plan
                                 where plan_id = :planId
                                 order by account_id
                                 for update
                                """
                        )
                        .param("planId", planId)
                        .query((rs, rowNum) ->
                                new PersistedRecipientSnapshot(
                                        rs.getLong("account_id"),
                                        rs.getString(
                                                "participant_category"
                                        ),
                                        rs.getString(
                                                "source_self_trade_group_id"
                                        ),
                                        rs.getLong(
                                                "source_institution_policy_version"
                                        ),
                                        rs.getBigDecimal(
                                                "source_base_stock_allocation_rate"
                                        ),
                                        rs.getBigDecimal(
                                                "source_max_stock_allocation_rate"
                                        ),
                                        rs.getBigDecimal("source_cash"),
                                        rs.getBigDecimal(
                                                "source_holding_market_value"
                                        ),
                                        rs.getBigDecimal("source_aum")
                                ))
                        .list()
                        .stream()
                        .collect(Collectors.toMap(
                                PersistedRecipientSnapshot::accountId,
                                Function.identity(),
                                (left, right) -> {
                                    throw new IllegalStateException(
                                            "Duplicate persisted role redistribution recipient"
                                    );
                                },
                                LinkedHashMap::new
                        ));
        if (persistedRecipients.size() != currentRecipients.size()) {
            throw StockException.conflict(
                    "Role redistribution recipient account set changed"
            );
        }
        for (RecipientSource current : currentRecipients) {
            PersistedRecipientSnapshot persisted =
                    persistedRecipients.get(current.accountId());
            if (persisted == null
                    || !persisted.participantCategory().equals(
                            current.participantCategory()
                    )
                    || !persisted.selfTradeGroupId().equals(
                            current.selfTradeGroupId()
                    )
                    || persisted.policyVersion()
                    != current.policyVersion()
                    || persisted.baseStockAllocationRate().compareTo(
                            current.baseStockAllocationRate()
                    ) != 0
                    || persisted.maxStockAllocationRate().compareTo(
                            current.maxStockAllocationRate()
                    ) != 0
                    || persisted.sourceCash().compareTo(
                            current.cash()
                    ) != 0
                    || persisted.sourceHoldingMarketValue().compareTo(
                            current.holdingValue()
                    ) != 0
                    || persisted.sourceAum().compareTo(
                            current.aum()
                    ) != 0) {
                throw StockException.conflict(
                        "Role redistribution recipient snapshot changed: "
                                + current.accountId()
                );
            }
        }

        Map<RecipientHoldingKey, PersistedRecipientHoldingSnapshot>
                persistedHoldings = jdbcClient.sql(
                                """
                                select account_id, symbol,
                                       source_quantity,
                                       source_reserved_quantity,
                                       source_average_price,
                                       reference_price,
                                       source_market_value
                                  from stock_scaled_market_role_redistribution_recipient_holding_plan
                                 where plan_id = :planId
                                 order by account_id, symbol
                                 for update
                                """
                        )
                        .param("planId", planId)
                        .query((rs, rowNum) ->
                                new PersistedRecipientHoldingSnapshot(
                                        rs.getLong("account_id"),
                                        rs.getString("symbol"),
                                        rs.getLong("source_quantity"),
                                        rs.getLong(
                                                "source_reserved_quantity"
                                        ),
                                        rs.getBigDecimal(
                                                "source_average_price"
                                        ),
                                        rs.getBigDecimal(
                                                "reference_price"
                                        ),
                                        rs.getBigDecimal(
                                                "source_market_value"
                                        )
                                ))
                        .list()
                        .stream()
                        .collect(Collectors.toMap(
                                persisted -> new RecipientHoldingKey(
                                        persisted.accountId(),
                                        persisted.symbol()
                                ),
                                Function.identity(),
                                (left, right) -> {
                                    throw new IllegalStateException(
                                            "Duplicate persisted role redistribution recipient holding"
                                    );
                                },
                                LinkedHashMap::new
                        ));
        int expectedHoldingCount = currentRecipients.stream()
                .mapToInt(recipient -> recipient.holdings().size())
                .sum();
        if (persistedHoldings.size() != expectedHoldingCount) {
            throw StockException.conflict(
                    "Role redistribution recipient holding set changed"
            );
        }
        for (RecipientSource recipient : currentRecipients) {
            for (RecipientHoldingSnapshot current
                    : recipient.holdings()) {
                PersistedRecipientHoldingSnapshot persisted =
                        persistedHoldings.get(
                                new RecipientHoldingKey(
                                        recipient.accountId(),
                                        current.symbol()
                                )
                        );
                if (persisted == null
                        || persisted.sourceQuantity()
                        != current.quantity()
                        || persisted.sourceReservedQuantity()
                        != current.reservedQuantity()
                        || persisted.sourceAveragePrice().compareTo(
                                current.averagePrice()
                        ) != 0
                        || persisted.referencePrice().compareTo(
                                current.referencePrice()
                        ) != 0
                        || persisted.sourceMarketValue().compareTo(
                                current.sourceMarketValue()
                        ) != 0) {
                    throw StockException.conflict(
                            "Role redistribution recipient holding snapshot changed: "
                                    + recipient.accountId() + "/"
                                    + current.symbol()
                    );
                }
            }
        }
    }

    private RoleCapacityPlan lockAppliedRoleCapacityPlan(
            long contractVersion
    ) {
        List<RoleCapacityPlan> plans = jdbcClient.sql(
                        """
                        select plan.plan_id, plan.source_business_date,
                               plan.source_state_version
                          from stock_scaled_market_rebase_plan plan
                          join stock_scaled_market_role_capacity_plan role_plan
                            on role_plan.plan_id = plan.plan_id
                         where plan.contract_version = :contractVersion
                           and plan.rebase_stage =
                               'MARKET_ROLE_CAPACITY'
                           and plan.status = 'APPLIED'
                         order by plan.plan_id
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new RoleCapacityPlan(
                        rs.getLong("plan_id"),
                        rs.getObject(
                                "source_business_date",
                                LocalDate.class
                        ),
                        rs.getLong("source_state_version")
                ))
                .list();
        if (plans.size() != 1) {
            throw StockException.conflict(
                    "Role redistribution requires exactly one APPLIED role-capacity plan"
            );
        }
        return plans.getFirst();
    }

    private RecipientExpectations lockRecipientExpectations(
            long contractVersion
    ) {
        int engineParticipantCount = jdbcClient.sql(
                        """
                        select engine_participant_count
                          from stock_auto_participant_population_contract
                         where contract_version = :contractVersion
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query(Integer.class)
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Role redistribution requires an auto-participant population contract"
                ));
        int institutionCount = jdbcClient.sql(
                        """
                        select target_institution_portfolio_count
                          from stock_scaled_market_role_capacity_plan
                         where plan_id = (
                           select plan_id
                             from stock_scaled_market_rebase_plan
                            where contract_version = :contractVersion
                              and rebase_stage =
                                  'MARKET_ROLE_CAPACITY'
                              and status = 'APPLIED'
                         )
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query(Integer.class)
                .single();
        return new RecipientExpectations(
                engineParticipantCount,
                institutionCount
        );
    }

    private long lockAndReadStateVersion() {
        return jdbcClient.sql(
                        """
                        select version
                          from stock_market_business_state
                         where state_id = 'DEFAULT'
                         for update
                        """
                )
                .query(Long.class)
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Market business state is not initialized"
                ));
    }

    private List<SourceLiquidityProvider>
    lockAndValidateLiquidityProviderSources(
            Contract contract,
            RoleCapacityPlan rolePlan,
            LocalDate sourceBusinessDate
    ) {
        List<SourceLiquidityProvider> sources = jdbcClient.sql(
                        """
                        select capacity.symbol, capacity.account_id,
                               mandate.participant_id, capacity.mandate_id,
                               capacity.target_policy_version,
                               capacity.source_holding_quantity,
                               capacity.source_reserved_quantity,
                               capacity.target_target_inventory_quantity,
                               capacity.target_inventory_band_quantity,
                               target.target_reference_price,
                               price.current_price,
                               holding.quantity as current_holding_quantity,
                               holding.reserved_quantity
                                   as current_reserved_quantity,
                               account.cash_balance,
                               account.self_trade_group_id
                                   as account_self_trade_group_id,
                               participant.self_trade_group_id
                                   as participant_self_trade_group_id
                          from stock_scaled_market_lp_capacity_plan capacity
                          join stock_scaled_market_symbol_target target
                            on target.contract_version =
                               :contractVersion
                           and target.symbol = capacity.symbol
                          join stock_price price
                            on price.symbol = capacity.symbol
                          join stock_liquidity_mandate mandate
                            on mandate.id = capacity.mandate_id
                           and mandate.account_id = capacity.account_id
                           and mandate.symbol = capacity.symbol
                           and mandate.policy_version =
                               capacity.target_policy_version
                           and mandate.target_inventory_quantity =
                               capacity.target_target_inventory_quantity
                           and mandate.inventory_band_quantity =
                               capacity.target_inventory_band_quantity
                           and mandate.execution_mode = 'LIVE'
                           and mandate.status = 'ACTIVE'
                          join stock_account account
                            on account.id = capacity.account_id
                           and account.status = 'ACTIVE'
                           and account.participant_category =
                               'LIQUIDITY_PROVIDER'
                          join stock_market_participant participant
                            on participant.id = mandate.participant_id
                           and participant.status = 'ACTIVE'
                           and participant.participant_type =
                               'LIQUIDITY_PROVIDER'
                          join stock_market_participant_account mapping
                            on mapping.participant_id = participant.id
                           and mapping.account_id = account.id
                           and mapping.status = 'ACTIVE'
                           and mapping.account_role =
                               'LIQUIDITY_PROVIDER'
                           and mapping.effective_from <= :businessDate
                           and (
                             mapping.effective_to is null
                             or mapping.effective_to >= :businessDate
                           )
                          join stock_holding holding
                            on holding.account_id = account.id
                           and holding.symbol = capacity.symbol
                         where capacity.plan_id = :rolePlanId
                           and target.lifecycle_status = 'MATURE'
                         order by capacity.symbol
                         for update
                        """
                )
                .param("contractVersion", contract.contractVersion())
                .param("rolePlanId", rolePlan.planId())
                .param("businessDate", sourceBusinessDate)
                .query((rs, rowNum) -> {
                    long sourceQuantity =
                            rs.getLong("source_holding_quantity");
                    long targetInventory = rs.getLong(
                            "target_target_inventory_quantity"
                    );
                    long targetBand = rs.getLong(
                            "target_inventory_band_quantity"
                    );
                    long upperBound = Math.addExact(
                            targetInventory,
                            targetBand
                    );
                    long targetFinal = Math.min(
                            sourceQuantity,
                            upperBound
                    );
                    long transferQuantity = Math.subtractExact(
                            sourceQuantity,
                            targetFinal
                    );
                    BigDecimal referencePrice =
                            rs.getBigDecimal("target_reference_price");
                    return new SourceLiquidityProvider(
                            rs.getString("symbol"),
                            rs.getLong("account_id"),
                            rs.getLong("participant_id"),
                            rs.getLong("mandate_id"),
                            rs.getLong("target_policy_version"),
                            sourceQuantity,
                            rs.getLong("source_reserved_quantity"),
                            targetInventory,
                            targetBand,
                            targetFinal,
                            transferQuantity,
                            referencePrice,
                            money(referencePrice.multiply(
                                    BigDecimal.valueOf(
                                            transferQuantity
                                    )
                            )),
                            rs.getBigDecimal("current_price"),
                            rs.getLong("current_holding_quantity"),
                            rs.getLong("current_reserved_quantity"),
                            money(rs.getBigDecimal("cash_balance")),
                            rs.getString(
                                    "account_self_trade_group_id"
                            ),
                            rs.getString(
                                    "participant_self_trade_group_id"
                            )
                    );
                })
                .list();
        if (sources.size() != contract.targetMatureSymbolCount()
                || sources.stream()
                .map(SourceLiquidityProvider::symbol)
                .collect(Collectors.toSet())
                .size() != contract.targetMatureSymbolCount()) {
            throw StockException.conflict(
                    "Role redistribution requires one liquidity provider for every target symbol"
            );
        }
        Set<Long> accountIds = new LinkedHashSet<>();
        for (SourceLiquidityProvider source : sources) {
            long lowerBound = Math.max(
                    0L,
                    Math.subtractExact(
                            source.targetInventoryQuantity(),
                            source.targetInventoryBandQuantity()
                    )
            );
            if (!accountIds.add(source.accountId())
                    || source.sourceHoldingQuantity()
                    != source.currentHoldingQuantity()
                    || source.sourceReservedQuantity()
                    != source.currentReservedQuantity()
                    || source.currentReservedQuantity() != 0L
                    || source.sourceHoldingQuantity() < lowerBound
                    || source.referencePrice().compareTo(
                            source.currentPrice()
                    ) != 0
                    || source.openingCash().signum() < 0
                    || isBlank(source.accountSelfTradeGroupId())
                    || !source.accountSelfTradeGroupId().equals(
                            source.participantSelfTradeGroupId()
                    )) {
                throw StockException.conflict(
                        "Liquidity-provider source snapshot is stale or outside its target band floor: "
                                + source.symbol()
                );
            }
        }
        return sources;
    }

    private List<RecipientSource> lockAndValidateRecipients(
            Contract contract,
            RecipientExpectations expectations,
            LocalDate sourceBusinessDate,
            List<SourceLiquidityProvider> sources
    ) {
        List<Long> automaticAccountIds = jdbcClient.sql(
                        """
                        select account.id
                          from stock_account account
                          join stock_auto_participant participant
                            on participant.user_key = account.user_key
                         where account.status = 'ACTIVE'
                           and account.participant_category =
                               'AUTO_PARTICIPANT'
                           and participant.enabled = true
                           and participant.withdrawn_at is null
                         order by account.id
                         for update
                        """
                )
                .query(Long.class)
                .list();
        List<AccountIdentity> identities = jdbcClient.sql(
                        """
                        select account.id, account.participant_category,
                               coalesce(
                                 nullif(
                                   trim(account.self_trade_group_id),
                                   ''
                                 ),
                                 concat('ACCOUNT:', account.id)
                               ) as self_trade_group_id,
                               account.cash_balance,
                               portfolio.policy_version,
                               portfolio.base_stock_allocation_rate,
                               portfolio.max_stock_allocation_rate
                          from stock_institution_portfolio portfolio
                          join stock_account account
                            on account.id = portfolio.account_id
                          join stock_market_participant participant
                            on participant.id = portfolio.participant_id
                          join stock_market_participant_account mapping
                            on mapping.participant_id = participant.id
                           and mapping.account_id = account.id
                         where portfolio.status = 'ACTIVE'
                           and portfolio.execution_mode = 'LIVE'
                           and account.status = 'ACTIVE'
                           and account.participant_category =
                               'INSTITUTIONAL_INVESTOR'
                           and participant.status = 'ACTIVE'
                           and participant.participant_type =
                               'INSTITUTIONAL_INVESTOR'
                           and mapping.status = 'ACTIVE'
                           and mapping.account_role =
                               'INSTITUTIONAL_INVESTOR'
                           and mapping.effective_from <= :businessDate
                           and (
                             mapping.effective_to is null
                             or mapping.effective_to >= :businessDate
                           )
                         order by account.id
                         for update
                        """
                )
                .param("businessDate", sourceBusinessDate)
                .query(accountIdentityMapper())
                .list();
        int automaticCount = automaticAccountIds.size();
        int institutionCount = identities.size();
        if (automaticCount != expectations.autoParticipantCount()
                || institutionCount
                != expectations.institutionAccountCount()) {
            throw StockException.conflict(
                    "Role redistribution recipient count does not match the population and role contracts: "
                            + automaticCount + "/"
                            + institutionCount
            );
        }
        if (new LinkedHashSet<>(automaticAccountIds).size()
                != automaticAccountIds.size()) {
            throw StockException.conflict(
                    "Role redistribution automatic-participant accounts are duplicated"
            );
        }
        Set<Long> accountIds = identities.stream()
                .map(AccountIdentity::accountId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        if (accountIds.size() != identities.size()) {
            throw StockException.conflict(
                    "Role redistribution recipient accounts are duplicated"
            );
        }
        if (automaticAccountIds.stream().anyMatch(accountIds::contains)) {
            throw StockException.conflict(
                    "Role redistribution automatic and institutional accounts overlap"
            );
        }
        if (identities.stream().anyMatch(identity ->
                identity.policyVersion() <= 0L
                        || identity.baseStockAllocationRate() == null
                        || identity.maxStockAllocationRate() == null
                        || identity.baseStockAllocationRate().signum() < 0
                        || identity.maxStockAllocationRate().compareTo(
                                identity.baseStockAllocationRate()
                        ) < 0
                        || identity.maxStockAllocationRate().compareTo(
                                BigDecimal.ONE
                        ) > 0
        )) {
            throw StockException.conflict(
                    "Role redistribution institution allocation policy is invalid"
            );
        }
        Set<String> sourceGroups = sources.stream()
                .map(SourceLiquidityProvider::accountSelfTradeGroupId)
                .collect(Collectors.toSet());
        Set<String> recipientGroups = new LinkedHashSet<>();
        for (AccountIdentity identity : identities) {
            if (isBlank(identity.selfTradeGroupId())
                    || sourceGroups.contains(identity.selfTradeGroupId())
                    || !recipientGroups.add(
                            identity.selfTradeGroupId()
                    )) {
                throw StockException.conflict(
                        "Role redistribution recipient self-trade groups are invalid"
                );
            }
        }
        List<String> symbols = jdbcClient.sql(
                        """
                        select symbol
                          from stock_scaled_market_symbol_target
                         where contract_version = :contractVersion
                           and lifecycle_status = 'MATURE'
                         order by symbol
                        """
                )
                .param("contractVersion", contract.contractVersion())
                .query(String.class)
                .list();
        if (symbols.size() != contract.targetMatureSymbolCount()) {
            throw StockException.conflict(
                    "Role redistribution target symbol set is incomplete"
            );
        }
        if (accountIds.isEmpty()) {
            throw StockException.conflict(
                    "Role redistribution has no eligible recipient account"
            );
        }
        Long unsupportedHoldingCount =
                namedParameterJdbcTemplate.queryForObject(
                        """
                        select count(*)
                          from stock_holding holding
                         where holding.account_id in (:accountIds)
                           and holding.quantity > 0
                           and holding.symbol not in (:symbols)
                        """,
                        new MapSqlParameterSource()
                                .addValue("accountIds", accountIds)
                                .addValue("symbols", symbols),
                        Long.class
                );
        if (unsupportedHoldingCount == null
                || unsupportedHoldingCount != 0L) {
            throw StockException.conflict(
                    "Role redistribution recipients hold symbols outside the scaled-market contract"
            );
        }
        List<RecipientHolding> holdings =
                namedParameterJdbcTemplate.query(
                        """
                        select holding.account_id, holding.symbol,
                               holding.quantity,
                               holding.reserved_quantity,
                               holding.average_price,
                               target.target_reference_price,
                               price.current_price
                          from stock_holding holding
                          join stock_scaled_market_symbol_target target
                            on target.contract_version =
                               :contractVersion
                           and target.symbol = holding.symbol
                          join stock_price price
                            on price.symbol = holding.symbol
                         where holding.account_id in (:accountIds)
                           and holding.quantity > 0
                         order by holding.account_id, holding.symbol
                         for update
                        """,
                        new MapSqlParameterSource()
                                .addValue(
                                        "contractVersion",
                                        contract.contractVersion()
                                )
                                .addValue("accountIds", accountIds),
                        (rs, rowNum) -> new RecipientHolding(
                                rs.getLong("account_id"),
                                rs.getString("symbol"),
                                rs.getLong("quantity"),
                                rs.getLong("reserved_quantity"),
                                rs.getBigDecimal("average_price"),
                                rs.getBigDecimal(
                                        "target_reference_price"
                                ),
                                rs.getBigDecimal("current_price")
                        )
                );
        Map<String, BigDecimal> referencePriceBySymbol =
                sources.stream().collect(Collectors.toMap(
                        SourceLiquidityProvider::symbol,
                        SourceLiquidityProvider::referencePrice,
                        (left, right) -> {
                            throw new IllegalStateException(
                                    "Duplicate role redistribution source symbol"
                            );
                        },
                        LinkedHashMap::new
                ));
        if (!referencePriceBySymbol.keySet().equals(
                new LinkedHashSet<>(symbols)
        )) {
            throw StockException.conflict(
                    "Role redistribution source and target symbol sets differ"
            );
        }
        Map<Long, Map<String, RecipientHolding>> holdingByAccount =
                new LinkedHashMap<>();
        for (RecipientHolding holding : holdings) {
            if (holding.reservedQuantity() != 0L
                    || holding.referencePrice().compareTo(
                            holding.currentPrice()
                    ) != 0) {
                throw StockException.conflict(
                        "Role redistribution recipient holdings are reserved or use a stale price: "
                                + holding.accountId() + "/"
                                + holding.symbol()
                );
            }
            RecipientHolding replaced = holdingByAccount
                    .computeIfAbsent(
                            holding.accountId(),
                            ignored -> new LinkedHashMap<>()
                    )
                    .put(holding.symbol(), holding);
            if (replaced != null) {
                throw new IllegalStateException(
                        "Duplicate recipient holding row: "
                                + holding.accountId() + "/"
                                + holding.symbol()
                );
            }
        }
        List<RecipientSource> recipients = identities.stream()
                .map(identity -> {
                    Map<String, RecipientHolding> accountHoldings =
                            holdingByAccount.getOrDefault(
                                    identity.accountId(),
                                    Map.of()
                            );
                    List<RecipientHoldingSnapshot> holdingSnapshots =
                            symbols.stream().map(symbol -> {
                                RecipientHolding holding =
                                        accountHoldings.get(symbol);
                                long quantity = holding == null
                                        ? 0L
                                        : holding.quantity();
                                long reservedQuantity = holding == null
                                        ? 0L
                                        : holding.reservedQuantity();
                                BigDecimal averagePrice = holding == null
                                        ? ZERO_MONEY
                                        : money(holding.averagePrice());
                                BigDecimal referencePrice =
                                        referencePriceBySymbol.get(symbol);
                                return new RecipientHoldingSnapshot(
                                        symbol,
                                        quantity,
                                        reservedQuantity,
                                        averagePrice,
                                        referencePrice,
                                        money(referencePrice.multiply(
                                                BigDecimal.valueOf(
                                                        quantity
                                                )
                                        ))
                                );
                            }).toList();
                    BigDecimal holdingValue = sum(
                            holdingSnapshots,
                            RecipientHoldingSnapshot::sourceMarketValue
                    );
                    BigDecimal cash = money(identity.cash());
                    return new RecipientSource(
                            identity.accountId(),
                            identity.participantCategory(),
                            identity.selfTradeGroupId(),
                            identity.policyVersion(),
                            identity.baseStockAllocationRate(),
                            identity.maxStockAllocationRate(),
                            cash,
                            holdingValue,
                            money(cash.add(holdingValue)),
                            holdingSnapshots
                    );
                })
                .toList();
        if (recipients.stream().anyMatch(
                recipient -> recipient.aum().signum() <= 0
        )) {
            throw StockException.conflict(
                    "Every enabled redistribution recipient must have positive AUM"
            );
        }
        return recipients;
    }

    private org.springframework.jdbc.core.RowMapper<AccountIdentity>
    accountIdentityMapper() {
        return (rs, rowNum) -> new AccountIdentity(
                rs.getLong("id"),
                rs.getString("participant_category"),
                rs.getString("self_trade_group_id"),
                money(rs.getBigDecimal("cash_balance")),
                rs.getLong("policy_version"),
                rs.getBigDecimal("base_stock_allocation_rate"),
                rs.getBigDecimal("max_stock_allocation_rate")
        );
    }

    private void requireNoOpenOrders(
            List<SourceLiquidityProvider> sources,
            List<RecipientSource> recipients,
            long contractVersion
    ) {
        Set<Long> accountIds = new LinkedHashSet<>();
        sources.forEach(source -> accountIds.add(source.accountId()));
        recipients.forEach(recipient ->
                accountIds.add(recipient.accountId())
        );
        List<String> symbols = sources.stream()
                .map(SourceLiquidityProvider::symbol)
                .toList();
        Long openOrderCount = namedParameterJdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_order
                 where account_id in (:accountIds)
                   and symbol in (:symbols)
                   and status in ('PENDING', 'PARTIALLY_FILLED')
                   and quantity > filled_quantity
                """,
                new MapSqlParameterSource()
                        .addValue("accountIds", accountIds)
                        .addValue("symbols", symbols),
                Long.class
        );
        long openDistributionCount = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_liquidity_distribution_plan
                         where contract_version = :contractVersion
                           and status in ('DRAFT', 'SCHEDULED', 'ACTIVE')
                        """
                )
                .param("contractVersion", contractVersion)
                .query(Long.class)
                .single();
        if (openOrderCount == null
                || openOrderCount != 0L
                || openDistributionCount != 0L) {
            throw StockException.conflict(
                    "Role redistribution requires an empty target order set and no open liquidity distribution"
            );
        }
    }

    private List<RecipientBudgetDraft> buildRecipientBudgets(
            List<RecipientSource> recipients,
            BigDecimal targetCashBuffer,
            BigDecimal targetTransferAmount,
            BigDecimal sourceCapitalCapacity
    ) {
        if (recipients.isEmpty()
                || recipients.stream().anyMatch(recipient ->
                !INSTITUTIONAL_INVESTOR.equals(
                        recipient.participantCategory()
                ))) {
            throw StockException.conflict(
                    "Role redistribution inventory may only be acquired by institutional portfolios"
            );
        }
        List<WeightedKey> aumWeights = recipients.stream()
                .map(recipient -> new WeightedKey(
                        recipient.accountId(),
                        recipient.aum()
                ))
                .toList();
        BigDecimal totalAum = sum(
                recipients,
                RecipientSource::aum
        );
        BigDecimal totalCash = sum(
                recipients,
                RecipientSource::cash
        );
        BigDecimal totalHoldingValue = sum(
                recipients,
                RecipientSource::holdingValue
        );
        BigDecimal targetFinalStockValue = money(
                totalHoldingValue.add(targetTransferAmount)
        );
        BigDecimal theoreticalMinimumCapital = money(
                targetTransferAmount
                        .add(targetCashBuffer)
                        .subtract(totalCash)
                        .max(ZERO_MONEY)
        );
        if (sourceCapitalCapacity.compareTo(
                theoreticalMinimumCapital
        ) < 0) {
            throw StockException.conflict(
                    "Liquidity-provider capital cannot fund institutional acquisition and both cash buffers"
            );
        }

        BigDecimal weightedBaseRate = recipients.stream()
                .map(recipient -> recipient.aum().multiply(
                        recipient.baseStockAllocationRate()
                ))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(totalAum, 18, RoundingMode.HALF_UP);
        BigDecimal weightedMaxRate = recipients.stream()
                .map(recipient -> recipient.aum().multiply(
                        recipient.maxStockAllocationRate()
                ))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(totalAum, 18, RoundingMode.HALF_UP);
        if (weightedBaseRate.signum() <= 0
                || weightedMaxRate.compareTo(weightedBaseRate) < 0) {
            throw StockException.conflict(
                    "Institutional portfolio allocation range cannot absorb role inventory"
            );
        }

        BigDecimal baseTargetAum = targetFinalStockValue.divide(
                weightedBaseRate,
                2,
                RoundingMode.CEILING
        );
        BigDecimal baseTargetCapital = money(
                baseTargetAum.subtract(totalAum).max(ZERO_MONEY)
        );
        BigDecimal plannedCapital;
        BigDecimal allocationProgress;
        if (baseTargetCapital.compareTo(sourceCapitalCapacity) <= 0) {
            plannedCapital = baseTargetCapital.max(
                    theoreticalMinimumCapital
            );
            allocationProgress = BigDecimal.ZERO;
        } else {
            plannedCapital = sourceCapitalCapacity;
            BigDecimal finalAum = money(totalAum.add(plannedCapital));
            BigDecimal requiredRate = targetFinalStockValue.divide(
                    finalAum,
                    18,
                    RoundingMode.HALF_UP
            );
            if (requiredRate.compareTo(weightedMaxRate) > 0) {
                throw StockException.conflict(
                        "Institutional maximum stock-allocation rates cannot absorb LP excess inventory"
                );
            }
            BigDecimal allocationRange = weightedMaxRate.subtract(
                    weightedBaseRate
            );
            if (requiredRate.compareTo(weightedBaseRate) <= 0) {
                allocationProgress = BigDecimal.ZERO;
            } else if (allocationRange.signum() <= 0) {
                throw StockException.conflict(
                        "Institutional stock-allocation range has no remaining capacity"
                );
            } else {
                allocationProgress = requiredRate.subtract(
                        weightedBaseRate
                ).divide(
                        allocationRange,
                        18,
                        RoundingMode.HALF_UP
                );
            }
            if (allocationProgress.signum() < 0
                    || allocationProgress.compareTo(
                            BigDecimal.ONE
                    ) > 0) {
                throw StockException.conflict(
                        "Institutional stock-allocation interpolation is outside its policy range"
                );
            }
        }

        Map<Long, RankedMoney> capitalByAccount = allocateMoney(
                plannedCapital,
                aumWeights
        );
        Map<Long, RankedMoney> bufferByAccount =
                allocateMoney(targetCashBuffer, aumWeights);
        BigDecimal progress = allocationProgress;
        List<WeightedKey> purchaseGapWeights = recipients.stream()
                .map(recipient -> {
                    BigDecimal finalAum = money(
                            recipient.aum().add(
                                    capitalByAccount.get(
                                            recipient.accountId()
                                    ).amount()
                            )
                    );
                    BigDecimal targetRate = recipient
                            .baseStockAllocationRate()
                            .add(progress.multiply(
                                    recipient.maxStockAllocationRate()
                                            .subtract(
                                                    recipient
                                                            .baseStockAllocationRate()
                                            )
                            ));
                    BigDecimal purchaseGap = money(
                            finalAum.multiply(targetRate)
                                    .subtract(recipient.holdingValue())
                                    .max(ZERO_MONEY)
                    );
                    return new WeightedKey(
                            recipient.accountId(),
                            purchaseGap
                    );
                })
                .toList();
        Map<Long, RankedMoney> purchaseAllocation = allocateMoney(
                targetTransferAmount,
                purchaseGapWeights
        );
        List<RecipientBudgetDraft> drafts = new ArrayList<>();
        for (RecipientSource recipient : recipients) {
            RankedMoney buffer = bufferByAccount.get(
                    recipient.accountId()
            );
            RankedMoney allocation = purchaseAllocation.get(
                    recipient.accountId()
            );
            BigDecimal purchaseBudget = allocation.amount();
            BigDecimal availableOpeningCash = money(
                    recipient.cash()
                            .subtract(buffer.amount())
                            .max(ZERO_MONEY)
            );
            BigDecimal baseSpendable = availableOpeningCash.min(
                    purchaseBudget
            );
            BigDecimal additionalBudget = money(
                    purchaseBudget.subtract(baseSpendable)
            );
            drafts.add(new RecipientBudgetDraft(
                    recipient,
                    divide(
                            recipient.aum(),
                            totalAum,
                            12
                    ),
                    buffer.amount(),
                    baseSpendable,
                    additionalBudget,
                    purchaseBudget,
                    capitalByAccount.get(
                            recipient.accountId()
                    ).amount(),
                    buffer.rank(),
                    allocation.rank()
            ));
        }
        BigDecimal plannedPurchase = sum(
                drafts,
                RecipientBudgetDraft::targetPurchaseBudget
        );
        if (plannedPurchase.compareTo(targetTransferAmount) != 0) {
            throw new IllegalStateException(
                    "Role redistribution purchase budgets do not reconcile"
            );
        }
        BigDecimal draftedCapital = sum(
                drafts,
                RecipientBudgetDraft::targetCapitalTransfer
        );
        if (draftedCapital.compareTo(plannedCapital) != 0) {
            throw new IllegalStateException(
                    "Role redistribution institutional capital does not reconcile"
            );
        }
        return drafts;
    }

    private List<AllocationPlan> buildAllocationPlans(
            List<SourceLiquidityProvider> sources,
            List<RecipientBudgetDraft> recipients
    ) {
        List<WeightedKey> purchaseWeights = recipients.stream()
                .map(recipient -> new WeightedKey(
                        recipient.source().accountId(),
                        recipient.targetPurchaseBudget()
                ))
                .toList();
        List<AllocationPlan> allocations = new ArrayList<>();
        for (SourceLiquidityProvider source : sources) {
            if (source.transferQuantity() == 0L) {
                continue;
            }
            Map<Long, RankedQuantity> quantityByAccount =
                    allocateQuantity(
                            source.transferQuantity(),
                            purchaseWeights
                    );
            for (RecipientBudgetDraft recipient : recipients) {
                RankedQuantity quantity = quantityByAccount.get(
                        recipient.source().accountId()
                );
                if (quantity.quantity() == 0L) {
                    continue;
                }
                allocations.add(new AllocationPlan(
                        source.symbol(),
                        recipient.source().accountId(),
                        quantity.quantity(),
                        source.referencePrice(),
                        money(source.referencePrice().multiply(
                                BigDecimal.valueOf(
                                        quantity.quantity()
                                )
                        )),
                        quantity.rank()
                ));
            }
        }
        return allocations.stream()
                .sorted(Comparator
                        .comparing(AllocationPlan::symbol)
                        .thenComparingLong(
                                AllocationPlan::targetAccountId
                        ))
                .toList();
    }

    private List<RecipientPlan> finalizeRecipientPlans(
            List<RecipientBudgetDraft> drafts,
            List<AllocationPlan> allocations
    ) {
        Map<Long, BigDecimal> amountByAccount =
                new LinkedHashMap<>();
        allocations.forEach(allocation -> amountByAccount.merge(
                allocation.targetAccountId(),
                allocation.targetAmount(),
                BigDecimal::add
        ));
        return drafts.stream()
                .map(draft -> {
                    BigDecimal purchaseAmount = money(
                            amountByAccount.getOrDefault(
                                    draft.source().accountId(),
                                    ZERO_MONEY
                            )
                    );
                    BigDecimal capitalTransfer =
                            draft.targetCapitalTransfer();
                    BigDecimal finalCash = money(
                            draft.source().cash()
                                    .add(capitalTransfer)
                                    .subtract(purchaseAmount)
                    );
                    BigDecimal finalAum = money(
                            draft.source().aum().add(capitalTransfer)
                    );
                    BigDecimal finalStockMarketValue = money(
                            draft.source().holdingValue().add(
                                    purchaseAmount
                            )
                    );
                    BigDecimal finalStockAllocationRate = divide(
                            finalStockMarketValue,
                            finalAum,
                            12
                    );
                    if (finalCash.compareTo(
                            draft.targetCashBuffer()
                    ) < 0) {
                        throw new IllegalStateException(
                            "Role redistribution recipient cash buffer is underfunded"
                        );
                    }
                    if (finalStockAllocationRate.compareTo(
                            draft.source().maxStockAllocationRate()
                    ) > 0) {
                        throw StockException.conflict(
                                "Institutional role inventory exceeds the portfolio maximum stock-allocation rate: "
                                        + draft.source().accountId()
                        );
                    }
                    return new RecipientPlan(
                            draft.source(),
                            draft.allocationWeight(),
                            draft.targetCashBuffer(),
                            draft.baseSpendableCash(),
                            draft.additionalPurchaseBudget(),
                            draft.targetPurchaseBudget(),
                            purchaseAmount,
                            capitalTransfer,
                            finalCash,
                            finalAum,
                            finalStockMarketValue,
                            finalStockAllocationRate,
                            draft.bufferRemainderRank(),
                            draft.purchaseRemainderRank()
                    );
                })
                .toList();
    }

    private List<SourcePlan> buildSourcePlans(
            List<SourceLiquidityProvider> sources,
            BigDecimal plannedCapitalTransfer
    ) {
        Map<Long, RankedMoney> withdrawalByAccount = allocateMoney(
                plannedCapitalTransfer,
                sources.stream()
                        .map(source -> new WeightedKey(
                                source.accountId(),
                                source.openingCash()
                        ))
                        .toList()
        );
        return sources.stream()
                .map(source -> {
                    RankedMoney withdrawal = withdrawalByAccount.get(
                            source.accountId()
                    );
                    BigDecimal targetCash = money(
                            source.openingCash()
                                    .subtract(withdrawal.amount())
                    );
                    if (targetCash.signum() < 0) {
                        throw StockException.conflict(
                                "Liquidity-provider source cash would become negative: "
                                        + source.symbol()
                        );
                    }
                    return new SourcePlan(
                            source,
                            withdrawal.amount(),
                            targetCash,
                            withdrawal.rank()
                    );
                })
                .toList();
    }

    private long insertPlan(
            Contract contract,
            RoleCapacityPlan rolePlan,
            LocalDate sourceBusinessDate,
            long sourceStateVersion,
            BigDecimal targetCashBuffer,
            long targetTransferQuantity,
            BigDecimal targetTransferAmount,
            List<SourcePlan> sourcePlans,
            BigDecimal sourceOpeningCash,
            List<RecipientSource> recipients,
            BigDecimal recipientOpeningCash,
            BigDecimal recipientOpeningAum,
            BigDecimal theoreticalMinimumCapitalTransfer,
            BigDecimal plannedCapitalTransfer,
            BigDecimal capitalRoundingExcess,
            String reason,
            String actor,
            LocalDateTime createdAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        int updated = jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    insert into stock_scaled_market_role_redistribution_plan(
                        contract_version, role_capacity_plan_id,
                        status, open_slot, source_business_date,
                        source_state_version, target_cash_buffer,
                        target_transfer_quantity, target_transfer_amount,
                        source_lp_account_count,
                        source_lp_opening_cash,
                        source_lp_capital_withdrawal,
                        recipient_account_count,
                        recipient_opening_cash, recipient_opening_aum,
                        theoretical_minimum_capital_transfer,
                        planned_capital_transfer,
                        capital_rounding_excess,
                        effective_business_date, state_reason,
                        change_reason, created_by, created_at,
                        scheduled_by, scheduled_at, activated_at,
                        completed_at, failed_at, failure_message,
                        updated_at
                    ) values (
                        ?, ?, 'DRAFT', 1, ?, ?, ?, ?, ?, ?, ?, ?,
                        ?, ?, ?, ?, ?, ?, null, 'DRAFT_CREATED',
                        ?, ?, ?, null, null, null, null, null, null, ?
                    )
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            int index = 1;
            statement.setLong(index++, contract.contractVersion());
            statement.setLong(index++, rolePlan.planId());
            statement.setObject(index++, sourceBusinessDate);
            statement.setLong(index++, sourceStateVersion);
            statement.setBigDecimal(index++, targetCashBuffer);
            statement.setLong(index++, targetTransferQuantity);
            statement.setBigDecimal(index++, targetTransferAmount);
            statement.setInt(index++, sourcePlans.size());
            statement.setBigDecimal(index++, sourceOpeningCash);
            statement.setBigDecimal(
                    index++,
                    plannedCapitalTransfer
            );
            statement.setInt(index++, recipients.size());
            statement.setBigDecimal(index++, recipientOpeningCash);
            statement.setBigDecimal(index++, recipientOpeningAum);
            statement.setBigDecimal(
                    index++,
                    theoreticalMinimumCapitalTransfer
            );
            statement.setBigDecimal(
                    index++,
                    plannedCapitalTransfer
            );
            statement.setBigDecimal(index++, capitalRoundingExcess);
            statement.setString(index++, reason);
            statement.setString(index++, actor);
            statement.setObject(index++, createdAt);
            statement.setObject(index, createdAt);
            return statement;
        }, keyHolder);
        if (updated != 1 || keyHolder.getKey() == null) {
            throw new IllegalStateException(
                    "Role redistribution plan insert did not return one key"
            );
        }
        return keyHolder.getKey().longValue();
    }

    private void insertSymbolPlans(
            long planId,
            List<SourcePlan> sources,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_role_redistribution_symbol_plan(
                    plan_id, symbol, source_lp_account_id,
                    source_lp_participant_id, source_lp_mandate_id,
                    source_lp_policy_version,
                    source_lp_self_trade_group_id,
                    source_holding_quantity, source_reserved_quantity,
                    target_inventory_quantity,
                    target_inventory_band_quantity,
                    target_final_quantity, target_transfer_quantity,
                    reference_price, target_transfer_amount,
                    source_opening_cash, source_capital_withdrawal,
                    source_target_cash, capital_remainder_rank,
                    created_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    ?, ?, ?
                )
                """,
                sources,
                INSERT_BATCH_SIZE,
                (statement, source) -> {
                    SourceLiquidityProvider item = source.source();
                    statement.setLong(1, planId);
                    statement.setString(2, item.symbol());
                    statement.setLong(3, item.accountId());
                    statement.setLong(4, item.participantId());
                    statement.setLong(5, item.mandateId());
                    statement.setLong(6, item.policyVersion());
                    statement.setString(
                            7,
                            item.accountSelfTradeGroupId()
                    );
                    statement.setLong(
                            8,
                            item.sourceHoldingQuantity()
                    );
                    statement.setLong(
                            9,
                            item.sourceReservedQuantity()
                    );
                    statement.setLong(
                            10,
                            item.targetInventoryQuantity()
                    );
                    statement.setLong(
                            11,
                            item.targetInventoryBandQuantity()
                    );
                    statement.setLong(12, item.targetFinalQuantity());
                    statement.setLong(13, item.transferQuantity());
                    statement.setBigDecimal(
                            14,
                            item.referencePrice()
                    );
                    statement.setBigDecimal(
                            15,
                            item.transferAmount()
                    );
                    statement.setBigDecimal(16, source.openingCash());
                    statement.setBigDecimal(
                            17,
                            source.capitalWithdrawal()
                    );
                    statement.setBigDecimal(18, source.targetCash());
                    statement.setLong(19, source.remainderRank());
                    statement.setObject(20, createdAt);
                }
        );
        requireBatchCount(counts, sources.size(), "source symbol");
    }

    private void insertRecipientPlans(
            long planId,
            List<RecipientPlan> recipients,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_role_redistribution_recipient_plan(
                    plan_id, account_id, participant_category,
                    source_self_trade_group_id,
                    source_institution_policy_version,
                    source_base_stock_allocation_rate,
                    source_max_stock_allocation_rate,
                    source_cash,
                    source_holding_market_value, source_aum,
                    allocation_weight, target_cash_buffer,
                    base_spendable_cash, additional_purchase_budget,
                    target_purchase_budget, target_purchase_amount,
                    target_capital_transfer, target_final_cash,
                    target_final_aum,
                    target_final_stock_market_value,
                    target_final_stock_allocation_rate,
                    buffer_remainder_rank, purchase_remainder_rank,
                    created_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?, ?, ?
                )
                """,
                recipients,
                INSERT_BATCH_SIZE,
                (statement, recipient) -> {
                    statement.setLong(1, planId);
                    statement.setLong(
                            2,
                            recipient.source().accountId()
                    );
                    statement.setString(
                            3,
                            recipient.source().participantCategory()
                    );
                    statement.setString(
                            4,
                            recipient.source().selfTradeGroupId()
                    );
                    statement.setLong(
                            5,
                            recipient.source().policyVersion()
                    );
                    statement.setBigDecimal(
                            6,
                            recipient.source()
                                    .baseStockAllocationRate()
                    );
                    statement.setBigDecimal(
                            7,
                            recipient.source()
                                    .maxStockAllocationRate()
                    );
                    statement.setBigDecimal(
                            8,
                            recipient.source().cash()
                    );
                    statement.setBigDecimal(
                            9,
                            recipient.source().holdingValue()
                    );
                    statement.setBigDecimal(
                            10,
                            recipient.source().aum()
                    );
                    statement.setBigDecimal(
                            11,
                            recipient.allocationWeight()
                    );
                    statement.setBigDecimal(
                            12,
                            recipient.targetCashBuffer()
                    );
                    statement.setBigDecimal(
                            13,
                            recipient.baseSpendableCash()
                    );
                    statement.setBigDecimal(
                            14,
                            recipient.additionalPurchaseBudget()
                    );
                    statement.setBigDecimal(
                            15,
                            recipient.targetPurchaseBudget()
                    );
                    statement.setBigDecimal(
                            16,
                            recipient.targetPurchaseAmount()
                    );
                    statement.setBigDecimal(
                            17,
                            recipient.targetCapitalTransfer()
                    );
                    statement.setBigDecimal(
                            18,
                            recipient.targetFinalCash()
                    );
                    statement.setBigDecimal(
                            19,
                            recipient.targetFinalAum()
                    );
                    statement.setBigDecimal(
                            20,
                            recipient.targetFinalStockMarketValue()
                    );
                    statement.setBigDecimal(
                            21,
                            recipient.targetFinalStockAllocationRate()
                    );
                    statement.setLong(
                            22,
                            recipient.bufferRemainderRank()
                    );
                    statement.setLong(
                            23,
                            recipient.purchaseRemainderRank()
                    );
                    statement.setObject(24, createdAt);
                }
        );
        requireBatchCount(counts, recipients.size(), "recipient");
    }

    private void insertRecipientHoldingPlans(
            long planId,
            List<RecipientSource> recipients,
            LocalDateTime createdAt
    ) {
        List<RecipientHoldingPlan> holdings = recipients.stream()
                .flatMap(recipient -> recipient.holdings().stream()
                        .map(holding -> new RecipientHoldingPlan(
                                recipient.accountId(),
                                holding
                        )))
                .toList();
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_role_redistribution_recipient_holding_plan(
                    plan_id, account_id, symbol,
                    source_quantity, source_reserved_quantity,
                    source_average_price, reference_price,
                    source_market_value, created_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                holdings,
                INSERT_BATCH_SIZE,
                (statement, holdingPlan) -> {
                    RecipientHoldingSnapshot holding =
                            holdingPlan.holding();
                    statement.setLong(1, planId);
                    statement.setLong(
                            2,
                            holdingPlan.accountId()
                    );
                    statement.setString(3, holding.symbol());
                    statement.setLong(4, holding.quantity());
                    statement.setLong(
                            5,
                            holding.reservedQuantity()
                    );
                    statement.setBigDecimal(
                            6,
                            holding.averagePrice()
                    );
                    statement.setBigDecimal(
                            7,
                            holding.referencePrice()
                    );
                    statement.setBigDecimal(
                            8,
                            holding.sourceMarketValue()
                    );
                    statement.setObject(9, createdAt);
                }
        );
        requireBatchCount(
                counts,
                holdings.size(),
                "recipient holding"
        );
    }

    private void insertAllocationPlans(
            long planId,
            List<AllocationPlan> allocations,
            LocalDateTime createdAt
    ) {
        int[][] counts = jdbcTemplate.batchUpdate(
                """
                insert into stock_scaled_market_role_redistribution_allocation_plan(
                    plan_id, symbol, target_account_id,
                    target_quantity, reference_price, target_amount,
                    remainder_rank, created_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                allocations,
                INSERT_BATCH_SIZE,
                (statement, allocation) -> {
                    statement.setLong(1, planId);
                    statement.setString(2, allocation.symbol());
                    statement.setLong(
                            3,
                            allocation.targetAccountId()
                    );
                    statement.setLong(
                            4,
                            allocation.targetQuantity()
                    );
                    statement.setBigDecimal(
                            5,
                            allocation.referencePrice()
                    );
                    statement.setBigDecimal(
                            6,
                            allocation.targetAmount()
                    );
                    statement.setLong(7, allocation.remainderRank());
                    statement.setObject(8, createdAt);
                }
        );
        requireBatchCount(counts, allocations.size(), "allocation");
    }

    private void requirePersistedReconciliation(long planId) {
        PersistedReconciliation reconciliation = jdbcClient.sql(
                        """
                        select plan.target_transfer_quantity,
                               plan.target_transfer_amount,
                               plan.source_lp_account_count,
                               plan.source_lp_opening_cash,
                               plan.source_lp_capital_withdrawal,
                               plan.recipient_account_count,
                               plan.recipient_opening_cash,
                               plan.recipient_opening_aum,
                               plan.target_cash_buffer,
                               plan.planned_capital_transfer,
                               (
                                 select coalesce(
                                          sum(target_transfer_quantity),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_symbol_plan
                                  where plan_id = plan.plan_id
                               ) as symbol_transfer_quantity,
                               (
                                 select coalesce(
                                          sum(target_transfer_amount),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_symbol_plan
                                  where plan_id = plan.plan_id
                               ) as symbol_transfer_amount,
                               (
                                 select count(*)
                                   from stock_scaled_market_role_redistribution_symbol_plan
                                  where plan_id = plan.plan_id
                               ) as symbol_count,
                               (
                                 select coalesce(
                                          sum(source_opening_cash),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_symbol_plan
                                  where plan_id = plan.plan_id
                               ) as symbol_opening_cash,
                               (
                                 select coalesce(
                                          sum(source_capital_withdrawal),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_symbol_plan
                                  where plan_id = plan.plan_id
                               ) as symbol_capital_withdrawal,
                               (
                                 select count(*)
                                   from stock_scaled_market_role_redistribution_recipient_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_count,
                               (
                                 select coalesce(sum(source_cash), 0)
                                   from stock_scaled_market_role_redistribution_recipient_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_source_cash,
                               (
                                 select coalesce(sum(source_aum), 0)
                                   from stock_scaled_market_role_redistribution_recipient_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_source_aum,
                               (
                                 select coalesce(
                                          sum(source_holding_market_value),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_recipient_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_source_holding_value,
                               (
                                 select coalesce(
                                          sum(target_cash_buffer),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_recipient_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_cash_buffer,
                               (
                                 select coalesce(
                                          sum(target_purchase_amount),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_recipient_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_purchase_amount,
                               (
                                 select coalesce(
                                          sum(target_capital_transfer),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_recipient_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_capital_transfer,
                               (
                                 select count(*)
                                   from stock_scaled_market_role_redistribution_recipient_holding_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_holding_count,
                               (
                                 select count(distinct account_id)
                                   from stock_scaled_market_role_redistribution_recipient_holding_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_holding_account_count,
                               (
                                 select count(distinct symbol)
                                   from stock_scaled_market_role_redistribution_recipient_holding_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_holding_symbol_count,
                               (
                                 select coalesce(
                                          sum(source_market_value),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_recipient_holding_plan
                                  where plan_id = plan.plan_id
                               ) as recipient_holding_market_value,
                               (
                                 select coalesce(
                                          sum(target_quantity),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_allocation_plan
                                  where plan_id = plan.plan_id
                               ) as allocation_quantity,
                               (
                                 select coalesce(
                                          sum(target_amount),
                                          0
                                        )
                                   from stock_scaled_market_role_redistribution_allocation_plan
                                  where plan_id = plan.plan_id
                               ) as allocation_amount
                          from stock_scaled_market_role_redistribution_plan plan
                         where plan.plan_id = :planId
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new PersistedReconciliation(
                        rs.getLong("target_transfer_quantity"),
                        rs.getBigDecimal("target_transfer_amount"),
                        rs.getInt("source_lp_account_count"),
                        rs.getBigDecimal("source_lp_opening_cash"),
                        rs.getBigDecimal(
                                "source_lp_capital_withdrawal"
                        ),
                        rs.getInt("recipient_account_count"),
                        rs.getBigDecimal("recipient_opening_cash"),
                        rs.getBigDecimal("recipient_opening_aum"),
                        rs.getBigDecimal("target_cash_buffer"),
                        rs.getBigDecimal("planned_capital_transfer"),
                        rs.getLong("symbol_transfer_quantity"),
                        rs.getBigDecimal("symbol_transfer_amount"),
                        rs.getInt("symbol_count"),
                        rs.getBigDecimal("symbol_opening_cash"),
                        rs.getBigDecimal(
                                "symbol_capital_withdrawal"
                        ),
                        rs.getInt("recipient_count"),
                        rs.getBigDecimal("recipient_source_cash"),
                        rs.getBigDecimal("recipient_source_aum"),
                        rs.getBigDecimal(
                                "recipient_source_holding_value"
                        ),
                        rs.getBigDecimal("recipient_cash_buffer"),
                        rs.getBigDecimal(
                                "recipient_purchase_amount"
                        ),
                        rs.getBigDecimal(
                                "recipient_capital_transfer"
                        ),
                        rs.getLong("recipient_holding_count"),
                        rs.getInt(
                                "recipient_holding_account_count"
                        ),
                        rs.getInt(
                                "recipient_holding_symbol_count"
                        ),
                        rs.getBigDecimal(
                                "recipient_holding_market_value"
                        ),
                        rs.getLong("allocation_quantity"),
                        rs.getBigDecimal("allocation_amount")
                ))
                .single();
        if (reconciliation.targetTransferQuantity()
                != reconciliation.symbolTransferQuantity()
                || reconciliation.targetTransferQuantity()
                != reconciliation.allocationQuantity()
                || reconciliation.targetTransferAmount().compareTo(
                        reconciliation.symbolTransferAmount()
                ) != 0
                || reconciliation.targetTransferAmount().compareTo(
                        reconciliation.recipientPurchaseAmount()
                ) != 0
                || reconciliation.targetTransferAmount().compareTo(
                        reconciliation.allocationAmount()
                ) != 0
                || reconciliation.sourceLpAccountCount()
                != reconciliation.symbolCount()
                || reconciliation.sourceLpOpeningCash().compareTo(
                        reconciliation.symbolOpeningCash()
                ) != 0
                || reconciliation.sourceLpCapitalWithdrawal().compareTo(
                        reconciliation.symbolCapitalWithdrawal()
                ) != 0
                || reconciliation.recipientAccountCount()
                != reconciliation.recipientCount()
                || reconciliation.recipientOpeningCash().compareTo(
                        reconciliation.recipientSourceCash()
                ) != 0
                || reconciliation.recipientOpeningAum().compareTo(
                        reconciliation.recipientSourceAum()
                ) != 0
                || reconciliation.recipientSourceAum().compareTo(
                        reconciliation.recipientSourceCash().add(
                                reconciliation
                                        .recipientSourceHoldingValue()
                        )
                ) != 0
                || reconciliation.recipientHoldingCount()
                != Math.multiplyExact(
                        (long) reconciliation.recipientCount(),
                        reconciliation.symbolCount()
                )
                || reconciliation.recipientHoldingAccountCount()
                != reconciliation.recipientCount()
                || reconciliation.recipientHoldingSymbolCount()
                != reconciliation.symbolCount()
                || reconciliation.recipientSourceHoldingValue().compareTo(
                        reconciliation
                                .recipientHoldingMarketValue()
                ) != 0
                || reconciliation.targetCashBuffer().compareTo(
                        reconciliation.recipientCashBuffer()
                ) != 0
                || reconciliation.plannedCapitalTransfer().compareTo(
                        reconciliation.recipientCapitalTransfer()
                ) != 0) {
            throw new IllegalStateException(
                    "Persisted role redistribution plan does not reconcile"
            );
        }
    }

    private void requireNoOpenPlan() {
        long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_role_redistribution_plan
                         where status in ('DRAFT', 'SCHEDULED', 'ACTIVE')
                        """
                )
                .query(Long.class)
                .single();
        if (count != 0L) {
            throw StockException.conflict(
                    "Complete the current role redistribution plan before creating another"
            );
        }
    }

    private Map<Long, RankedMoney> allocateMoney(
            BigDecimal targetAmount,
            List<WeightedKey> weights
    ) {
        BigInteger targetCents = cents(targetAmount);
        if (weights.isEmpty()) {
            throw new IllegalStateException(
                    "Money allocation requires at least one target"
            );
        }
        BigInteger totalWeight = weights.stream()
                .map(WeightedKey::weight)
                .map(this::cents)
                .reduce(BigInteger.ZERO, BigInteger::add);
        if (totalWeight.signum() <= 0) {
            if (targetCents.signum() == 0) {
                Map<Long, RankedMoney> zero = new LinkedHashMap<>();
                weights.stream()
                        .sorted(Comparator.comparingLong(
                                WeightedKey::key
                        ))
                        .forEach(weight -> zero.put(
                                weight.key(),
                                new RankedMoney(
                                        ZERO_MONEY,
                                        zero.size() + 1L
                                )
                        ));
                return zero;
            }
            throw new IllegalStateException(
                    "Positive money allocation requires positive weights"
            );
        }
        List<MoneyAllocationDraft> drafts = weights.stream()
                .map(weight -> {
                    BigInteger[] quotientAndRemainder =
                            targetCents.multiply(
                                    cents(weight.weight())
                            ).divideAndRemainder(totalWeight);
                    return new MoneyAllocationDraft(
                            weight.key(),
                            quotientAndRemainder[0],
                            quotientAndRemainder[1]
                    );
                })
                .sorted(Comparator
                        .comparing(MoneyAllocationDraft::remainder)
                        .reversed()
                        .thenComparingLong(
                                MoneyAllocationDraft::key
                        ))
                .toList();
        BigInteger floorTotal = drafts.stream()
                .map(MoneyAllocationDraft::floorCents)
                .reduce(BigInteger.ZERO, BigInteger::add);
        int extraCentCount = targetCents
                .subtract(floorTotal)
                .intValueExact();
        if (extraCentCount < 0
                || extraCentCount > drafts.size()) {
            throw new IllegalStateException(
                    "Money allocation remainder is invalid"
            );
        }
        Map<Long, RankedMoney> result = new LinkedHashMap<>();
        for (int index = 0; index < drafts.size(); index++) {
            MoneyAllocationDraft draft = drafts.get(index);
            BigInteger allocated = draft.floorCents().add(
                    index < extraCentCount
                            ? BigInteger.ONE
                            : BigInteger.ZERO
            );
            result.put(
                    draft.key(),
                    new RankedMoney(
                            moneyFromCents(allocated),
                            index + 1L
                    )
            );
        }
        return result;
    }

    private Map<Long, RankedQuantity> allocateQuantity(
            long targetQuantity,
            List<WeightedKey> weights
    ) {
        if (targetQuantity < 0L || weights.isEmpty()) {
            throw new IllegalStateException(
                    "Quantity allocation input is invalid"
            );
        }
        BigInteger totalWeight = weights.stream()
                .map(WeightedKey::weight)
                .map(this::cents)
                .reduce(BigInteger.ZERO, BigInteger::add);
        if (totalWeight.signum() <= 0) {
            throw new IllegalStateException(
                    "Quantity allocation requires positive weights"
            );
        }
        BigInteger quantity = BigInteger.valueOf(targetQuantity);
        List<QuantityAllocationDraft> drafts = weights.stream()
                .map(weight -> {
                    BigInteger[] quotientAndRemainder =
                            quantity.multiply(
                                    cents(weight.weight())
                            ).divideAndRemainder(totalWeight);
                    return new QuantityAllocationDraft(
                            weight.key(),
                            quotientAndRemainder[0],
                            quotientAndRemainder[1]
                    );
                })
                .sorted(Comparator
                        .comparing(QuantityAllocationDraft::remainder)
                        .reversed()
                        .thenComparingLong(
                                QuantityAllocationDraft::key
                        ))
                .toList();
        BigInteger floorTotal = drafts.stream()
                .map(QuantityAllocationDraft::floorQuantity)
                .reduce(BigInteger.ZERO, BigInteger::add);
        int extraShareCount = quantity.subtract(
                floorTotal
        ).intValueExact();
        if (extraShareCount < 0
                || extraShareCount > drafts.size()) {
            throw new IllegalStateException(
                    "Quantity allocation remainder is invalid"
            );
        }
        Map<Long, RankedQuantity> result = new LinkedHashMap<>();
        for (int index = 0; index < drafts.size(); index++) {
            QuantityAllocationDraft draft = drafts.get(index);
            long allocated = draft.floorQuantity().add(
                    index < extraShareCount
                            ? BigInteger.ONE
                            : BigInteger.ZERO
            ).longValueExact();
            result.put(
                    draft.key(),
                    new RankedQuantity(allocated, index + 1L)
            );
        }
        return result;
    }

    private String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw StockException.badRequest(
                    "Role redistribution change reason is required"
            );
        }
        String normalized = reason.trim();
        if (normalized.length() > 500) {
            throw StockException.badRequest(
                    "Role redistribution change reason is too long"
            );
        }
        return normalized;
    }

    private String normalizeActor(String actor) {
        String normalized = actor == null ? "system" : actor.trim();
        if (normalized.isBlank() || normalized.length() > 64) {
            throw StockException.badRequest(
                    "Role redistribution actor is invalid"
            );
        }
        return normalized;
    }

    private BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private BigInteger cents(BigDecimal value) {
        return money(value).movePointRight(2).toBigIntegerExact();
    }

    private BigDecimal moneyFromCents(BigInteger cents) {
        return new BigDecimal(cents, 2);
    }

    private BigDecimal divide(
            BigDecimal numerator,
            BigDecimal denominator,
            int scale
    ) {
        if (denominator.signum() <= 0) {
            throw new IllegalArgumentException(
                    "Allocation denominator must be positive"
            );
        }
        return numerator.divide(
                denominator,
                scale,
                RoundingMode.HALF_UP
        );
    }

    private <T> BigDecimal sum(
            List<T> values,
            Function<T, BigDecimal> mapper
    ) {
        return money(values.stream()
                .map(mapper)
                .reduce(ZERO_MONEY, BigDecimal::add));
    }

    private void requireBatchCount(
            int[][] counts,
            int expected,
            String label
    ) {
        int actual = 0;
        for (int[] batch : counts) {
            for (int count : batch) {
                if (count == Statement.SUCCESS_NO_INFO || count == 1) {
                    actual++;
                }
            }
        }
        if (actual != expected) {
            throw new IllegalStateException(
                    "Role redistribution "
                            + label
                            + " batch count mismatch: "
                            + actual + "/" + expected
            );
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record Contract(
            long contractVersion,
            int targetMatureSymbolCount,
            BigDecimal targetDailyTurnoverUpper
    ) {
    }

    private record SchedulePlan(
            long planId,
            long contractVersion,
            long roleCapacityPlanId,
            LocalDate sourceBusinessDate,
            long sourceStateVersion
    ) {
    }

    private record RoleCapacityPlan(
            long planId,
            LocalDate sourceBusinessDate,
            long sourceStateVersion
    ) {
    }

    private record RecipientExpectations(
            int autoParticipantCount,
            int institutionAccountCount
    ) {
    }

    private record SourceLiquidityProvider(
            String symbol,
            long accountId,
            long participantId,
            long mandateId,
            long policyVersion,
            long sourceHoldingQuantity,
            long sourceReservedQuantity,
            long targetInventoryQuantity,
            long targetInventoryBandQuantity,
            long targetFinalQuantity,
            long transferQuantity,
            BigDecimal referencePrice,
            BigDecimal transferAmount,
            BigDecimal currentPrice,
            long currentHoldingQuantity,
            long currentReservedQuantity,
            BigDecimal openingCash,
            String accountSelfTradeGroupId,
            String participantSelfTradeGroupId
    ) {
    }

    private record AccountIdentity(
            long accountId,
            String participantCategory,
            String selfTradeGroupId,
            BigDecimal cash,
            long policyVersion,
            BigDecimal baseStockAllocationRate,
            BigDecimal maxStockAllocationRate
    ) {
    }

    private record RecipientHolding(
            long accountId,
            String symbol,
            long quantity,
            long reservedQuantity,
            BigDecimal averagePrice,
            BigDecimal referencePrice,
            BigDecimal currentPrice
    ) {
    }

    private record RecipientHoldingSnapshot(
            String symbol,
            long quantity,
            long reservedQuantity,
            BigDecimal averagePrice,
            BigDecimal referencePrice,
            BigDecimal sourceMarketValue
    ) {
    }

    private record RecipientSource(
            long accountId,
            String participantCategory,
            String selfTradeGroupId,
            long policyVersion,
            BigDecimal baseStockAllocationRate,
            BigDecimal maxStockAllocationRate,
            BigDecimal cash,
            BigDecimal holdingValue,
            BigDecimal aum,
            List<RecipientHoldingSnapshot> holdings
    ) {
    }

    private record RecipientHoldingPlan(
            long accountId,
            RecipientHoldingSnapshot holding
    ) {
    }

    private record PersistedSourceSnapshot(
            String symbol,
            long accountId,
            long participantId,
            long mandateId,
            long policyVersion,
            String selfTradeGroupId,
            long sourceHoldingQuantity,
            long sourceReservedQuantity,
            long targetInventoryQuantity,
            long targetInventoryBandQuantity,
            long targetFinalQuantity,
            long targetTransferQuantity,
            BigDecimal referencePrice,
            BigDecimal targetTransferAmount,
            BigDecimal sourceOpeningCash
    ) {
    }

    private record PersistedRecipientSnapshot(
            long accountId,
            String participantCategory,
            String selfTradeGroupId,
            long policyVersion,
            BigDecimal baseStockAllocationRate,
            BigDecimal maxStockAllocationRate,
            BigDecimal sourceCash,
            BigDecimal sourceHoldingMarketValue,
            BigDecimal sourceAum
    ) {
    }

    private record PersistedRecipientHoldingSnapshot(
            long accountId,
            String symbol,
            long sourceQuantity,
            long sourceReservedQuantity,
            BigDecimal sourceAveragePrice,
            BigDecimal referencePrice,
            BigDecimal sourceMarketValue
    ) {
    }

    private record RecipientHoldingKey(
            long accountId,
            String symbol
    ) {
    }

    private record RecipientBudgetDraft(
            RecipientSource source,
            BigDecimal allocationWeight,
            BigDecimal targetCashBuffer,
            BigDecimal baseSpendableCash,
            BigDecimal additionalPurchaseBudget,
            BigDecimal targetPurchaseBudget,
            BigDecimal targetCapitalTransfer,
            long bufferRemainderRank,
            long purchaseRemainderRank
    ) {
    }

    private record AllocationPlan(
            String symbol,
            long targetAccountId,
            long targetQuantity,
            BigDecimal referencePrice,
            BigDecimal targetAmount,
            long remainderRank
    ) {
    }

    private record RecipientPlan(
            RecipientSource source,
            BigDecimal allocationWeight,
            BigDecimal targetCashBuffer,
            BigDecimal baseSpendableCash,
            BigDecimal additionalPurchaseBudget,
            BigDecimal targetPurchaseBudget,
            BigDecimal targetPurchaseAmount,
            BigDecimal targetCapitalTransfer,
            BigDecimal targetFinalCash,
            BigDecimal targetFinalAum,
            BigDecimal targetFinalStockMarketValue,
            BigDecimal targetFinalStockAllocationRate,
            long bufferRemainderRank,
            long purchaseRemainderRank
    ) {
    }

    private record SourcePlan(
            SourceLiquidityProvider source,
            BigDecimal capitalWithdrawal,
            BigDecimal targetCash,
            long remainderRank
    ) {

        private BigDecimal openingCash() {
            return source.openingCash();
        }
    }

    private record WeightedKey(long key, BigDecimal weight) {
    }

    private record MoneyAllocationDraft(
            long key,
            BigInteger floorCents,
            BigInteger remainder
    ) {
    }

    private record QuantityAllocationDraft(
            long key,
            BigInteger floorQuantity,
            BigInteger remainder
    ) {
    }

    private record RankedMoney(BigDecimal amount, long rank) {
    }

    private record RankedQuantity(long quantity, long rank) {
    }

    private record CategoryCount(String category, int count) {
    }

    private record PlanRow(
            long planId,
            long contractVersion,
            long roleCapacityPlanId,
            String status,
            LocalDate sourceBusinessDate,
            long sourceStateVersion,
            BigDecimal targetCashBuffer,
            long targetTransferQuantity,
            BigDecimal targetTransferAmount,
            int sourceLpAccountCount,
            BigDecimal sourceLpOpeningCash,
            BigDecimal sourceLpCapitalWithdrawal,
            int recipientAccountCount,
            BigDecimal recipientOpeningCash,
            BigDecimal recipientOpeningAum,
            BigDecimal theoreticalMinimumCapitalTransfer,
            BigDecimal plannedCapitalTransfer,
            BigDecimal capitalRoundingExcess,
            LocalDate effectiveBusinessDate,
            String stateReason,
            String changeReason,
            String createdBy,
            LocalDateTime createdAt,
            String scheduledBy,
            LocalDateTime scheduledAt,
            LocalDateTime activatedAt,
            LocalDateTime completedAt,
            LocalDateTime failedAt,
            String failureMessage
    ) {
    }

    private record PersistedReconciliation(
            long targetTransferQuantity,
            BigDecimal targetTransferAmount,
            int sourceLpAccountCount,
            BigDecimal sourceLpOpeningCash,
            BigDecimal sourceLpCapitalWithdrawal,
            int recipientAccountCount,
            BigDecimal recipientOpeningCash,
            BigDecimal recipientOpeningAum,
            BigDecimal targetCashBuffer,
            BigDecimal plannedCapitalTransfer,
            long symbolTransferQuantity,
            BigDecimal symbolTransferAmount,
            int symbolCount,
            BigDecimal symbolOpeningCash,
            BigDecimal symbolCapitalWithdrawal,
            int recipientCount,
            BigDecimal recipientSourceCash,
            BigDecimal recipientSourceAum,
            BigDecimal recipientSourceHoldingValue,
            BigDecimal recipientCashBuffer,
            BigDecimal recipientPurchaseAmount,
            BigDecimal recipientCapitalTransfer,
            long recipientHoldingCount,
            int recipientHoldingAccountCount,
            int recipientHoldingSymbolCount,
            BigDecimal recipientHoldingMarketValue,
            long allocationQuantity,
            BigDecimal allocationAmount
    ) {
    }
}
