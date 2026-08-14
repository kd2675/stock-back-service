package stock.back.service.market.biz;

import org.springframework.util.StringUtils;

final class BatchJobNames {

    static final String MARKET_DATA_REFRESH = "market-data-refresh";
    static final String ORDER_BOOK_EXECUTION = "order-book-execution";
    static final String CORPORATE_ACTIONS = "corporate-actions";
    static final String MARKET_NEWS_STORYLINE_GENERATION = "market-news-storyline-generation";
    static final String MARKET_NEWS_DUE_PUBLICATION = "market-news-due-publication";
    static final String AUTO_MARKET = "auto-market";
    static final String AUTO_MARKET_ORDER_EXPIRY = "auto-market-order-expiry";
    static final String LIQUIDITY_PROVIDER_MARKET = "liquidity-provider-market";
    static final String ISSUE_UNDERWRITER_MARKET = "issue-underwriter-market";
    static final String INSTITUTION_MARKET = "institution-market";
    static final String AUTO_PARTICIPANT_CASH_FLOW = "auto-participant-cash-flow";
    static final String AUTO_PARTICIPANT_POPULATION_EXPANSION =
            "auto-participant-population-expansion";
    static final String MARKET_CLOSE_ROLLOVER = "market-close-rollover";
    static final String PORTFOLIO_SETTLEMENT = "portfolio-settlement";
    static final String HOLDING_CLEANUP = "holding-cleanup";

    private BatchJobNames() {
    }

    static String normalize(String jobName) {
        if (!StringUtils.hasText(jobName)) {
            throw new IllegalArgumentException("jobName is required");
        }
        return jobName.trim();
    }
}
