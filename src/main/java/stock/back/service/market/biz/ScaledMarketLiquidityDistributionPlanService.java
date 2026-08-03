package stock.back.service.market.biz;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketLiquidityDistributionPlanRequest;
import stock.back.service.market.vo.ScaledMarketLiquidityDistributionPlanResponse;
import stock.back.service.market.vo.ScaledMarketLiquidityDistributionScheduleRequest;
import web.common.core.simulation.SimulationClockSnapshot;

@Service
public class ScaledMarketLiquidityDistributionPlanService {

    private static final String DRAFT = "DRAFT";
    private static final String SCHEDULED = "SCHEDULED";
    private static final BigDecimal DAILY_LIMIT_RATE =
            new BigDecimal("0.100000");
    private static final BigDecimal SINGLE_ORDER_RATE =
            new BigDecimal("0.020000");
    private static final String DISTRIBUTION_CHECKPOINT_PRESET =
            "DISTRIBUTED_TRADABLE_SHARE_CHECKPOINT_V1";
    private static final Set<String> SOURCE_CATEGORIES = Set.of(
            "MANUAL_PARTICIPANT",
            "ISSUE_UNDERWRITER"
    );

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;
    private final MarketRoleActivationDateService activationDateService;
    private final boolean enabled;

    public ScaledMarketLiquidityDistributionPlanService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard,
            MarketRoleActivationDateService activationDateService,
            @Value("${stock.scaled-market.liquidity-distribution.enabled:false}")
            boolean enabled
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.objectMapper = objectMapper;
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
        this.activationDateService = activationDateService;
        this.enabled = enabled;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketLiquidityDistributionPlanResponse createDraft(
            long contractVersion,
            String symbol,
            ScaledMarketLiquidityDistributionPlanRequest request,
            String createdBy
    ) {
        requireEnabled();
        if (contractVersion <= 0L || request == null) {
            throw StockException.badRequest(
                    "Scaled-market contract and liquidity distribution request are required"
            );
        }
        String normalizedSymbol = requireSymbol(symbol);
        long sourceAccountId = requirePositive(
                request.sourceAccountId(),
                "Source account id"
        );
        long mandateId = requirePositive(
                request.targetLiquidityMandateId(),
                "Target liquidity mandate id"
        );
        long fundingSourceAccountId = requirePositive(
                request.fundingSourceAccountId(),
                "Funding source account id"
        );
        long targetQuantity = requirePositive(
                request.targetQuantity(),
                "Target quantity"
        );
        String reason = normalizeReason(request.changeReason());
        String actor = normalizeActor(createdBy);

        LocalDate sourceBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcMutationPermit(
                        "scaled-market liquidity distribution draft"
                );
        requireNoOpenPlan(0L);
        Target target = lockTarget(contractVersion, normalizedSymbol);
        SourceAccount source = lockSourceAccount(
                sourceAccountId,
                normalizedSymbol
        );
        requireSourceSupplyCompatibility(
                target,
                source,
                normalizedSymbol,
                targetQuantity,
                null
        );
        LiquidityTarget liquidity = lockLiquidityTarget(
                mandateId,
                normalizedSymbol,
                sourceBusinessDate
        );
        FundingSource fundingSource = lockFundingSource(
                fundingSourceAccountId,
                sourceBusinessDate
        );
        requireDistinctAccounts(source, liquidity, fundingSource);
        requireNoOpenOrders(
                source.accountId(),
                liquidity.accountId(),
                fundingSource.accountId(),
                normalizedSymbol
        );
        requireCapacity(
                target,
                source,
                liquidity,
                fundingSource,
                targetQuantity
        );

        long dailyQuantityLimit = scaledQuantity(
                target.referenceDailyVolume(),
                DAILY_LIMIT_RATE
        );
        long maxOrderQuantity = scaledQuantity(
                target.referenceDailyVolume(),
                SINGLE_ORDER_RATE
        );
        LocalDateTime now = simulationClockService
                .currentSnapshot()
                .simulationDateTime();
        long planId = insertPlan(
                contractVersion,
                normalizedSymbol,
                source,
                liquidity,
                fundingSource,
                targetQuantity,
                target.referenceDailyVolume(),
                dailyQuantityLimit,
                maxOrderQuantity,
                sourceBusinessDate,
                reason,
                actor,
                now
        );
        return getPlan(planId);
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketLiquidityDistributionPlanResponse schedule(
            long planId,
            ScaledMarketLiquidityDistributionScheduleRequest request,
            String scheduledBy
    ) {
        requireEnabled();
        if (planId <= 0L
                || request == null
                || request.effectiveBusinessDate() == null) {
            throw StockException.badRequest(
                    "Liquidity distribution plan and effective business date are required"
            );
        }
        String actor = normalizeActor(scheduledBy);
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        LocalDate activeBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcMutationPermit(
                        "scaled-market liquidity distribution schedule"
                );
        LocalDate expectedEffectiveDate =
                activationDateService.resolveNextOpeningDate(
                        clock,
                        activeBusinessDate
                );
        if (!expectedEffectiveDate.equals(request.effectiveBusinessDate())) {
            throw StockException.conflict(
                    "Liquidity distribution plan must start at the next opening: "
                            + expectedEffectiveDate
            );
        }

        PlanRow plan = lockPlan(planId, DRAFT);
        requireNoOpenPlan(plan.planId());
        Target target = lockTarget(plan.contractVersion(), plan.symbol());
        SourceAccount source = lockSourceAccount(
                plan.sourceAccountId(),
                plan.symbol()
        );
        requireSourceSupplyCompatibility(
                target,
                source,
                plan.symbol(),
                plan.targetQuantity(),
                expectedEffectiveDate
        );
        LiquidityTarget liquidity = lockLiquidityTarget(
                plan.targetLiquidityMandateId(),
                plan.symbol(),
                activeBusinessDate
        );
        FundingSource fundingSource = lockFundingSource(
                plan.fundingSourceAccountId(),
                activeBusinessDate
        );
        requireDistinctAccounts(source, liquidity, fundingSource);
        requireNoOpenOrders(
                source.accountId(),
                liquidity.accountId(),
                fundingSource.accountId(),
                plan.symbol()
        );
        requireCapacity(
                target,
                source,
                liquidity,
                fundingSource,
                plan.targetQuantity()
        );
        requireSourceSnapshot(plan, source, liquidity, fundingSource);

        LocalDateTime now = clock.simulationDateTime();
        int updated = jdbcTemplate.update(
                """
                update stock_scaled_market_liquidity_distribution_plan
                   set status = 'SCHEDULED',
                       effective_business_date = ?,
                       state_reason = 'WAITING_EFFECTIVE_OPEN',
                       scheduled_by = ?,
                       scheduled_at = ?,
                       updated_at = ?
                 where plan_id = ?
                   and status = 'DRAFT'
                """,
                expectedEffectiveDate,
                actor,
                now,
                now,
                plan.planId()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Liquidity distribution plan could not be scheduled: "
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
    public ScaledMarketLiquidityDistributionPlanResponse getPlan(long planId) {
        if (planId <= 0L) {
            throw StockException.badRequest(
                    "Liquidity distribution plan id must be positive"
            );
        }
        PlanRow plan = jdbcClient.sql(planSelect() + " where plan_id = :planId")
                .param("planId", planId)
                .query(planMapper())
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Liquidity distribution plan not found: " + planId
                ));
        long remainingQuantity = Math.subtractExact(
                plan.targetQuantity(),
                plan.filledQuantity()
        );
        int estimatedTradingDays = Math.toIntExact(
                divideCeiling(plan.targetQuantity(), plan.dailyQuantityLimit())
        );
        return new ScaledMarketLiquidityDistributionPlanResponse(
                plan.planId(),
                plan.contractVersion(),
                plan.symbol(),
                plan.sourceAccountId(),
                plan.sourceParticipantCategory(),
                plan.targetAccountId(),
                plan.targetLiquidityMandateId(),
                plan.targetParticipantId(),
                plan.fundingSourceAccountId(),
                plan.status(),
                plan.targetQuantity(),
                plan.referenceDailyVolume(),
                plan.dailyQuantityLimit(),
                plan.maxOrderQuantity(),
                plan.sourceOpeningQuantity(),
                plan.sourceOpeningReservedQuantity(),
                plan.targetOpeningQuantity(),
                plan.targetOpeningCash(),
                plan.fundingSourceOpeningCash(),
                plan.submittedQuantity(),
                plan.filledQuantity(),
                remainingQuantity,
                plan.filledAmount(),
                plan.transferredCashAmount(),
                estimatedTradingDays,
                plan.sourceBusinessDate(),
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
                plan.updatedAt()
        );
    }

    private Target lockTarget(long contractVersion, String symbol) {
        Target target = jdbcClient.sql(
                        """
                        select contract.contract_version,
                               contract.status,
                               target.lifecycle_status,
                               target.target_daily_volume,
                               instrument.tradable_shares,
                               instrument.price_limit_rate,
                               price.current_price
                          from stock_scaled_market_contract contract
                          join stock_scaled_market_symbol_target target
                            on target.contract_version = contract.contract_version
                           and target.symbol = :symbol
                          join stock_order_book_instrument instrument
                            on instrument.symbol = target.symbol
                           and instrument.enabled = true
                          join stock_price price
                            on price.symbol = target.symbol
                           and price.current_price > 0
                         where contract.contract_version = :contractVersion
                         for update
                        """
                )
                .param("symbol", symbol)
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new Target(
                        rs.getLong("contract_version"),
                        rs.getString("status"),
                        rs.getString("lifecycle_status"),
                        rs.getLong("target_daily_volume"),
                        rs.getLong("tradable_shares"),
                        rs.getBigDecimal("price_limit_rate"),
                        rs.getBigDecimal("current_price")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Scaled-market symbol target not found: " + symbol
                ));
        if (!DRAFT.equals(target.contractStatus())) {
            throw StockException.conflict(
                    "Liquidity distribution requires a DRAFT scaled-market contract"
            );
        }
        if (!"MATURE".equals(target.lifecycleStatus())
                && !"STRESS".equals(target.lifecycleStatus())) {
            throw StockException.conflict(
                    "Liquidity distribution requires a distributed or mature symbol: "
                            + symbol
            );
        }
        return target;
    }

