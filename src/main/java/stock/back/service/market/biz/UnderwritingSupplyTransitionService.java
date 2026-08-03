package stock.back.service.market.biz;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.UnderwritingSupplyActivationRequest;
import stock.back.service.market.vo.UnderwritingSupplySuspensionRequest;
import web.common.core.simulation.SimulationClockSnapshot;

@Service
public class UnderwritingSupplyTransitionService {

    static final String DISTRIBUTION_CHECKPOINT_PRESET =
            "DISTRIBUTED_TRADABLE_SHARE_CHECKPOINT_V1";
    static final List<BigDecimal> DISTRIBUTION_CHECKPOINTS = List.of(
            new BigDecimal("0.050000"),
            new BigDecimal("0.100000"),
            new BigDecimal("0.250000"),
            new BigDecimal("0.500000"),
            new BigDecimal("0.750000"),
            new BigDecimal("1.000000")
    );
    static final int DEFAULT_DURATION_DAYS = 20;

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;
    private final MarketRoleActivationDateService activationDateService;
    private final MarketRoleOrderCleanupService marketRoleOrderCleanupService;
    private final MarketReferenceVolumeResolver marketReferenceVolumeResolver;

    public UnderwritingSupplyTransitionService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard,
            MarketRoleActivationDateService activationDateService,
            MarketRoleOrderCleanupService marketRoleOrderCleanupService,
            MarketReferenceVolumeResolver marketReferenceVolumeResolver
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.objectMapper = objectMapper;
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
        this.activationDateService = activationDateService;
        this.marketRoleOrderCleanupService = marketRoleOrderCleanupService;
        this.marketReferenceVolumeResolver = marketReferenceVolumeResolver;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void activate(
            long contractId,
            UnderwritingSupplyActivationRequest request,
            String changedBy
    ) {
        requirePositiveContractId(contractId);
        LocalDate activeBusinessDate = marketLedgerFreezeGuard.acquireJdbcMutationPermit(
                "issue-underwriter scaled supply activation"
        );
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        LocalDate effectiveBusinessDate = activationDateService.resolveNextOpeningDate(
                clock,
                activeBusinessDate
        );

        ContractTarget target = lockContract(contractId);
        requireNoManualLiquidityDistributionPlan(target.symbol());
        if ("STABILIZING".equals(target.status())) {
            return;
        }
        if (!"ALLOCATED".equals(target.status())) {
            throw StockException.conflict(
                    "Issue-underwriter supply cannot activate from status " + target.status()
            );
        }
        requireSupplyMarketPrerequisites(target.symbol());
        RoleSnapshot role = lockRoleSnapshot(target, effectiveBusinessDate);
        validateDedicatedRole(role);
        validateSupplyReconciliation(target);
        if (role.openContractOrderCount() > 0L) {
            throw StockException.conflict(
                    "Issue-underwriter contract already has open orders; suspend and reconcile first"
            );
        }

        BigDecimal targetDistributedShareRate =
                normalizedTargetDistributedShareRate(
                        request,
                        target.currentTradableShares(),
                        role.holdingQuantity()
                );
        long requiredCheckpointQuantity = requiredCheckpointQuantity(
                target.currentTradableShares(),
                role.holdingQuantity(),
                targetDistributedShareRate
        );
        SupplyCapacity supplyCapacity = resolveSupplyCapacity(target);
        long availableQuantity = Math.max(
                0L,
                role.holdingQuantity() - role.reservedQuantity()
        );
        /*
         * Initial-allocation quantities stay immutable audit facts after a stock split,
         * while holdings and active supply limits move to the new share unit. Use the
         * current unreserved inventory as the policy base and keep the contract limit
         * as a separate lifetime cap.
         */
        if (availableQuantity <= 0L) {
            throw StockException.conflict(
                    "No unreserved issue-underwriter inventory remains"
            );
        }
        long nextPolicyVersion = Math.addExact(target.policyVersion(), 1L);
        LocalDateTime now = clock.simulationDateTime();
        upsertScheduledPolicyVersion(
                target,
                nextPolicyVersion,
                effectiveBusinessDate,
                "STABILIZING",
                targetDistributedShareRate,
                DEFAULT_DURATION_DAYS,
                requiredCheckpointQuantity,
                supplyCapacity,
                normalizeReason(
                        request == null ? null : request.changeReason(),
                        "Schedule the next distributed-tradable-share checkpoint"
                ),
                normalizeChangedBy(changedBy),
                now
        );
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void suspend(
            long contractId,
            UnderwritingSupplySuspensionRequest request,
            String changedBy
    ) {
        requirePositiveContractId(contractId);
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        LocalDate businessDate = marketLedgerFreezeGuard.acquireJdbcMutationPermit(
                "issue-underwriter supply emergency suspension"
        );
        ContractTarget target = lockContract(contractId);
        if ("ALLOCATED".equals(target.status())) {
            cancelScheduledSupply(target.contractCode());
            return;
        }
        if (!"STABILIZING".equals(target.status())) {
            throw StockException.conflict(
                    "Only an active issue-underwriter supply contract can be suspended"
            );
        }
        RoleSnapshot role = lockRoleSnapshot(target, businessDate);
        validateDedicatedRole(role);

        LocalDateTime now = clock.simulationDateTime();
        long nextPolicyVersion = Math.addExact(target.policyVersion(), 1L);
        requireSingleUpdate(
                jdbcTemplate.update(
                        """
                        update stock_underwriting_contract
                           set status = 'ALLOCATED',
                               policy_version = ?,
                               updated_at = ?
                         where id = ?
                           and status = 'STABILIZING'
                        """,
                        nextPolicyVersion,
                        now,
                        contractId
                ),
                "Issue-underwriter supply suspension"
        );
        int cancelledOrderCount = marketRoleOrderCleanupService.cancelOpenOrderBookOrders(
                target.accountId(),
                "ISSUE_UNDERWRITER",
                target.symbol(),
                now
        );
        markDailyStateSuspended(
                contractId,
                businessDate,
                cancelledOrderCount,
                nextPolicyVersion,
                now
        );
        insertPolicyVersion(
                target,
                nextPolicyVersion,
                businessDate,
                "ALLOCATED",
                null,
                null,
                target.stabilizationQuantityLimit(),
                target.stabilizationAmountLimit(),
                normalizeReason(
                        request == null ? null : request.changeReason(),
                        "Suspend issue-underwriter supply and cancel open orders"
                ),
                normalizeChangedBy(changedBy),
                now
        );
    }

    private ContractTarget lockContract(long contractId) {
        return jdbcClient.sql(
                        """
                        select contract.id, contract.contract_code, contract.symbol,
                               contract.participant_id, contract.account_id,
                               contract.total_issue_quantity,
                               contract.tradable_allocation_quantity,
                               contract.locked_allocation_quantity,
                               contract.external_allocation_quantity,
                               contract.underwritten_quantity, contract.issue_price,
                               contract.stabilization_quantity_limit,
                               contract.stabilization_amount_limit,
                               contract.status, contract.policy_version,
                               instrument.tradable_shares
                          from stock_underwriting_contract contract
                          join stock_order_book_instrument instrument
                            on instrument.symbol = contract.symbol
                         where contract.id = :contractId
                         for update
                        """
                )
                .param("contractId", contractId)
                .query((rs, rowNum) -> new ContractTarget(
                        rs.getLong("id"),
                        rs.getString("contract_code"),
                        rs.getString("symbol"),
                        rs.getLong("participant_id"),
                        rs.getLong("account_id"),
                        rs.getLong("total_issue_quantity"),
                        rs.getLong("tradable_allocation_quantity"),
                        rs.getLong("locked_allocation_quantity"),
                        rs.getLong("external_allocation_quantity"),
                        rs.getLong("underwritten_quantity"),
                        rs.getBigDecimal("issue_price"),
                        rs.getLong("tradable_shares"),
                        rs.getLong("stabilization_quantity_limit"),
                        rs.getBigDecimal("stabilization_amount_limit"),
                        rs.getString("status"),
                        rs.getLong("policy_version")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Unknown underwriting contract: " + contractId
                ));
    }

    private void requireNoManualLiquidityDistributionPlan(String symbol) {
        long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_liquidity_distribution_plan
                         where symbol = :symbol
                           and source_participant_category =
                               'MANUAL_PARTICIPANT'
                           and status in ('DRAFT', 'SCHEDULED', 'ACTIVE')
                        """
                )
                .param("symbol", symbol)
                .query(Long.class)
                .single();
        if (count != 0L) {
            throw StockException.conflict(
                    "Issue-underwriter checkpoint cannot overlap an open "
                            + "manual liquidity distribution plan"
            );
        }
    }

    private RoleSnapshot lockRoleSnapshot(
            ContractTarget target,
            LocalDate businessDate
    ) {
        return jdbcClient.sql(
                        """
                        select account.status as account_status,
                               account.participant_category,
                               account.self_trade_group_id as account_self_trade_group_id,
                               participant.participant_type,
                               participant.status as participant_status,
                               participant.self_trade_group_id as participant_self_trade_group_id,
                               role_mapping.account_role,
                               role_mapping.status as role_mapping_status,
                               role_mapping.effective_from,
                               role_mapping.effective_to,
                               coalesce(holding.quantity, 0) as holding_quantity,
                               coalesce(holding.reserved_quantity, 0) as reserved_quantity,
                               (
                                   select count(*)
                                     from stock_holding other_holding
                                    where other_holding.account_id = :accountId
                                      and other_holding.symbol <> :symbol
                                      and (
                                          other_holding.quantity > 0
                                          or other_holding.reserved_quantity > 0
                                      )
                               ) as unmanaged_holding_count,
                               (
                                   select count(*)
                                     from stock_order open_order
                                    where open_order.account_id = :accountId
                                      and open_order.status in ('PENDING', 'PARTIALLY_FILLED')
                                      and open_order.quantity > open_order.filled_quantity
                                      and not exists (
                                          select 1
                                            from stock_order_strategy_origin strategy_origin
                                           where strategy_origin.order_id = open_order.id
                                             and strategy_origin.origin_type = 'ISSUE_UNDERWRITER'
                                             and strategy_origin.underwriting_contract_id = :contractId
                                      )
                               ) as non_contract_open_order_count,
                               (
                                   select count(*)
                                     from stock_order_strategy_origin strategy_origin
                                     join stock_order open_order
                                       on open_order.id = strategy_origin.order_id
                                    where strategy_origin.underwriting_contract_id = :contractId
                                      and strategy_origin.origin_type = 'ISSUE_UNDERWRITER'
                                      and open_order.status in ('PENDING', 'PARTIALLY_FILLED')
                                      and open_order.quantity > open_order.filled_quantity
                               ) as open_contract_order_count
                          from stock_account account
                          join stock_market_participant participant
                            on participant.id = :participantId
                          left join stock_market_participant_account role_mapping
                            on role_mapping.participant_id = participant.id
                           and role_mapping.account_id = account.id
                          left join stock_holding holding
                            on holding.account_id = account.id
                           and holding.symbol = :symbol
                         where account.id = :accountId
                         for update
                        """
                )
                .param("contractId", target.contractId())
                .param("participantId", target.participantId())
                .param("accountId", target.accountId())
                .param("symbol", target.symbol())
                .query((rs, rowNum) -> new RoleSnapshot(
                        rs.getString("account_status"),
                        rs.getString("participant_category"),
                        rs.getString("account_self_trade_group_id"),
                        rs.getString("participant_type"),
                        rs.getString("participant_status"),
                        rs.getString("participant_self_trade_group_id"),
                        rs.getString("account_role"),
                        rs.getString("role_mapping_status"),
                        rs.getObject("effective_from", LocalDate.class),
                        rs.getObject("effective_to", LocalDate.class),
                        rs.getLong("holding_quantity"),
                        rs.getLong("reserved_quantity"),
                        rs.getLong("unmanaged_holding_count"),
                        rs.getLong("non_contract_open_order_count"),
                        rs.getLong("open_contract_order_count"),
                        businessDate
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Issue-underwriter role mapping is missing"
                ));
    }

    private void validateDedicatedRole(RoleSnapshot role) {
        boolean roleDatesActive = role.effectiveFrom() != null
                && !role.businessDate().isBefore(role.effectiveFrom())
                && (role.effectiveTo() == null
                || !role.businessDate().isAfter(role.effectiveTo()));
        boolean selfTradeGroupMatched = role.participantSelfTradeGroupId() != null
                && role.participantSelfTradeGroupId().equals(role.accountSelfTradeGroupId());
        if (!"ACTIVE".equals(role.accountStatus())
                || !"ACTIVE".equals(role.participantStatus())
                || !"ACTIVE".equals(role.roleMappingStatus())
                || !"ISSUE_UNDERWRITER".equals(role.participantCategory())
                || !"ISSUE_UNDERWRITER".equals(role.participantType())
                || !"ISSUE_UNDERWRITER".equals(role.accountRole())
                || !roleDatesActive
                || !selfTradeGroupMatched) {
            throw StockException.conflict(
                    "Issue-underwriter participant, account, mapping, or self-trade group is invalid"
            );
        }
        if (role.holdingQuantity() < 0L
                || role.reservedQuantity() < 0L
                || role.reservedQuantity() > role.holdingQuantity()) {
            throw StockException.conflict("Issue-underwriter holding reservation is invalid");
        }
        if (role.unmanagedHoldingCount() > 0L) {
            throw StockException.conflict(
                    "Issue-underwriter account contains holdings for another symbol"
            );
        }
        if (role.nonContractOpenOrderCount() > 0L) {
            throw StockException.conflict(
                    "Issue-underwriter account contains an order not owned by this contract"
            );
        }
    }

    private void validateSupplyReconciliation(ContractTarget target) {
        SupplyReconciliation reconciliation = jdbcClient.sql(
                        """
                        select instrument.issued_shares,
                               instrument.tradable_shares,
                               (
                                   select coalesce(sum(holding.quantity), 0)
                                     from stock_holding holding
                                    where holding.symbol = :symbol
                               ) as total_holding_quantity,
                               (
                                   select count(*)
                                     from stock_holding holding
                                    where holding.symbol = :symbol
                                      and (
                                          holding.quantity < 0
                                          or holding.reserved_quantity < 0
                                          or holding.reserved_quantity > holding.quantity
                                      )
                               ) as invalid_holding_count,
                               (
                                   select coalesce(sum(allocation.quantity), 0)
                                     from stock_security_allocation_ledger allocation
                                    where allocation.underwriting_contract_id = :contractId
                                      and allocation.event_type = 'INITIAL_ISSUE'
                                      and allocation.source_account_id is null
                               ) as initial_ledger_quantity,
                               (
                                   select coalesce(sum(allocation.quantity), 0)
                                     from stock_security_allocation_ledger allocation
                                    where allocation.underwriting_contract_id = :contractId
                                      and allocation.event_type = 'INITIAL_ISSUE'
                                      and allocation.source_account_id is null
                                      and allocation.tradability_status = 'TRADABLE'
                               ) as initial_tradable_ledger_quantity,
                               (
                                   select coalesce(sum(allocation.quantity), 0)
                                     from stock_security_allocation_ledger allocation
                                    where allocation.underwriting_contract_id = :contractId
                                      and allocation.event_type = 'INITIAL_ISSUE'
                                      and allocation.source_account_id is null
                                      and allocation.tradability_status = 'LOCKED'
                               ) as initial_locked_ledger_quantity
                          from stock_order_book_instrument instrument
                         where instrument.symbol = :symbol
                        """
                )
                .param("symbol", target.symbol())
                .param("contractId", target.contractId())
                .query((rs, rowNum) -> new SupplyReconciliation(
                        rs.getLong("issued_shares"),
                        rs.getLong("tradable_shares"),
                        rs.getLong("total_holding_quantity"),
                        rs.getLong("invalid_holding_count"),
                        rs.getLong("initial_ledger_quantity"),
                        rs.getLong("initial_tradable_ledger_quantity"),
                        rs.getLong("initial_locked_ledger_quantity")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Issue-underwriter instrument reconciliation is missing"
                ));
        if (!reconciliation.matches(target)) {
            throw StockException.conflict(
                    "Issue-underwriter supply reconciliation failed; "
                            + "repair contract, allocation ledger, and issued-share holdings first"
            );
        }
    }

    private void requireSupplyMarketPrerequisites(String symbol) {
        Integer ready = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_order_book_instrument instrument
                          join stock_order_book_market_config market_config
                            on market_config.symbol = instrument.symbol
                          join stock_auto_market_config auto_config
                            on auto_config.symbol = instrument.symbol
                          join stock_price price
                            on price.symbol = instrument.symbol
                         where instrument.symbol = :symbol
                           and instrument.enabled = true
                           and instrument.tradable_shares > 0
                           and instrument.tick_size > 0
                           and auto_config.enabled = true
                           and market_config.market_status in ('OPEN', 'CLOSED')
                           and price.current_price > 0
                           and price.previous_close > 0
                        """
                )
                .param("symbol", symbol)
                .query(Integer.class)
                .single();
        if (ready == null || ready != 1) {
            throw StockException.conflict(
                    "Prepare the order-book and automatic-market configuration "
                            + "before scheduling issue-underwriter supply: "
                            + symbol
            );
        }
    }

