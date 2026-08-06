package stock.back.service.market.biz;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import stock.back.service.common.exception.StockException;
import stock.back.service.database.repository.StockOrderBookInstrumentRepository;
import stock.back.service.database.repository.StockOrderRepository;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderBookQueryServiceTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private StockOrderBookInstrumentRepository stockOrderBookInstrumentRepository;

    @Mock
    private StockOrderRepository stockOrderRepository;

    @Mock
    private SimulationClockService simulationClockService;

    private OrderBookQueryService service;

    @BeforeEach
    void setUp() {
        lenient().when(simulationClockService.currentMarketDayStart()).thenReturn(SimulationDayClock.currentDayStart());
        lenient().when(simulationClockService.currentMarketDateTime()).thenReturn(SimulationDayClock.currentDayStart().plusMinutes(15));
        service = new OrderBookQueryService(jdbcTemplate, stockOrderBookInstrumentRepository, stockOrderRepository, simulationClockService);
    }

    @Test
    void getRecentOrderBookExecutions_pairedAccountRows_returnsOneMarketTradePerPair() {
        JdbcTemplate realJdbcTemplate = createJdbcTemplate(
                "recent_order_book_execution_test"
        );
        OrderBookQueryService realService = new OrderBookQueryService(
                realJdbcTemplate,
                stockOrderBookInstrumentRepository,
                stockOrderRepository,
                simulationClockService
        );
        when(stockOrderBookInstrumentRepository.existsBySymbolAndEnabledTrue("ZQ001")).thenReturn(true);
        insertExecution(realJdbcTemplate, 1L, "ZQ001", "BUY", 5L, "71000.00", "355000.00", 1);
        insertExecution(realJdbcTemplate, 2L, "ZQ001", "SELL", 5L, "71000.00", "355000.00", 1);
        insertExecution(realJdbcTemplate, 3L, "ZQ001", "BUY", 10L, "72000.00", "720000.00", 2);
        insertExecution(realJdbcTemplate, 4L, "ZQ001", "SELL", 10L, "72000.00", "720000.00", 2);

        var executions = realService.getRecentOrderBookExecutions(" zq001 ");

        assertThat(executions).hasSize(2);
        assertThat(executions.get(0).id()).isEqualTo(3L);
        assertThat(executions.get(0).quantity()).isEqualTo(10L);
        assertThat(executions.get(0).priceChange()).isEqualByComparingTo(new BigDecimal("1000.00"));
        assertThat(executions.get(1).priceChange()).isEqualByComparingTo(BigDecimal.ZERO);
        verify(stockOrderBookInstrumentRepository).existsBySymbolAndEnabledTrue("ZQ001");
    }

    @Test
    void getOrderBookTradeSummary_readsAggregateWithJdbcClient() {
        JdbcTemplate realJdbcTemplate = createJdbcTemplate(
                "order_book_trade_summary_test"
        );
        OrderBookQueryService realService = new OrderBookQueryService(
                realJdbcTemplate,
                stockOrderBookInstrumentRepository,
                stockOrderRepository,
                simulationClockService
        );
        when(stockOrderBookInstrumentRepository.existsBySymbolAndEnabledTrue("ZQ001")).thenReturn(true);
        insertExecution(realJdbcTemplate, 1L, "ZQ001", "BUY", 2L, "70000.00", "140000.00", 2);
        insertExecution(realJdbcTemplate, 2L, "ZQ001", "SELL", 2L, "70000.00", "140000.00", 2);
        insertExecution(realJdbcTemplate, 3L, "OTHER", "BUY", 10L, "1.00", "10.00", 0);
        insertExecution(realJdbcTemplate, 4L, "ZQ001", "BUY", 100L, "99999.00", "9999900.00", 40);

        var summary = realService.getOrderBookTradeSummary("zq001");

        assertThat(summary.symbol()).isEqualTo("ZQ001");
        assertThat(summary.todayExecutionCount()).isEqualTo(1L);
        assertThat(summary.todayVolume()).isEqualTo(2L);
        assertThat(summary.todayTurnover()).isEqualByComparingTo(new BigDecimal("140000.00"));
        assertThat(summary.vwap()).isEqualByComparingTo(new BigDecimal("70000.0000"));
        assertThat(summary.highPrice()).isEqualByComparingTo(new BigDecimal("70000.00"));
        assertThat(summary.lowPrice()).isEqualByComparingTo(new BigDecimal("70000.00"));
        assertThat(summary.lastPrice()).isEqualByComparingTo(new BigDecimal("70000.00"));
        assertThat(summary.lastExecutedAt()).isEqualTo(SimulationDayClock.currentDayStart().plusMinutes(12));
    }

    @Test
    void getOrderBook_blankSymbol_throwsBadRequest() {
        assertThatThrownBy(() -> service.getOrderBook(" "))
                .isInstanceOf(StockException.class)
                .hasMessageContaining("Symbol is required");
    }

    private JdbcTemplate createJdbcTemplate(String databaseName) {
        JdbcTemplate jdbcTemplate = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:" + databaseName
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_UPPER=false",
                "sa",
                ""
        ));
        jdbcTemplate.execute("""
                create table stock_execution (
                    id bigint primary key,
                    symbol varchar(20) not null,
                    side varchar(10) not null,
                    quantity bigint not null,
                    price decimal(19, 2) not null,
                    gross_amount decimal(19, 2) not null,
                    source varchar(50) not null,
                    executed_at timestamp not null
                )
                """);
        return jdbcTemplate;
    }

    private void insertExecution(
            JdbcTemplate jdbcTemplate,
            long id,
            String symbol,
            String side,
            long quantity,
            String price,
            String grossAmount,
            long minute
    ) {
        jdbcTemplate.update(
                """
                insert into stock_execution(id, symbol, side, quantity, price, gross_amount, source, executed_at)
                values (?, ?, ?, ?, ?, ?, 'INTERNAL_ORDER_BOOK', ?)
                """,
                id,
                symbol,
                side,
                quantity,
                new BigDecimal(price),
                new BigDecimal(grossAmount),
                SimulationDayClock.currentDayStart().plusMinutes(10 + minute)
        );
    }
}
