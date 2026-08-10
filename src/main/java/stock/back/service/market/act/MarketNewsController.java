package stock.back.service.market.act;

import auth.common.core.constant.UserRole;
import auth.common.core.context.RequirePrincipalRole;
import auth.common.core.context.UserContext;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import stock.back.service.market.biz.MarketNewsService;
import stock.back.service.market.biz.MarketNewsStorylineQueryService;
import stock.back.service.market.vo.MarketNewsCreateRequest;
import stock.back.service.market.vo.MarketNewsResponse;
import stock.back.service.market.vo.MarketNewsRetractionRequest;
import stock.back.service.market.vo.MarketNewsStorylineResponse;
import web.common.core.response.base.dto.ResponseDataDTO;

import java.util.List;

@RestController
@RequestMapping("/api/stock/v1/markets")
@RequiredArgsConstructor
public class MarketNewsController {

    private final MarketNewsService marketNewsService;
    private final MarketNewsStorylineQueryService marketNewsStorylineQueryService;

    @GetMapping("/news")
    public ResponseDataDTO<List<MarketNewsResponse>> getPublicNews(
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) Integer limit
    ) {
        return ResponseDataDTO.of(marketNewsService.getPublicNews(symbol, limit));
    }

    @GetMapping("/admin/news")
    @RequirePrincipalRole(anyOf = {UserRole.ADMIN})
    public ResponseDataDTO<List<MarketNewsResponse>> getAdminNews(
            @RequestParam(required = false) Integer limit
    ) {
        return ResponseDataDTO.of(marketNewsService.getAdminNews(limit));
    }

    @GetMapping("/admin/news/storylines")
    @RequirePrincipalRole(anyOf = {UserRole.ADMIN})
    public ResponseDataDTO<List<MarketNewsStorylineResponse>> getStorylines() {
        return ResponseDataDTO.of(marketNewsStorylineQueryService.getStates());
    }

    @PostMapping("/admin/news")
    @RequirePrincipalRole(anyOf = {UserRole.ADMIN})
    public ResponseDataDTO<MarketNewsResponse> createNews(
            @Valid @RequestBody MarketNewsCreateRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(marketNewsService.create(request, userContext.getUserKey()));
    }

    @PostMapping("/admin/news/{publicationId}/corrections")
    @RequirePrincipalRole(anyOf = {UserRole.ADMIN})
    public ResponseDataDTO<MarketNewsResponse> correctNews(
            @PathVariable long publicationId,
            @Valid @RequestBody MarketNewsCreateRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(marketNewsService.correct(publicationId, request, userContext.getUserKey()));
    }

    @PostMapping("/admin/news/{publicationId}/retraction")
    @RequirePrincipalRole(anyOf = {UserRole.ADMIN})
    public ResponseDataDTO<MarketNewsResponse> retractNews(
            @PathVariable long publicationId,
            @Valid @RequestBody MarketNewsRetractionRequest request,
            UserContext userContext
    ) {
        return ResponseDataDTO.of(marketNewsService.retract(
                publicationId,
                request.reason(),
                userContext.getUserKey()
        ));
    }
}
