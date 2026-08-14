package stock.back.service.market.biz;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import stock.back.service.market.vo.AutoParticipantActivityScope;
import stock.back.service.market.vo.AutoParticipantProfileOverviewResponse;
import stock.back.service.market.vo.AutoParticipantProfileSymbolHoldingResponse;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

@Service
public class AutoParticipantProfileOverviewQueryService {

    private final JdbcClient jdbcClient;
    private final SimulationClockService simulationClockService;
    private final MeterRegistry meterRegistry;

    public AutoParticipantProfileOverviewQueryService(
            JdbcTemplate jdbcTemplate,
            SimulationClockService simulationClockService,
            MeterRegistry meterRegistry
    ) {
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.simulationClockService = simulationClockService;
        this.meterRegistry = meterRegistry;
    }

    public List<AutoParticipantProfileOverviewResponse> getAutoParticipantProfileOverviews() {
        return getAutoParticipantProfileOverviews(AutoParticipantActivityScope.RECENT_SIMULATION_DAY);
    }

    public List<AutoParticipantProfileOverviewResponse> getAutoParticipantProfileOverviews(AutoParticipantActivityScope activityScope) {
        return getAutoParticipantProfileOverviews(activityScope, List.of());
    }

    @Transactional(readOnly = true)
    public List<AutoParticipantProfileOverviewResponse> getAutoParticipantProfileOverviews(
            AutoParticipantActivityScope activityScope,
            List<String> profileTypes
    ) {
        return meterRegistry.timer(
                "stock.auto.participant.overview.query.duration",
                "view",
                "profile"
        ).record(() -> loadAutoParticipantProfileOverviews(activityScope, profileTypes));
    }

    private List<AutoParticipantProfileOverviewResponse> loadAutoParticipantProfileOverviews(
            AutoParticipantActivityScope activityScope,
            List<String> profileTypes
    ) {
        AutoParticipantAggregateQuerySupport.ActivityWindow activityWindow = activityWindow(activityScope);
        LocalDateTime todayStart = simulationClockService.currentMarketDayStart();
        Set<String> normalizedProfileTypes = normalizeProfileTypes(profileTypes);
        Map<String, ProfileAccumulator> profiles = findProfileSeeds(normalizedProfileTypes);
        applyOpenOrderAggregates(profiles, normalizedProfileTypes);
        applyLastOrderAggregates(profiles, normalizedProfileTypes, activityWindow);
        applyHoldingAggregates(profiles, normalizedProfileTypes);
        applyNetCashFlowAggregates(profiles, normalizedProfileTypes);
        applyExecutionAggregates(profiles, normalizedProfileTypes, todayStart, activityWindow);
        applyStrategyAggregates(profiles, normalizedProfileTypes);

        return profiles.values().stream()
                .map(ProfileAccumulator::toResponse)
                .toList();
    }

    private AutoParticipantAggregateQuerySupport.ActivityWindow activityWindow(AutoParticipantActivityScope activityScope) {
        LocalDateTime activityEnd = simulationClockService.currentMarketDateTime();
        if (activityScope == AutoParticipantActivityScope.ALL) {
            return AutoParticipantAggregateQuerySupport.ActivityWindow.allUntil(activityEnd);
        }
        return AutoParticipantAggregateQuerySupport.ActivityWindow.recent(activityEnd.minusDays(1), activityEnd);
    }

    private Map<String, ProfileAccumulator> findProfileSeeds(Set<String> profileTypes) {
        Map<String, ProfileAccumulator> profiles = new TreeMap<>();
        statement("""
                        select p.profile_type,
                               count(*) as total_count,
                               sum(case when p.enabled = true then 1 else 0 end) as enabled_count,
                               count(a.id) as account_count,
                               coalesce(sum(a.cash_balance), 0) as available_cash
                          from stock_auto_participant p
                          join stock_account a on a.user_key = p.user_key
                           and a.status = 'ACTIVE'
                           and a.participant_category = 'AUTO_PARTICIPANT'
                         where p.withdrawn_at is null
                        %s
                         group by p.profile_type
                        """, profileTypes)
                .query(rs -> {
                    ProfileAccumulator profile = new ProfileAccumulator(rs.getString("profile_type"));
                    profile.totalCount = rs.getLong("total_count");
                    profile.enabledCount = rs.getLong("enabled_count");
                    profile.accountCount = rs.getLong("account_count");
                    profile.availableCash = AutoParticipantQuerySupport.zeroIfNull(rs.getBigDecimal("available_cash"));
                    profiles.put(profile.profileType, profile);
                });
        return profiles;
    }

