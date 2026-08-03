package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Locale;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.LiquidityProviderCashAdjustmentRequest;

@Service
public class LiquidityProviderCashAdjustmentService {

    private static final BigDecimal MAX_ADJUSTMENT_AMOUNT =
            new BigDecimal("99999999999999999.99");

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;

    public LiquidityProviderCashAdjustmentService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public void adjustCash(
            String symbol,
            LiquidityProviderCashAdjustmentRequest request,
            String changedBy
    ) {
        String normalizedSymbol = normalizeSymbol(symbol);
        String adjustmentType = normalizeAdjustmentType(
                request == null ? null : request.adjustmentType()
        );
        BigDecimal amount = normalizeAmount(request == null ? null : request.amount());

        LocalDate businessDate = marketLedgerFreezeGuard.acquireJdbcMutationPermit(
                "liquidity-provider cash adjustment"
        );
        LiquidityProviderCashTarget target = lockTarget(normalizedSymbol);
        validateTarget(target, businessDate);
        validateBalanceChange(target, adjustmentType, amount);

        LocalDateTime adjustedAt = simulationClockService.currentMarketDateTime();
        BigDecimal nextBalance = "DEPOSIT".equals(adjustmentType)
                ? target.cashBalance().add(amount)
                : target.cashBalance().subtract(amount);
        int updated = jdbcTemplate.update(
                """
                update stock_account
                   set cash_balance = ?,
                       updated_at = ?
                 where id = ?
                   and status = 'ACTIVE'
                   and cash_balance = ?
                """,
                nextBalance,
                adjustedAt,
                target.accountId(),
                target.cashBalance()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Liquidity-provider cash balance changed while the adjustment was being applied"
            );
        }
        insertCashFlow(
                target.accountId(),
                adjustmentType,
                amount,
                normalizeActor(changedBy),
                adjustedAt
        );
    }

    private LiquidityProviderCashTarget lockTarget(String symbol) {
        return jdbcClient.sql(
                        """
                        select mandate.mandate_code,
                               mandate.symbol,
                               mandate.execution_mode,
                               mandate.status as mandate_status,
                               participant.participant_type,
                               participant.status as participant_status,
                               participant.self_trade_group_id
                                   as participant_self_trade_group_id,
                               account.id as account_id,
                               account.user_key,
                               account.participant_category,
                               account.status as account_status,
                               account.self_trade_group_id
                                   as account_self_trade_group_id,
                               account.cash_balance,
                               mapping.account_role,
                               mapping.desk_code,
                               mapping.status as mapping_status,
                               mapping.effective_from,
                               mapping.effective_to
                          from stock_liquidity_mandate mandate
                          join stock_market_participant participant
                            on participant.id = mandate.participant_id
                          join stock_account account
                            on account.id = mandate.account_id
                          join stock_market_participant_account mapping
                            on mapping.participant_id = mandate.participant_id
                           and mapping.account_id = mandate.account_id
                         where mandate.symbol = :symbol
                         for update
                        """
                )
                .param("symbol", symbol)
                .query((rs, rowNum) -> new LiquidityProviderCashTarget(
                        rs.getString("mandate_code"),
                        rs.getString("symbol"),
                        rs.getString("execution_mode"),
                        rs.getString("mandate_status"),
                        rs.getString("participant_type"),
                        rs.getString("participant_status"),
                        rs.getString("participant_self_trade_group_id"),
                        rs.getLong("account_id"),
                        rs.getString("user_key"),
                        rs.getString("participant_category"),
                        rs.getString("account_status"),
                        rs.getString("account_self_trade_group_id"),
                        rs.getBigDecimal("cash_balance"),
                        rs.getString("account_role"),
                        rs.getString("desk_code"),
                        rs.getString("mapping_status"),
                        rs.getObject("effective_from", LocalDate.class),
                        rs.getObject("effective_to", LocalDate.class)
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Liquidity-provider mandate not found: " + symbol
                ));
    }

    private void validateTarget(
            LiquidityProviderCashTarget target,
            LocalDate businessDate
    ) {
        String expectedUserKey = "stock-liquidity-provider-"
                + target.symbol().toLowerCase(Locale.ROOT);
        boolean validSystemUserKey = target.accountUserKey() == null
                || expectedUserKey.equals(target.accountUserKey());
        boolean mappingEffective = target.effectiveFrom() != null
                && !target.effectiveFrom().isAfter(businessDate)
                && (target.effectiveTo() == null
                || !target.effectiveTo().isBefore(businessDate));
        if (!"LIVE".equals(target.executionMode())
                || (!"ACTIVE".equals(target.mandateStatus())
                && !"SUSPENDED".equals(target.mandateStatus()))
                || !"LIQUIDITY_PROVIDER".equals(target.participantType())
                || !"ACTIVE".equals(target.participantStatus())
                || !"LIQUIDITY_PROVIDER".equals(target.participantCategory())
                || !"ACTIVE".equals(target.accountStatus())
                || !validSystemUserKey
                || target.participantSelfTradeGroupId() == null
                || !target.participantSelfTradeGroupId().equals(
                target.accountSelfTradeGroupId()
        )
                || !"LIQUIDITY_PROVIDER".equals(target.accountRole())
                || !target.symbol().equals(target.deskCode())
                || !"ACTIVE".equals(target.mappingStatus())
                || !mappingEffective) {
            throw StockException.conflict(
                    "Liquidity-provider cash target identity is not valid: "
                            + target.mandateCode()
            );
        }
    }

    private void validateBalanceChange(
            LiquidityProviderCashTarget target,
            String adjustmentType,
            BigDecimal amount
    ) {
        if (target.cashBalance() == null || target.cashBalance().signum() < 0) {
            throw StockException.conflict(
                    "Liquidity-provider account has an invalid cash balance: "
                            + target.mandateCode()
            );
        }
        if ("DEPOSIT".equals(adjustmentType)
                && target.cashBalance().add(amount).compareTo(MAX_ADJUSTMENT_AMOUNT) > 0) {
            throw StockException.badRequest(
                    "Liquidity-provider cash deposit would exceed the account balance limit"
            );
        }
        if ("WITHDRAW".equals(adjustmentType)
                && target.cashBalance().compareTo(amount) < 0) {
            throw StockException.badRequest(
                    "Liquidity-provider cash balance is insufficient for this withdrawal"
            );
        }
    }

    private void insertCashFlow(
            long accountId,
            String adjustmentType,
            BigDecimal amount,
            String actor,
            LocalDateTime adjustedAt
    ) {
        int inserted = jdbcTemplate.update(
                """
                insert into stock_account_cash_flow(
                    account_id, flow_type, amount, reason, created_by,
                    corporate_action_id, corporate_action_entitlement_id,
                    effective_business_date, created_at
                ) values (?, ?, ?, ?, ?, null, null, null, ?)
                """,
                accountId,
                adjustmentType,
                amount,
                "DEPOSIT".equals(adjustmentType)
                        ? "ADMIN_DEPOSIT"
                        : "ADMIN_WITHDRAW",
                actor,
                adjustedAt
        );
        if (inserted != 1) {
            throw new IllegalStateException(
                    "Liquidity-provider cash adjustment must write exactly one ledger row"
            );
        }
    }

    private String normalizeSymbol(String value) {
        String normalized = value == null
                ? ""
                : value.trim().toUpperCase(Locale.ROOT);
        if (normalized.isBlank() || normalized.length() > 20
                || !normalized.matches("[A-Z0-9._-]+")) {
            throw StockException.badRequest("Liquidity-provider symbol is invalid");
        }
        return normalized;
    }

    private String normalizeAdjustmentType(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
        if (!"DEPOSIT".equals(normalized) && !"WITHDRAW".equals(normalized)) {
            throw StockException.badRequest(
                    "Liquidity-provider cash adjustment type must be DEPOSIT or WITHDRAW"
            );
        }
        return normalized;
    }

    private BigDecimal normalizeAmount(BigDecimal value) {
        if (value == null
                || value.signum() <= 0
                || value.compareTo(MAX_ADJUSTMENT_AMOUNT) > 0) {
            throw StockException.badRequest(
                    "Liquidity-provider cash adjustment amount must be positive and fit the account"
            );
        }
        try {
            return value.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException ex) {
            throw StockException.badRequest(
                    "Liquidity-provider cash adjustment amount supports at most two decimal places"
            );
        }
    }

    private String normalizeActor(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank()) {
            return "ADMIN";
        }
        return normalized.length() <= 64
                ? normalized
                : normalized.substring(0, 64);
    }

    private record LiquidityProviderCashTarget(
            String mandateCode,
            String symbol,
            String executionMode,
            String mandateStatus,
            String participantType,
            String participantStatus,
            String participantSelfTradeGroupId,
            long accountId,
            String accountUserKey,
            String participantCategory,
            String accountStatus,
            String accountSelfTradeGroupId,
            BigDecimal cashBalance,
            String accountRole,
            String deskCode,
            String mappingStatus,
            LocalDate effectiveFrom,
            LocalDate effectiveTo
    ) {
    }
}
