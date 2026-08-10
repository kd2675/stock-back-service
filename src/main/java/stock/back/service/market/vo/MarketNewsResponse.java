package stock.back.service.market.vo;

import com.fasterxml.jackson.databind.JsonNode;
import stock.back.service.database.entity.StockMarketFactCertainty;
import stock.back.service.database.entity.StockMarketFactDirection;
import stock.back.service.database.entity.StockMarketFactScopeType;
import stock.back.service.database.entity.StockMarketFactSourceType;
import stock.back.service.database.entity.StockMarketFactStatus;
import stock.back.service.database.entity.StockMarketFactType;
import stock.back.service.database.entity.StockNewsPublicationStatus;
import stock.back.service.database.entity.StockNewsPublicationType;

import java.time.LocalDateTime;

public record MarketNewsResponse(
        Long publicationId,
        Long factId,
        String lineageKey,
        int revisionNo,
        StockMarketFactType factType,
        StockMarketFactScopeType scopeType,
        String scopeKey,
        StockMarketFactSourceType sourceType,
        StockMarketFactCertainty certainty,
        StockMarketFactDirection direction,
        double materiality,
        JsonNode payload,
        LocalDateTime occurredAt,
        LocalDateTime embargoUntil,
        StockMarketFactStatus factStatus,
        StockNewsPublicationType publicationType,
        String headline,
        String summary,
        String body,
        String sourceLabel,
        StockNewsPublicationStatus publicationStatus,
        LocalDateTime publishedAt,
        String createdBy,
        LocalDateTime createdAt
) {
}