    private void markDailyStateSuspended(
            long contractId,
            LocalDate simulationTradeDate,
            long cancelledOrderCount,
            long policyVersion,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                update stock_underwriting_daily_supply_state
                   set cancelled_order_count = cancelled_order_count + ?,
                       state_status = 'SUSPENDED',
                       gate_reason = 'ADMIN_SUSPENDED',
                       policy_version = ?,
                       version = version + 1,
                       updated_at = ?
                 where simulation_trade_date = ?
                   and underwriting_contract_id = ?
                """,
                cancelledOrderCount,
                policyVersion,
                now,
                simulationTradeDate,
                contractId
        );
    }

    private void upsertScheduledPolicyVersion(
            ContractTarget target,
            long version,
            LocalDate effectiveBusinessDate,
            String targetStatus,
            BigDecimal targetDistributedShareRate,
            int durationDays,
            long requiredCheckpointQuantity,
            SupplyCapacity supplyCapacity,
            String reason,
            String changedBy,
            LocalDateTime now
    ) {
        String configJson = scheduledPolicyConfigJson(
                target,
                targetStatus,
                targetDistributedShareRate,
                durationDays,
                requiredCheckpointQuantity,
                supplyCapacity
        );
        ScheduledPolicy scheduledPolicy = jdbcClient.sql(
                        """
                        select id, version_no
                          from stock_market_policy_version
                         where policy_scope = 'UNDERWRITING_CONTRACT'
                           and scope_key = ?
                           and status = 'SCHEDULED'
                         for update
                        """
                )
                .param(target.contractCode())
                .query((rs, rowNum) -> new ScheduledPolicy(
                        rs.getLong("id"),
                        rs.getLong("version_no")
                ))
                .optional()
                .orElse(null);
        if (scheduledPolicy == null) {
            requireSingleUpdate(
                    jdbcTemplate.update(
                            """
                            insert into stock_market_policy_version(
                                policy_scope, scope_key, version_no,
                                effective_business_date, status, config_json,
                                change_reason, changed_by, created_at, updated_at
                            ) values (
                                'UNDERWRITING_CONTRACT', ?, ?, ?, 'SCHEDULED', ?,
                                ?, ?, ?, ?
                            )
                            """,
                            target.contractCode(),
                            version,
                            effectiveBusinessDate,
                            configJson,
                            reason,
                            changedBy,
                            now,
                            now
                    ),
                    "Scheduled issue-underwriter supply policy"
            );
            return;
        }
        if (scheduledPolicy.version() != version) {
            throw StockException.conflict(
                    "Scheduled issue-underwriter supply policy version is not aligned"
            );
        }
        requireSingleUpdate(
                jdbcTemplate.update(
                        """
                        update stock_market_policy_version
                           set effective_business_date = ?,
                               config_json = ?,
                               change_reason = ?,
                               changed_by = ?,
                               updated_at = ?
                         where id = ?
                           and status = 'SCHEDULED'
                        """,
                        effectiveBusinessDate,
                        configJson,
                        reason,
                        changedBy,
                        now,
                        scheduledPolicy.id()
                ),
                "Scheduled issue-underwriter supply policy update"
        );
    }

    private String scheduledPolicyConfigJson(
            ContractTarget target,
            String targetStatus,
            BigDecimal targetDistributedShareRate,
            int durationDays,
            long requiredCheckpointQuantity,
            SupplyCapacity supplyCapacity
    ) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("preset", DISTRIBUTION_CHECKPOINT_PRESET);
        config.put("activationAction", "ACTIVATE_SUPPLY");
        config.put("targetStatus", targetStatus);
        config.put("contractId", target.contractId());
        config.put("contractCode", target.contractCode());
        config.put("symbol", target.symbol());
        config.put(
                "targetDistributedTradableShareRate",
                targetDistributedShareRate
        );
        config.put("durationDays", durationDays);
        config.put(
                "capacityReferenceDailyVolume",
                supplyCapacity.referenceDailyVolume()
        );
        config.put(
                "capacityReferenceVolumeSource",
                supplyCapacity.source()
        );
        config.put(
                "capacityReferenceContractVersion",
                supplyCapacity.contractVersion()
        );
        config.put(
                "requiredCheckpointQuantity",
                requiredCheckpointQuantity
        );
        config.put(
                "minimumDailySubmissionQuantity",
                divideCeiling(requiredCheckpointQuantity, durationDays)
        );
        config.put("sellOnly", true);
        config.put("passiveOnly", true);
        config.put("cancellationRefundsSubmissionBudget", false);
        try {
            return objectMapper.writeValueAsString(config);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(
                    "Issue-underwriter policy JSON serialization failed",
                    ex
            );
        }
    }

    private void cancelScheduledSupply(String contractCode) {
        jdbcTemplate.update(
                """
                delete from stock_market_policy_version
                 where policy_scope = 'UNDERWRITING_CONTRACT'
                   and scope_key = ?
                   and status = 'SCHEDULED'
                """,
                contractCode
        );
    }

    private void insertPolicyVersion(
            ContractTarget target,
            long version,
            LocalDate effectiveBusinessDate,
            String status,
            BigDecimal targetDistributedShareRate,
            Integer durationDays,
            long quantityLimit,
            BigDecimal amountLimit,
            String reason,
            String changedBy,
            LocalDateTime now
    ) {
        retireExistingPolicyVersions(target.contractCode(), now);
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("preset", DISTRIBUTION_CHECKPOINT_PRESET);
        config.put("contractId", target.contractId());
        config.put("contractCode", target.contractCode());
        config.put("symbol", target.symbol());
        config.put("status", status);
        config.put(
                "targetDistributedTradableShareRate",
                targetDistributedShareRate
        );
        config.put("durationDays", durationDays);
        config.put("quantityLimit", quantityLimit);
        config.put("amountLimit", amountLimit);
        config.put("sellOnly", true);
        config.put("passiveOnly", true);
        config.put("cancellationRefundsSubmissionBudget", false);
        String configJson;
        try {
            configJson = objectMapper.writeValueAsString(config);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(
                    "Issue-underwriter policy JSON serialization failed",
                    ex
            );
        }
        requireSingleUpdate(
                jdbcTemplate.update(
                        """
                        insert into stock_market_policy_version(
                            policy_scope, scope_key, version_no,
                            effective_business_date, status, config_json,
                            change_reason, changed_by, created_at, updated_at
                        ) values (
                            'UNDERWRITING_CONTRACT', ?, ?, ?, 'ACTIVE', ?,
                            ?, ?, ?, ?
                        )
                        """,
                        target.contractCode(),
                        version,
                        effectiveBusinessDate,
                        configJson,
                        reason,
                        changedBy,
                        now,
                        now
                ),
                "Issue-underwriter policy version"
        );
    }

    private void retireExistingPolicyVersions(
            String contractCode,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                update stock_market_policy_version
                   set status = 'RETIRED',
                       updated_at = ?
                 where policy_scope = 'UNDERWRITING_CONTRACT'
                   and scope_key = ?
                   and status in ('DRAFT', 'SCHEDULED', 'ACTIVE')
                """,
                now,
                contractCode
        );
    }

    private BigDecimal normalizedTargetDistributedShareRate(
            UnderwritingSupplyActivationRequest request,
            long tradableShares,
            long underwriterHolding
    ) {
        if (tradableShares <= 0L
                || underwriterHolding < 0L
                || underwriterHolding > tradableShares) {
            throw StockException.conflict(
                    "Issue-underwriter distributed-share baseline is invalid"
            );
        }
        long distributedQuantity = tradableShares - underwriterHolding;
        BigDecimal currentRate = BigDecimal.valueOf(distributedQuantity)
                .divide(
                        BigDecimal.valueOf(tradableShares),
                        8,
                        RoundingMode.HALF_UP
                );
        BigDecimal nextCheckpoint = DISTRIBUTION_CHECKPOINTS.stream()
                .filter(checkpoint -> checkpoint.compareTo(currentRate) > 0)
                .findFirst()
                .orElseThrow(() -> StockException.conflict(
                        "Issue-underwriter tradable inventory is already fully distributed"
                ));
        BigDecimal requestedRate = request == null
                || request.targetDistributedTradableShareRate() == null
                ? nextCheckpoint
                : request.targetDistributedTradableShareRate()
                .setScale(6, RoundingMode.HALF_UP);
        boolean knownCheckpoint = DISTRIBUTION_CHECKPOINTS.stream()
                .anyMatch(checkpoint -> checkpoint.compareTo(requestedRate) == 0);
        if (!knownCheckpoint) {
            throw StockException.badRequest(
                    "Distributed tradable share rate must be one of "
                            + "0.05, 0.10, 0.25, 0.50, 0.75, or 1.00"
            );
        }
        if (requestedRate.compareTo(nextCheckpoint) != 0) {
            throw StockException.badRequest(
                    "The next distributed tradable share checkpoint is "
                            + nextCheckpoint.toPlainString()
            );
        }
        return requestedRate;
    }

    private long requiredCheckpointQuantity(
            long tradableShares,
            long underwriterHolding,
            BigDecimal targetDistributedShareRate
    ) {
        long distributedQuantity = Math.subtractExact(
                tradableShares,
                underwriterHolding
        );
        long targetDistributedQuantity = BigDecimal.valueOf(tradableShares)
                .multiply(targetDistributedShareRate)
                .setScale(0, RoundingMode.CEILING)
                .longValueExact();
        long required = Math.subtractExact(
                targetDistributedQuantity,
                distributedQuantity
        );
        if (required <= 0L || required > underwriterHolding) {
            throw StockException.conflict(
                    "Issue-underwriter checkpoint quantity is invalid"
            );
        }
        return required;
    }

    private SupplyCapacity resolveSupplyCapacity(ContractTarget target) {
        List<DraftTargetCapacity> draftTargets = jdbcClient.sql(
                        """
                        select contract.contract_version,
                               contract.baseline_close_run_id,
                               target.target_daily_volume,
                               target.lifecycle_status,
                               target.pre_rebase_issued_shares,
                               target.pre_rebase_tradable_shares,
                               instrument.issued_shares,
                               instrument.tradable_shares,
                               baseline.issued_shares as baseline_issued_shares,
                               baseline.tradable_shares as baseline_tradable_shares
                          from stock_scaled_market_contract contract
                          join stock_scaled_market_symbol_target target
                            on target.contract_version =
                               contract.contract_version
                          join stock_order_book_instrument instrument
                            on instrument.symbol = target.symbol
                          left join stock_order_book_daily_snapshot baseline
                            on baseline.close_run_id =
                               contract.baseline_close_run_id
                           and baseline.symbol = target.symbol
                         where contract.status = 'DRAFT'
                           and target.symbol = :symbol
                         order by contract.contract_version
                         for update
                        """
                )
                .param("symbol", target.symbol())
                .query((rs, rowNum) -> new DraftTargetCapacity(
                        rs.getLong("contract_version"),
                        rs.getObject("baseline_close_run_id", Long.class),
                        rs.getLong("target_daily_volume"),
                        rs.getString("lifecycle_status"),
                        rs.getObject("pre_rebase_issued_shares", Long.class),
                        rs.getObject("pre_rebase_tradable_shares", Long.class),
                        rs.getLong("issued_shares"),
                        rs.getLong("tradable_shares"),
                        rs.getObject("baseline_issued_shares", Long.class),
                        rs.getObject("baseline_tradable_shares", Long.class)
                ))
                .list();
        if (draftTargets.size() > 1) {
            throw StockException.conflict(
                    "More than one DRAFT scaled-market target supplies "
                            + "underwriting capacity for " + target.symbol()
            );
        }
        if (!draftTargets.isEmpty()) {
            DraftTargetCapacity draft = draftTargets.getFirst();
            if (!draft.isEligibleSource()) {
                throw StockException.conflict(
                        "DRAFT scaled-market underwriting capacity source "
                                + "does not match the current share structure: "
                                + target.symbol()
                );
            }
            return new SupplyCapacity(
                    draft.targetDailyVolume(),
                    "SCALED_MARKET_DRAFT_TARGET",
                    draft.contractVersion()
            );
        }

        MarketReferenceVolumeResolver.Resolution fallback =
                marketReferenceVolumeResolver.resolve(List.of(
                        new MarketReferenceVolumeResolver.SymbolFloat(
                                target.symbol(),
                                target.currentTradableShares()
                        )
                )).get(target.symbol());
        if (fallback == null || fallback.referenceDailyVolume() <= 0L) {
            throw StockException.conflict(
                    "Issue-underwriter reference volume is unavailable: "
                            + target.symbol()
            );
        }
        return new SupplyCapacity(
                fallback.referenceDailyVolume(),
                fallback.source(),
                null
        );
    }

    private long divideCeiling(long quantity, int divisor) {
        if (quantity <= 0L || divisor <= 0) {
            throw new IllegalArgumentException(
                    "Positive quantity and divisor are required"
            );
        }
        return Math.addExact(quantity, divisor - 1L) / divisor;
    }

    private String normalizeReason(String value, String fallback) {
        String normalized = value == null ? "" : value.trim();
        return truncate(normalized.isBlank() ? fallback : normalized, 500);
    }

    private String normalizeChangedBy(String value) {
        String normalized = value == null ? "" : value.trim();
        return truncate(normalized.isBlank() ? "SYSTEM" : normalized, 64);
    }

    private String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }

    private void requirePositiveContractId(long contractId) {
        if (contractId <= 0L) {
            throw StockException.badRequest("Underwriting contract id must be positive");
        }
    }

    private void requireSingleUpdate(int updated, String operation) {
        if (updated != 1) {
            throw new IllegalStateException(
                    operation + " count mismatch: " + updated
            );
        }
    }

    private record ContractTarget(
            long contractId,
            String contractCode,
            String symbol,
            long participantId,
            long accountId,
            long totalIssueQuantity,
            long tradableAllocationQuantity,
            long lockedAllocationQuantity,
            long externalAllocationQuantity,
            long underwrittenQuantity,
            BigDecimal issuePrice,
            long currentTradableShares,
            long stabilizationQuantityLimit,
            BigDecimal stabilizationAmountLimit,
            String status,
            long policyVersion
    ) {
    }

    private record SupplyCapacity(
            long referenceDailyVolume,
            String source,
            Long contractVersion
    ) {
        SupplyCapacity {
            if (referenceDailyVolume <= 0L
                    || source == null
                    || source.isBlank()
                    || contractVersion != null && contractVersion <= 0L) {
                throw new IllegalArgumentException(
                        "Issue-underwriter supply capacity is invalid"
                );
            }
        }
    }

    private record DraftTargetCapacity(
            long contractVersion,
            Long baselineCloseRunId,
            long targetDailyVolume,
            String lifecycleStatus,
            Long preRebaseIssuedShares,
            Long preRebaseTradableShares,
            long currentIssuedShares,
            long currentTradableShares,
            Long baselineIssuedShares,
            Long baselineTradableShares
    ) {
        boolean isEligibleSource() {
            boolean lifecycleEligible =
                    "STRESS".equals(lifecycleStatus)
                            || "PREPARING".equals(lifecycleStatus);
            boolean baselineMatches = baselineCloseRunId != null
                    && baselineIssuedShares != null
                    && baselineTradableShares != null
                    && baselineIssuedShares == currentIssuedShares
                    && baselineTradableShares == currentTradableShares;
            boolean preparationSourceMatches =
                    preRebaseIssuedShares != null
                            && preRebaseTradableShares != null
                            && preRebaseIssuedShares == currentIssuedShares
                            && preRebaseTradableShares
                            == currentTradableShares;
            return contractVersion > 0L
                    && targetDailyVolume > 0L
                    && lifecycleEligible
                    && (baselineMatches || preparationSourceMatches);
        }
    }

    private record RoleSnapshot(
            String accountStatus,
            String participantCategory,
            String accountSelfTradeGroupId,
            String participantType,
            String participantStatus,
            String participantSelfTradeGroupId,
            String accountRole,
            String roleMappingStatus,
            LocalDate effectiveFrom,
            LocalDate effectiveTo,
            long holdingQuantity,
            long reservedQuantity,
            long unmanagedHoldingCount,
            long nonContractOpenOrderCount,
            long openContractOrderCount,
            LocalDate businessDate
    ) {
    }

    private record ScheduledPolicy(long id, long version) {
    }

    private record SupplyReconciliation(
            long issuedShares,
            long tradableShares,
            long totalHoldingQuantity,
            long invalidHoldingCount,
            long initialLedgerQuantity,
            long initialTradableLedgerQuantity,
            long initialLockedLedgerQuantity
    ) {
        boolean matches(ContractTarget target) {
            try {
                return Math.addExact(
                        target.tradableAllocationQuantity(),
                        target.lockedAllocationQuantity()
                ) == target.totalIssueQuantity()
                        && Math.addExact(
                                target.externalAllocationQuantity(),
                                target.underwrittenQuantity()
                        ) == target.tradableAllocationQuantity()
                        && issuedShares >= target.totalIssueQuantity()
                        && tradableShares >= target.tradableAllocationQuantity()
                        && totalHoldingQuantity == issuedShares
                        && invalidHoldingCount == 0L
                        && initialLedgerQuantity == target.totalIssueQuantity()
                        && initialTradableLedgerQuantity
                        == target.tradableAllocationQuantity()
                        && initialLockedLedgerQuantity
                        == target.lockedAllocationQuantity();
            } catch (ArithmeticException ignored) {
                return false;
            }
        }
    }
}
