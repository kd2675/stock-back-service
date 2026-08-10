package stock.back.service.market.biz;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import stock.back.service.common.exception.StockException;
import stock.back.service.database.entity.StockAutoMarketConfig;
import stock.back.service.database.entity.StockCorporateAction;
import stock.back.service.database.entity.StockOrderBookInstrument;
import stock.back.service.database.entity.StockOrderBookMarketConfig;
import stock.back.service.database.entity.StockPrice;
import stock.back.service.database.repository.StockAutoMarketConfigRepository;
import stock.back.service.database.repository.StockCorporateActionRepository;
import stock.back.service.database.repository.StockInstrumentRepository;
import stock.back.service.database.repository.StockOrderBookInstrumentRepository;
import stock.back.service.database.repository.StockOrderBookMarketConfigRepository;
import stock.back.service.database.repository.StockPriceRepository;
import stock.back.service.market.vo.InitialIssueAllocationRequest;
import stock.back.service.market.vo.OrderBookInstrumentRequest;
import stock.back.service.market.vo.OrderBookInstrumentResponse;
import stock.back.service.market.vo.OrderBookInstrumentTradingRulesRequest;
import web.common.core.simulation.SimulationClockSnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

@Service
public class OrderBookInstrumentCommandService {

    private static final String ROLE_SEPARATED_MODE = "SCALED_ROLE_SEPARATED";
    private static final BigDecimal DEFAULT_TRADABLE_SHARE_RATE = new BigDecimal("0.500000");
    private static final BigDecimal MIN_TRADABLE_SHARE_RATE = new BigDecimal("0.200000");
    private static final BigDecimal MAX_TRADABLE_SHARE_RATE = new BigDecimal("0.850000");
    private static final String SYSTEM_CUSTODY_PARTICIPANT_CODE = "SYSTEM_CUSTODY";
    private static final String SYSTEM_CUSTODY_SELF_TRADE_GROUP =
            "SYSTEM_CUSTODY:DEFAULT";
    private static final String ISSUANCE_FLOAT_USER_KEY_PREFIX =
            "stock-issuance-float-";
    private static final String ISSUANCE_FLOAT_ACCOUNT_CODE_PREFIX =
            "FLOAT-";
    private static final String ISSUANCE_LOCKUP_USER_KEY_PREFIX =
            "stock-issuance-lockup-";
    private static final String ISSUANCE_LOCKUP_ACCOUNT_CODE_PREFIX =
            "LOCKUP-";

    private final StockInstrumentRepository stockInstrumentRepository;
    private final StockPriceRepository stockPriceRepository;
    private final StockAutoMarketConfigRepository stockAutoMarketConfigRepository;
    private final StockOrderBookInstrumentRepository stockOrderBookInstrumentRepository;
    private final StockOrderBookMarketConfigRepository stockOrderBookMarketConfigRepository;
    private final StockCorporateActionRepository stockCorporateActionRepository;
    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final MarketRoleParticipantResolver marketRoleParticipantResolver;
    private final SimulationClockService simulationClockService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;
    private final MarketNewsService marketNewsService;

    @Autowired
    public OrderBookInstrumentCommandService(
            StockInstrumentRepository stockInstrumentRepository,
            StockPriceRepository stockPriceRepository,
            StockAutoMarketConfigRepository stockAutoMarketConfigRepository,
            StockOrderBookInstrumentRepository stockOrderBookInstrumentRepository,
            StockOrderBookMarketConfigRepository stockOrderBookMarketConfigRepository,
            StockCorporateActionRepository stockCorporateActionRepository,
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard,
            MarketNewsService marketNewsService
    ) {
        this.stockInstrumentRepository = stockInstrumentRepository;
        this.stockPriceRepository = stockPriceRepository;
        this.stockAutoMarketConfigRepository = stockAutoMarketConfigRepository;
        this.stockOrderBookInstrumentRepository = stockOrderBookInstrumentRepository;
        this.stockOrderBookMarketConfigRepository = stockOrderBookMarketConfigRepository;
        this.stockCorporateActionRepository = stockCorporateActionRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.marketRoleParticipantResolver =
                new MarketRoleParticipantResolver(jdbcClient);
        this.simulationClockService = simulationClockService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
        this.marketNewsService = marketNewsService;
    }

