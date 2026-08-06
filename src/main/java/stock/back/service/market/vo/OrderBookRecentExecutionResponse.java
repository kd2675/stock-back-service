package stock.back.service.market.vo;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record OrderBookRecentExecutionResponse(
        Long id,
        String symbol,
        long quantity,
        BigDecimal price,
        BigDecimal grossAmount,
        BigDecimal priceChange,
        LocalDateTime executedAt
) {
}