    private SourceAccount lockSourceAccount(long accountId, String symbol) {
        SourceAccount source = jdbcClient.sql(
                        """
                        select account.id, account.status,
                               account.participant_category,
                               coalesce(
                                 nullif(trim(account.self_trade_group_id), ''),
                                 concat('ACCOUNT:', account.id)
                               ) as self_trade_group_id,
                               holding.quantity, holding.reserved_quantity
                          from stock_account account
                          join stock_holding holding
                            on holding.account_id = account.id
                           and holding.symbol = :symbol
                         where account.id = :accountId
                         for update
                        """
                )
                .param("symbol", symbol)
                .param("accountId", accountId)
                .query((rs, rowNum) -> new SourceAccount(
                        rs.getLong("id"),
                        rs.getString("status"),
                        rs.getString("participant_category"),
                        rs.getString("self_trade_group_id"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Distribution source holding was not found"
                ));
        if (!"ACTIVE".equals(source.status())
                || !SOURCE_CATEGORIES.contains(
                        source.participantCategory()
                )) {
            throw StockException.conflict(
                    "Distribution source must be an active manual or underwriting account"
            );
        }
        return source;
    }

    private LiquidityTarget lockLiquidityTarget(
            long mandateId,
            String symbol,
            LocalDate businessDate
    ) {
        LiquidityTarget target = jdbcClient.sql(
                        """
                        select mandate.id, mandate.account_id,
                               mandate.participant_id,
                               mandate.status as mandate_status,
                               mandate.execution_mode,
                               account.status as account_status,
                               account.participant_category,
                               account.self_trade_group_id,
                               account.cash_balance,
                               coalesce(holding.quantity, 0) as quantity,
                               coalesce(holding.reserved_quantity, 0)
                                   as reserved_quantity,
                               mapping.account_role,
                               mapping.desk_code,
                               participant.status as participant_status,
                               participant.participant_type,
                               participant.self_trade_group_id
                                   as participant_self_trade_group_id
                          from stock_liquidity_mandate mandate
                          join stock_account account
                            on account.id = mandate.account_id
                          join stock_market_participant participant
                            on participant.id = mandate.participant_id
                          join stock_market_participant_account mapping
                            on mapping.participant_id = mandate.participant_id
                           and mapping.account_id = mandate.account_id
                           and mapping.status = 'ACTIVE'
                           and mapping.effective_from <= :businessDate
                           and (
                             mapping.effective_to is null
                             or mapping.effective_to >= :businessDate
                           )
                          left join stock_holding holding
                            on holding.account_id = mandate.account_id
                           and holding.symbol = mandate.symbol
                         where mandate.id = :mandateId
                           and mandate.symbol = :symbol
                         for update
                        """
                )
                .param("businessDate", businessDate)
                .param("mandateId", mandateId)
                .param("symbol", symbol)
                .query((rs, rowNum) -> new LiquidityTarget(
                        rs.getLong("id"),
                        rs.getLong("account_id"),
                        rs.getLong("participant_id"),
                        rs.getString("mandate_status"),
                        rs.getString("execution_mode"),
                        rs.getString("account_status"),
                        rs.getString("participant_category"),
                        rs.getString("self_trade_group_id"),
                        rs.getBigDecimal("cash_balance"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity"),
                        rs.getString("account_role"),
                        rs.getString("desk_code"),
                        rs.getString("participant_status"),
                        rs.getString("participant_type"),
                        rs.getString("participant_self_trade_group_id")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Dedicated liquidity target was not found for " + symbol
                ));
        if (!"ACTIVE".equals(target.mandateStatus())
                || !"LIVE".equals(target.executionMode())
                || !"ACTIVE".equals(target.accountStatus())
                || !"LIQUIDITY_PROVIDER".equals(
                        target.participantCategory()
                )
                || !"ACTIVE".equals(target.participantStatus())
                || !"LIQUIDITY_PROVIDER".equals(target.participantType())
                || !"LIQUIDITY_PROVIDER".equals(target.accountRole())
                || !symbol.equals(target.deskCode())
                || isBlank(target.selfTradeGroupId())
                || !target.selfTradeGroupId().equals(
                        target.participantSelfTradeGroupId()
                )) {
            throw StockException.conflict(
                    "Target mandate is not the active dedicated LP for " + symbol
            );
        }
        return target;
    }

    private FundingSource lockFundingSource(
            long accountId,
            LocalDate businessDate
    ) {
        FundingSource source = jdbcClient.sql(
                        """
                        select account.id, account.status,
                               account.participant_category,
                               account.self_trade_group_id,
                               account.cash_balance,
                               mapping.account_role,
                               participant.status as participant_status,
                               participant.participant_type,
                               participant.self_trade_group_id
                                   as participant_self_trade_group_id
                          from stock_account account
                          join stock_market_participant_account mapping
                            on mapping.account_id = account.id
                           and mapping.status = 'ACTIVE'
                           and mapping.effective_from <= :businessDate
                           and (
                             mapping.effective_to is null
                             or mapping.effective_to >= :businessDate
                           )
                          join stock_market_participant participant
                            on participant.id = mapping.participant_id
                         where account.id = :accountId
                         for update
                        """
                )
                .param("accountId", accountId)
                .param("businessDate", businessDate)
                .query((rs, rowNum) -> new FundingSource(
                        rs.getLong("id"),
                        rs.getString("status"),
                        rs.getString("participant_category"),
                        rs.getString("self_trade_group_id"),
                        rs.getBigDecimal("cash_balance"),
                        rs.getString("account_role"),
                        rs.getString("participant_status"),
                        rs.getString("participant_type"),
                        rs.getString("participant_self_trade_group_id")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Liquidity funding source account was not found"
                ));
        if (!"ACTIVE".equals(source.status())
                || !"LIQUIDITY_PROVIDER".equals(
                        source.participantCategory()
                )
                || !"LIQUIDITY_PROVIDER".equals(source.accountRole())
                || !"ACTIVE".equals(source.participantStatus())
                || !"LIQUIDITY_PROVIDER".equals(
                        source.participantType()
                )
                || isBlank(source.selfTradeGroupId())
                || !source.selfTradeGroupId().equals(
                        source.participantSelfTradeGroupId()
                )) {
            throw StockException.conflict(
                    "Funding source must be an active liquidity-provider account"
            );
        }
        return source;
    }

    private void requireDistinctAccounts(
            SourceAccount source,
            LiquidityTarget target,
            FundingSource fundingSource
    ) {
        if (source.accountId() == target.accountId()
                || source.accountId() == fundingSource.accountId()
                || target.accountId() == fundingSource.accountId()) {
            throw StockException.badRequest(
                    "Source, target, and LP funding accounts must be distinct"
            );
        }
        if (isBlank(source.selfTradeGroupId())) {
            throw StockException.conflict(
                    "Distribution source must have a self-trade group"
            );
        }
        if (source.selfTradeGroupId().equals(
                        target.selfTradeGroupId()
                )) {
            throw StockException.conflict(
                    "Distribution source and LP target cannot share a self-trade group"
            );
        }
    }

    private void requireCapacity(
            Target target,
            SourceAccount source,
            LiquidityTarget liquidity,
            FundingSource fundingSource,
            long targetQuantity
    ) {
        long availableSource = Math.subtractExact(
                source.quantity(),
                source.reservedQuantity()
        );
        if (availableSource < targetQuantity) {
            throw StockException.conflict(
                    "Distribution source inventory is insufficient: available="
                            + availableSource + ", required=" + targetQuantity
            );
        }
        if (liquidity.reservedQuantity() != 0L) {
            throw StockException.conflict(
                    "Target LP must have zero reserved inventory"
            );
        }
        long projectedTargetQuantity = Math.addExact(
                liquidity.quantity(),
                targetQuantity
        );
        if (projectedTargetQuantity > target.currentTradableShares()) {
            throw StockException.conflict(
                    "Target LP inventory would exceed current tradable shares"
            );
        }
        BigDecimal upperPriceMultiplier = BigDecimal.ONE.add(
                target.priceLimitRate().movePointLeft(2)
        );
        BigDecimal requiredPlanCash = target.currentPrice()
                .multiply(upperPriceMultiplier)
                .multiply(BigDecimal.valueOf(targetQuantity))
                .setScale(2, RoundingMode.CEILING);
        if (liquidity.cashBalance()
                .add(fundingSource.cashBalance())
                .compareTo(requiredPlanCash) < 0) {
            throw StockException.conflict(
                    "LP cohort cannot fund the full distribution plan at the price-limit ceiling"
            );
        }
    }

    private void requireNoOpenOrders(
            long sourceAccountId,
            long targetAccountId,
            long fundingSourceAccountId,
            String symbol
    ) {
        long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_order
                         where status in ('PENDING', 'PARTIALLY_FILLED')
                           and quantity > filled_quantity
                           and (
                             (account_id = :sourceAccountId and symbol = :symbol)
                             or account_id = :targetAccountId
                             or account_id = :fundingSourceAccountId
                           )
                        """
                )
                .param("sourceAccountId", sourceAccountId)
                .param("targetAccountId", targetAccountId)
                .param("fundingSourceAccountId", fundingSourceAccountId)
                .param("symbol", symbol)
                .query(Long.class)
                .single();
        if (count != 0L) {
            throw StockException.conflict(
                    "Distribution accounts must have no open orders"
            );
        }
    }

    private void requireSourceSupplyCompatibility(
            Target target,
            SourceAccount source,
            String symbol,
            long targetQuantity,
            LocalDate expectedEffectiveDate
    ) {
        if ("MANUAL_PARTICIPANT".equals(source.participantCategory())) {
            requireNoCompetingUnderwriterSupply(symbol);
            return;
        }

        List<UnderwriterCheckpoint> checkpoints = jdbcClient.sql(
                        """
                        select contract.id, contract.contract_code,
                               contract.account_id, contract.status,
                               contract.policy_version,
                               policy.version_no, policy.status as policy_status,
                               policy.effective_business_date,
                               policy.config_json
                          from stock_underwriting_contract contract
                          join stock_market_policy_version policy
                            on policy.policy_scope = 'UNDERWRITING_CONTRACT'
                           and policy.scope_key = contract.contract_code
                         where contract.symbol = :symbol
                           and (
                             (
                               contract.status = 'ALLOCATED'
                               and policy.status = 'SCHEDULED'
                               and policy.version_no =
                                   contract.policy_version + 1
                             )
                             or (
                               contract.status = 'STABILIZING'
                               and policy.status = 'ACTIVE'
                               and policy.version_no = contract.policy_version
                             )
                           )
                         order by contract.id, policy.version_no
                         for update
                        """
                )
                .param("symbol", symbol)
                .query((rs, rowNum) -> new UnderwriterCheckpoint(
                        rs.getLong("id"),
                        rs.getString("contract_code"),
                        rs.getLong("account_id"),
                        rs.getString("status"),
                        rs.getLong("policy_version"),
                        rs.getLong("version_no"),
                        rs.getString("policy_status"),
                        rs.getObject("effective_business_date", LocalDate.class),
                        rs.getString("config_json")
                ))
                .list();
        if (checkpoints.size() != 1) {
            throw StockException.conflict(
                    "Underwriting liquidity distribution requires exactly one "
                            + "scheduled or active checkpoint for the symbol"
            );
        }
        UnderwriterCheckpoint checkpoint = checkpoints.getFirst();
        UnderwriterCheckpointConfig config = parseCheckpointConfig(
                checkpoint.configJson()
        );
        if (checkpoint.accountId() != source.accountId()
                || config.contractId() != checkpoint.contractId()
                || !checkpoint.contractCode().equals(config.contractCode())
                || !symbol.equals(config.symbol())
                || config.contractVersion() != target.contractVersion()
                || config.referenceDailyVolume()
                != target.referenceDailyVolume()) {
            throw StockException.conflict(
                    "Underwriting liquidity distribution does not own the "
                            + "scaled-market checkpoint"
            );
        }
        long filledQuantity = jdbcClient.sql(
                        """
                        select coalesce(sum(execution.quantity), 0)
                          from stock_order_strategy_origin origin
                          join stock_execution execution
                            on execution.order_id = origin.order_id
                           and execution.side = 'SELL'
                           and execution.source = 'INTERNAL_ORDER_BOOK'
                         where origin.origin_type = 'ISSUE_UNDERWRITER'
                           and origin.underwriting_contract_id = :contractId
                           and origin.policy_version = :policyVersion
                        """
                )
                .param("contractId", checkpoint.contractId())
                .param("policyVersion", checkpoint.policyVersion())
                .query(Long.class)
                .single();
        long remainingQuantity = Math.subtractExact(
                config.requiredCheckpointQuantity(),
                filledQuantity
        );
        if (remainingQuantity <= 0L || targetQuantity != remainingQuantity) {
            throw StockException.conflict(
                    "Underwriting liquidity distribution quantity must equal "
                            + "the checkpoint remainder: " + remainingQuantity
            );
        }
        if (expectedEffectiveDate != null
                && !expectedEffectiveDate.equals(
                        checkpoint.effectiveBusinessDate()
                )) {
            throw StockException.conflict(
                    "Underwriting checkpoint and liquidity distribution must "
                            + "start at the same opening"
            );
        }
        if ("ACTIVE".equals(checkpoint.policyStatus())) {
            long expectedDailyLimit = scaledQuantity(
                    target.referenceDailyVolume(),
                    DAILY_LIMIT_RATE
            );
            long expectedSingleLimit = scaledQuantity(
                    target.referenceDailyVolume(),
                    SINGLE_ORDER_RATE
            );
            if (config.dailyQuantityLimit() == null
                    || config.maxOrderQuantity() == null
                    || config.dailyQuantityLimit() != expectedDailyLimit
                    || config.maxOrderQuantity() != expectedSingleLimit) {
                throw StockException.conflict(
                        "Active underwriting checkpoint limits do not match "
                                + "the liquidity distribution plan"
                );
            }
        }
    }

    private void requireNoCompetingUnderwriterSupply(String symbol) {
        long count = jdbcClient.sql(
                        """
                        select count(distinct contract.id)
                          from stock_underwriting_contract contract
                         where contract.symbol = :symbol
                           and (
                             contract.status = 'STABILIZING'
                             or exists (
                               select 1
                                 from stock_market_policy_version policy
                                where policy.policy_scope =
                                      'UNDERWRITING_CONTRACT'
                                  and policy.scope_key =
                                      contract.contract_code
                                  and policy.status = 'SCHEDULED'
                             )
                           )
                        """
                )
                .param("symbol", symbol)
                .query(Long.class)
                .single();
        if (count != 0L) {
            throw StockException.conflict(
                    "Manual liquidity distribution requires the symbol's "
                            + "underwriting checkpoint to be suspended"
            );
        }
    }

    private UnderwriterCheckpointConfig parseCheckpointConfig(
            String configJson
    ) {
        try {
            JsonNode root = objectMapper.readTree(configJson);
            if (root != null && root.isTextual()) {
                root = objectMapper.readTree(root.textValue());
            }
            if (root == null
                    || !root.isObject()
                    || !DISTRIBUTION_CHECKPOINT_PRESET.equals(
                            requiredText(root, "preset")
                    )
                    || !"ACTIVATE_SUPPLY".equals(
                            requiredText(root, "activationAction")
                    )) {
                throw new IllegalArgumentException("preset");
            }
            return new UnderwriterCheckpointConfig(
                    requiredPositiveLong(root, "contractId"),
                    requiredText(root, "contractCode"),
                    requiredText(root, "symbol"),
                    requiredPositiveLong(
                            root,
                            "capacityReferenceContractVersion"
                    ),
                    requiredPositiveLong(
                            root,
                            "capacityReferenceDailyVolume"
                    ),
                    requiredPositiveLong(
                            root,
                            "requiredCheckpointQuantity"
                    ),
                    optionalPositiveLong(
                            root,
                            "dailySubmissionQuantityLimit"
                    ),
                    optionalPositiveLong(
                            root,
                            "singleOrderQuantityLimit"
                    )
            );
        } catch (JsonProcessingException | IllegalArgumentException ex) {
            throw StockException.conflict(
                    "Underwriting checkpoint policy is not a valid scaled-market contract"
            );
        }
    }

    private long requiredPositiveLong(JsonNode root, String fieldName) {
        JsonNode value = root.get(fieldName);
        if (value == null
                || !value.isIntegralNumber()
                || value.longValue() <= 0L) {
            throw new IllegalArgumentException(fieldName);
        }
        return value.longValue();
    }

    private Long optionalPositiveLong(JsonNode root, String fieldName) {
        JsonNode value = root.get(fieldName);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isIntegralNumber() || value.longValue() <= 0L) {
            throw new IllegalArgumentException(fieldName);
        }
        return value.longValue();
    }

    private String requiredText(JsonNode root, String fieldName) {
        JsonNode value = root.get(fieldName);
        String parsed = value == null || value.isNull()
                ? ""
                : value.asText().trim();
        if (parsed.isEmpty() || parsed.length() > 100) {
            throw new IllegalArgumentException(fieldName);
        }
        return parsed;
    }

    private void requireNoOpenPlan(long excludedPlanId) {
        long count = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_liquidity_distribution_plan
                         where status in ('DRAFT', 'SCHEDULED', 'ACTIVE')
                           and plan_id <> :excludedPlanId
                        """
                )
                .param("excludedPlanId", excludedPlanId)
                .query(Long.class)
                .single();
        if (count != 0L) {
            throw StockException.conflict(
                    "Complete the current liquidity distribution plan before creating another"
            );
        }
    }

    private void requireEnabled() {
        if (!enabled) {
            throw StockException.conflict(
                    "Scaled-market liquidity distribution is disabled"
            );
        }
    }

    private void requireSourceSnapshot(
            PlanRow plan,
            SourceAccount source,
            LiquidityTarget target,
            FundingSource fundingSource
    ) {
        if (plan.sourceOpeningQuantity() != source.quantity()
                || plan.sourceOpeningReservedQuantity()
                != source.reservedQuantity()
                || plan.targetAccountId() != target.accountId()
                || plan.targetOpeningQuantity() != target.quantity()
                || plan.targetOpeningCash().compareTo(
                        target.cashBalance()
                ) != 0
                || plan.fundingSourceOpeningCash().compareTo(
                        fundingSource.cashBalance()
                ) != 0) {
            throw StockException.conflict(
                    "Liquidity distribution source snapshot changed after draft creation"
            );
        }
    }

    private long insertPlan(
            long contractVersion,
            String symbol,
            SourceAccount source,
            LiquidityTarget target,
            FundingSource fundingSource,
            long targetQuantity,
            long referenceDailyVolume,
            long dailyQuantityLimit,
            long maxOrderQuantity,
            LocalDate sourceBusinessDate,
            String reason,
            String actor,
            LocalDateTime now
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        int updated = jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    insert into stock_scaled_market_liquidity_distribution_plan(
                        contract_version, symbol,
                        source_account_id, source_participant_category,
                        target_account_id, target_liquidity_mandate_id,
                        target_participant_id, funding_source_account_id,
                        status, target_quantity, reference_daily_volume,
                        daily_quantity_limit, max_order_quantity,
                        source_opening_quantity,
                        source_opening_reserved_quantity,
                        target_opening_quantity, target_opening_cash,
                        funding_source_opening_cash,
                        submitted_quantity, filled_quantity, filled_amount,
                        transferred_cash_amount, source_business_date,
                        effective_business_date, state_reason,
                        change_reason, created_by, created_at,
                        scheduled_by, scheduled_at, activated_at,
                        completed_at, failed_at, failure_message, updated_at
                    ) values (
                        ?, ?, ?, ?, ?, ?, ?, ?,
                        'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?,
                        0, 0, 0.00, 0.00, ?, null, 'DRAFT_CREATED',
                        ?, ?, ?, null, null, null, null, null, null, ?
                    )
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            int index = 1;
            statement.setLong(index++, contractVersion);
            statement.setString(index++, symbol);
            statement.setLong(index++, source.accountId());
            statement.setString(index++, source.participantCategory());
            statement.setLong(index++, target.accountId());
            statement.setLong(index++, target.mandateId());
            statement.setLong(index++, target.participantId());
            statement.setLong(index++, fundingSource.accountId());
            statement.setLong(index++, targetQuantity);
            statement.setLong(index++, referenceDailyVolume);
            statement.setLong(index++, dailyQuantityLimit);
            statement.setLong(index++, maxOrderQuantity);
            statement.setLong(index++, source.quantity());
            statement.setLong(index++, source.reservedQuantity());
            statement.setLong(index++, target.quantity());
            statement.setBigDecimal(index++, money(target.cashBalance()));
            statement.setBigDecimal(
                    index++,
                    money(fundingSource.cashBalance())
            );
            statement.setObject(index++, sourceBusinessDate);
            statement.setString(index++, reason);
            statement.setString(index++, actor);
            statement.setObject(index++, now);
            statement.setObject(index, now);
            return statement;
        }, keyHolder);
        if (updated != 1 || keyHolder.getKey() == null) {
            throw new IllegalStateException(
                    "Liquidity distribution plan insert did not return one key"
            );
        }
        return keyHolder.getKey().longValue();
    }

    private PlanRow lockPlan(long planId, String status) {
        return jdbcClient.sql(
                        planSelect()
                                + " where plan_id = :planId and status = :status for update"
                )
                .param("planId", planId)
                .param("status", status)
                .query(planMapper())
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Liquidity distribution plan is not " + status
                ));
    }

    private String planSelect() {
        return """
                select plan_id, contract_version, symbol,
                       source_account_id, source_participant_category,
                       target_account_id, target_liquidity_mandate_id,
                       target_participant_id, funding_source_account_id,
                       status, target_quantity, reference_daily_volume,
                       daily_quantity_limit, max_order_quantity,
                       source_opening_quantity,
                       source_opening_reserved_quantity,
                       target_opening_quantity, target_opening_cash,
                       funding_source_opening_cash,
                       submitted_quantity, filled_quantity, filled_amount,
                       transferred_cash_amount, source_business_date,
                       effective_business_date, state_reason,
                       change_reason, created_by, created_at,
                       scheduled_by, scheduled_at, activated_at,
                       completed_at, failed_at, failure_message, updated_at
                  from stock_scaled_market_liquidity_distribution_plan
                """;
    }

    private org.springframework.jdbc.core.RowMapper<PlanRow> planMapper() {
        return (rs, rowNum) -> new PlanRow(
                rs.getLong("plan_id"),
                rs.getLong("contract_version"),
                rs.getString("symbol"),
                rs.getLong("source_account_id"),
                rs.getString("source_participant_category"),
                rs.getLong("target_account_id"),
                rs.getLong("target_liquidity_mandate_id"),
                rs.getLong("target_participant_id"),
                rs.getLong("funding_source_account_id"),
                rs.getString("status"),
                rs.getLong("target_quantity"),
                rs.getLong("reference_daily_volume"),
                rs.getLong("daily_quantity_limit"),
                rs.getLong("max_order_quantity"),
                rs.getLong("source_opening_quantity"),
                rs.getLong("source_opening_reserved_quantity"),
                rs.getLong("target_opening_quantity"),
                rs.getBigDecimal("target_opening_cash"),
                rs.getBigDecimal("funding_source_opening_cash"),
                rs.getLong("submitted_quantity"),
                rs.getLong("filled_quantity"),
                rs.getBigDecimal("filled_amount"),
                rs.getBigDecimal("transferred_cash_amount"),
                rs.getObject("source_business_date", LocalDate.class),
                rs.getObject("effective_business_date", LocalDate.class),
                rs.getString("state_reason"),
                rs.getString("change_reason"),
                rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getString("scheduled_by"),
                rs.getObject("scheduled_at", LocalDateTime.class),
                rs.getObject("activated_at", LocalDateTime.class),
                rs.getObject("completed_at", LocalDateTime.class),
                rs.getObject("failed_at", LocalDateTime.class),
                rs.getString("failure_message"),
                rs.getObject("updated_at", LocalDateTime.class)
        );
    }

    private long scaledQuantity(long reference, BigDecimal rate) {
        return Math.max(
                1L,
                BigDecimal.valueOf(reference)
                        .multiply(rate)
                        .setScale(0, RoundingMode.DOWN)
                        .longValueExact()
        );
    }

    private long divideCeiling(long numerator, long denominator) {
        return Math.floorDiv(
                Math.addExact(numerator, denominator - 1L),
                denominator
        );
    }

    private long requirePositive(Long value, String label) {
        if (value == null || value <= 0L) {
            throw StockException.badRequest(label + " must be positive");
        }
        return value;
    }

    private String requireSymbol(String symbol) {
        if (symbol == null
                || !symbol.matches("[A-Z0-9._-]{1,20}")) {
            throw StockException.badRequest(
                    "Liquidity distribution symbol is required and must be canonical"
            );
        }
        return symbol;
    }

    private String normalizeReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw StockException.badRequest(
                    "Liquidity distribution change reason is required"
            );
        }
        String normalized = reason.trim();
        if (normalized.length() > 500) {
            throw StockException.badRequest(
                    "Liquidity distribution change reason is too long"
            );
        }
        return normalized;
    }

    private String normalizeActor(String actor) {
        String normalized = actor == null ? "system" : actor.trim();
        if (normalized.isBlank() || normalized.length() > 64) {
            throw StockException.badRequest(
                    "Liquidity distribution actor is invalid"
            );
        }
        return normalized;
    }

    private BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record Target(
            long contractVersion,
            String contractStatus,
            String lifecycleStatus,
            long referenceDailyVolume,
            long currentTradableShares,
            BigDecimal priceLimitRate,
            BigDecimal currentPrice
    ) {
    }

    private record UnderwriterCheckpoint(
            long contractId,
            String contractCode,
            long accountId,
            String contractStatus,
            long contractPolicyVersion,
            long policyVersion,
            String policyStatus,
            LocalDate effectiveBusinessDate,
            String configJson
    ) {
    }

    private record UnderwriterCheckpointConfig(
            long contractId,
            String contractCode,
            String symbol,
            long contractVersion,
            long referenceDailyVolume,
            long requiredCheckpointQuantity,
            Long dailyQuantityLimit,
            Long maxOrderQuantity
    ) {
    }

    private record SourceAccount(
            long accountId,
            String status,
            String participantCategory,
            String selfTradeGroupId,
            long quantity,
            long reservedQuantity
    ) {
    }

    private record LiquidityTarget(
            long mandateId,
            long accountId,
            long participantId,
            String mandateStatus,
            String executionMode,
            String accountStatus,
            String participantCategory,
            String selfTradeGroupId,
            BigDecimal cashBalance,
            long quantity,
            long reservedQuantity,
            String accountRole,
            String deskCode,
            String participantStatus,
            String participantType,
            String participantSelfTradeGroupId
    ) {
    }

    private record FundingSource(
            long accountId,
            String status,
            String participantCategory,
            String selfTradeGroupId,
            BigDecimal cashBalance,
            String accountRole,
            String participantStatus,
            String participantType,
            String participantSelfTradeGroupId
    ) {
    }

    private record PlanRow(
            long planId,
            long contractVersion,
            String symbol,
            long sourceAccountId,
            String sourceParticipantCategory,
            long targetAccountId,
            long targetLiquidityMandateId,
            long targetParticipantId,
            long fundingSourceAccountId,
            String status,
            long targetQuantity,
            long referenceDailyVolume,
            long dailyQuantityLimit,
            long maxOrderQuantity,
            long sourceOpeningQuantity,
            long sourceOpeningReservedQuantity,
            long targetOpeningQuantity,
            BigDecimal targetOpeningCash,
            BigDecimal fundingSourceOpeningCash,
            long submittedQuantity,
            long filledQuantity,
            BigDecimal filledAmount,
            BigDecimal transferredCashAmount,
            LocalDate sourceBusinessDate,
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
            String failureMessage,
            LocalDateTime updatedAt
    ) {
    }
}