    public OrderBookInstrumentCommandService(
            StockInstrumentRepository stockInstrumentRepository,
            StockPriceRepository stockPriceRepository,
            StockAutoMarketConfigRepository stockAutoMarketConfigRepository,
            StockOrderBookInstrumentRepository stockOrderBookInstrumentRepository,
            StockOrderBookMarketConfigRepository stockOrderBookMarketConfigRepository,
            StockCorporateActionRepository stockCorporateActionRepository,
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard
    ) {
        this(
                stockInstrumentRepository,
                stockPriceRepository,
                stockAutoMarketConfigRepository,
                stockOrderBookInstrumentRepository,
                stockOrderBookMarketConfigRepository,
                stockCorporateActionRepository,
                jdbcTemplate,
                simulationClockService,
                marketLedgerFreezeGuard,
                null
        );
    }

    @Transactional
    public OrderBookInstrumentResponse createOrderBookInstrument(OrderBookInstrumentRequest request) {
        String symbol = MarketTextNormalizer.symbol(request == null ? null : request.symbol());
        String name = MarketTextNormalizer.text(request == null ? null : request.name());
        String market = MarketTextNormalizer.text(request == null ? null : request.market());
        if (symbol.isBlank()) {
            throw StockException.badRequest("Symbol is required");
        }
        if (name.isBlank()) {
            throw StockException.badRequest("Name is required");
        }
        if (market.isBlank()) {
            market = "ORDERBOOK";
        }
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        LocalDate activeBusinessDate = marketLedgerFreezeGuard.acquireMutationPermit(
                "order-book instrument staging"
        );
        requireCompatibleBusinessDate(clock, activeBusinessDate);
        validateInstrumentRequest(symbol, name, market, request);
        if (stockInstrumentRepository.existsById(symbol)) {
            throw StockException.conflict("Symbol already exists in virtual price market: " + symbol);
        }
        if (stockOrderBookInstrumentRepository.existsById(symbol)) {
            throw StockException.conflict("Order book symbol already exists: " + symbol);
        }

        InitialIssueAllocationPlan allocationPlan = resolveInitialIssueAllocation(
                request.initialIssueAllocation(),
                request.issuedShares()
        );
        requireScaledMarketPreRebaseContract(
                symbol,
                market,
                request,
                allocationPlan
        );
        BigDecimal tickSize = KoreanStockTickSizePolicy.tickSizeForCurrentPrice(market, request.initialPrice());
        BigDecimal priceLimitRate = request.priceLimitRate() == null ? BigDecimal.valueOf(30) : request.priceLimitRate();
        LocalDateTime now = clock.simulationDateTime();
        StockOrderBookInstrument instrument = stockOrderBookInstrumentRepository.save(
                StockOrderBookInstrument.listedWithTradableShares(
                        symbol,
                        name,
                        market,
                        request.initialPrice(),
                        request.issuedShares(),
                        allocationPlan.tradableShares(),
                        tickSize,
                        priceLimitRate,
                        now
                )
        );
        StockCorporateAction initialIssue = stockCorporateActionRepository.save(
                StockCorporateAction.initialIssue(symbol, request.issuedShares(), request.initialPrice(), now)
        );
        stockOrderBookMarketConfigRepository.save(
                StockOrderBookMarketConfig.pendingActivation(symbol, now)
        );
        int recommendedMaxOrderQuantity =
                AutoMarketOrderQuantityLimitPolicy.recommendedMaxOrderQuantity(
                        request.initialPrice(),
                        allocationPlan.tradableShares()
                );
        stockAutoMarketConfigRepository.save(
                StockAutoMarketConfig.defaults(
                        symbol,
                        recommendedMaxOrderQuantity,
                        now
                )
        );
        stockPriceRepository.save(StockPrice.initial(symbol, request.initialPrice(), now));
        seedRoleSeparatedInitialAllocation(
                symbol,
                request.initialPrice(),
                request.issuedShares(),
                allocationPlan,
                initialIssue.getId(),
                now
        );
        if (marketNewsService != null) {
            marketNewsService.publishCorporateAction(initialIssue, "instrument-command");
        }
        return OrderBookInstrumentResponseMapper.toResponse(instrument, findPrice(instrument));
    }

    private void requireCompatibleBusinessDate(
            SimulationClockSnapshot clock,
            LocalDate activeBusinessDate
    ) {
        LocalDate simulationDate = clock.simulationDate();
        if (!simulationDate.equals(activeBusinessDate)
                && !simulationDate.equals(activeBusinessDate.plusDays(1))) {
            throw StockException.conflict(
                    "Simulation date is inconsistent with the active market business date: "
                            + "active=" + activeBusinessDate
                            + ", simulation=" + simulationDate
            );
        }
    }

