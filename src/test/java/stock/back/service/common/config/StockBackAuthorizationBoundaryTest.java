package stock.back.service.common.config;

import auth.common.core.context.RequirePrincipalRoleFilter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
class StockBackAuthorizationBoundaryTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private FilterRegistrationBean<RequirePrincipalRoleFilter> requirePrincipalRoleFilter;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .addFilters(requirePrincipalRoleFilter.getFilter())
                .build();
        ensureExecutionAccountDaySummaryTable();
        ensureAccountAssetTransferTable();
        ensureAutoParticipantBehaviorStateTables();
        ensureMarketRoleTables();
        ensureScaledMarketListingStagingTables();
        ensureMarketFlowSnapshotTables();
        cleanAdminMarketTestData();
        ensureDefaultVirtualMarketData();
    }

    private void ensureAccountAssetTransferTable() {
        jdbcTemplate.execute("""
                create table if not exists stock_account_asset_transfer (
                    source_account_id bigint not null,
                    target_account_id bigint not null,
                    transfer_amount decimal(24, 2) not null
                )
                """);
        jdbcTemplate.update("delete from stock_account_asset_transfer");
    }

    private void ensureScaledMarketListingStagingTables() {
        jdbcTemplate.execute("""
                create table if not exists stock_scaled_market_contract (
                    contract_version bigint primary key,
                    reference_market varchar(40) not null,
                    reference_date date,
                    effective_business_date date,
                    status varchar(20) not null
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_scaled_market_symbol_target (
                    contract_version bigint not null,
                    symbol varchar(20) not null,
                    lifecycle_status varchar(20) not null,
                    distributed_tradable_share_rate decimal(12, 8) not null,
                    activation_business_date date null,
                    pre_rebase_issued_shares bigint null,
                    pre_rebase_tradable_shares bigint null,
                    pre_rebase_reference_price decimal(19, 2) null,
                    primary key (contract_version, symbol)
                )
                """);
    }

    private void ensureMarketFlowSnapshotTables() {
        jdbcTemplate.execute("""
                create table if not exists stock_market_close_run (
                    id bigint primary key,
                    symbol varchar(20),
                    business_date date not null,
                    status varchar(20) not null,
                    completed_at timestamp
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_post_close_cycle (
                    id bigint primary key,
                    business_date date not null,
                    close_run_id bigint,
                    scope_type varchar(20) not null,
                    scope_key varchar(120) not null,
                    cycle_kind varchar(20) not null,
                    phase varchar(60) not null,
                    status varchar(20) not null,
                    updated_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_order_book_daily_snapshot (
                    id bigint generated by default as identity primary key,
                    close_run_id bigint not null,
                    symbol varchar(20) not null,
                    simulation_trade_date date not null,
                    close_price decimal(19, 2) not null,
                    previous_close decimal(19, 2) not null,
                    snapshot_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_close_price_snapshot (
                    id bigint generated by default as identity primary key,
                    close_cycle_id bigint not null,
                    close_run_id bigint not null,
                    symbol varchar(20) not null,
                    close_price decimal(19, 2) not null,
                    previous_close decimal(19, 2) not null,
                    snapshot_at timestamp not null
                )
                """);
    }

    private void ensureExecutionAccountDaySummaryTable() {
        jdbcTemplate.execute("""
                create table if not exists stock_execution_account_day_summary (
                    simulation_trade_date date not null,
                    account_id bigint not null,
                    execution_count bigint not null default 0,
                    buy_quantity bigint not null default 0,
                    sell_quantity bigint not null default 0,
                    gross_amount decimal(24, 2) not null default 0,
                    buy_gross_amount decimal(24, 2) not null default 0,
                    sell_gross_amount decimal(24, 2) not null default 0,
                    buy_net_amount decimal(24, 2) not null default 0,
                    sell_net_amount decimal(24, 2) not null default 0,
                    fee_amount decimal(24, 2) not null default 0,
                    tax_amount decimal(24, 2) not null default 0,
                    realized_profit decimal(24, 2) not null default 0,
                    last_executed_at timestamp null,
                    updated_at timestamp not null,
                    primary key (simulation_trade_date, account_id)
                )
                """);
    }

    private void ensureAutoParticipantBehaviorStateTables() {
        jdbcTemplate.execute("""
                create table if not exists stock_auto_participant_position_state (
                    account_id bigint not null,
                    symbol varchar(20) not null,
                    position_opened_business_date date not null,
                    holding_trading_days int not null,
                    average_down_rounds int not null default 0,
                    last_average_down_business_date date null,
                    peak_close_price decimal(19, 2) not null,
                    last_seen_business_date date not null,
                    updated_at timestamp not null,
                    primary key (account_id, symbol)
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_auto_participant_performance_state (
                    account_id bigint not null primary key,
                    recent_profitable_trading_days int not null default 0,
                    recent_closed_trading_days int not null default 0,
                    last_seen_business_date date not null,
                    updated_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_auto_participant_funding_budget (
                    id bigint generated by default as identity primary key,
                    account_id bigint not null,
                    budget_type varchar(20) not null,
                    source_key varchar(160) not null,
                    source_symbol varchar(20) null,
                    corporate_action_id bigint null,
                    corporate_action_entitlement_id bigint null,
                    granted_amount decimal(19, 2) not null,
                    available_amount decimal(19, 2) not null,
                    reserved_amount decimal(19, 2) not null default 0,
                    spent_amount decimal(19, 2) not null default 0,
                    expires_business_date date null,
                    status varchar(20) not null default 'ACTIVE',
                    created_at timestamp not null,
                    updated_at timestamp not null,
                    unique (account_id, budget_type, source_key)
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_auto_participant_withdrawal (
                    id bigint generated by default as identity primary key,
                    participant_user_key varchar(64) not null unique,
                    account_id bigint not null,
                    returned_cash_amount decimal(19, 2) not null,
                    returned_share_quantity bigint not null,
                    returned_symbol_count int not null,
                    created_by varchar(64) not null,
                    created_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_auto_participant_share_return (
                    withdrawal_id bigint not null,
                    symbol varchar(20) not null,
                    receiver_account_id bigint not null,
                    receiver_role varchar(40) not null,
                    transfer_reason varchar(50) not null,
                    quantity bigint not null,
                    source_average_price decimal(19, 2) not null,
                    created_at timestamp not null,
                    primary key (withdrawal_id, symbol)
                )
                """);
    }

    private void ensureMarketRoleTables() {
        jdbcTemplate.execute("""
                create table if not exists stock_market_participant (
                    id bigint generated by default as identity primary key,
                    participant_code varchar(64) not null unique,
                    display_name varchar(120) not null,
                    participant_type varchar(40) not null,
                    status varchar(20) not null,
                    self_trade_group_id varchar(80) not null unique,
                    created_at timestamp not null,
                    updated_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_market_participant_account (
                    id bigint generated by default as identity primary key,
                    participant_id bigint not null,
                    account_id bigint not null unique,
                    account_role varchar(40) not null,
                    desk_code varchar(64) not null,
                    effective_from date not null,
                    effective_to date null,
                    status varchar(20) not null,
                    created_at timestamp not null,
                    updated_at timestamp not null
                )
                """);
        jdbcTemplate.execute("""
                create table if not exists stock_security_allocation_ledger (
                    id bigint generated by default as identity primary key,
                    idempotency_key varchar(120) not null unique,
                    event_type varchar(40) not null,
                    corporate_action_id bigint null,
                    underwriting_contract_id bigint null,
                    source_account_id bigint null,
                    destination_account_id bigint not null,
                    symbol varchar(20) not null,
                    quantity bigint not null,
                    unit_price decimal(19, 2) not null,
                    allocation_reason varchar(50) not null,
                    tradability_status varchar(20) not null,
                    effective_business_date date not null,
                    unlock_business_date date null,
                    created_at timestamp not null
                )
                """);
        jdbcTemplate.update("""
                merge into stock_market_participant(
                    participant_code, display_name, participant_type, status,
                    self_trade_group_id, created_at, updated_at
                )
                key(participant_code)
                values (
                    'SYSTEM_CUSTODY', '기본 시스템 보관기관',
                    'SYSTEM_CUSTODY', 'ACTIVE', 'SYSTEM_CUSTODY:DEFAULT', ?, ?
                )
                """, LocalDateTime.now(), LocalDateTime.now());
    }

    private void cleanAdminMarketTestData() {
        jdbcTemplate.update("delete from stock_security_allocation_ledger where symbol like 'ZQAUTH%'");
        jdbcTemplate.update("""
                delete from stock_market_participant_account
                 where account_id in (
                       select id
                         from stock_account
                        where user_key like 'stock-issuance-%zqauth%'
                 )
                """);
        jdbcTemplate.update("delete from stock_corporate_action where symbol like 'ZQAUTH%'");
        jdbcTemplate.update("delete from stock_price_tick where symbol like 'ZQAUTH%'");
        jdbcTemplate.update("delete from stock_holding where symbol like 'ZQAUTH%'");
        jdbcTemplate.update("delete from stock_price where symbol like 'ZQAUTH%'");
        jdbcTemplate.update("delete from stock_auto_participant_symbol_config where symbol like 'ZQAUTH%' or user_key like 'stock-auto-auth%'");
        jdbcTemplate.update("delete from stock_auto_market_config where symbol like 'ZQAUTH%'");
        jdbcTemplate.update("""
                delete from stock_auto_participant_share_return
                 where withdrawal_id in (
                       select id
                         from stock_auto_participant_withdrawal
                        where participant_user_key like 'stock-auto-auth%'
                 )
                """);
        jdbcTemplate.update("delete from stock_auto_participant_withdrawal where participant_user_key like 'stock-auto-auth%'");
        jdbcTemplate.update("delete from stock_auto_participant where user_key like 'stock-auto-auth%'");
        jdbcTemplate.update("delete from stock_auto_participant_profile_config where profile_type in ('NOISE_TRADER', 'MOMENTUM_FOLLOWER')");
        jdbcTemplate.update("""
                delete from stock_account_cash_flow
                 where account_id in (
                       select id
                         from stock_account
                        where user_key like 'stock-auto-auth%'
                           or user_key like 'stock-user-auth%'
                 )
                """);
        jdbcTemplate.update("delete from stock_account where user_key like 'stock-auto-auth%'");
        jdbcTemplate.update("delete from stock_account where user_key like 'stock-user-auth%'");
        jdbcTemplate.update("delete from stock_account where user_key like 'stock-issuance-%zqauth%'");
        jdbcTemplate.update("delete from stock_order_book_market_config where symbol like 'ZQAUTH%'");
        jdbcTemplate.update("delete from stock_order_book_instrument where symbol like 'ZQAUTH%'");
    }

    private void ensureDefaultVirtualMarketData() {
        Long instrumentCount = jdbcTemplate.queryForObject(
                "select count(*) from stock_instrument where symbol = ?",
                Long.class,
                "005930"
        );
        if (instrumentCount == null || instrumentCount == 0) {
            jdbcTemplate.update(
                    """
                    insert into stock_instrument(symbol, name, market, enabled, created_at)
                    values (?, ?, ?, true, ?)
                    """,
                    "005930",
                    "삼성전자",
                    "KOSPI",
                    LocalDateTime.now()
            );
        }

        Long priceCount = jdbcTemplate.queryForObject(
                "select count(*) from stock_price where symbol = ?",
                Long.class,
                "005930"
        );
        if (priceCount == null || priceCount == 0) {
            jdbcTemplate.update(
                    """
                    insert into stock_price(symbol, current_price, previous_close, price_time, provider)
                    values (?, ?, ?, ?, 'test-seed')
                    """,
                    "005930",
                    new BigDecimal("72400.00"),
                    new BigDecimal("72400.00"),
                    LocalDateTime.now()
            );
        }
        jdbcTemplate.update(
                """
                merge into stock_virtual_market_config(symbol, enabled, market_status, updated_at)
                key(symbol)
                values ('005930', true, 'OPEN', ?)
                """,
                LocalDateTime.now()
        );
        jdbcTemplate.update(
                """
                merge into stock_simulation_clock(
                    clock_id,
                    base_simulation_date,
                    real_seconds_per_simulation_day,
                    accumulated_real_seconds,
                    running,
                    last_started_at,
                    last_heartbeat_at,
                    timezone,
                    created_at,
                    updated_at
                )
                key(clock_id)
                values ('DEFAULT', date '2026-07-01', 7200, 3000, false, null, null, 'Asia/Seoul', ?, ?)
                """,
                LocalDateTime.now(),
                LocalDateTime.now()
        );
        jdbcTemplate.update(
                """
                merge into stock_market_business_state(
                    state_id, active_business_date, preparing_business_date,
                    raw_simulation_date, version, created_at, updated_at
                )
                key(state_id)
                values ('DEFAULT', date '2026-07-01', null, date '2026-07-01', 0, ?, ?)
                """,
                LocalDateTime.now(),
                LocalDateTime.now()
        );
        jdbcTemplate.update(
                """
                merge into stock_market_session_fence(
                    market_type, symbol, business_date, session_epoch, session_state,
                    state_changed_at, version, created_at, updated_at
                )
                key(market_type, symbol)
                values ('VIRTUAL_PRICE', '005930', date '2026-07-01', 1, 'OPEN', ?, 0, ?, ?)
                """,
                LocalDateTime.now(),
                LocalDateTime.now(),
                LocalDateTime.now()
        );
    }

    private void seedAutoParticipant(String userKey) {
        jdbcTemplate.update(
                """
                insert into stock_auto_participant(
                    user_key, display_name, enabled, profile_type,
                    behavior_seed,
                    created_at, updated_at
                )
                values (?, ?, true, 'NOISE_TRADER', 1, ?, ?)
                """,
                userKey,
                userKey + " 참여자",
                LocalDateTime.now(),
                LocalDateTime.now()
        );
    }

    private void seedStockAccount(String userKey) {
        jdbcTemplate.update(
                """
                merge into stock_account(user_key, cash_balance, created_at, updated_at)
                key(user_key)
                values (?, 10000000.00, ?, ?)
                """,
                userKey,
                LocalDateTime.now(),
                LocalDateTime.now()
        );
    }

    private Long stockAccountCount(String userKey) {
        return jdbcTemplate.queryForObject(
                "select count(*) from stock_account where user_key = ?",
                Long.class,
                userKey
        );
    }

    private void seedOrderBookInstrument(String symbol) {
        jdbcTemplate.update(
                """
                insert into stock_order_book_instrument(
                  symbol, name, market, initial_price, issued_shares, tradable_shares,
                  tick_size, price_limit_rate, enabled, created_at, updated_at
                )
                values (?, ?, 'ORDERBOOK', 70000.00, 100000, 100000, 1.00, 30.00, true, ?, ?)
                """,
                symbol,
                symbol + " 종목",
                LocalDateTime.now(),
                LocalDateTime.now()
        );
        jdbcTemplate.update(
                "insert into stock_price(symbol, current_price, previous_close, price_time, provider) values (?, 70000.00, 70000.00, ?, 'test')",
                symbol,
                LocalDateTime.now()
        );
    }

    private String corporateActionBody() {
        return """
                {
                  "actionType": "STOCK_SPLIT",
                  "splitFrom": 1,
                  "splitTo": 2,
                  "listingDate": "%s"
                }
                """.formatted(LocalDate.now().plusDays(1));
    }

    private String autoParticipantProfileConfigBody() {
        return """
                {
                  "newsWeight": 0.2,
                  "momentumWeight": 0.3,
                  "contrarianWeight": 0.1,
                  "lossAversionWeight": 0.4,
                  "herdingWeight": 0.2,
                  "marketMakingWeight": 0.1,
                  "overconfidenceWeight": 0.3,
                  "noiseWeight": 0.2,
                  "panicSellWeight": 0.1,
                  "dipBuyWeight": 0.2,
                  "orderMultiplier": 1.2,
                  "aggressionMultiplier": 1.1,
                  "pricePressureSensitivity": 1.2,
                  "orderTtlMultiplier": 0.9,
                  "quantityMultiplier": 1.3,
                  "holdingPatienceWeight": 0.2,
                  "deepLossHoldWeight": 0.1,
                  "profitTakingWeight": 0.4,
                  "recurringDepositAmount": 500000,
                  "recurringDepositIntervalValue": 30,
                  "recurringDepositIntervalUnit": "DAY"
                }
                """;
    }

    @Test
    void marketPrices_withoutPrincipalHeaders_isPublic() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/prices"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")));
    }

    @Test
    void corporateActionFeed_withoutPrincipalHeaders_isPublic() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/corporate-actions")
                        .param("actionType", "PAID_IN_CAPITAL_INCREASE")
                        .param("limit", "200"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")));
    }

    @Test
    void createOrderBookInstrument_withoutPrincipalHeaders_returnsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/stock/v1/markets/order-book-instruments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol": "ZQAUTH01",
                                  "name": "권한 테스트",
                                  "market": "ORDERBOOK",
                                  "initialPrice": 70000,
                                  "issuedShares": 100000
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(containsString("Login required")));
    }

    @Test
    void createOrderBookInstrument_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(post("/api/stock/v1/markets/order-book-instruments")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol": "ZQAUTH01",
                                  "name": "권한 테스트",
                                  "market": "ORDERBOOK",
                                  "initialPrice": 70000,
                                  "issuedShares": 100000
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void createOrderBookInstrument_adminPrincipalHeaders_isAllowed() throws Exception {
        jdbcTemplate.update(
                """
                update stock_simulation_clock
                   set accumulated_real_seconds = 0,
                       running = false,
                       last_started_at = null,
                       updated_at = ?
                 where clock_id = 'DEFAULT'
                """,
                LocalDateTime.now()
        );
        mockMvc.perform(post("/api/stock/v1/markets/order-book-instruments")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol": "ZQAUTH01",
                                  "name": "권한 테스트",
                                  "market": "ORDERBOOK",
                                  "initialPrice": 70000,
                                  "issuedShares": 100000,
                                  "initialIssueAllocation": {
                                    "mode": "SCALED_ROLE_SEPARATED"
                                  }
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"symbol\":\"ZQAUTH01\"")));

        Long listedInstrumentCount = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_order_book_instrument
                 where symbol = 'ZQAUTH01'
                   and initial_price = 70000.00
                   and issued_shares = 100000
                   and tradable_shares = 50000
                   and enabled = true
                """,
                Long.class
        );
        Long initialIssueCount = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_corporate_action
                 where symbol = 'ZQAUTH01'
                   and action_type = 'INITIAL_ISSUE'
                   and share_quantity = 100000
                   and issue_price = 70000.00
                   and status = 'LISTED'
                   and listed_at is not null
                   and applied_at is null
                   and paid_at is null
                """,
                Long.class
        );
        Long floatCustodyHoldingCount = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_holding h
                  join stock_account a on a.id = h.account_id
                 where h.symbol = 'ZQAUTH01'
                   and a.user_key = 'stock-issuance-float-zqauth01'
                   and a.participant_category = 'SYSTEM_CUSTODY'
                   and h.quantity = 50000
                   and h.reserved_quantity = 0
                   and h.average_price = 70000.00
                """,
                Long.class
        );
        Long lockupCustodyHoldingCount = jdbcTemplate.queryForObject(
                """
                select count(*)
                  from stock_holding h
                  join stock_account a on a.id = h.account_id
                 where h.symbol = 'ZQAUTH01'
                   and a.user_key = 'stock-issuance-lockup-zqauth01'
                   and a.participant_category = 'SYSTEM_CUSTODY'
                   and h.quantity = 50000
                   and h.reserved_quantity = 0
                   and h.average_price = 70000.00
                """,
                Long.class
        );
        Long askLevelQuantity = jdbcTemplate.queryForObject(
                """
                select coalesce(sum(quantity - filled_quantity), 0)
                  from stock_order
                 where symbol = 'ZQAUTH01'
                   and side = 'SELL'
                   and market_type = 'ORDER_BOOK'
                   and status in ('PENDING', 'PARTIALLY_FILLED')
                   and limit_price = 70000.00
                """,
                Long.class
        );
        assertThat(listedInstrumentCount).isEqualTo(1L);
        assertThat(initialIssueCount).isEqualTo(1L);
        assertThat(floatCustodyHoldingCount).isEqualTo(1L);
        assertThat(lockupCustodyHoldingCount).isEqualTo(1L);
        assertThat(askLevelQuantity).isZero();

        String orderBookContent = mockMvc.perform(get("/api/stock/v1/markets/order-books/ZQAUTH01"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode asks = objectMapper.readTree(orderBookContent).path("data").path("asks");
        assertThat(asks).isEmpty();
    }

    @Test
    void applyCorporateAction_userPrincipalHeaders_returnsForbidden() throws Exception {
        seedOrderBookInstrument("ZQAUTH02");

        mockMvc.perform(post("/api/stock/v1/markets/order-book-instruments/ZQAUTH02/corporate-actions")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(corporateActionBody()))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void applyCorporateAction_adminPrincipalHeaders_isAllowed() throws Exception {
        seedOrderBookInstrument("ZQAUTH03");

        mockMvc.perform(post("/api/stock/v1/markets/order-book-instruments/ZQAUTH03/corporate-actions")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(corporateActionBody()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"symbol\":\"ZQAUTH03\"")));
    }

    @Test
    void subscribeCorporateAction_withoutPrincipalHeaders_returnsUnauthorized() throws Exception {
        mockMvc.perform(post("/api/stock/v1/markets/corporate-actions/1/subscriptions/me")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "shareQuantity": 1
                                }
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(containsString("Login required")));
    }

    @Test
    void subscribeCorporateAction_nonPositiveQuantity_returnsValidationError() throws Exception {
        mockMvc.perform(post("/api/stock/v1/markets/corporate-actions/1/subscriptions/me")
                        .header("X-User-Key", "stock-user-auth-subscription")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "shareQuantity": 0
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("shareQuantity")));
    }

    @Test
    void updateAutoMarketConfig_userPrincipalHeaders_returnsForbidden() throws Exception {
        seedOrderBookInstrument("ZQAUTH04");

        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/configs/ZQAUTH04")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "enabled": true,
                                  "maxOrderQuantity": 3,
                                  "orderTtlSeconds": 15,
                                  "primaryDistributionBias": {
                                    "pricePressure": 75,
                                    "assetPreferencePressure": 0,
                                    "volatilityPressure": 0,
                                    "liquidityPressure": 0,
                                    "executionAggressionPressure": 0
                                  }
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void updateAutoMarketConfig_adminPrincipalHeaders_isAllowed() throws Exception {
        seedOrderBookInstrument("ZQAUTH05");

        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/configs/ZQAUTH05")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "enabled": true,
                                  "maxOrderQuantity": 3,
                                  "orderTtlSeconds": 15,
                                  "primaryDistributionBias": {
                                    "pricePressure": 75,
                                    "assetPreferencePressure": 0,
                                    "volatilityPressure": 0,
                                    "liquidityPressure": 0,
                                    "executionAggressionPressure": 0
                                  }
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"symbol\":\"ZQAUTH05\"")))
                .andExpect(content().string(containsString("\"pricePressure\":75")));
    }

    @Test
    void updateAutoParticipantProfileConfig_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/profile-configs/NOISE_TRADER")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(autoParticipantProfileConfigBody()))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void updateAutoParticipantProfileConfig_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/profile-configs/MOMENTUM_FOLLOWER")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(autoParticipantProfileConfigBody()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"profileType\":\"MOMENTUM_FOLLOWER\"")))
                .andExpect(content().string(containsString("\"orderMultiplier\":1.2")))
                .andExpect(content().string(containsString("\"customized\":true")));
    }

    @Test
    void upsertAutoParticipant_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/participants/stock-auto-auth")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
	                                {
	                                  "displayName": "권한 자동 참여자",
	                                  "enabled": true
	                                }
	                                """))
	                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth\"")));
    }

    @Test
    void getAutoParticipantOverviews_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/overviews")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAutoParticipants_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAutoParticipantSymbolConfigs_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/symbol-configs")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAutoParticipantSymbolConfigs_withdrawnScope_adminPrincipalHeaders_isAllowed() throws Exception {
        seedAutoParticipant("stock-auto-auth-dormant-config");
        jdbcTemplate.update(
                """
                update stock_auto_participant
                   set enabled = false,
                       withdrawn_at = ?
                 where user_key = 'stock-auto-auth-dormant-config'
                """,
                LocalDateTime.now()
        );
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_symbol_config(
                    user_key, symbol, enabled, intensity, updated_at
                ) values ('stock-auto-auth-dormant-config', 'ZQAUTH09', true, 7, ?)
                """,
                LocalDateTime.now()
        );

        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/symbol-configs")
                        .queryParam("lifecycleScope", "WITHDRAWN")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth-dormant-config\"")))
                .andExpect(content().string(containsString("\"symbol\":\"ZQAUTH09\"")))
                .andExpect(content().string(containsString("\"intensity\":7")));
    }

    @Test
    void getAutoParticipantProfileOverviews_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/profile-overviews")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAutoParticipantHoldings_adminPrincipalHeaders_isAllowed() throws Exception {
        seedOrderBookInstrument("ZQAUTH08");
        seedAutoParticipant("stock-auto-auth-holding");
        seedStockAccount("stock-auto-auth-holding");
        Long accountId = jdbcTemplate.queryForObject(
                "select id from stock_account where user_key = ?",
                Long.class,
                "stock-auto-auth-holding"
        );
        jdbcTemplate.update(
                """
                insert into stock_holding(account_id, symbol, quantity, reserved_quantity, average_price, updated_at)
                values (?, 'ZQAUTH08', 10, 2, 70000.00, ?)
                """,
                accountId,
                LocalDateTime.now()
        );

        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/holdings?userKeys=stock-auto-auth-holding")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth-holding\"")))
                .andExpect(content().string(containsString("\"symbol\":\"ZQAUTH08\"")))
                .andExpect(content().string(containsString("\"quantity\":10")));
    }

    @Test
    void getAutoParticipantHoldings_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/holdings?userKeys=stock-auto-auth-holding")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "GET /api/stock/v1/markets/auto-market/cash-flow",
            "GET /api/stock/v1/markets/auto-market/cash-flow/run/latest",
            "PATCH /api/stock/v1/markets/auto-market/cash-flow",
            "POST /api/stock/v1/markets/auto-market/cash-flow/run",
            "POST /api/stock/v1/markets/batch-jobs/market-close/rollover",
            "GET /api/stock/v1/markets/batch-jobs/eod/overview",
            "POST /api/stock/v1/markets/batch-jobs/eod/cycles/1/retry",
            "GET /api/stock/v1/markets/batch-jobs/runtime-controls",
            "PATCH /api/stock/v1/markets/batch-jobs/runtime-controls/auto-market",
            "PATCH /api/stock/v1/markets/simulation-clock",
            "GET /api/stock/v1/markets/institution-portfolios",
            "GET /api/stock/v1/markets/institution-portfolios/recommendations",
            "POST /api/stock/v1/markets/institution-portfolios",
            "POST /api/stock/v1/markets/institution-portfolios/1/cash-adjustments",
            "PATCH /api/stock/v1/markets/institution-portfolios/1/policy",
            "POST /api/stock/v1/markets/institution-portfolios/1/suspend",
            "GET /api/stock/v1/markets/liquidity-mandates",
            "GET /api/stock/v1/markets/liquidity-mandates/recommendations",
            "POST /api/stock/v1/markets/liquidity-mandates/ZQAUTH01",
            "PATCH /api/stock/v1/markets/liquidity-mandates/ZQAUTH01/policy",
            "POST /api/stock/v1/markets/liquidity-mandates/ZQAUTH01/suspend",
            "POST /api/stock/v1/markets/liquidity-mandates/ZQAUTH01/resume",
            "POST /api/stock/v1/markets/underwriting-contracts/ZQAUTH01",
            "POST /api/stock/v1/markets/underwriting-contracts/1/supply/activate",
            "POST /api/stock/v1/markets/underwriting-contracts/1/supply/suspend",
            "GET /api/stock/v1/markets/underwriting-contracts",
            "GET /api/stock/v1/markets/underwriting-contracts/recommendations",
            "GET /api/stock/v1/markets/system-custody"
    })
    void autoParticipantCashFlowAdminEndpoints_withoutPrincipalHeaders_returnUnauthorized(String requestLine) throws Exception {
        String[] parts = requestLine.split(" ", 2);
        String method = parts[0];
        String path = parts[1];

        switch (method) {
            case "GET" -> mockMvc.perform(get(path))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().string(containsString("Login required")));
            case "PATCH" -> mockMvc.perform(patch(path)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "runtimeEnabled": false
                                    }
                                    """))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().string(containsString("Login required")));
            case "POST" -> mockMvc.perform(post(path))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().string(containsString("Login required")));
            default -> throw new IllegalArgumentException("Unknown method: " + method);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "GET /api/stock/v1/markets/auto-market/cash-flow",
            "GET /api/stock/v1/markets/auto-market/cash-flow/run/latest",
            "PATCH /api/stock/v1/markets/auto-market/cash-flow",
            "POST /api/stock/v1/markets/auto-market/cash-flow/run",
            "POST /api/stock/v1/markets/batch-jobs/market-close/rollover",
            "GET /api/stock/v1/markets/batch-jobs/eod/overview",
            "POST /api/stock/v1/markets/batch-jobs/eod/cycles/1/retry",
            "GET /api/stock/v1/markets/batch-jobs/runtime-controls",
            "PATCH /api/stock/v1/markets/batch-jobs/runtime-controls/auto-market",
            "PATCH /api/stock/v1/markets/simulation-clock",
            "GET /api/stock/v1/markets/institution-portfolios",
            "GET /api/stock/v1/markets/institution-portfolios/recommendations",
            "POST /api/stock/v1/markets/institution-portfolios",
            "POST /api/stock/v1/markets/institution-portfolios/1/cash-adjustments",
            "PATCH /api/stock/v1/markets/institution-portfolios/1/policy",
            "POST /api/stock/v1/markets/institution-portfolios/1/suspend",
            "GET /api/stock/v1/markets/liquidity-mandates",
            "GET /api/stock/v1/markets/liquidity-mandates/recommendations",
            "POST /api/stock/v1/markets/liquidity-mandates/ZQAUTH01",
            "PATCH /api/stock/v1/markets/liquidity-mandates/ZQAUTH01/policy",
            "POST /api/stock/v1/markets/liquidity-mandates/ZQAUTH01/suspend",
            "POST /api/stock/v1/markets/liquidity-mandates/ZQAUTH01/resume",
            "POST /api/stock/v1/markets/underwriting-contracts/ZQAUTH01",
            "POST /api/stock/v1/markets/underwriting-contracts/1/supply/activate",
            "POST /api/stock/v1/markets/underwriting-contracts/1/supply/suspend",
            "GET /api/stock/v1/markets/underwriting-contracts",
            "GET /api/stock/v1/markets/underwriting-contracts/recommendations",
            "GET /api/stock/v1/markets/system-custody"
    })
    void autoParticipantCashFlowAdminEndpoints_userPrincipalHeaders_returnForbidden(String requestLine) throws Exception {
        String[] parts = requestLine.split(" ", 2);
        String method = parts[0];
        String path = parts[1];

        switch (method) {
            case "GET" -> mockMvc.perform(get(path)
                            .header("X-User-Key", "stock-user-key")
                            .header("X-User-Role", "ROLE_USER"))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("Required role: ADMIN")));
            case "PATCH" -> mockMvc.perform(patch(path)
                            .header("X-User-Key", "stock-user-key")
                            .header("X-User-Role", "ROLE_USER")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "runtimeEnabled": false
                                    }
                                    """))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("Required role: ADMIN")));
            case "POST" -> mockMvc.perform(post(path)
                            .header("X-User-Key", "stock-user-key")
                            .header("X-User-Role", "ROLE_USER"))
                    .andExpect(status().isForbidden())
                    .andExpect(content().string(containsString("Required role: ADMIN")));
            default -> throw new IllegalArgumentException("Unknown method: " + method);
        }
    }

    @Test
    void updateAutoParticipantCashFlowStatus_missingRuntimeEnabled_returnsBadRequestBeforeBatchCall() throws Exception {
        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/cash-flow")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "updatedBy": "ignored-client-value"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("runtimeEnabled is required")));
    }

    @Test
    void updateBatchJobRuntimeControl_missingRuntimeEnabled_returnsBadRequestBeforeBatchCall() throws Exception {
        mockMvc.perform(patch("/api/stock/v1/markets/batch-jobs/runtime-controls/auto-market")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "updatedBy": "ignored-client-value"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(containsString("runtimeEnabled is required")));
    }

    @Test
    void getAutoParticipantOverviews_adminPrincipalHeaders_isAllowed() throws Exception {
        seedAutoParticipant("stock-auto-auth-overview");
        seedStockAccount("stock-auto-auth-overview");
        Long accountId = jdbcTemplate.queryForObject(
                "select id from stock_account where user_key = ?",
                Long.class,
                "stock-auto-auth-overview"
        );
        jdbcTemplate.update(
                """
                insert into stock_account_cash_flow(account_id, flow_type, amount, reason, created_by, created_at)
                values (?, 'DEPOSIT', 10000000.00, 'OPENING_GRANT', 'SYSTEM', ?)
                """,
                accountId,
                LocalDateTime.now()
        );

        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/overviews")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")))
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth-overview\"")))
                .andExpect(content().string(containsString("\"availableCash\":10000000.00")))
                .andExpect(content().string(containsString("\"estimatedTotalAsset\":10000000.00")))
                .andExpect(content().string(containsString("\"netCashFlow\":10000000.00")))
                .andExpect(content().string(containsString("\"totalProfit\":0.00")))
                .andExpect(content().string(containsString("\"returnRate\":0")));
    }

    @Test
    void getAutoParticipants_adminPrincipalHeaders_isAllowed() throws Exception {
        seedAutoParticipant("stock-auto-auth-list");
        seedStockAccount("stock-auto-auth-list");

        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")))
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth-list\"")))
                .andExpect(content().string(containsString("\"displayName\":\"stock-auto-auth-list 참여자\"")));
    }

    @Test
    void getAutoParticipantProfileOverviews_adminPrincipalHeaders_isAllowed() throws Exception {
        seedAutoParticipant("stock-auto-auth-profile-overview");
        seedStockAccount("stock-auto-auth-profile-overview");
        Long accountId = jdbcTemplate.queryForObject(
                "select id from stock_account where user_key = ?",
                Long.class,
                "stock-auto-auth-profile-overview"
        );
        jdbcTemplate.update(
                """
                insert into stock_account_cash_flow(account_id, flow_type, amount, reason, created_by, created_at)
                values (?, 'DEPOSIT', 10000000.00, 'OPENING_GRANT', 'SYSTEM', ?)
                """,
                accountId,
                LocalDateTime.now()
        );

        mockMvc.perform(get("/api/stock/v1/markets/auto-market/participants/profile-overviews")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")))
                .andExpect(content().string(containsString("\"profileType\":\"NOISE_TRADER\"")))
                .andExpect(content().string(containsString("\"totalCount\":1")))
                .andExpect(content().string(containsString("\"availableCash\":10000000.00")))
                .andExpect(content().string(containsString("\"estimatedTotalAsset\":10000000.00")))
                .andExpect(content().string(containsString("\"netCashFlow\":10000000.00")));
    }

    @Test
    void withdrawAutoParticipant_adminPrincipalHeaders_isAllowed() throws Exception {
        seedAutoParticipant("stock-auto-auth-withdraw");

        mockMvc.perform(delete("/api/stock/v1/markets/auto-market/participants/stock-auto-auth-withdraw")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth-withdraw\"")))
                .andExpect(content().string(containsString("\"enabled\":false")))
                .andExpect(content().string(containsString("\"withdrawnAt\":")));
    }

    @Test
    void adjustAutoParticipantCash_adminPrincipalHeaders_isAllowed() throws Exception {
        seedAutoParticipant("stock-auto-auth-cash");
        seedStockAccount("stock-auto-auth-cash");

        mockMvc.perform(post("/api/stock/v1/markets/auto-market/participants/stock-auto-auth-cash/cash-adjustments")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "adjustmentType": "DEPOSIT",
                                  "amount": 1000000
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth-cash\"")))
                .andExpect(content().string(containsString("\"adjustmentType\":\"DEPOSIT\"")))
                .andExpect(content().string(containsString("\"cashBalance\":11000000")));

        BigDecimal cashBalance = jdbcTemplate.queryForObject(
                "select cash_balance from stock_account where user_key = ?",
                BigDecimal.class,
                "stock-auto-auth-cash"
        );
        assertThat(cashBalance).isEqualByComparingTo(new BigDecimal("11000000.00"));
    }

    @Test
    void adjustAutoParticipantCash_userPrincipalHeaders_returnsForbidden() throws Exception {
        seedAutoParticipant("stock-auto-auth-cash-user");
        seedStockAccount("stock-auto-auth-cash-user");

        mockMvc.perform(post("/api/stock/v1/markets/auto-market/participants/stock-auto-auth-cash-user/cash-adjustments")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "adjustmentType": "DEPOSIT",
                                  "amount": 1000000
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));

        BigDecimal cashBalance = jdbcTemplate.queryForObject(
                "select cash_balance from stock_account where user_key = ?",
                BigDecimal.class,
                "stock-auto-auth-cash-user"
        );
        assertThat(cashBalance).isEqualByComparingTo(new BigDecimal("10000000.00"));
    }

    @Test
    void adjustUserAccountCash_adminPrincipalHeaders_isAllowed() throws Exception {
        seedStockAccount("stock-user-auth-cash");

        mockMvc.perform(post("/api/stock/v1/accounts/admin/users/stock-user-auth-cash/cash-adjustments")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "adjustmentType": "DEPOSIT",
                                  "amount": 1000000
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-user-auth-cash\"")))
                .andExpect(content().string(containsString("\"adjustmentType\":\"DEPOSIT\"")))
                .andExpect(content().string(containsString("\"cashBalance\":11000000")));

        BigDecimal cashBalance = jdbcTemplate.queryForObject(
                "select cash_balance from stock_account where user_key = ?",
                BigDecimal.class,
                "stock-user-auth-cash"
        );
        assertThat(cashBalance).isEqualByComparingTo(new BigDecimal("11000000.00"));
    }

    @Test
    void adjustUserAccountCash_userPrincipalHeaders_returnsForbidden() throws Exception {
        seedStockAccount("stock-user-auth-cash-user");

        mockMvc.perform(post("/api/stock/v1/accounts/admin/users/stock-user-auth-cash-user/cash-adjustments")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "adjustmentType": "DEPOSIT",
                                  "amount": 1000000
                                }
                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));

        BigDecimal cashBalance = jdbcTemplate.queryForObject(
                "select cash_balance from stock_account where user_key = ?",
                BigDecimal.class,
                "stock-user-auth-cash-user"
        );
        assertThat(cashBalance).isEqualByComparingTo(new BigDecimal("10000000.00"));
    }

    @Test
    void getUserFundFlow_adminPrincipalHeaders_isAllowed() throws Exception {
        seedStockAccount("stock-user-auth-fund-flow");

        mockMvc.perform(get("/api/stock/v1/accounts/admin/users/stock-user-auth-fund-flow/fund-flow")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"cashBalance\":10000000")))
                .andExpect(content().string(containsString("\"recentCashFlows\"")));
    }

    @Test
    void getUserFundFlow_userPrincipalHeaders_returnsForbidden() throws Exception {
        seedStockAccount("stock-user-auth-fund-flow-user");

        mockMvc.perform(get("/api/stock/v1/accounts/admin/users/stock-user-auth-fund-flow-user/fund-flow")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminFlowOverview_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/flow-overview")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"fundFlow\"")))
                .andExpect(content().string(containsString("\"symbolFlows\"")))
                .andExpect(content().string(containsString("\"recentCashFlows\"")));
    }

    @Test
    void getAdminFlowOverview_withoutFundFlow_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/flow-overview?includeFundFlow=false")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"fundFlow\":null")))
                .andExpect(content().string(containsString("\"symbolFlows\"")))
                .andExpect(content().string(containsString("\"recentCashFlows\"")));
    }

    @Test
    void getAdminFlowOverview_withoutSymbolFlows_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/flow-overview?includeSymbolFlows=false")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"symbolFlowTotalCount\"")))
                .andExpect(content().string(containsString("\"symbolFlows\":[]")))
                .andExpect(content().string(containsString("\"recentCashFlows\"")));
    }

    @Test
    void getAdminFlowOverview_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/flow-overview")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminFundFlowBreakdown_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/fund-flow-breakdown")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"activeAccountCount\"")))
                .andExpect(content().string(containsString("\"totalAsset\"")));
    }

    @Test
    void getAdminFundFlowBreakdown_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/fund-flow-breakdown")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminInvestorFlowSummary_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/investor-flow-summary")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"simulationTradeDate\"")))
                .andExpect(content().string(containsString("\"categories\"")))
                .andExpect(content().string(containsString("\"sourceStatus\":\"LIVE_ASYNC\"")));
    }

    @Test
    void getAdminInvestorFlowSummary_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/investor-flow-summary")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminMarketIndex_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/market-index?historyDays=7")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk());
    }

    @Test
    void getAdminMarketIndex_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/market-index")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminInvestorFlowHistory_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/investor-flow-history?days=7")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"rangeStart\"")))
                .andExpect(content().string(containsString("\"dailyFlows\"")))
                .andExpect(content().string(containsString("\"sourceStatus\":\"LIVE_ASYNC\"")));
    }

    @Test
    void getAdminInvestorFlowHistory_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/investor-flow-history")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminTotalAssetHistory_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/total-asset-history?page=0")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"content\"")))
                .andExpect(content().string(containsString("\"totalElements\"")));
    }

    @Test
    void getAdminTotalAssetHistory_groupScope_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/total-asset-history?page=0&participantScope=INSTITUTIONAL")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"participantScope\":\"INSTITUTIONAL\"")));
    }

    @Test
    void getAdminTotalAssetHistory_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/total-asset-history")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminSymbolFlows_adminPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/symbol-flows?limit=8")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"totalCount\"")))
                .andExpect(content().string(containsString("\"symbolFlows\"")));
    }

    @Test
    void getAdminSymbolFlows_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/symbol-flows")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void getAdminCashFlows_adminPrincipalHeaders_isAllowed() throws Exception {
        seedStockAccount("stock-admin-auth-cash-flow");
        Long accountId = jdbcTemplate.queryForObject(
                "select id from stock_account where user_key = ?",
                Long.class,
                "stock-admin-auth-cash-flow"
        );
        jdbcTemplate.update(
                """
                insert into stock_account_cash_flow(account_id, flow_type, amount, reason, created_by, created_at)
                values (?, 'DEPOSIT', 500000.00, 'ADMIN_DEPOSIT', 'stock-admin-key', ?)
                """,
                accountId,
                LocalDateTime.now()
        );

        mockMvc.perform(get("/api/stock/v1/markets/admin/cash-flows?page=0&size=10")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"content\"")))
                .andExpect(content().string(containsString("\"totalElements\"")))
                .andExpect(content().string(containsString("stock-admin-auth-cash-flow")));
    }

    @Test
    void getAdminCashFlows_userPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/markets/admin/cash-flows")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void updateAutoParticipantSymbolConfig_userPrincipalHeaders_returnsForbidden() throws Exception {
        seedOrderBookInstrument("ZQAUTH06");
        seedAutoParticipant("stock-auto-auth-symbol");

        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/participants/stock-auto-auth-symbol/symbols/ZQAUTH06")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
	                                {
	                                  "enabled": true,
	                                  "intensity": 10
	                                }
	                                """))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("Required role: ADMIN")));
    }

    @Test
    void updateAutoParticipantSymbolConfig_adminPrincipalHeaders_isAllowed() throws Exception {
        seedOrderBookInstrument("ZQAUTH07");
        seedAutoParticipant("stock-auto-auth-symbol-admin");

        mockMvc.perform(patch("/api/stock/v1/markets/auto-market/participants/stock-auto-auth-symbol-admin/symbols/ZQAUTH07")
                        .header("X-User-Key", "stock-admin-key")
                        .header("X-User-Role", "ROLE_ADMIN")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
	                                {
	                                  "enabled": true,
	                                  "intensity": 1
	                                }
	                                """))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-auto-auth-symbol-admin\"")))
                .andExpect(content().string(containsString("\"symbol\":\"ZQAUTH07\"")))
                .andExpect(content().string(containsString("\"intensity\":1")));
    }

    @Test
    void portfolio_withoutPrincipalHeaders_returnsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/stock/v1/portfolio/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(containsString("\"success\":false")))
                .andExpect(content().string(containsString("Login required")));
    }

    @Test
    void holdings_withoutPrincipalHeaders_returnsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/stock/v1/holdings"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().string(containsString("\"success\":false")))
                .andExpect(content().string(containsString("Login required")));
    }

    @Test
    void portfolio_userPrincipalHeaders_isAllowed() throws Exception {
        seedStockAccount("stock-user-key");

        mockMvc.perform(get("/api/stock/v1/portfolio/me")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")));
    }

    @Test
    void holdings_userPrincipalHeaders_isAllowed() throws Exception {
        mockMvc.perform(get("/api/stock/v1/holdings")
                        .header("X-User-Key", "stock-user-key")
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")));
    }

    @Test
    void portfolio_gatewayPrincipalHeaders_returnsForbidden() throws Exception {
        mockMvc.perform(get("/api/stock/v1/portfolio/me")
                        .header("X-User-Key", "gateway:GW-STORE-001")
                        .header("X-User-Role", "ROLE_GATEWAY"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("\"success\":false")))
                .andExpect(content().string(containsString("Required role: USER")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_MANAGER"})
    void portfolio_nonUserNonAdminAccountRoleHeaders_returnsForbidden(String role) throws Exception {
        mockMvc.perform(get("/api/stock/v1/portfolio/me")
                        .header("X-User-Key", "operator-key")
                        .header("X-User-Role", role))
                .andExpect(status().isForbidden())
                .andExpect(content().string(containsString("\"success\":false")))
                .andExpect(content().string(containsString("Required role: USER")));
    }

    @Test
    void portfolio_adminPrincipalHeaders_isAllowed() throws Exception {
        seedStockAccount("admin-key");

        mockMvc.perform(get("/api/stock/v1/portfolio/me")
                        .header("X-User-Key", "admin-key")
                        .header("X-User-Role", "ROLE_ADMIN"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"success\":true")));
    }

    @Test
    void placeOrder_marketWithNonPositiveLimitPrice_ignoresLimitAtApiBoundary() throws Exception {
        seedStockAccount("stock-market-order-user");

        mockMvc.perform(post("/api/stock/v1/orders")
                        .header("X-User-Key", "stock-market-order-user")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "symbol": "005930",
                                  "side": "BUY",
                                  "orderType": "MARKET",
                                  "limitPrice": 0,
                                  "quantity": 1
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"orderType\":\"MARKET\"")))
                .andExpect(content().string(containsString("\"limitPrice\":null")));
    }

    @Test
    void placeOrder_duplicateClientOrderId_returnsExistingOrderWithoutCreatingDuplicate() throws Exception {
        seedStockAccount("stock-api-idempotent-user");

        String requestBody = """
                {
                  "symbol": "005930",
                  "side": "BUY",
                  "orderType": "LIMIT",
                  "limitPrice": 70000,
                  "quantity": 1,
                  "clientOrderId": "api-idempotent-order"
                }
                """;

        mockMvc.perform(post("/api/stock/v1/orders")
                        .header("X-User-Key", "stock-api-idempotent-user")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"clientOrderId\":\"api-idempotent-order\"")));

        mockMvc.perform(post("/api/stock/v1/orders")
                        .header("X-User-Key", "stock-api-idempotent-user")
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"clientOrderId\":\"api-idempotent-order\"")));

        Long orderCount = jdbcTemplate.queryForObject(
                "select count(*) from stock_order where client_order_id = 'api-idempotent-order'",
                Long.class
        );
        Long accountCount = jdbcTemplate.queryForObject(
                "select count(*) from stock_account where user_key = 'stock-api-idempotent-user'",
                Long.class
        );
        BigDecimal cashBalance = jdbcTemplate.queryForObject(
                "select cash_balance from stock_account where user_key = 'stock-api-idempotent-user'",
                BigDecimal.class
        );

        assertThat(orderCount).isEqualTo(1L);
        assertThat(accountCount).isEqualTo(1L);
        assertThat(cashBalance).isEqualByComparingTo(new BigDecimal("9930000.00"));
    }

    @Test
    void getMyAccount_withoutExistingAccount_returnsNotFoundWithoutOpeningAccount() throws Exception {
        String userKey = "stock-no-auto-account-user";

        mockMvc.perform(get("/api/stock/v1/accounts/me")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("Account not found")));

        assertThat(stockAccountCount(userKey)).isZero();
    }

    @Test
    void getMyAccountStatus_withExistingAccount_returnsConnectedAccountWithoutOpeningDuplicate() throws Exception {
        String userKey = "stock-existing-status-user";
        seedStockAccount(userKey);

        mockMvc.perform(get("/api/stock/v1/accounts/me/status")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"hasAccount\":true")))
                .andExpect(content().string(containsString("\"userKey\":\"stock-existing-status-user\"")));

        assertThat(stockAccountCount(userKey)).isEqualTo(1L);
    }

    @Test
    void readListAndSummaryApis_withoutExistingAccount_doNotOpenAccount() throws Exception {
        String userKey = "stock-no-auto-read-user";

        mockMvc.perform(get("/api/stock/v1/orders")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"data\":[]")));

        mockMvc.perform(get("/api/stock/v1/executions")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"data\":[]")));

        mockMvc.perform(get("/api/stock/v1/holdings")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"data\":[]")));

        mockMvc.perform(get("/api/stock/v1/portfolio/me/snapshots")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"data\":[]")));

        mockMvc.perform(get("/api/stock/v1/portfolio/me/profit-summary")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"executionCount\":0")));

        assertThat(stockAccountCount(userKey)).isZero();
    }

    @Test
    void openMyAccount_withoutExistingAccount_createsAccount() throws Exception {
        String userKey = "stock-explicit-open-user";

        mockMvc.perform(post("/api/stock/v1/accounts/me")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-explicit-open-user\"")))
                .andExpect(content().string(containsString("\"accountCode\":\"STK-")))
                .andExpect(content().string(containsString("\"recoveryCode\":\"RC-")));

        assertThat(stockAccountCount(userKey)).isEqualTo(1L);
    }

    @Test
    void openMyAccount_withExistingAccount_returnsExistingAccountWithoutOpeningDuplicate() throws Exception {
        String userKey = "stock-explicit-open-existing-user";
        seedStockAccount(userKey);

        mockMvc.perform(post("/api/stock/v1/accounts/me")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-explicit-open-existing-user\"")))
                .andExpect(content().string(containsString("\"accountCode\":\"STK-")))
                .andExpect(content().string(containsString("\"recoveryCode\":\"RC-")));

        assertThat(stockAccountCount(userKey)).isEqualTo(1L);
    }

    @Test
    void detachMyAccount_withExistingAccount_detachesAccountAndIssuesRecoveryCode() throws Exception {
        String userKey = "stock-detach-user";
        seedStockAccount(userKey);

        String content = mockMvc.perform(delete("/api/stock/v1/accounts/me")
                        .header("X-User-Key", userKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"status\":\"DETACHED\"")))
                .andExpect(content().string(containsString("\"userKey\":null")))
                .andExpect(content().string(containsString("\"accountCode\":\"STK-")))
                .andExpect(content().string(containsString("\"recoveryCode\":\"RC-")))
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode account = objectMapper.readTree(content).path("data");
        assertThat(stockAccountCount(userKey)).isZero();
        assertThat(account.path("recoveryExpiresAt").asText()).isNotBlank();
        assertThat(account.path("purgeAfter").asText()).isNotBlank();
    }

    @Test
    void reconnectMyAccount_withDetachedAccount_connectsNewUserAndRotatesRecoveryCode() throws Exception {
        String oldUserKey = "stock-reconnect-old-user";
        String newUserKey = "stock-reconnect-new-user";
        seedStockAccount(oldUserKey);

        String detachContent = mockMvc.perform(delete("/api/stock/v1/accounts/me")
                        .header("X-User-Key", oldUserKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode detachedAccount = objectMapper.readTree(detachContent).path("data");
        String accountCode = detachedAccount.path("accountCode").asText();
        String recoveryCode = detachedAccount.path("recoveryCode").asText();

        String reconnectContent = mockMvc.perform(post("/api/stock/v1/accounts/reconnect")
                        .header("X-User-Key", newUserKey)
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"accountCode":"%s","recoveryCode":"%s"}
                                """.formatted(accountCode, recoveryCode)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("\"userKey\":\"stock-reconnect-new-user\"")))
                .andExpect(content().string(containsString("\"status\":\"ACTIVE\"")))
                .andExpect(content().string(containsString("\"recoveryCode\":\"RC-")))
                .andReturn()
                .getResponse()
                .getContentAsString();

        JsonNode reconnectedAccount = objectMapper.readTree(reconnectContent).path("data");
        assertThat(stockAccountCount(oldUserKey)).isZero();
        assertThat(stockAccountCount(newUserKey)).isEqualTo(1L);
        assertThat(reconnectedAccount.path("recoveryCode").asText()).isNotEqualTo(recoveryCode);
    }

    @Test
    void reconnectMyAccount_withExpiredRecoveryCode_returnsConflict() throws Exception {
        String oldUserKey = "stock-reconnect-expired-old-user";
        String newUserKey = "stock-reconnect-expired-new-user";
        seedStockAccount(oldUserKey);

        String detachContent = mockMvc.perform(delete("/api/stock/v1/accounts/me")
                        .header("X-User-Key", oldUserKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode detachedAccount = objectMapper.readTree(detachContent).path("data");
        String accountCode = detachedAccount.path("accountCode").asText();
        String recoveryCode = detachedAccount.path("recoveryCode").asText();
        jdbcTemplate.update(
                "update stock_account set recovery_expires_at = ? where account_code = ?",
                LocalDateTime.now().minusDays(1),
                accountCode
        );

        mockMvc.perform(post("/api/stock/v1/accounts/reconnect")
                        .header("X-User-Key", newUserKey)
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"accountCode":"%s","recoveryCode":"%s"}
                                """.formatted(accountCode, recoveryCode)))
                .andExpect(status().isConflict())
                .andExpect(content().string(containsString("Account recovery code expired")));
    }

    @Test
    void reconnectMyAccount_afterPurgeWindow_returnsNotFoundAndClosesAccount() throws Exception {
        String oldUserKey = "stock-reconnect-purge-old-user";
        String newUserKey = "stock-reconnect-purge-new-user";
        seedStockAccount(oldUserKey);

        String detachContent = mockMvc.perform(delete("/api/stock/v1/accounts/me")
                        .header("X-User-Key", oldUserKey)
                        .header("X-User-Role", "ROLE_USER"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        JsonNode detachedAccount = objectMapper.readTree(detachContent).path("data");
        String accountCode = detachedAccount.path("accountCode").asText();
        String recoveryCode = detachedAccount.path("recoveryCode").asText();
        jdbcTemplate.update(
                "update stock_account set recovery_expires_at = ?, purge_after = ? where account_code = ?",
                LocalDateTime.now().minusDays(61),
                LocalDateTime.now().minusDays(1),
                accountCode
        );

        mockMvc.perform(post("/api/stock/v1/accounts/reconnect")
                        .header("X-User-Key", newUserKey)
                        .header("X-User-Role", "ROLE_USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"accountCode":"%s","recoveryCode":"%s"}
                                """.formatted(accountCode, recoveryCode)))
                .andExpect(status().isNotFound())
                .andExpect(content().string(containsString("Account recovery period expired")));

        String status = jdbcTemplate.queryForObject(
                "select status from stock_account where account_code = ?",
                String.class,
                accountCode
        );
        assertThat(status).isEqualTo("CLOSED");
    }
}
