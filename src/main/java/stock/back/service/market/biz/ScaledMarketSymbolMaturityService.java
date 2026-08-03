package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketSymbolMaturityRequest;
import stock.back.service.market.vo.ScaledMarketSymbolMaturityResponse;
import web.common.core.simulation.SimulationClockSnapshot;

@Service
public class ScaledMarketSymbolMaturityService {

    private static final BigDecimal FULLY_DISTRIBUTED =
            BigDecimal.ONE.setScale(8);

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;
    private final MarketRoleActivationDateService activationDateService;

    public ScaledMarketSymbolMaturityService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard,
            MarketRoleActivationDateService activationDateService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
        this.activationDateService = activationDateService;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketSymbolMaturityResponse promote(
            long contractVersion,
            String symbol,
            ScaledMarketSymbolMaturityRequest request,
            String changedBy
    ) {
        if (contractVersion <= 0L) {
            throw StockException.badRequest(
                    "Scaled-market contract version must be positive"
            );
        }
        String normalizedSymbol = normalizeSymbol(symbol);
        String reason = normalizeReason(request);
        String actor = normalizeActor(changedBy);
        LocalDate activeBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcMutationPermit(
                        "scaled-market symbol maturity promotion"
                );
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        LocalDate effectiveBusinessDate =
                activationDateService.resolveNextOpeningDate(
                        clock,
                        activeBusinessDate
                );
        LocalDateTime createdAt = clock.simulationDateTime();

        Contract contract = lockDraftContract(contractVersion);
        Target target = lockTarget(contractVersion, normalizedSymbol);
        requireLifecycleEligible(target);
        requireMaturityCapacity(contract);
        requireOnePrimaryChangePerBusinessDate(
                contractVersion,
                effectiveBusinessDate
        );

        RuntimeSymbol runtime = lockRuntimeSymbol(normalizedSymbol);
        Underwriter underwriter = lockUnderwriter(normalizedSymbol);
        HoldingState holdings = lockHoldingState(normalizedSymbol);
        LatestClose latestClose = findLatestCompletedClose(normalizedSymbol);
        requirePromotionReady(
                normalizedSymbol,
                target,
                runtime,
                underwriter,
                holdings,
                latestClose,
                activeBusinessDate
        );

        long changeId = insertChange(
                contractVersion,
                normalizedSymbol,
                target,
                runtime,
                underwriter,
                latestClose,
                effectiveBusinessDate,
                reason,
                actor,
                createdAt
        );
        int updated = jdbcTemplate.update(
                """
                update stock_scaled_market_symbol_target
                   set distributed_tradable_share_rate = ?,
                       lifecycle_status = 'MATURE',
                       activation_business_date = ?,
                       updated_at = ?
                 where contract_version = ?
                   and symbol = ?
                   and lifecycle_status = ?
                   and distributed_tradable_share_rate = ?
                """,
                FULLY_DISTRIBUTED,
                effectiveBusinessDate,
                createdAt,
                contractVersion,
                normalizedSymbol,
                target.lifecycleStatus(),
                target.distributedShareRate()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Scaled-market symbol target changed before maturity promotion: "
                            + normalizedSymbol
            );
        }
        return new ScaledMarketSymbolMaturityResponse(
                changeId,
                contractVersion,
                normalizedSymbol,
                target.lifecycleStatus(),
                "MATURE",
                target.distributedShareRate(),
                FULLY_DISTRIBUTED,
                runtime.issuedShares(),
                runtime.tradableShares(),
                underwriter.holdingQuantity(),
                latestClose.closeRunId(),
                latestClose.businessDate(),
                effectiveBusinessDate,
                reason,
                actor,
                createdAt
        );
    }

    private Contract lockDraftContract(long contractVersion) {
        return jdbcClient.sql(
                        """
                        select contract_version, target_mature_symbol_count
                          from stock_scaled_market_contract
                         where contract_version = :contractVersion
                           and status = 'DRAFT'
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .query((rs, rowNum) -> new Contract(
                        rs.getLong("contract_version"),
                        rs.getInt("target_mature_symbol_count")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Exactly one DRAFT scaled-market contract is required: "
                                + contractVersion
                ));
    }

    private Target lockTarget(long contractVersion, String symbol) {
        return jdbcClient.sql(
                        """
                        select lifecycle_status,
                               distributed_tradable_share_rate,
                               pre_rebase_issued_shares,
                               pre_rebase_tradable_shares,
                               pre_rebase_reference_price
                          from stock_scaled_market_symbol_target
                         where contract_version = :contractVersion
                           and symbol = :symbol
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .param("symbol", symbol)
                .query((rs, rowNum) -> new Target(
                        rs.getString("lifecycle_status"),
                        rs.getBigDecimal("distributed_tradable_share_rate"),
                        rs.getObject("pre_rebase_issued_shares", Long.class),
                        rs.getObject("pre_rebase_tradable_shares", Long.class),
                        rs.getBigDecimal("pre_rebase_reference_price")
                ))
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Scaled-market symbol target not found: " + symbol
                ));
    }

    private void requireLifecycleEligible(Target target) {
        if (!List.of("PREPARING", "PRE_OPEN", "STRESS")
                .contains(target.lifecycleStatus())) {
            throw StockException.conflict(
                    "Scaled-market symbol cannot promote to MATURE from "
                            + target.lifecycleStatus()
            );
        }
    }

    private void requireMaturityCapacity(Contract contract) {
        Integer matureCount = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_scaled_market_symbol_target
                         where contract_version = :contractVersion
                           and lifecycle_status = 'MATURE'
                        """
                )
                .param("contractVersion", contract.contractVersion())
                .query(Integer.class)
                .single();
        int currentCount = matureCount == null ? 0 : matureCount;
        if (currentCount >= contract.targetMatureSymbolCount()) {
            throw StockException.conflict(
                    "Scaled-market mature symbol target is already reached"
            );
        }
    }

    private void requireOnePrimaryChangePerBusinessDate(
            long contractVersion,
            LocalDate effectiveBusinessDate
    ) {
        Long existing = jdbcClient.sql(
                        """
                        select change_id
                          from stock_scaled_market_symbol_maturity_change
                         where contract_version = :contractVersion
                           and effective_business_date = :effectiveBusinessDate
                         for update
                        """
                )
                .param("contractVersion", contractVersion)
                .param("effectiveBusinessDate", effectiveBusinessDate)
                .query(Long.class)
                .optional()
                .orElse(null);
        if (existing != null) {
            throw StockException.conflict(
                    "Only one symbol maturity change is allowed per business date: "
                            + effectiveBusinessDate
            );
        }
    }

    private RuntimeSymbol lockRuntimeSymbol(String symbol) {
        return jdbcClient.sql(
                        """
                        select instrument.issued_shares,
                               instrument.tradable_shares,
                               instrument.initial_price,
                               instrument.enabled as instrument_enabled,
                               market.enabled as market_enabled,
                               market.market_status
                          from stock_order_book_instrument instrument
                          join stock_order_book_market_config market
                            on market.symbol = instrument.symbol
                         where instrument.symbol = :symbol
                         for update
                        """
                )
                .param("symbol", symbol)
                .query((rs, rowNum) -> new RuntimeSymbol(
                        rs.getLong("issued_shares"),
                        rs.getLong("tradable_shares"),
                        rs.getBigDecimal("initial_price"),
                        rs.getBoolean("instrument_enabled"),
                        rs.getBoolean("market_enabled"),
                        rs.getString("market_status")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Scaled-market symbol is not provisioned: " + symbol
                ));
    }

    private Underwriter lockUnderwriter(String symbol) {
        List<Underwriter> rows = jdbcClient.sql(
                        """
                        select contract.id, contract.status,
                               contract.account_id,
                               coalesce(holding.quantity, 0)
                                   as holding_quantity,
                               coalesce(holding.reserved_quantity, 0)
                                   as reserved_quantity
                          from stock_underwriting_contract contract
                          left join stock_holding holding
                            on holding.account_id = contract.account_id
                           and holding.symbol = contract.symbol
                         where contract.symbol = :symbol
                           and contract.status <> 'CANCELLED'
                         order by contract.id
                         for update
                        """
                )
                .param("symbol", symbol)
                .query((rs, rowNum) -> new Underwriter(
                        rs.getLong("id"),
                        rs.getString("status"),
                        rs.getLong("account_id"),
                        rs.getLong("holding_quantity"),
                        rs.getLong("reserved_quantity")
                ))
                .list();
        if (rows.size() != 1) {
            throw StockException.conflict(
                    "Exactly one underwriting contract is required for maturity: "
                            + symbol
            );
        }
        return rows.getFirst();
    }

    private HoldingState lockHoldingState(String symbol) {
        List<HoldingRow> holdings = jdbcClient.sql(
                        """
                        select id, quantity, reserved_quantity
                          from stock_holding
                         where symbol = :symbol
                         order by account_id
                         for update
                        """
                )
                .param("symbol", symbol)
                .query((rs, rowNum) -> new HoldingRow(
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity")
                ))
                .list();
        long quantity = holdings.stream()
                .mapToLong(HoldingRow::quantity)
                .reduce(0L, Math::addExact);
        long reserved = holdings.stream()
                .mapToLong(HoldingRow::reservedQuantity)
                .reduce(0L, Math::addExact);
        return new HoldingState(quantity, reserved);
    }

    private LatestClose findLatestCompletedClose(String symbol) {
        return jdbcClient.sql(
                        """
                        select snapshot.close_run_id,
                               snapshot.simulation_trade_date
                          from stock_order_book_daily_snapshot snapshot
                          join stock_market_close_run close_run
                            on close_run.id = snapshot.close_run_id
                           and close_run.status = 'COMPLETED'
                         where snapshot.symbol = :symbol
                         order by snapshot.simulation_trade_date desc,
                                  snapshot.close_run_id desc
                         limit 1
                        """
                )
                .param("symbol", symbol)
                .query((rs, rowNum) -> new LatestClose(
                        rs.getLong("close_run_id"),
                        rs.getObject(
                                "simulation_trade_date",
                                LocalDate.class
                        )
                ))
                .optional()
                .orElse(null);
    }

    private void requirePromotionReady(
            String symbol,
            Target target,
            RuntimeSymbol runtime,
            Underwriter underwriter,
            HoldingState holdings,
            LatestClose latestClose,
            LocalDate activeBusinessDate
    ) {
        boolean noPreRebaseSourceContract =
                target.preRebaseIssuedShares() == null
                        && target.preRebaseTradableShares() == null
                        && target.preRebaseReferencePrice() == null;
        boolean completePreRebaseSourceContract =
                target.preRebaseIssuedShares() != null
                        && target.preRebaseTradableShares() != null
                        && target.preRebaseReferencePrice() != null;
        boolean runtimeMatchesPreRebaseSource =
                noPreRebaseSourceContract
                        || (completePreRebaseSourceContract
                        && runtime.issuedShares()
                        == target.preRebaseIssuedShares()
                        && runtime.tradableShares()
                        == target.preRebaseTradableShares()
                        && runtime.initialPrice().compareTo(
                                target.preRebaseReferencePrice()
                        ) == 0);
        long openOrders = count(
                """
                select count(*)
                  from stock_order
                 where symbol = :symbol
                   and status in ('PENDING', 'PARTIALLY_FILLED')
                   and quantity > filled_quantity
                """,
                symbol
        );
        long activeIntents = count(
                """
                select count(*)
                  from stock_auto_participant_order_intent
                 where symbol = :symbol
                   and status = 'ACTIVE'
                """,
                symbol
        );
        long activePolicies = count(
                """
                select count(*)
                  from stock_market_policy_version policy
                  join stock_underwriting_contract contract
                    on contract.contract_code = policy.scope_key
                 where contract.symbol = :symbol
                   and policy.policy_scope = 'UNDERWRITING_CONTRACT'
                   and policy.status in ('ACTIVE', 'SCHEDULED')
                """,
                symbol
        );
        boolean currentBusinessDateClose =
                latestClose != null
                        && activeBusinessDate.equals(latestClose.businessDate());
        if (!runtime.instrumentEnabled()
                || !runtime.marketEnabled()
                || !"CLOSED".equals(runtime.marketStatus())
                || !runtimeMatchesPreRebaseSource
                || runtime.issuedShares() <= 0L
                || runtime.tradableShares() <= 0L
                || runtime.tradableShares() > runtime.issuedShares()
                || holdings.quantity() != runtime.issuedShares()
                || holdings.reservedQuantity() != 0L
                || !"COMPLETED".equals(underwriter.status())
                || underwriter.holdingQuantity() != 0L
                || underwriter.reservedQuantity() != 0L
                || openOrders != 0L
                || activeIntents != 0L
                || activePolicies != 0L
                || !currentBusinessDateClose) {
            throw StockException.conflict(
                    "Scaled-market symbol is not maturity-ready: " + symbol
            );
        }
    }

    private long count(String sql, String symbol) {
        Long count = jdbcClient.sql(sql)
                .param("symbol", symbol)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private long insertChange(
            long contractVersion,
            String symbol,
            Target target,
            RuntimeSymbol runtime,
            Underwriter underwriter,
            LatestClose latestClose,
            LocalDate effectiveBusinessDate,
            String reason,
            String actor,
            LocalDateTime createdAt
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        int inserted = jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    """
                    insert into stock_scaled_market_symbol_maturity_change(
                        contract_version, symbol,
                        source_lifecycle_status, target_lifecycle_status,
                        source_contract_distributed_share_rate,
                        observed_distributed_share_rate,
                        source_issued_shares, source_tradable_shares,
                        source_underwriter_quantity, source_close_run_id,
                        source_business_date, effective_business_date,
                        change_reason, changed_by, created_at
                    ) values (
                        ?, ?, ?, 'MATURE', ?, ?,
                        ?, ?, ?, ?, ?, ?, ?, ?, ?
                    )
                    """,
                    Statement.RETURN_GENERATED_KEYS
            );
            int index = 1;
            statement.setLong(index++, contractVersion);
            statement.setString(index++, symbol);
            statement.setString(index++, target.lifecycleStatus());
            statement.setBigDecimal(index++, target.distributedShareRate());
            statement.setBigDecimal(index++, FULLY_DISTRIBUTED);
            statement.setLong(index++, runtime.issuedShares());
            statement.setLong(index++, runtime.tradableShares());
            statement.setLong(index++, underwriter.holdingQuantity());
            statement.setLong(index++, latestClose.closeRunId());
            statement.setObject(index++, latestClose.businessDate());
            statement.setObject(index++, effectiveBusinessDate);
            statement.setString(index++, reason);
            statement.setString(index++, actor);
            statement.setObject(index, createdAt);
            return statement;
        }, keyHolder);
        if (inserted != 1 || keyHolder.getKey() == null) {
            throw new IllegalStateException(
                    "Scaled-market maturity audit insertion failed"
            );
        }
        return keyHolder.getKey().longValue();
    }

    private String normalizeSymbol(String value) {
        String normalized = value == null
                ? ""
                : value.trim().toUpperCase(Locale.ROOT);
        if (!normalized.matches("[A-Z0-9]{2,20}")) {
            throw StockException.badRequest(
                    "Scaled-market symbol must be 2-20 uppercase letters or digits"
            );
        }
        return normalized;
    }

    private String normalizeReason(ScaledMarketSymbolMaturityRequest request) {
        String normalized = request == null || request.changeReason() == null
                ? ""
                : request.changeReason().trim();
        if (normalized.isEmpty() || normalized.length() > 500) {
            throw StockException.badRequest(
                    "Maturity change reason must contain 1 to 500 characters"
            );
        }
        return normalized;
    }

    private String normalizeActor(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isEmpty()) {
            normalized = "SYSTEM";
        }
        return normalized.length() <= 64
                ? normalized
                : normalized.substring(0, 64);
    }

    private record Contract(
            long contractVersion,
            int targetMatureSymbolCount
    ) {
    }

    private record Target(
            String lifecycleStatus,
            BigDecimal distributedShareRate,
            Long preRebaseIssuedShares,
            Long preRebaseTradableShares,
            BigDecimal preRebaseReferencePrice
    ) {
    }

    private record RuntimeSymbol(
            long issuedShares,
            long tradableShares,
            BigDecimal initialPrice,
            boolean instrumentEnabled,
            boolean marketEnabled,
            String marketStatus
    ) {
    }

    private record Underwriter(
            long contractId,
            String status,
            long accountId,
            long holdingQuantity,
            long reservedQuantity
    ) {
    }

    private record HoldingRow(long quantity, long reservedQuantity) {
    }

    private record HoldingState(long quantity, long reservedQuantity) {
    }

    private record LatestClose(long closeRunId, LocalDate businessDate) {
    }
}