    @Transactional
    public OrderBookInstrumentResponse updateTradingRules(String symbol, OrderBookInstrumentTradingRulesRequest request) {
        String normalizedSymbol = MarketTextNormalizer.symbol(symbol);
        if (normalizedSymbol.isBlank()) {
            throw StockException.badRequest("Symbol is required");
        }
        BigDecimal priceLimitRate = request == null ? null : request.priceLimitRate();
        validatePriceLimitRate(priceLimitRate);
        StockOrderBookInstrument instrument = stockOrderBookInstrumentRepository.findById(normalizedSymbol)
                .orElseThrow(() -> StockException.notFound("Unknown order book symbol: " + normalizedSymbol));
        instrument.updatePriceLimitRate(priceLimitRate);
        return OrderBookInstrumentResponseMapper.toResponse(instrument, findPrice(instrument));
    }

    private void validateInstrumentRequest(String symbol, String name, String market, OrderBookInstrumentRequest request) {
        if (!symbol.matches("[A-Z0-9]{2,20}")) {
            throw StockException.badRequest("Symbol must be 2-20 uppercase letters or digits");
        }
        if (name.length() > 120) {
            throw StockException.badRequest("Name must be 120 characters or less");
        }
        if (market.length() > 20) {
            throw StockException.badRequest("Market must be 20 characters or less");
        }
        if (request == null || request.initialPrice() == null || request.initialPrice().compareTo(BigDecimal.ZERO) <= 0) {
            throw StockException.badRequest("Initial price must be positive");
        }
        if (request.issuedShares() == null || request.issuedShares() <= 0) {
            throw StockException.badRequest("Issued shares must be positive");
        }
        validatePriceLimitRate(request.priceLimitRate() == null ? BigDecimal.valueOf(30) : request.priceLimitRate());
    }

    private void validatePriceLimitRate(BigDecimal priceLimitRate) {
        if (priceLimitRate == null || priceLimitRate.compareTo(BigDecimal.ZERO) <= 0 || priceLimitRate.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw StockException.badRequest("Price limit rate must be greater than 0 and 100 or less");
        }
    }

    private InitialIssueAllocationPlan resolveInitialIssueAllocation(
            InitialIssueAllocationRequest request,
            long issuedShares
    ) {
        String mode = request == null || request.mode() == null
                ? ROLE_SEPARATED_MODE
                : request.mode().trim().toUpperCase(Locale.ROOT);
        if (!ROLE_SEPARATED_MODE.equals(mode)) {
            throw StockException.badRequest("Unsupported initial-issue allocation mode: " + mode);
        }
        if (issuedShares < 2L) {
            throw StockException.badRequest(
                    "Role-separated issuance requires at least two issued shares"
            );
        }
        BigDecimal tradableRate = request == null || request.tradableShareRate() == null
                ? DEFAULT_TRADABLE_SHARE_RATE
                : request.tradableShareRate();
        if (tradableRate.compareTo(MIN_TRADABLE_SHARE_RATE) < 0
                || tradableRate.compareTo(MAX_TRADABLE_SHARE_RATE) > 0) {
            throw StockException.badRequest(
                    "Role-separated tradable-share rate must be between 0.20 and 0.85"
            );
        }
        long tradableShares = BigDecimal.valueOf(issuedShares)
                .multiply(tradableRate)
                .setScale(0, RoundingMode.DOWN)
                .longValueExact();
        if (tradableShares <= 0L || tradableShares >= issuedShares) {
            throw StockException.badRequest(
                    "Role-separated issuance must leave both tradable and locked shares"
            );
        }
        return new InitialIssueAllocationPlan(
                tradableShares,
                Math.subtractExact(issuedShares, tradableShares)
        );
    }

