package stock.back.service.market.vo;

import java.math.BigDecimal;

public record LiquidityProviderCashAdjustmentRequest(
        String adjustmentType,
        BigDecimal amount
) {
}
