package stock.back.service.market.biz;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import stock.back.service.market.vo.AdminCashFlowPageResponse;
import stock.back.service.market.vo.AdminCorporateActionFlowSummaryResponse;
import stock.back.service.market.vo.AdminFlowOverviewResponse;
import stock.back.service.market.vo.AdminFundFlowBreakdownResponse;
import stock.back.service.market.vo.AdminFundFlowScope;
import stock.back.service.market.vo.AdminFundFlowSummaryResponse;
import stock.back.service.market.vo.AdminInvestorCategoryFlowResponse;
import stock.back.service.market.vo.AdminInvestorFlowHistoryResponse;
import stock.back.service.market.vo.AdminInvestorFlowSourceStatus;
import stock.back.service.market.vo.AdminInvestorFlowSummaryResponse;
import stock.back.service.market.vo.AdminOrderFlowSummaryResponse;
import stock.back.service.market.vo.AdminParticipantFundFlowResponse;
import stock.back.service.market.vo.AdminParticipantCategory;
import stock.back.service.market.vo.AdminParticipantScope;
import stock.back.service.market.vo.AdminRecentCashFlowResponse;
import stock.back.service.market.vo.AdminSymbolFlowListResponse;
import stock.back.service.market.vo.AdminTotalAssetHistoryPageResponse;
import stock.back.service.market.vo.AdminTotalAssetHistoryPointResponse;
import stock.back.service.market.vo.AdminTotalAssetPeriodSummaryResponse;
import web.common.core.simulation.SimulationClockSnapshot;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class AdminFlowQueryService {

    private static final int TOTAL_ASSET_HISTORY_PAGE_SIZE = 7;
    private static final List<String> PARTICIPANT_CATEGORIES = List.of(
            "MANUAL_PARTICIPANT",
            "AUTO_PARTICIPANT",
            "INSTITUTIONAL_INVESTOR",
            "LIQUIDITY_PROVIDER",
            "ISSUE_UNDERWRITER",
            "SYSTEM_CUSTODY"
    );
    private static final Set<String> REPORT_READY_PHASES = Set.of(
            "REPORTS_AGGREGATED",
            "PREOPEN_SECURITY_TRANSFORMS_APPLIED",
            "MARKET_DATA_PREPARED",
            "AUTO_MARKET_PREPARED",
            "READY_TO_OPEN",
            "COMPLETED"
    );

    static final String INVESTOR_FLOW_SUMMARY_SQL = """
            select account.participant_category,
                   sum(summary.buy_quantity) as buy_quantity,
                   sum(summary.sell_quantity) as sell_quantity,
                   sum(summary.buy_gross_amount) as buy_amount,
                   sum(summary.sell_gross_amount) as sell_amount,
                   sum(summary.sell_net_amount) - sum(summary.buy_net_amount) as net_cash_flow,
                   max(summary.updated_at) as source_updated_at
              from stock_execution_account_day_summary summary
              join stock_account account on account.id = summary.account_id
             where summary.simulation_trade_date = ?
             group by account.participant_category
            """;

    static final String INVESTOR_FLOW_HISTORY_CYCLE_SQL = """
            select cycle.business_date,
                   cycle.cycle_kind,
                   cycle.phase,
                   cycle.status,
                   cycle.close_run_id,
                   cycle.updated_at,
                   close_run.status as close_run_status
              from stock_post_close_cycle cycle
              left join stock_market_close_run close_run
                on close_run.id = cycle.close_run_id
               and close_run.symbol is null
             where cycle.business_date >= ?
               and cycle.business_date <= ?
               and cycle.scope_type = 'FULL_MARKET'
               and cycle.scope_key = 'ALL'
             order by cycle.business_date desc, cycle.id desc
            """;

    static final String INVESTOR_FLOW_HISTORY_SNAPSHOT_SQL = """
            select snapshot.simulation_trade_date,
                   snapshot.participant_category,
                   sum(snapshot.buy_quantity) as buy_quantity,
                   sum(snapshot.sell_quantity) as sell_quantity,
                   sum(snapshot.buy_amount) as buy_amount,
                   sum(snapshot.sell_amount) as sell_amount,
                   sum(snapshot.net_cash_flow) as net_cash_flow,
                   max(snapshot.created_at) as source_updated_at
              from stock_execution_daily_account_snapshot snapshot
              join stock_post_close_cycle cycle
                on cycle.close_run_id = snapshot.close_run_id
               and cycle.business_date = snapshot.simulation_trade_date
               and cycle.scope_type = 'FULL_MARKET'
               and cycle.scope_key = 'ALL'
               and cycle.cycle_kind = 'TRADING'
               and cycle.phase in (
                   'REPORTS_AGGREGATED', 'PREOPEN_SECURITY_TRANSFORMS_APPLIED',
                   'MARKET_DATA_PREPARED', 'AUTO_MARKET_PREPARED',
                   'READY_TO_OPEN', 'COMPLETED'
               )
              join stock_market_close_run close_run
                on close_run.id = cycle.close_run_id
               and close_run.symbol is null
               and close_run.status = 'COMPLETED'
             where snapshot.simulation_trade_date >= ?
               and snapshot.simulation_trade_date <= ?
             group by snapshot.simulation_trade_date, snapshot.participant_category
             order by snapshot.simulation_trade_date desc
            """;

    static final String FUND_FLOW_BREAKDOWN_SQL = fundFlowBreakdownSql("", "");

    static final String FUND_FLOW_BREAKDOWN_RECENT_SIMULATION_DAY_SQL = fundFlowBreakdownSql(
            """
             where f.created_at >= ?
               and f.created_at <= ?
            """,
            """
             where e.simulation_trade_date = ?
            """
    );

    private static String fundFlowBreakdownSql(String cashFlowDatePredicate, String executionDatePredicate) {
        return """
            with category_catalog(participant_category) as (
                select 'MANUAL_PARTICIPANT'
                union all select 'AUTO_PARTICIPANT'
                union all select 'INSTITUTIONAL_INVESTOR'
                union all select 'LIQUIDITY_PROVIDER'
                union all select 'ISSUE_UNDERWRITER'
                union all select 'SYSTEM_CUSTODY'
            ),
            active_accounts as (
                select id, cash_balance, participant_category
                  from stock_account
                 where status = 'ACTIVE'
                   and user_key is not null
            ),
            account_aggregate as (
              select participant_category,
                     count(*) as active_account_count,
                     sum(cash_balance) as total_cash_balance
                from active_accounts
               group by participant_category
            ),
            order_aggregate as (
              select aa.participant_category,
                     sum(o.reserved_cash) as reserved_cash
                from stock_order o
                join active_accounts aa on aa.id = o.account_id
               where o.market_type = 'ORDER_BOOK'
                 and o.side = 'BUY'
                 and o.status in ('PENDING', 'PARTIALLY_FILLED')
               group by aa.participant_category
            ),
            subscription_aggregate as (
              select aa.participant_category,
                     sum(entitlement.subscribed_cash_amount) as reserved_cash
                from stock_corporate_action_entitlement entitlement
                join active_accounts aa on aa.id = entitlement.account_id
               where entitlement.status in ('PARTIALLY_SUBSCRIBED', 'SUBSCRIBED')
               group by aa.participant_category
            ),
            holding_aggregate as (
              select aa.participant_category,
                     sum(h.quantity * coalesce(p.current_price, h.average_price)) as total_holding_market_value,
                     sum(h.quantity) as total_holding_quantity,
                     sum(h.reserved_quantity) as total_reserved_sell_quantity,
                     sum(case when h.quantity > 0 then 1 else 0 end) as holding_position_count
                from stock_holding h
                join active_accounts aa on aa.id = h.account_id
                left join stock_price p on p.symbol = h.symbol
               group by aa.participant_category
            ),
            cash_flow_aggregate as (
              select aa.participant_category,
                     sum(case when f.flow_type = 'DEPOSIT' and f.reason <> 'DIVIDEND_PAYMENT' then f.amount else 0 end) as external_deposit_amount,
                     sum(case when f.flow_type = 'WITHDRAW' and f.reason <> 'CAPITAL_INCREASE_SUBSCRIPTION' then f.amount else 0 end) as external_withdraw_amount,
                     sum(case when f.flow_type = 'DEPOSIT' and f.reason = 'DIVIDEND_PAYMENT' then f.amount else 0 end) as dividend_income_amount
                from stock_account_cash_flow f
                join active_accounts aa on aa.id = f.account_id
            %s
               group by aa.participant_category
            ),
            execution_aggregate as (
              select aa.participant_category,
                     sum(e.buy_net_amount) as buy_net_amount,
                     sum(e.sell_net_amount) as sell_net_amount,
                     sum(e.fee_amount) as total_fee_amount,
                     sum(e.tax_amount) as total_tax_amount,
                     sum(e.realized_profit) as realized_profit,
                     sum(e.execution_count) as execution_count
                from stock_execution_account_day_summary e
                join active_accounts aa on aa.id = e.account_id
            %s
               group by aa.participant_category
            )
            select category.participant_category,
                   coalesce(account.active_account_count, 0) as active_account_count,
                   coalesce(account.total_cash_balance, 0) as total_cash_balance,
                   coalesce(open_order.reserved_cash, 0) + coalesce(subscription.reserved_cash, 0) as total_reserved_buy_cash,
                   coalesce(holding.total_holding_market_value, 0) as total_holding_market_value,
                   coalesce(holding.total_holding_quantity, 0) as total_holding_quantity,
                   coalesce(holding.total_reserved_sell_quantity, 0) as total_reserved_sell_quantity,
                   coalesce(holding.holding_position_count, 0) as holding_position_count,
                   coalesce(cash_flow.external_deposit_amount, 0) as external_deposit_amount,
                   coalesce(cash_flow.external_withdraw_amount, 0) as external_withdraw_amount,
                   coalesce(cash_flow.dividend_income_amount, 0) as dividend_income_amount,
                   coalesce(execution.buy_net_amount, 0) as buy_net_amount,
                   coalesce(execution.sell_net_amount, 0) as sell_net_amount,
                   coalesce(execution.total_fee_amount, 0) as total_fee_amount,
                   coalesce(execution.total_tax_amount, 0) as total_tax_amount,
                   coalesce(execution.realized_profit, 0) as realized_profit,
                   coalesce(execution.execution_count, 0) as execution_count
              from category_catalog category
              left join account_aggregate account on account.participant_category = category.participant_category
              left join order_aggregate open_order on open_order.participant_category = category.participant_category
              left join subscription_aggregate subscription on subscription.participant_category = category.participant_category
              left join holding_aggregate holding on holding.participant_category = category.participant_category
              left join cash_flow_aggregate cash_flow on cash_flow.participant_category = category.participant_category
              left join execution_aggregate execution on execution.participant_category = category.participant_category
             order by case category.participant_category
                        when 'MANUAL_PARTICIPANT' then 1
                        when 'AUTO_PARTICIPANT' then 2
                        when 'INSTITUTIONAL_INVESTOR' then 3
                        when 'LIQUIDITY_PROVIDER' then 4
                        when 'ISSUE_UNDERWRITER' then 5
                        else 6
                      end
            """.formatted(cashFlowDatePredicate, executionDatePredicate);
    }

    static final String CORPORATE_ACTION_FLOW_SUMMARY_SQL = """
            select
              coalesce(s.announced_count, 0) as announced_count,
              coalesce(s.ex_rights_applied_count, 0) as ex_rights_applied_count,
              coalesce(s.paid_count, 0) as paid_count,
              coalesce(s.listed_count, 0) as listed_count,
              coalesce(s.delisted_count, 0) as delisted_count,
              coalesce(s.pending_count, 0) as pending_count,
              coalesce(t.today_created_count, 0) as today_created_count
            from (
              select sum(case when status = 'ANNOUNCED' then 1 else 0 end) as announced_count,
                     sum(case when status = 'EX_RIGHTS_APPLIED' then 1 else 0 end) as ex_rights_applied_count,
                     sum(case when status = 'PAID' then 1 else 0 end) as paid_count,
                     sum(case when status = 'LISTED' then 1 else 0 end) as listed_count,
                     sum(case when status = 'DELISTED' then 1 else 0 end) as delisted_count,
                     sum(case when status in ('ANNOUNCED', 'EX_RIGHTS_APPLIED') then 1 else 0 end) as pending_count
                from stock_corporate_action
            ) s
            cross join (
              select count(*) as today_created_count
                from stock_corporate_action
               where created_at >= ?
                 and created_at <= ?
            ) t
            """;

    static final String ORDER_FLOW_SUMMARY_SQL = """
            select
              coalesce(o.open_order_count, 0) as open_order_count,
              coalesce(o.open_buy_order_count, 0) as open_buy_order_count,
              coalesce(o.open_sell_order_count, 0) as open_sell_order_count,
              coalesce(o.partially_filled_order_count, 0) as partially_filled_order_count,
              coalesce(o.reserved_buy_cash, 0) as reserved_buy_cash,
              coalesce(o.reserved_sell_quantity, 0) as reserved_sell_quantity,
              coalesce(t.today_order_count, 0) as today_order_count,
              coalesce(t.today_filled_order_count, 0) as today_filled_order_count,
              coalesce(t.today_cancelled_order_count, 0) as today_cancelled_order_count,
              coalesce(t.today_rejected_order_count, 0) as today_rejected_order_count
            from (
              select count(*) as open_order_count,
                     sum(case when side = 'BUY' then 1 else 0 end) as open_buy_order_count,
                     sum(case when side = 'SELL' then 1 else 0 end) as open_sell_order_count,
                     sum(case when status = 'PARTIALLY_FILLED' then 1 else 0 end) as partially_filled_order_count,
                     sum(case when side = 'BUY' then reserved_cash else 0 end) as reserved_buy_cash,
                     sum(case when side = 'SELL' then quantity - filled_quantity else 0 end) as reserved_sell_quantity
                from stock_order
               where market_type = 'ORDER_BOOK'
                 and status in ('PENDING', 'PARTIALLY_FILLED')
            ) o
            cross join (
              select count(*) as today_order_count,
                     sum(case when status = 'FILLED' then 1 else 0 end) as today_filled_order_count,
                     sum(case when status = 'CANCELLED' then 1 else 0 end) as today_cancelled_order_count,
                     sum(case when status = 'REJECTED' then 1 else 0 end) as today_rejected_order_count
                from stock_order
               where market_type = 'ORDER_BOOK'
                 and created_at >= ?
                 and created_at <= ?
            ) t
            """;

    private static final String CASH_FLOW_SELECT_SQL = """
            select f.id,
                   a.id as account_id,
                   a.user_key,
                   f.flow_type,
                   f.amount,
                   f.reason,
                   f.created_by,
                   f.created_at
              from stock_account_cash_flow f
             join stock_account a on a.id = f.account_id
             order by f.created_at desc, f.id desc
            """;

    private final JdbcClient jdbcClient;
    private final AdminSymbolFlowQueryService adminSymbolFlowQueryService;
    private final SimulationClockService simulationClockService;

    public AdminFlowQueryService(
            JdbcTemplate jdbcTemplate,
            AdminSymbolFlowQueryService adminSymbolFlowQueryService,
            SimulationClockService simulationClockService
    ) {
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.adminSymbolFlowQueryService = adminSymbolFlowQueryService;
        this.simulationClockService = simulationClockService;
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFlowOverviewResponse getAdminFlowOverview() {
        return getAdminFlowOverview(0, true, true);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFlowOverviewResponse getAdminFlowOverview(int symbolFlowLimit) {
        return getAdminFlowOverview(symbolFlowLimit, true, true);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFlowOverviewResponse getAdminFlowOverview(int symbolFlowLimit, boolean includeFundFlow) {
        return getAdminFlowOverview(symbolFlowLimit, includeFundFlow, true);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFlowOverviewResponse getAdminFlowOverview(int symbolFlowLimit, boolean includeFundFlow, boolean includeSymbolFlows) {
        return getAdminFlowOverview(
                symbolFlowLimit,
                includeFundFlow,
                includeSymbolFlows,
                AdminFundFlowScope.RECENT_SIMULATION_DAY,
                AdminFundFlowScope.RECENT_SIMULATION_DAY
        );
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFlowOverviewResponse getAdminFlowOverview(
            int symbolFlowLimit,
            boolean includeFundFlow,
            boolean includeSymbolFlows,
            AdminFundFlowScope fundFlowScope
    ) {
        return getAdminFlowOverview(
                symbolFlowLimit,
                includeFundFlow,
                includeSymbolFlows,
                fundFlowScope,
                AdminFundFlowScope.RECENT_SIMULATION_DAY
        );
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFlowOverviewResponse getAdminFlowOverview(
            int symbolFlowLimit,
            boolean includeFundFlow,
            boolean includeSymbolFlows,
            AdminFundFlowScope fundFlowScope,
            AdminFundFlowScope symbolFlowScope
    ) {
        SimulationClockSnapshot clock = simulationClockService.currentSnapshot();
        AdminMarketFlowWindow window = AdminMarketFlowWindow.current(clock);
        AdminSymbolFlowListResponse symbolFlowList = includeSymbolFlows
                ? adminSymbolFlowQueryService.getAdminSymbolFlows(
                        symbolFlowLimit,
                        normalizeFlowScope(symbolFlowScope),
                        false,
                        1,
                        0,
                        window
                )
                : new AdminSymbolFlowListResponse(
                        window.simulationTradeDate(),
                        window.rangeStart(),
                        window.rangeEnd(),
                        null,
                        null,
                        adminSymbolFlowQueryService.countSymbols(),
                        List.of(),
                        List.of()
                );
        return new AdminFlowOverviewResponse(
                window.simulationTradeDate(),
                window.rangeStart(),
                window.rangeEnd(),
                symbolFlowList.sourceStatus(),
                symbolFlowList.sourceUpdatedAt(),
                includeFundFlow
                        ? loadAdminFundFlowBreakdown(normalizeFlowScope(fundFlowScope), window)
                        : null,
                loadAdminOrderFlowSummary(window.rangeStart(), window.rangeEnd()),
                loadAdminCorporateActionFlowSummary(window.rangeStart(), window.rangeEnd()),
                loadPreferredInvestorFlowSummary(window.simulationTradeDate()),
                symbolFlowList.totalCount(),
                symbolFlowList.symbolFlows(),
                loadAdminRecentCashFlows(),
                window.rangeEnd()
        );
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFundFlowBreakdownResponse getAdminFundFlowBreakdown() {
        return getAdminFundFlowBreakdown(AdminFundFlowScope.RECENT_SIMULATION_DAY);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminFundFlowBreakdownResponse getAdminFundFlowBreakdown(AdminFundFlowScope scope) {
        AdminMarketFlowWindow window = AdminMarketFlowWindow.current(
                simulationClockService.currentSnapshot()
        );
        return loadAdminFundFlowBreakdown(normalizeFlowScope(scope), window);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminInvestorFlowSummaryResponse getAdminInvestorFlowSummary() {
        LocalDate simulationTradeDate = simulationClockService.currentSnapshot().simulationDate();
        return loadPreferredInvestorFlowSummary(simulationTradeDate);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminInvestorFlowHistoryResponse getAdminInvestorFlowHistory(int days) {
        int normalizedDays = Math.clamp(days, 1, 14);
        LocalDate rangeEnd = simulationClockService.currentSnapshot().simulationDate();
        LocalDate rangeStart = rangeEnd.minusDays(normalizedDays - 1L);
        Map<LocalDate, Map<String, InvestorCategoryAggregate>> aggregatesByDate = new LinkedHashMap<>();
        Map<LocalDate, InvestorFlowCycleSource> cycleSourcesByDate = new LinkedHashMap<>();
        aggregatesByDate.put(rangeEnd, loadLiveInvestorFlowAggregates(rangeEnd));

        loadInvestorFlowCycleSources(rangeStart, rangeEnd).forEach(source ->
                cycleSourcesByDate.putIfAbsent(source.businessDate(), source));
        Map<LocalDate, Map<String, InvestorCategoryAggregate>> closedAggregatesByDate =
                new LinkedHashMap<>();
        loadClosedInvestorFlowAggregates(rangeStart, rangeEnd).forEach(datedAggregate ->
                closedAggregatesByDate
                        .computeIfAbsent(
                                datedAggregate.simulationTradeDate(),
                                ignored -> new LinkedHashMap<>()
                        )
                        .put(datedAggregate.aggregate().category(), datedAggregate.aggregate()));

        List<AdminInvestorFlowSummaryResponse> dailyFlows = new ArrayList<>(normalizedDays);
        for (int dayOffset = 0; dayOffset < normalizedDays; dayOffset++) {
            LocalDate simulationTradeDate = rangeEnd.minusDays(dayOffset);
            if (simulationTradeDate.equals(rangeEnd)) {
                InvestorFlowCycleSource currentCycle = cycleSourcesByDate.get(simulationTradeDate);
                boolean hasClosedSnapshot = resolveInvestorFlowSourceStatus(currentCycle)
                        == AdminInvestorFlowSourceStatus.CLOSED_SNAPSHOT;
                dailyFlows.add(toInvestorFlowSummary(
                        simulationTradeDate,
                        hasClosedSnapshot
                                ? closedAggregatesByDate.getOrDefault(simulationTradeDate, Map.of())
                                : aggregatesByDate.getOrDefault(simulationTradeDate, Map.of()),
                        hasClosedSnapshot
                                ? AdminInvestorFlowSourceStatus.CLOSED_SNAPSHOT
                                : AdminInvestorFlowSourceStatus.LIVE_ASYNC,
                        hasClosedSnapshot ? currentCycle.closeRunId() : null,
                        hasClosedSnapshot ? currentCycle.updatedAt() : null
                ));
                continue;
            }
            InvestorFlowCycleSource cycleSource = cycleSourcesByDate.get(simulationTradeDate);
            AdminInvestorFlowSourceStatus sourceStatus = resolveInvestorFlowSourceStatus(cycleSource);
            dailyFlows.add(toInvestorFlowSummary(
                    simulationTradeDate,
                    closedAggregatesByDate.getOrDefault(simulationTradeDate, Map.of()),
                    sourceStatus,
                    cycleSource == null ? null : cycleSource.closeRunId(),
                    cycleSource == null ? null : cycleSource.updatedAt()
            ));
        }
        return new AdminInvestorFlowHistoryResponse(rangeStart, rangeEnd, dailyFlows);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminSymbolFlowListResponse getAdminSymbolFlows(int symbolFlowLimit) {
        return getAdminSymbolFlows(symbolFlowLimit, AdminFundFlowScope.RECENT_SIMULATION_DAY);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminSymbolFlowListResponse getAdminSymbolFlows(int symbolFlowLimit, AdminFundFlowScope scope) {
        return adminSymbolFlowQueryService.getAdminSymbolFlows(symbolFlowLimit, normalizeFlowScope(scope));
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminSymbolFlowListResponse getAdminSymbolFlows(
            int symbolFlowLimit,
            AdminFundFlowScope scope,
            boolean includeDailyCumulative,
            int dailyCumulativeDays
    ) {
        return getAdminSymbolFlows(
                symbolFlowLimit,
                scope,
                includeDailyCumulative,
                dailyCumulativeDays,
                0
        );
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminSymbolFlowListResponse getAdminSymbolFlows(
            int symbolFlowLimit,
            AdminFundFlowScope scope,
            boolean includeDailyCumulative,
            int dailyCumulativeDays,
            int dailyCumulativeDayOffset
    ) {
        return adminSymbolFlowQueryService.getAdminSymbolFlows(
                symbolFlowLimit,
                normalizeFlowScope(scope),
                includeDailyCumulative,
                dailyCumulativeDays,
                dailyCumulativeDayOffset
        );
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminCashFlowPageResponse getAdminCashFlows(int page, int size) {
        AdminCashFlowPageRequest pageRequest = AdminCashFlowPageRequest.of(page, size);
        long total = jdbcClient.sql("""
                select count(*)
                  from stock_account_cash_flow
                """)
                .query(Long.class)
                .single();
        int totalPages = pageRequest.totalPages(total);
        List<AdminRecentCashFlowResponse> content = jdbcClient.sql(CASH_FLOW_SELECT_SQL + " limit ? offset ?")
                .params(pageRequest.size(), pageRequest.offset())
                .query((rs, rowNum) -> AdminFlowResponseMapper.toRecentCashFlow(rs))
                .list();
        return new AdminCashFlowPageResponse(
                content,
                pageRequest.page(),
                pageRequest.size(),
                total,
                totalPages,
                pageRequest.hasPrevious(totalPages),
                pageRequest.hasNext(totalPages)
        );
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminTotalAssetHistoryPageResponse getAdminTotalAssetHistory(int page) {
        return getAdminTotalAssetHistory(page, AdminParticipantScope.ALL);
    }

    @Transactional(readOnly = true, timeout = 10)
    public AdminTotalAssetHistoryPageResponse getAdminTotalAssetHistory(
            int page,
            AdminParticipantScope participantScope
    ) {
        AdminParticipantScope normalizedParticipantScope = participantScope == null
                ? AdminParticipantScope.ALL
                : participantScope;
        List<String> participantCategories = normalizedParticipantScope.participantCategories().stream()
                .map(Enum::name)
                .toList();
        AdminTotalAssetHistoryPageRequest pageRequest = AdminTotalAssetHistoryPageRequest.of(page);
        long total = jdbcClient.sql("""
                select count(distinct cycle.business_date)
                  from stock_close_account_snapshot snapshot
                  join stock_post_close_cycle cycle on cycle.id = snapshot.close_cycle_id
                 where cycle.scope_type = 'FULL_MARKET'
                   and cycle.scope_key = 'ALL'
                   and cycle.cycle_kind = 'TRADING'
                   and cycle.phase in (
                       'PORTFOLIO_SETTLED', 'OVERNIGHT_CASH_APPLIED', 'CORPORATE_CASH_APPLIED',
                       'REPORTS_AGGREGATED', 'PREOPEN_SECURITY_TRANSFORMS_APPLIED',
                       'MARKET_DATA_PREPARED', 'AUTO_MARKET_PREPARED', 'READY_TO_OPEN', 'COMPLETED'
                   )
                   and snapshot.account_status = 'ACTIVE'
                   and snapshot.user_key is not null
                   and snapshot.reconciliation_status = 'MATCHED'
                   and snapshot.participant_category in (:participantCategories)
                """)
                .param("participantCategories", participantCategories)
                .query(Long.class)
                .single();
        int totalPages = pageRequest.totalPages(total);
        List<TotalAssetDailyAggregate> aggregates = jdbcClient.sql("""
                select cycle.business_date as snapshot_date,
                       count(*) as account_count,
                       sum(snapshot.post_cancel_cash + snapshot.subscription_reserved_cash + snapshot.holding_market_value) as total_asset,
                       sum(snapshot.post_cancel_cash) as cash_balance,
                       sum(snapshot.holding_market_value) as market_value,
                       sum(snapshot.subscription_reserved_cash) as pending_subscription_asset,
                       sum(snapshot.holding_quantity) as holding_quantity,
                       sum(snapshot.reserved_sell_quantity) as reserved_sell_quantity,
                       sum(snapshot.holding_position_count) as holding_position_count
                  from stock_close_account_snapshot snapshot
                  join stock_post_close_cycle cycle on cycle.id = snapshot.close_cycle_id
                 where cycle.scope_type = 'FULL_MARKET'
                   and cycle.scope_key = 'ALL'
                   and cycle.cycle_kind = 'TRADING'
                   and cycle.phase in (
                       'PORTFOLIO_SETTLED', 'OVERNIGHT_CASH_APPLIED', 'CORPORATE_CASH_APPLIED',
                       'REPORTS_AGGREGATED', 'PREOPEN_SECURITY_TRANSFORMS_APPLIED',
                       'MARKET_DATA_PREPARED', 'AUTO_MARKET_PREPARED', 'READY_TO_OPEN', 'COMPLETED'
                   )
                   and snapshot.account_status = 'ACTIVE'
                   and snapshot.user_key is not null
                   and snapshot.reconciliation_status = 'MATCHED'
                   and snapshot.participant_category in (:participantCategories)
                 group by cycle.business_date
                 order by cycle.business_date desc
                 limit :querySize offset :offset
                """)
                .param("participantCategories", participantCategories)
                .param("querySize", pageRequest.querySize())
                .param("offset", pageRequest.offset())
                .query((rs, rowNum) -> new TotalAssetDailyAggregate(
                        rs.getObject("snapshot_date", LocalDate.class),
                        rs.getLong("account_count"),
                        rs.getBigDecimal("total_asset"),
                        rs.getBigDecimal("cash_balance"),
                        rs.getBigDecimal("market_value"),
                        rs.getBigDecimal("pending_subscription_asset"),
                        rs.getObject("holding_quantity", Long.class),
                        rs.getObject("reserved_sell_quantity", Long.class),
                        rs.getObject("holding_position_count", Long.class)
                ))
                .list();
        LocalDate roleFrozenFrom = jdbcClient.sql("""
                select min(cycle.business_date)
                  from stock_close_account_snapshot snapshot
                  join stock_post_close_cycle cycle on cycle.id = snapshot.close_cycle_id
                 where cycle.scope_type = 'FULL_MARKET'
                   and cycle.scope_key = 'ALL'
                   and cycle.cycle_kind = 'TRADING'
                   and snapshot.account_status = 'ACTIVE'
                   and snapshot.user_key is not null
                   and snapshot.reconciliation_status = 'MATCHED'
                   and snapshot.participant_category in (:participantCategories)
                having min(cycle.business_date) is not null
                """)
                .param("participantCategories", participantCategories)
                .query(LocalDate.class)
                .optional()
                .orElse(null);
        List<AdminTotalAssetHistoryPointResponse> content = toTotalAssetHistoryPoints(aggregates);
        return new AdminTotalAssetHistoryPageResponse(
                normalizedParticipantScope,
                roleFrozenFrom,
                content,
                toTotalAssetPeriodSummary(content),
                pageRequest.page(),
                TOTAL_ASSET_HISTORY_PAGE_SIZE,
                total,
                totalPages,
                pageRequest.hasPrevious(totalPages),
                pageRequest.hasNext(totalPages)
        );
    }

    private List<AdminTotalAssetHistoryPointResponse> toTotalAssetHistoryPoints(
            List<TotalAssetDailyAggregate> aggregates
    ) {
        int contentSize = Math.min(TOTAL_ASSET_HISTORY_PAGE_SIZE, aggregates.size());
        List<AdminTotalAssetHistoryPointResponse> content = new ArrayList<>(contentSize);
        for (int index = 0; index < contentSize; index++) {
            TotalAssetDailyAggregate current = aggregates.get(index);
            BigDecimal previousTotalAsset = index + 1 < aggregates.size()
                    ? aggregates.get(index + 1).totalAsset()
                    : null;
            BigDecimal changeAmount = previousTotalAsset == null
                    ? null
                    : current.totalAsset().subtract(previousTotalAsset);
            content.add(new AdminTotalAssetHistoryPointResponse(
                    current.snapshotDate(),
                    current.accountCount(),
                    current.totalAsset(),
                    current.cashBalance(),
                    current.marketValue(),
                    current.pendingSubscriptionAsset(),
                    current.holdingQuantity(),
                    current.reservedSellQuantity(),
                    availableHoldingQuantity(current.holdingQuantity(), current.reservedSellQuantity()),
                    current.holdingPositionCount(),
                    changeAmount,
                    percentageChange(changeAmount, previousTotalAsset)
            ));
        }
        return List.copyOf(content);
    }

    private AdminTotalAssetPeriodSummaryResponse toTotalAssetPeriodSummary(
            List<AdminTotalAssetHistoryPointResponse> content
    ) {
        if (content.isEmpty()) {
            return null;
        }
        AdminTotalAssetHistoryPointResponse newest = content.getFirst();
        AdminTotalAssetHistoryPointResponse oldest = content.getLast();
        BigDecimal changeAmount = newest.totalAsset().subtract(oldest.totalAsset());
        BigDecimal total = content.stream()
                .map(AdminTotalAssetHistoryPointResponse::totalAsset)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal highest = content.stream()
                .map(AdminTotalAssetHistoryPointResponse::totalAsset)
                .max(BigDecimal::compareTo)
                .orElse(BigDecimal.ZERO);
        BigDecimal lowest = content.stream()
                .map(AdminTotalAssetHistoryPointResponse::totalAsset)
                .min(BigDecimal::compareTo)
                .orElse(BigDecimal.ZERO);
        return new AdminTotalAssetPeriodSummaryResponse(
                oldest.snapshotDate(),
                newest.snapshotDate(),
                oldest.totalAsset(),
                newest.totalAsset(),
                changeAmount,
                percentageChange(changeAmount, oldest.totalAsset()),
                total.divide(BigDecimal.valueOf(content.size()), 2, RoundingMode.HALF_UP),
                highest,
                lowest
        );
    }

    private BigDecimal percentageChange(BigDecimal changeAmount, BigDecimal baseAmount) {
        if (changeAmount == null || baseAmount == null || baseAmount.compareTo(BigDecimal.ZERO) == 0) {
            return null;
        }
        return changeAmount.multiply(BigDecimal.valueOf(100))
                .divide(baseAmount, 4, RoundingMode.HALF_UP);
    }

    private Long availableHoldingQuantity(Long holdingQuantity, Long reservedSellQuantity) {
        if (holdingQuantity == null || reservedSellQuantity == null) {
            return null;
        }
        return holdingQuantity - reservedSellQuantity;
    }

    private AdminFundFlowBreakdownResponse loadAdminFundFlowBreakdown(
            AdminFundFlowScope scope,
            AdminMarketFlowWindow window
    ) {
        LocalDateTime generatedAt = window.rangeEnd();
        List<AdminParticipantFundFlowResponse> categories;
        if (scope == AdminFundFlowScope.ALL) {
            categories = jdbcClient.sql(FUND_FLOW_BREAKDOWN_SQL)
                    .query((rs, rowNum) -> new AdminParticipantFundFlowResponse(
                            AdminParticipantCategory.valueOf(rs.getString("participant_category")),
                            AdminFlowResponseMapper.toFundFlowSummary(rs)
                    ))
                    .list();
        } else {
            LocalDateTime rangeStart = window.rangeStart();
            categories = jdbcClient.sql(FUND_FLOW_BREAKDOWN_RECENT_SIMULATION_DAY_SQL)
                    .param(rangeStart)
                    .param(generatedAt)
                    .param(rangeStart.toLocalDate())
                    .query((rs, rowNum) -> new AdminParticipantFundFlowResponse(
                            AdminParticipantCategory.valueOf(rs.getString("participant_category")),
                            AdminFlowResponseMapper.toFundFlowSummary(rs)
                    ))
                    .list();
        }
        AdminFundFlowSummaryResponse total = categories.stream()
                .map(AdminParticipantFundFlowResponse::summary)
                .reduce(AdminFundFlowSummaryResponse.zero(), AdminFundFlowSummaryResponse::plus);
        return new AdminFundFlowBreakdownResponse(scope, generatedAt, total, List.copyOf(categories));
    }

    private AdminOrderFlowSummaryResponse loadAdminOrderFlowSummary(LocalDateTime todayStart, LocalDateTime todayEnd) {
        return jdbcClient.sql(ORDER_FLOW_SUMMARY_SQL)
                .param(todayStart)
                .param(todayEnd)
                .query((rs, rowNum) -> AdminFlowResponseMapper.toOrderFlowSummary(rs))
                .single();
    }

    private AdminCorporateActionFlowSummaryResponse loadAdminCorporateActionFlowSummary(
            LocalDateTime todayStart,
            LocalDateTime todayEnd
    ) {
        return jdbcClient.sql(CORPORATE_ACTION_FLOW_SUMMARY_SQL)
                .param(todayStart)
                .param(todayEnd)
                .query((rs, rowNum) -> AdminFlowResponseMapper.toCorporateActionFlowSummary(rs))
                .single();
    }

    private AdminInvestorFlowSummaryResponse loadPreferredInvestorFlowSummary(
            LocalDate simulationTradeDate
    ) {
        InvestorFlowCycleSource cycleSource = loadInvestorFlowCycleSources(
                simulationTradeDate,
                simulationTradeDate
        ).stream().findFirst().orElse(null);
        if (resolveInvestorFlowSourceStatus(cycleSource)
                == AdminInvestorFlowSourceStatus.CLOSED_SNAPSHOT) {
            Map<String, InvestorCategoryAggregate> closedAggregates = new LinkedHashMap<>();
            loadClosedInvestorFlowAggregates(simulationTradeDate, simulationTradeDate)
                    .forEach(datedAggregate -> closedAggregates.put(
                            datedAggregate.aggregate().category(),
                            datedAggregate.aggregate()
                    ));
            return toInvestorFlowSummary(
                    simulationTradeDate,
                    closedAggregates,
                    AdminInvestorFlowSourceStatus.CLOSED_SNAPSHOT,
                    cycleSource.closeRunId(),
                    cycleSource.updatedAt()
            );
        }
        return toInvestorFlowSummary(
                simulationTradeDate,
                loadLiveInvestorFlowAggregates(simulationTradeDate),
                AdminInvestorFlowSourceStatus.LIVE_ASYNC,
                null,
                null
        );
    }

    private Map<String, InvestorCategoryAggregate> loadLiveInvestorFlowAggregates(LocalDate simulationTradeDate) {
        Map<String, InvestorCategoryAggregate> aggregatesByCategory = new LinkedHashMap<>();
        jdbcClient.sql(INVESTOR_FLOW_SUMMARY_SQL)
                .param(simulationTradeDate)
                .query((rs, rowNum) -> new InvestorCategoryAggregate(
                        rs.getString("participant_category"),
                        rs.getLong("buy_quantity"),
                        rs.getLong("sell_quantity"),
                        MarketQuerySupport.zeroIfNull(rs.getBigDecimal("buy_amount")),
                        MarketQuerySupport.zeroIfNull(rs.getBigDecimal("sell_amount")),
                        MarketQuerySupport.zeroIfNull(rs.getBigDecimal("net_cash_flow")),
                        MarketQuerySupport.toDateTime(rs.getTimestamp("source_updated_at"))
                ))
                .list()
                .forEach(aggregate -> aggregatesByCategory.put(aggregate.category(), aggregate));
        return aggregatesByCategory;
    }

    private List<InvestorFlowCycleSource> loadInvestorFlowCycleSources(LocalDate rangeStart, LocalDate rangeEnd) {
        return jdbcClient.sql(INVESTOR_FLOW_HISTORY_CYCLE_SQL)
                .params(rangeStart, rangeEnd)
                .query((rs, rowNum) -> new InvestorFlowCycleSource(
                        rs.getObject("business_date", LocalDate.class),
                        rs.getString("cycle_kind"),
                        rs.getString("phase"),
                        rs.getString("status"),
                        rs.getObject("close_run_id", Long.class),
                        rs.getString("close_run_status"),
                        rs.getObject("updated_at", LocalDateTime.class)
                ))
                .list();
    }

    private List<DatedInvestorCategoryAggregate> loadClosedInvestorFlowAggregates(
            LocalDate rangeStart,
            LocalDate rangeEnd
    ) {
        return jdbcClient.sql(INVESTOR_FLOW_HISTORY_SNAPSHOT_SQL)
                .params(rangeStart, rangeEnd)
                .query((rs, rowNum) -> new DatedInvestorCategoryAggregate(
                        rs.getObject("simulation_trade_date", LocalDate.class),
                        new InvestorCategoryAggregate(
                                rs.getString("participant_category"),
                                rs.getLong("buy_quantity"),
                                rs.getLong("sell_quantity"),
                                MarketQuerySupport.zeroIfNull(rs.getBigDecimal("buy_amount")),
                                MarketQuerySupport.zeroIfNull(rs.getBigDecimal("sell_amount")),
                                MarketQuerySupport.zeroIfNull(rs.getBigDecimal("net_cash_flow")),
                                rs.getObject("source_updated_at", LocalDateTime.class)
                        )
                ))
                .list();
    }

    private AdminInvestorFlowSourceStatus resolveInvestorFlowSourceStatus(InvestorFlowCycleSource source) {
        if (source == null) {
            return AdminInvestorFlowSourceStatus.MISSING;
        }
        if ("SKIPPED".equals(source.cycleKind())) {
            return AdminInvestorFlowSourceStatus.NO_TRADING;
        }
        if (REPORT_READY_PHASES.contains(source.phase())
                && source.closeRunId() != null
                && "COMPLETED".equals(source.closeRunStatus())) {
            return AdminInvestorFlowSourceStatus.CLOSED_SNAPSHOT;
        }
        if ("FAILED".equals(source.status())) {
            return AdminInvestorFlowSourceStatus.EOD_FAILED;
        }
        return AdminInvestorFlowSourceStatus.EOD_PENDING;
    }

    private AdminInvestorFlowSummaryResponse toInvestorFlowSummary(
            LocalDate simulationTradeDate,
            Map<String, InvestorCategoryAggregate> aggregatesByCategory,
            AdminInvestorFlowSourceStatus sourceStatus,
            Long closeRunId,
            LocalDateTime sourceUpdatedAtFallback
    ) {
        long totalBuyQuantity = aggregatesByCategory.values().stream()
                .mapToLong(InvestorCategoryAggregate::buyQuantity)
                .sum();
        long totalSellQuantity = aggregatesByCategory.values().stream()
                .mapToLong(InvestorCategoryAggregate::sellQuantity)
                .sum();
        long totalParticipationQuantity = totalBuyQuantity + totalSellQuantity;
        LocalDateTime sourceUpdatedAt = aggregatesByCategory.values().stream()
                .map(InvestorCategoryAggregate::sourceUpdatedAt)
                .filter(Objects::nonNull)
                .max(LocalDateTime::compareTo)
                .orElse(sourceUpdatedAtFallback);

        List<AdminInvestorCategoryFlowResponse> categories = PARTICIPANT_CATEGORIES.stream()
                .map(category -> toInvestorCategoryFlow(
                        aggregatesByCategory.getOrDefault(category, InvestorCategoryAggregate.empty(category)),
                        totalBuyQuantity,
                        totalSellQuantity,
                        totalParticipationQuantity
                ))
                .toList();
        return new AdminInvestorFlowSummaryResponse(
                simulationTradeDate,
                totalBuyQuantity,
                totalSellQuantity,
                totalParticipationQuantity,
                categories,
                sourceUpdatedAt,
                sourceStatus,
                closeRunId
        );
    }

    private AdminInvestorCategoryFlowResponse toInvestorCategoryFlow(
            InvestorCategoryAggregate aggregate,
            long totalBuyQuantity,
            long totalSellQuantity,
            long totalParticipationQuantity
    ) {
        long participationQuantity = aggregate.buyQuantity() + aggregate.sellQuantity();
        return new AdminInvestorCategoryFlowResponse(
                aggregate.category(),
                aggregate.buyQuantity(),
                aggregate.sellQuantity(),
                aggregate.buyQuantity() - aggregate.sellQuantity(),
                participationQuantity,
                aggregate.buyAmount(),
                aggregate.sellAmount(),
                aggregate.netCashFlow(),
                percentageOf(aggregate.buyQuantity(), totalBuyQuantity),
                percentageOf(aggregate.sellQuantity(), totalSellQuantity),
                percentageOf(participationQuantity, totalParticipationQuantity)
        );
    }

    private BigDecimal percentageOf(long value, long total) {
        if (total <= 0) {
            return BigDecimal.ZERO.setScale(4);
        }
        return BigDecimal.valueOf(value)
                .multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP);
    }

    private List<AdminRecentCashFlowResponse> loadAdminRecentCashFlows() {
        return jdbcClient.sql(CASH_FLOW_SELECT_SQL + " limit 20")
                .query((rs, rowNum) -> AdminFlowResponseMapper.toRecentCashFlow(rs))
                .list();
    }

    private LocalDateTime todayStart() {
        return simulationClockService.currentMarketDayStart();
    }

    private AdminFundFlowScope normalizeFlowScope(AdminFundFlowScope scope) {
        return scope == null ? AdminFundFlowScope.RECENT_SIMULATION_DAY : scope;
    }

    private record TotalAssetDailyAggregate(
            LocalDate snapshotDate,
            long accountCount,
            BigDecimal totalAsset,
            BigDecimal cashBalance,
            BigDecimal marketValue,
            BigDecimal pendingSubscriptionAsset,
            Long holdingQuantity,
            Long reservedSellQuantity,
            Long holdingPositionCount
    ) {
    }

    private record InvestorCategoryAggregate(
            String category,
            long buyQuantity,
            long sellQuantity,
            BigDecimal buyAmount,
            BigDecimal sellAmount,
            BigDecimal netCashFlow,
            LocalDateTime sourceUpdatedAt
    ) {
        private static InvestorCategoryAggregate empty(String category) {
            return new InvestorCategoryAggregate(
                    category,
                    0,
                    0,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    BigDecimal.ZERO,
                    null
            );
        }
    }

    private record DatedInvestorCategoryAggregate(
            LocalDate simulationTradeDate,
            InvestorCategoryAggregate aggregate
    ) {
    }

    private record InvestorFlowCycleSource(
            LocalDate businessDate,
            String cycleKind,
            String phase,
            String status,
            Long closeRunId,
            String closeRunStatus,
            LocalDateTime updatedAt
    ) {
    }
}