    private void requireScaledMarketPreRebaseContract(
            String symbol,
            String market,
            OrderBookInstrumentRequest request,
            InitialIssueAllocationPlan allocationPlan
    ) {
        List<ScaledMarketPreRebaseTarget> targets = jdbcClient.sql(
                        """
                        select contract.contract_version,
                               contract.reference_market,
                               target.lifecycle_status,
                               target.distributed_tradable_share_rate,
                               target.activation_business_date,
                               target.pre_rebase_issued_shares,
                               target.pre_rebase_tradable_shares,
                               target.pre_rebase_reference_price
                          from stock_scaled_market_symbol_target target
                          join stock_scaled_market_contract contract
                            on contract.contract_version =
                               target.contract_version
                           and contract.status = 'DRAFT'
                         where target.symbol = ?
                         order by contract.contract_version
                         for update
                        """
                )
                .param(symbol)
                .query((rs, rowNum) -> new ScaledMarketPreRebaseTarget(
                        rs.getLong("contract_version"),
                        rs.getString("reference_market"),
                        rs.getString("lifecycle_status"),
                        rs.getBigDecimal(
                                "distributed_tradable_share_rate"
                        ),
                        rs.getObject(
                                "activation_business_date",
                                LocalDate.class
                        ),
                        rs.getObject(
                                "pre_rebase_issued_shares",
                                Long.class
                        ),
                        rs.getObject(
                                "pre_rebase_tradable_shares",
                                Long.class
                        ),
                        rs.getBigDecimal(
                                "pre_rebase_reference_price"
                        )
                ))
                .list();
        if (targets.isEmpty()) {
            return;
        }
        if (targets.size() != 1) {
            throw StockException.conflict(
                    "Exactly one DRAFT scaled-market target may own a "
                            + "preparation listing: " + symbol
            );
        }
        ScaledMarketPreRebaseTarget target = targets.getFirst();
        boolean kospiContract = "KOSPI_COMMON".equals(
                target.referenceMarket()
        );
        boolean kospiInstrument = "KOSPI".equals(
                market.toUpperCase(Locale.ROOT)
        );
        boolean lifecycleReady = "PREPARING".equals(
                target.lifecycleStatus()
        )
                && target.distributedTradableShareRate()
                        .compareTo(BigDecimal.ZERO) == 0
                && target.activationBusinessDate() == null;
        boolean structureReady = target.preRebaseIssuedShares() != null
                && target.preRebaseTradableShares() != null
                && target.preRebaseReferencePrice() != null
                && request.issuedShares().longValue()
                        == target.preRebaseIssuedShares()
                && allocationPlan.tradableShares()
                        == target.preRebaseTradableShares()
                && request.initialPrice().compareTo(
                        target.preRebaseReferencePrice()
                ) == 0;
        boolean tickReady = KoreanStockTickSizePolicy.isValidQuotePrice(
                market,
                request.initialPrice()
        );
        if (!kospiContract
                || !kospiInstrument
                || !lifecycleReady
                || !structureReady
                || !tickReady) {
            throw StockException.conflict(
                    "Preparation listing does not match scaled-market "
                            + "pre-rebase target: contract="
                            + target.contractVersion()
                            + ", symbol=" + symbol
            );
        }
    }

    private void seedRoleSeparatedInitialAllocation(
            String symbol,
            BigDecimal issuePrice,
            long issuedShares,
            InitialIssueAllocationPlan allocationPlan,
            Long corporateActionId,
            LocalDateTime now
    ) {
        if (corporateActionId == null || corporateActionId <= 0L) {
            throw new IllegalStateException(
                    "Role-separated initial issue requires a persisted corporate action"
            );
        }
        MarketRoleParticipantResolver.ResolvedParticipant custody =
                marketRoleParticipantResolver.requireUniqueActiveRole(
                SYSTEM_CUSTODY_PARTICIPANT_CODE,
                "SYSTEM_CUSTODY",
                SYSTEM_CUSTODY_SELF_TRADE_GROUP
        );
        long floatCustodyAccountId = createIssuanceCustodyAccount(
                custody.id(),
                custody.selfTradeGroupId(),
                symbol,
                ISSUANCE_FLOAT_USER_KEY_PREFIX,
                ISSUANCE_FLOAT_ACCOUNT_CODE_PREFIX,
                "ISSUANCE_FLOAT:",
                now
        );
        long lockupCustodyAccountId = createIssuanceCustodyAccount(
                custody.id(),
                custody.selfTradeGroupId(),
                symbol,
                ISSUANCE_LOCKUP_USER_KEY_PREFIX,
                ISSUANCE_LOCKUP_ACCOUNT_CODE_PREFIX,
                "ISSUANCE_LOCKUP:",
                now
        );
        insertInitialHolding(
                floatCustodyAccountId,
                symbol,
                allocationPlan.tradableShares(),
                issuePrice,
                now
        );
        insertInitialHolding(
                lockupCustodyAccountId,
                symbol,
                allocationPlan.lockedShares(),
                issuePrice,
                now
        );
        insertSecurityAllocation(
                "INITIAL_ISSUE:" + symbol + ":FLOAT_CUSTODY",
                corporateActionId,
                null,
                floatCustodyAccountId,
                symbol,
                allocationPlan.tradableShares(),
                issuePrice,
                "INITIAL_FLOAT_CUSTODY",
                "TRADABLE",
                now
        );
        insertSecurityAllocation(
                "INITIAL_ISSUE:" + symbol + ":LOCKED",
                corporateActionId,
                null,
                lockupCustodyAccountId,
                symbol,
                allocationPlan.lockedShares(),
                issuePrice,
                "INITIAL_LOCKED_CUSTODY",
                "LOCKED",
                now
        );
        Long allocatedQuantity = jdbcClient.sql(
                        """
                        select coalesce(sum(quantity), 0)
                          from stock_holding
                         where symbol = ?
                        """
                )
                .param(symbol)
                .query(Long.class)
                .single();
        if (allocatedQuantity == null || allocatedQuantity != issuedShares) {
            throw new IllegalStateException(
                    "Initial security allocation does not reconcile to issued shares"
            );
        }
    }

