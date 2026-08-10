package stock.back.service.market.vo;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import stock.back.service.database.entity.StockMarketFactCertainty;
import stock.back.service.database.entity.StockMarketFactDirection;
import stock.back.service.database.entity.StockMarketFactScopeType;
import stock.back.service.database.entity.StockMarketFactSourceType;
import stock.back.service.database.entity.StockMarketFactType;
import stock.back.service.database.entity.StockNewsPublicationType;

import java.time.LocalDateTime;

public record MarketNewsCreateRequest(
        @NotNull StockMarketFactType factType,
        @NotNull StockMarketFactScopeType scopeType,
        @NotBlank @Size(max = 40) String scopeKey,
        @NotNull StockMarketFactSourceType sourceType,
        @NotNull StockMarketFactCertainty certainty,
        @NotNull StockMarketFactDirection direction,
        @NotNull @DecimalMin("0.0") @DecimalMax("1.0") Double materiality,
        @NotNull JsonNode payload,
        LocalDateTime occurredAt,
        LocalDateTime embargoUntil,
        @NotNull StockNewsPublicationType publicationType,
        @NotBlank @Size(max = 200) String headline,
        @NotBlank @Size(max = 1500) String summary,
        @NotBlank String body,
        @NotBlank @Size(max = 100) String sourceLabel,
        @NotBlank @Size(max = 160) String idempotencyKey
) {
}