    private void applyOpenOrderAggregates(
            Map<String, ProfileAccumulator> profiles,
            Set<String> profileTypes
    ) {
        statement("""
                        select p.profile_type,
                               coalesce(sum(case when o.side = 'BUY' then o.reserved_cash else 0 end), 0) as reserved_buy_cash,
                               count(*) as open_order_count,
                               sum(case when o.side = 'BUY' then 1 else 0 end) as open_buy_order_count,
                               sum(case when o.side = 'SELL' then 1 else 0 end) as open_sell_order_count,
                               coalesce(sum(case when o.side = 'BUY' then o.quantity - o.filled_quantity else 0 end), 0) as open_buy_quantity,
                               coalesce(sum(case when o.side = 'SELL' then o.quantity - o.filled_quantity else 0 end), 0) as open_sell_quantity
                          from stock_order o
                          join stock_account a on a.id = o.account_id
                           and a.status = 'ACTIVE'
                           and a.participant_category = 'AUTO_PARTICIPANT'
                          join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                         where o.market_type = 'ORDER_BOOK'
                           and o.status in ('PENDING', 'PARTIALLY_FILLED')
                        %s
                         group by p.profile_type
                        """, profileTypes)
                .query((RowCallbackHandler) rs -> target(profiles, rs.getString("profile_type")).addOpenOrderSummary(
                        AutoParticipantQuerySupport.zeroIfNull(rs.getBigDecimal("reserved_buy_cash")),
                        rs.getLong("open_order_count"),
                        rs.getLong("open_buy_order_count"),
                        rs.getLong("open_sell_order_count"),
                        rs.getLong("open_buy_quantity"),
                        rs.getLong("open_sell_quantity")
                ));

        statement("""
                        select p.profile_type,
                               coalesce(sum(e.subscribed_cash_amount), 0) as reserved_buy_cash
                          from stock_corporate_action_entitlement e
                          join stock_account a on a.id = e.account_id
                           and a.status = 'ACTIVE'
                           and a.participant_category = 'AUTO_PARTICIPANT'
                          join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                         where e.status in ('PARTIALLY_SUBSCRIBED', 'SUBSCRIBED')
                        %s
                         group by p.profile_type
                        """, profileTypes)
                .query((RowCallbackHandler) rs -> target(profiles, rs.getString("profile_type")).addOpenOrderSummary(
                        AutoParticipantQuerySupport.zeroIfNull(rs.getBigDecimal("reserved_buy_cash")),
                        0, 0, 0, 0, 0
                ));
    }

    private void applyLastOrderAggregates(
            Map<String, ProfileAccumulator> profiles,
            Set<String> profileTypes,
            AutoParticipantAggregateQuerySupport.ActivityWindow activityWindow
    ) {
        String startPredicate = activityWindow.all() ? "" : " and o.created_at >= :activityStart\n";
        JdbcClient.StatementSpec statement = statement("""
                        select p.profile_type,
                               max(o.created_at) as last_order_at
                          from stock_order o
                          join stock_account a on a.id = o.account_id
                           and a.status = 'ACTIVE'
                           and a.participant_category = 'AUTO_PARTICIPANT'
                          join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                         where o.market_type = 'ORDER_BOOK'
                           and o.created_at <= :activityEnd
                        %s%s
                         group by p.profile_type
                        """.formatted(startPredicate, "%s"), profileTypes)
                .param("activityEnd", activityWindow.end());
        if (!activityWindow.all()) {
            statement = statement.param("activityStart", activityWindow.start());
        }
        statement.query((RowCallbackHandler) rs -> target(profiles, rs.getString("profile_type"))
                .recordLastOrderAt(rs.getObject("last_order_at", LocalDateTime.class)));
    }