    private long createIssuanceCustodyAccount(
            long participantId,
            String selfTradeGroupId,
            String symbol,
            String userKeyPrefix,
            String accountCodePrefix,
            String deskCodePrefix,
            LocalDateTime now
    ) {
        String userKey = userKeyPrefix + symbol.toLowerCase(Locale.ROOT);
        String accountCode = accountCodePrefix + symbol;
        int accountInserted = jdbcTemplate.update(
                """
                insert into stock_account(
                    user_key, account_code, status, participant_category,
                    self_trade_group_id, cash_balance, created_at, updated_at
                ) values (?, ?, 'ACTIVE', 'SYSTEM_CUSTODY', ?, 0.00, ?, ?)
                """,
                userKey,
                accountCode,
                selfTradeGroupId,
                now,
                now
        );
        if (accountInserted != 1) {
            throw new IllegalStateException(
                    "Issuance custody account creation failed: " + symbol
            );
        }
        long accountId = jdbcClient.sql(
                        "select id from stock_account where user_key = ?"
                )
                .param(userKey)
                .query(Long.class)
                .single();
        int mappingInserted = jdbcTemplate.update(
                        """
                        insert into stock_market_participant_account(
                            participant_id, account_id, account_role, desk_code,
                            effective_from, effective_to, status, created_at, updated_at
                        ) values (
                            ?, ?, 'SYSTEM_CUSTODY', ?,
                            ?, null, 'ACTIVE', ?, ?
                        )
                        """,
                participantId,
                accountId,
                deskCodePrefix + symbol,
                now.toLocalDate(),
                now,
                now
        );
        if (mappingInserted != 1) {
            throw new IllegalStateException(
                    "Issuance custody mapping creation failed: " + symbol
            );
        }
        return accountId;
    }

    private void insertInitialHolding(
            long accountId,
            String symbol,
            long quantity,
            BigDecimal averagePrice,
            LocalDateTime now
    ) {
        int inserted = jdbcTemplate.update(
                """
                insert into stock_holding(
                    account_id, symbol, quantity, reserved_quantity, average_price, updated_at
                ) values (?, ?, ?, 0, ?, ?)
                """,
                accountId,
                symbol,
                quantity,
                averagePrice,
                now
        );
        if (inserted != 1) {
            throw new IllegalStateException("Initial security holding allocation failed");
        }
    }

    private void insertSecurityAllocation(
            String idempotencyKey,
            long corporateActionId,
            Long contractId,
            long destinationAccountId,
            String symbol,
            long quantity,
            BigDecimal unitPrice,
            String allocationReason,
            String tradabilityStatus,
            LocalDateTime now
    ) {
        int inserted = jdbcTemplate.update(
                """
                insert into stock_security_allocation_ledger(
                    idempotency_key, event_type, corporate_action_id,
                    underwriting_contract_id, source_account_id,
                    destination_account_id, symbol, quantity, unit_price,
                    allocation_reason, tradability_status,
                    effective_business_date, unlock_business_date, created_at
                ) values (
                    ?, 'INITIAL_ISSUE', ?, ?,
                    null, ?, ?, ?, ?,
                    ?, ?, ?, null, ?
                )
                """,
                idempotencyKey,
                corporateActionId,
                contractId,
                destinationAccountId,
                symbol,
                quantity,
                unitPrice,
                allocationReason,
                tradabilityStatus,
                now.toLocalDate(),
                now
        );
        if (inserted != 1) {
            throw new IllegalStateException("Initial security-allocation audit insert failed");
        }
    }

    private StockPrice findPrice(StockOrderBookInstrument instrument) {
        return stockPriceRepository.findById(instrument.getSymbol()).orElse(null);
    }

    private record InitialIssueAllocationPlan(
            long tradableShares,
            long lockedShares
    ) {
    }

    private record ScaledMarketPreRebaseTarget(
            long contractVersion,
            String referenceMarket,
            String lifecycleStatus,
            BigDecimal distributedTradableShareRate,
            LocalDate activationBusinessDate,
            Long preRebaseIssuedShares,
            Long preRebaseTradableShares,
            BigDecimal preRebaseReferencePrice
    ) {
    }

}
