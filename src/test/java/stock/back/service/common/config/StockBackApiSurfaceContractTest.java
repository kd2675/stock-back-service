package stock.back.service.common.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class StockBackApiSurfaceContractTest {

    private static final Set<String> EXPECTED_STOCK_API_SURFACE = Set.of(
            "GET /api/stock/v1/system/status",
            "GET /api/stock/v1/accounts/me",
            "GET /api/stock/v1/accounts/me/status",
            "POST /api/stock/v1/accounts/me",
            "DELETE /api/stock/v1/accounts/me",
            "POST /api/stock/v1/accounts/reconnect",
            "POST /api/stock/v1/accounts/admin/users/{userKey}/cash-adjustments",
            "GET /api/stock/v1/accounts/admin/users/{userKey}/fund-flow",
            "GET /api/stock/v1/users/me",
            "GET /api/stock/v1/portfolio/me",
            "GET /api/stock/v1/portfolio/me/snapshots",
            "GET /api/stock/v1/portfolio/me/profit-summary",
            "GET /api/stock/v1/orders",
            "POST /api/stock/v1/orders",
            "DELETE /api/stock/v1/orders/{orderId}",
            "PATCH /api/stock/v1/orders/{orderId}",
            "POST /api/stock/v1/orders/{orderId}/cancel",
            "GET /api/stock/v1/executions",
            "GET /api/stock/v1/holdings",
            "GET /api/stock/v1/markets/instruments",
            "GET /api/stock/v1/markets/order-book-instruments",
            "POST /api/stock/v1/markets/order-book-instruments",
            "POST /api/stock/v1/markets/order-book-instruments/{symbol}/corporate-actions",
            "GET /api/stock/v1/markets/order-book-instruments/{symbol}/corporate-actions",
            "GET /api/stock/v1/markets/order-book-instruments/{symbol}/cash-dividend-guidance",
            "GET /api/stock/v1/markets/order-book-instruments/{symbol}/reports",
            "GET /api/stock/v1/markets/order-book-instruments/{symbol}/market-report",
            "GET /api/stock/v1/markets/order-book-instruments/{symbol}/reports/latest",
            "POST /api/stock/v1/markets/order-book-instruments/{symbol}/reports",
            "PATCH /api/stock/v1/markets/order-book-instruments/{symbol}/reports",
            "DELETE /api/stock/v1/markets/order-book-instruments/{symbol}/reports",
            "PATCH /api/stock/v1/markets/order-book-instruments/{symbol}/trading-rules",
            "GET /api/stock/v1/markets/corporate-action-entitlements/me",
            "GET /api/stock/v1/markets/corporate-actions",
            "GET /api/stock/v1/markets/news",
            "GET /api/stock/v1/markets/admin/news",
            "GET /api/stock/v1/markets/admin/news/storylines",
            "POST /api/stock/v1/markets/admin/news",
            "POST /api/stock/v1/markets/admin/news/{publicationId}/corrections",
            "POST /api/stock/v1/markets/admin/news/{publicationId}/retraction",
            "PATCH /api/stock/v1/markets/{marketType}/symbols/{symbol}/status",
            "GET /api/stock/v1/markets/prices",
            "GET /api/stock/v1/markets/prices/stream",
            "GET /api/stock/v1/markets/prices/{symbol}/ticks",
            "GET /api/stock/v1/markets/order-books/{symbol}",
            "GET /api/stock/v1/markets/order-books/{symbol}/trade-summary",
            "GET /api/stock/v1/markets/order-books/{symbol}/executions/recent",
            "GET /api/stock/v1/markets/order-books/{symbol}/candles/{interval}",
            "GET /api/stock/v1/markets/rankings",
            "GET /api/stock/v1/markets/simulation-clock",
            "PATCH /api/stock/v1/markets/simulation-clock",
            "GET /api/stock/v1/markets/virtual-market",
            "GET /api/stock/v1/markets/order-book-market",
            "GET /api/stock/v1/markets/auto-market",
            "GET /api/stock/v1/markets/auto-market/v5/operations",
            "GET /api/stock/v1/markets/admin/cash-flows",
            "GET /api/stock/v1/markets/admin/flow-overview",
            "GET /api/stock/v1/markets/admin/fund-flow-breakdown",
            "GET /api/stock/v1/markets/admin/investor-flow-history",
            "GET /api/stock/v1/markets/admin/investor-flow-summary",
            "GET /api/stock/v1/markets/admin/market-index",
            "POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/price-capital-rebase-plans",
            "GET /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/rebase-preview",
            "POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/symbols/{symbol}/liquidity-distribution-plans",
            "POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/role-capacity-plans",
            "POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/role-redistribution-plans",
            "POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/schedule",
            "POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/share-rebase-plans",
            "POST /api/stock/v1/markets/admin/scaled-market/contracts/{contractVersion}/symbols/{symbol}/promote-mature",
            "GET /api/stock/v1/markets/admin/scaled-market/overview",
            "POST /api/stock/v1/markets/admin/scaled-market/population-expansions",
            "GET /api/stock/v1/markets/admin/scaled-market/population-expansions/{expansionId}",
            "GET /api/stock/v1/markets/admin/scaled-market/price-capital-rebase-plans/{planId}",
            "POST /api/stock/v1/markets/admin/scaled-market/price-capital-rebase-plans/{planId}/schedule",
            "GET /api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/{planId}",
            "POST /api/stock/v1/markets/admin/scaled-market/liquidity-distribution-plans/{planId}/schedule",
            "GET /api/stock/v1/markets/admin/scaled-market/role-capacity-plans/{planId}",
            "POST /api/stock/v1/markets/admin/scaled-market/role-capacity-plans/{planId}/schedule",
            "GET /api/stock/v1/markets/admin/scaled-market/role-redistribution-plans/{planId}",
            "POST /api/stock/v1/markets/admin/scaled-market/role-redistribution-plans/{planId}/schedule",
            "GET /api/stock/v1/markets/admin/scaled-market/share-rebase-plans/{planId}",
            "POST /api/stock/v1/markets/admin/scaled-market/share-rebase-plans/{planId}/schedule",
            "GET /api/stock/v1/markets/admin/total-asset-history",
            "GET /api/stock/v1/markets/admin/symbol-flows",
            "GET /api/stock/v1/markets/auto-market/participants",
            "GET /api/stock/v1/markets/auto-market/participants/holdings",
            "GET /api/stock/v1/markets/auto-market/participants/overviews",
            "GET /api/stock/v1/markets/auto-market/participants/performance-summary",
            "GET /api/stock/v1/markets/auto-market/participants/profile-overviews",
            "GET /api/stock/v1/markets/auto-market/participants/symbol-configs",
            "GET /api/stock/v1/markets/auto-market/participants/withdrawal-audits",
            "GET /api/stock/v1/markets/institution-portfolios",
            "GET /api/stock/v1/markets/institution-portfolios/recommendations",
            "POST /api/stock/v1/markets/institution-portfolios",
            "POST /api/stock/v1/markets/institution-portfolios/{portfolioId}/cash-adjustments",
            "PATCH /api/stock/v1/markets/institution-portfolios/{portfolioId}/policy",
            "POST /api/stock/v1/markets/institution-portfolios/{portfolioId}/suspend",
            "GET /api/stock/v1/markets/liquidity-mandates",
            "GET /api/stock/v1/markets/liquidity-mandates/recommendations",
            "GET /api/stock/v1/markets/underwriting-contracts",
            "GET /api/stock/v1/markets/underwriting-contracts/recommendations",
            "GET /api/stock/v1/markets/system-custody",
            "GET /api/stock/v1/markets/auto-market/cash-flow",
            "PATCH /api/stock/v1/markets/auto-market/cash-flow",
            "POST /api/stock/v1/markets/auto-market/cash-flow/run",
            "GET /api/stock/v1/markets/auto-market/cash-flow/run/latest",
            "POST /api/stock/v1/markets/batch-jobs/market-close/rollover",
            "GET /api/stock/v1/markets/batch-jobs/eod/overview",
            "POST /api/stock/v1/markets/batch-jobs/eod/cycles/{cycleId}/retry",
            "POST /api/stock/v1/markets/corporate-actions/{actionId}/subscriptions/me",
            "GET /api/stock/v1/markets/batch-jobs/runtime-controls",
            "PATCH /api/stock/v1/markets/batch-jobs/runtime-controls/{jobName}",
            "PATCH /api/stock/v1/markets/auto-market/profile-configs/{profileType}",
            "PATCH /api/stock/v1/markets/auto-market/configs/{symbol}",
            "GET /api/stock/v1/markets/auto-market/configs/{symbol}/regime-history",
            "GET /api/stock/v1/markets/auto-market/configs/{symbol}/regime-history/range",
            "POST /api/stock/v1/markets/auto-market/configs/{symbol}/daily-regime/regenerate",
            "POST /api/stock/v1/markets/auto-market/configs/{symbol}/regime-modifier/regenerate",
            "POST /api/stock/v1/markets/liquidity-mandates/{symbol}",
            "POST /api/stock/v1/markets/liquidity-mandates/{symbol}/cash-adjustments",
            "PATCH /api/stock/v1/markets/liquidity-mandates/{symbol}/policy",
            "POST /api/stock/v1/markets/liquidity-mandates/{symbol}/suspend",
            "POST /api/stock/v1/markets/liquidity-mandates/{symbol}/resume",
            "POST /api/stock/v1/markets/underwriting-contracts/{contractId}/supply/activate",
            "POST /api/stock/v1/markets/underwriting-contracts/{contractId}/supply/suspend",
            "POST /api/stock/v1/markets/underwriting-contracts/{symbol}",
            "PATCH /api/stock/v1/markets/auto-market/participants/{userKey}",
            "DELETE /api/stock/v1/markets/auto-market/participants/{userKey}",
            "POST /api/stock/v1/markets/auto-market/participants/{userKey}/cash-adjustments",
            "PATCH /api/stock/v1/markets/auto-market/participants/{userKey}/symbols/{symbol}"
    );

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Test
    void stockBackApiSurface_matchesInitialEssentialScope() {
        assertThat(stockApiSurface()).isEqualTo(new TreeSet<>(EXPECTED_STOCK_API_SURFACE));
    }

    private Set<String> stockApiSurface() {
        return requestMappingHandlerMapping.getHandlerMethods()
                .keySet()
                .stream()
                .flatMap(mappingInfo -> paths(mappingInfo).stream()
                        .filter(path -> path.startsWith("/api/stock/v1"))
                        .flatMap(path -> methods(mappingInfo).stream().map(method -> method + " " + path)))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private Set<String> paths(RequestMappingInfo mappingInfo) {
        if (mappingInfo.getPathPatternsCondition() == null) {
            return Set.of();
        }
        return mappingInfo.getPathPatternsCondition().getPatternValues();
    }

    private Set<RequestMethod> methods(RequestMappingInfo mappingInfo) {
        Set<RequestMethod> methods = mappingInfo.getMethodsCondition().getMethods();
        if (methods.isEmpty()) {
            return Set.of(RequestMethod.GET);
        }
        return methods;
    }
}
