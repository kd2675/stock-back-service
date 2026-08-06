package stock.back.service.market.vo;

public enum AdminMarketFlowSourceStatus {
    LIVE_CURRENT_PRICE,
    POST_CLOSE_FROZEN,
    CLOSED_SNAPSHOT,
    HISTORICAL_LEDGER_FALLBACK
}
