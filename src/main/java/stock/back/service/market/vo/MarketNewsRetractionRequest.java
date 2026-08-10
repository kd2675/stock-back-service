package stock.back.service.market.vo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record MarketNewsRetractionRequest(
        @NotBlank @Size(max = 500) String reason
) {
}