    private void applyHoldingAggregates(
            Map<String, ProfileAccumulator> profiles,
            Set<String> profileTypes
    ) {
        statement("""
                        select p.profile_type,
                               h.symbol,
                               sum(case when h.quantity > 0 then 1 else 0 end) as holder_count,
                               sum(h.quantity) as quantity,
                               sum(coalesce(h.reserved_quantity, 0)) as reserved_quantity,
                               sum(case
                                       when h.quantity - coalesce(h.reserved_quantity, 0) > 0 then h.quantity - coalesce(h.reserved_quantity, 0)
                                       else 0
                                   end) as available_quantity,
                               sum(case
                                       when h.quantity > 0 then h.quantity * coalesce(sp.current_price, h.average_price, 0)
                                       else 0
                                   end) as market_value,
                               sum((coalesce(sp.current_price, h.average_price, 0) - coalesce(h.average_price, 0)) * h.quantity) as unrealized_profit
                          from stock_holding h
                          join stock_account a on a.id = h.account_id
                           and a.status = 'ACTIVE'
                           and a.participant_category = 'AUTO_PARTICIPANT'
                          join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                          left join stock_price sp on sp.symbol = h.symbol
                         where (h.quantity > 0 or coalesce(h.reserved_quantity, 0) > 0)
                        %s
                         group by p.profile_type, h.symbol
                        """, profileTypes)
                .query((RowCallbackHandler) rs -> target(profiles, rs.getString("profile_type")).addHoldingGroup(
                        rs.getString("symbol"),
                        rs.getLong("holder_count"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity"),
                        rs.getLong("available_quantity"),
                        AutoParticipantQuerySupport.zeroIfNull(rs.getBigDecimal("market_value")),
                        AutoParticipantQuerySupport.zeroIfNull(rs.getBigDecimal("unrealized_profit"))
                ));
    }

    private void applyNetCashFlowAggregates(
            Map<String, ProfileAccumulator> profiles,
            Set<String> profileTypes
    ) {
        String profileFilter = profileTypes.isEmpty()
                ? ""
                : " and categorized.profile_type in (:profileTypes)\n";
        JdbcClient.StatementSpec statement = jdbcClient.sql("""
                        select categorized.profile_type,
                               sum(categorized.net_cash_flow) as net_cash_flow
                          from (
                               select p.profile_type,
                                      case
                                          when f.flow_type = 'DEPOSIT' and f.reason <> 'DIVIDEND_PAYMENT' then f.amount
                                          when f.flow_type = 'WITHDRAW' and f.reason <> 'CAPITAL_INCREASE_SUBSCRIPTION' then -f.amount
                                          else 0
                                      end as net_cash_flow
                                 from stock_account_cash_flow f
                                 join stock_account a on a.id = f.account_id
                                  and a.status = 'ACTIVE'
                                  and a.participant_category = 'AUTO_PARTICIPANT'
                                 join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                                where ((f.flow_type = 'WITHDRAW' and f.reason <> 'CAPITAL_INCREASE_SUBSCRIPTION')
                                    or (f.flow_type = 'DEPOSIT' and f.reason <> 'DIVIDEND_PAYMENT'))
                               union all
                               select p.profile_type, t.transfer_amount
                                 from stock_account_asset_transfer t
                                 join stock_account a on a.id = t.target_account_id
                                  and a.status = 'ACTIVE'
                                  and a.participant_category = 'AUTO_PARTICIPANT'
                                 join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                               union all
                               select p.profile_type, -t.transfer_amount
                                 from stock_account_asset_transfer t
                                 join stock_account a on a.id = t.source_account_id
                                  and a.status = 'ACTIVE'
                                  and a.participant_category = 'AUTO_PARTICIPANT'
                                 join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                          ) categorized
                         where 1 = 1
                        %s
                         group by categorized.profile_type
                        """.formatted(profileFilter));
        if (!profileTypes.isEmpty()) {
            statement = statement.param("profileTypes", profileTypes);
        }
        statement.query((RowCallbackHandler) rs -> target(profiles, rs.getString("profile_type")).addNetCashFlow(
                        AutoParticipantQuerySupport.zeroIfNull(rs.getBigDecimal("net_cash_flow"))
                ));
    }

    private void applyExecutionAggregates(
            Map<String, ProfileAccumulator> profiles,
            Set<String> profileTypes,
            LocalDateTime todayStart,
            AutoParticipantAggregateQuerySupport.ActivityWindow activityWindow
    ) {
        String dateStartPredicate = activityWindow.all()
                ? ""
                : " and s.simulation_trade_date >= :activityStartDate\n";
        String lastExecutionExpression = activityWindow.all()
                ? "max(case when s.last_executed_at <= :activityEnd then s.last_executed_at end)"
                : "max(case when s.last_executed_at >= :activityStart and s.last_executed_at <= :activityEnd then s.last_executed_at end)";
        JdbcClient.StatementSpec statement = statement("""
                        select p.profile_type,
                               sum(case when s.simulation_trade_date = :todayDate then s.execution_count else 0 end) as today_execution_count,
                               sum(case when s.simulation_trade_date = :todayDate then s.buy_quantity else 0 end) as today_buy_quantity,
                               sum(case when s.simulation_trade_date = :todayDate then s.sell_quantity else 0 end) as today_sell_quantity,
                               sum(case when s.simulation_trade_date = :todayDate then s.gross_amount else 0 end) as today_gross_amount,
                               %s as last_execution_at
                          from stock_execution_account_day_summary s
                          join stock_account a on a.id = s.account_id
                           and a.status = 'ACTIVE'
                           and a.participant_category = 'AUTO_PARTICIPANT'
                          join stock_auto_participant p on p.user_key = a.user_key and p.withdrawn_at is null
                         where s.simulation_trade_date <= :activityEndDate
                        %s%s
                         group by p.profile_type
                        """.formatted(lastExecutionExpression, dateStartPredicate, "%s"), profileTypes)
                .param("todayDate", todayStart.toLocalDate())
                .param("activityEnd", activityWindow.end())
                .param("activityEndDate", activityWindow.end().toLocalDate());
        if (!activityWindow.all()) {
            statement = statement
                    .param("activityStart", activityWindow.start())
                    .param("activityStartDate", activityWindow.start().toLocalDate());
        }
        statement.query(rs -> {
            ProfileAccumulator profile = target(profiles, rs.getString("profile_type"));
            profile.addTodayExecutionSummary(
                    rs.getLong("today_execution_count"),
                    rs.getLong("today_buy_quantity"),
                    rs.getLong("today_sell_quantity"),
                    AutoParticipantQuerySupport.zeroIfNull(rs.getBigDecimal("today_gross_amount"))
            );
            profile.recordLastExecutionAt(rs.getObject("last_execution_at", LocalDateTime.class));
        });
    }

    private void applyStrategyAggregates(
            Map<String, ProfileAccumulator> profiles,
            Set<String> profileTypes
    ) {
        statement("""
                        select p.profile_type,
                               count(c.symbol) as strategy_count,
                               sum(case when c.enabled = true then 1 else 0 end) as enabled_strategy_count
                          from (
                               select distinct participant.profile_type
                                 from stock_auto_participant participant
                                 join stock_account account on account.user_key = participant.user_key
                                  and account.status = 'ACTIVE'
                                  and account.participant_category = 'AUTO_PARTICIPANT'
                                where participant.withdrawn_at is null
                          ) p
                          left join stock_auto_profile_symbol_config c on c.profile_type = p.profile_type
                         where 1 = 1
                        %s
                         group by p.profile_type
                        """, profileTypes)
                .query((RowCallbackHandler) rs -> target(profiles, rs.getString("profile_type")).addStrategySummary(
                        rs.getLong("strategy_count"),
                        rs.getLong("enabled_strategy_count")
                ));
    }

    private JdbcClient.StatementSpec statement(String sqlTemplate, Set<String> profileTypes) {
        String profileFilter = profileTypes.isEmpty() ? "" : " and p.profile_type in (:profileTypes)\n";
        JdbcClient.StatementSpec statement = jdbcClient.sql(sqlTemplate.formatted(profileFilter));
        return profileTypes.isEmpty() ? statement : statement.param("profileTypes", profileTypes);
    }

    private ProfileAccumulator target(Map<String, ProfileAccumulator> profiles, String profileType) {
        ProfileAccumulator target = profiles.get(profileType);
        if (target == null) {
            throw new IllegalStateException("Aggregate returned an unknown automatic participant profile: " + profileType);
        }
        return target;
    }

    private Set<String> normalizeProfileTypes(List<String> profileTypes) {
        Set<String> normalizedProfileTypes = new HashSet<>();
        if (profileTypes == null) {
            return normalizedProfileTypes;
        }
        for (String profileType : profileTypes) {
            String normalizedProfileType = MarketTextNormalizer.text(profileType).toUpperCase();
            if (!normalizedProfileType.isBlank()) {
                normalizedProfileTypes.add(normalizedProfileType);
            }
        }
        return normalizedProfileTypes;
    }

    private static final class ProfileAccumulator extends AutoParticipantAggregateAccumulator {
        private final String profileType;
        private long totalCount;
        private long enabledCount;
        private long accountCount;
        private BigDecimal availableCash = BigDecimal.ZERO;
        private final Map<String, SymbolHoldingAccumulator> symbolHoldings = new HashMap<>();

        private ProfileAccumulator(String profileType) {
            this.profileType = profileType;
        }

        @Override
        protected void afterHoldingSummaryAdded(
                String symbol,
                long quantity,
                long reservedQuantity,
                long availableQuantity,
                BigDecimal marketValue,
                BigDecimal unrealizedProfit
        ) {
            symbolHoldings.computeIfAbsent(symbol, SymbolHoldingAccumulator::new)
                    .add(1, quantity, reservedQuantity, availableQuantity, marketValue, unrealizedProfit);
        }

        private AutoParticipantProfileOverviewResponse toResponse() {
            AutoParticipantAssetSummary assetSummary = aggregate.toAssetSummary(availableCash);
            List<AutoParticipantProfileSymbolHoldingResponse> topSymbolHoldings = symbolHoldings.values().stream()
                    .sorted(Comparator.comparing(SymbolHoldingAccumulator::marketValue).reversed()
                            .thenComparing(SymbolHoldingAccumulator::symbol))
                    .limit(3)
                    .map(SymbolHoldingAccumulator::toResponse)
                    .toList();
            return new AutoParticipantProfileOverviewResponse(
                    profileType,
                    totalCount,
                    enabledCount,
                    totalCount - enabledCount,
                    accountCount,
                    availableCash,
                    aggregate.reservedBuyCash(),
                    aggregate.holdingMarketValue(),
                    assetSummary.estimatedTotalAsset(),
                    aggregate.netCashFlow(),
                    assetSummary.totalProfit(),
                    assetSummary.returnRate(),
                    assetSummary.returnRateStatus().name(),
                    aggregate.holdingCount(),
                    aggregate.totalHoldingQuantity(),
                    aggregate.reservedSellQuantity(),
                    aggregate.openOrderCount(),
                    aggregate.openBuyOrderCount(),
                    aggregate.openSellOrderCount(),
                    aggregate.openBuyQuantity(),
                    aggregate.openSellQuantity(),
                    aggregate.todayExecutionCount(),
                    aggregate.todayBuyQuantity(),
                    aggregate.todaySellQuantity(),
                    aggregate.todayGrossAmount(),
                    aggregate.strategyCount(),
                    aggregate.enabledStrategyCount(),
                    aggregate.lastOrderAt(),
                    aggregate.lastExecutionAt(),
                    topSymbolHoldings
            );
        }

        private void addHoldingGroup(
                String symbol,
                long holderCount,
                long quantity,
                long reservedQuantity,
                long availableQuantity,
                BigDecimal marketValue,
                BigDecimal unrealizedProfit
        ) {
            aggregate.addHoldingGroupSummary(holderCount, quantity, reservedQuantity, marketValue);
            symbolHoldings.computeIfAbsent(symbol, SymbolHoldingAccumulator::new)
                    .add(holderCount, quantity, reservedQuantity, availableQuantity, marketValue, unrealizedProfit);
        }
    }

    private static final class SymbolHoldingAccumulator {
        private final String symbol;
        private long holderCount;
        private long quantity;
        private long reservedQuantity;
        private long availableQuantity;
        private BigDecimal marketValue = BigDecimal.ZERO;
        private BigDecimal unrealizedProfit = BigDecimal.ZERO;

        private SymbolHoldingAccumulator(String symbol) {
            this.symbol = symbol;
        }

        private void add(
                long nextHolderCount,
                long nextQuantity,
                long nextReservedQuantity,
                long nextAvailableQuantity,
                BigDecimal nextMarketValue,
                BigDecimal nextUnrealizedProfit
        ) {
            holderCount += nextHolderCount;
            quantity += nextQuantity;
            reservedQuantity += nextReservedQuantity;
            availableQuantity += nextAvailableQuantity;
            marketValue = marketValue.add(nextMarketValue);
            unrealizedProfit = unrealizedProfit.add(nextUnrealizedProfit);
        }

        private String symbol() {
            return symbol;
        }

        private BigDecimal marketValue() {
            return marketValue;
        }

        private AutoParticipantProfileSymbolHoldingResponse toResponse() {
            return new AutoParticipantProfileSymbolHoldingResponse(
                    symbol,
                    holderCount,
                    quantity,
                    reservedQuantity,
                    availableQuantity,
                    marketValue,
                    unrealizedProfit
            );
        }
    }
}
