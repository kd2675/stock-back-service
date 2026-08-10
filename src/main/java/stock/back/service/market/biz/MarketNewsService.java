package stock.back.service.market.biz;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import stock.back.service.common.exception.StockException;
import stock.back.service.database.entity.StockCorporateAction;
import stock.back.service.database.entity.StockCorporateActionType;
import stock.back.service.database.entity.StockInstrumentReportEvent;
import stock.back.service.database.entity.StockInstrumentReportEventType;
import stock.back.service.database.entity.StockMarketFact;
import stock.back.service.database.entity.StockMarketFactCertainty;
import stock.back.service.database.entity.StockMarketFactDirection;
import stock.back.service.database.entity.StockMarketFactScopeType;
import stock.back.service.database.entity.StockMarketFactSourceType;
import stock.back.service.database.entity.StockMarketFactType;
import stock.back.service.database.entity.StockNewsPublication;
import stock.back.service.database.entity.StockNewsPublicationStatus;
import stock.back.service.database.entity.StockNewsPublicationType;
import stock.back.service.database.repository.StockMarketFactRepository;
import stock.back.service.database.repository.StockNewsPublicationRepository;
import stock.back.service.database.repository.StockOrderBookInstrumentRepository;
import stock.back.service.market.vo.MarketNewsCreateRequest;
import stock.back.service.market.vo.MarketNewsResponse;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class MarketNewsService {

    public static final String GENERATOR_VERSION = "MARKET_NEWS_V1";
    private static final Pattern NUMBER_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9])[-+]?\\d[\\d,]*(?:\\.\\d+)?%?"
    );

    private final StockMarketFactRepository stockMarketFactRepository;
    private final StockNewsPublicationRepository stockNewsPublicationRepository;
    private final StockOrderBookInstrumentRepository stockOrderBookInstrumentRepository;
    private final SimulationClockService simulationClockService;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<MarketNewsResponse> getPublicNews(String symbol, Integer limit) {
        LocalDateTime now = simulationClockService.currentMarketDateTime();
        PageRequest page = PageRequest.of(0, normalizeLimit(limit));
        List<StockNewsPublication> publications;
        if (MarketTextNormalizer.symbol(symbol).isBlank()) {
            publications = stockNewsPublicationRepository
                    .findByStatusAndPublishedAtLessThanEqualOrderByPublishedAtDescIdDesc(
                            StockNewsPublicationStatus.PUBLISHED,
                            now,
                            page
                    );
        } else {
            String normalizedSymbol = requireOrderBookSymbol(symbol);
            publications = stockNewsPublicationRepository.findPublishedForSymbol(
                    normalizedSymbol,
                    StockNewsPublicationStatus.PUBLISHED,
                    now,
                    page
            );
        }
        return toResponses(publications);
    }

    @Transactional(readOnly = true)
    public List<MarketNewsResponse> getAdminNews(Integer limit) {
        PageRequest page = PageRequest.of(
                0,
                normalizeLimit(limit),
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))
        );
        return toResponses(stockNewsPublicationRepository.findAll(page).getContent());
    }

    @Transactional
    public MarketNewsResponse create(MarketNewsCreateRequest request, String createdBy) {
        requireCreateRequest(request);
        LocalDateTime now = simulationClockService.currentMarketDateTime();
        String idempotencyKey = normalizedIdempotencyKey(request.idempotencyKey());
        return stockMarketFactRepository.findByIdempotencyKey(idempotencyKey)
                .map(this::responseForFact)
                .orElseGet(() -> createNewLineage(request, createdBy, now, idempotencyKey));
    }

    @Transactional
    public MarketNewsResponse correct(long publicationId, MarketNewsCreateRequest request, String createdBy) {
        requireCreateRequest(request);
        String idempotencyKey = normalizedIdempotencyKey(request.idempotencyKey());
        var existing = stockMarketFactRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return responseForFact(existing.get());
        }
        StockNewsPublication originalPublication = requirePublication(publicationId);
        StockMarketFact originalFact = requireFact(originalPublication.getFactId());
        requireSameLineageScope(originalFact, request);
        StockMarketFact latestFact = requireLatestFactForUpdate(originalFact);
        LocalDateTime now = simulationClockService.currentMarketDateTime();
        StockMarketFact correction = saveFact(
                latestFact.getLineageKey(),
                latestFact.getRevisionNo() + 1,
                request,
                latestFact.getId(),
                idempotencyKey,
                now
        );
        latestFact.markCorrected();
        StockNewsPublication publication = savePublication(
                correction,
                StockNewsPublicationType.CORRECTION,
                request,
                createdBy,
                now
        );
        return toResponse(publication, correction);
    }

    @Transactional
    public MarketNewsResponse retract(long publicationId, String reason, String createdBy) {
        String normalizedReason = MarketTextNormalizer.text(reason);
        if (normalizedReason.isBlank()) {
            throw StockException.badRequest("Retraction reason is required");
        }
        String idempotencyKey = "news-retraction:" + publicationId;
        var existing = stockMarketFactRepository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return responseForFact(existing.get());
        }
        StockNewsPublication originalPublication = requirePublication(publicationId);
        StockMarketFact originalFact = requireFact(originalPublication.getFactId());
        StockMarketFact latestFact = requireLatestFactForUpdate(originalFact);
        LocalDateTime now = simulationClockService.currentMarketDateTime();
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("reason", normalizedReason);
        StockMarketFact retraction = StockMarketFact.create(
                latestFact.getLineageKey(),
                latestFact.getRevisionNo() + 1,
                latestFact.getFactType(),
                latestFact.getScopeType(),
                latestFact.getScopeKey(),
                latestFact.getSourceType(),
                StockMarketFactCertainty.CONFIRMED,
                StockMarketFactDirection.NEUTRAL,
                0.0,
                writePayload(payload),
                now,
                now,
                latestFact.getId(),
                idempotencyKey,
                GENERATOR_VERSION,
                null,
                now
        );
        retraction.markRetracted();
        stockMarketFactRepository.save(retraction);
        latestFact.markRetracted();
        StockNewsPublication publication = StockNewsPublication.create(
                retraction.getId(),
                StockNewsPublicationType.RETRACTION,
                "[철회] " + originalPublication.getHeadline(),
                normalizedReason,
                normalizedReason,
                originalPublication.getSourceLabel(),
                now,
                now,
                MarketTextNormalizer.text(createdBy)
        );
        stockNewsPublicationRepository.save(publication);
        return toResponse(publication, retraction);
    }

    @Transactional
    public MarketNewsResponse publishSourceFact(
            String idempotencyKey,
            StockMarketFactType factType,
            String symbol,
            StockMarketFactSourceType sourceType,
            StockMarketFactDirection direction,
            double materiality,
            JsonNode payload,
            LocalDateTime occurredAt,
            String headline,
            String summary,
            String body,
            String sourceLabel,
            String createdBy
    ) {
        MarketNewsCreateRequest request = new MarketNewsCreateRequest(
                factType,
                StockMarketFactScopeType.SYMBOL,
                symbol,
                sourceType,
                StockMarketFactCertainty.CONFIRMED,
                direction,
                materiality,
                payload,
                occurredAt,
                occurredAt,
                sourceType == StockMarketFactSourceType.ANALYST_REPORT
                        ? StockNewsPublicationType.FULL_ARTICLE
                        : StockNewsPublicationType.DISCLOSURE,
                headline,
                summary,
                body,
                sourceLabel,
                idempotencyKey
        );
        return create(request, createdBy);
    }

    @Transactional
    public void synchronizeInstrumentReport(StockInstrumentReportEvent event) {
        if (event == null || event.getId() == null) {
            throw new IllegalArgumentException("Saved instrument report event is required");
        }
        if (event.getEventType() == StockInstrumentReportEventType.DELETE) {
            latestAnalystFact(event.getSymbol()).ifPresent(fact -> {
                StockNewsPublication publication = stockNewsPublicationRepository.findByFactId(fact.getId())
                        .orElseThrow(() -> new IllegalStateException("Analyst publication is missing: " + fact.getId()));
                retract(publication.getId(), event.getDeleteReason(), event.getCreatedBy());
            });
            return;
        }
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("instrumentReportEventId", event.getId());
        payload.put("score", event.getScore());
        putNullable(payload, "riseReason", event.getRiseReason());
        putNullable(payload, "fallReason", event.getFallReason());
        MarketNewsCreateRequest request = new MarketNewsCreateRequest(
                StockMarketFactType.ANALYST_OPINION,
                StockMarketFactScopeType.SYMBOL,
                event.getSymbol(),
                StockMarketFactSourceType.ANALYST_REPORT,
                StockMarketFactCertainty.ESTIMATED,
                reportDirection(event.getScore()),
                reportMateriality(event.getScore()),
                payload,
                event.getCreatedAt(),
                event.getCreatedAt(),
                StockNewsPublicationType.FULL_ARTICLE,
                event.getTitle(),
                event.getSummary(),
                analystReportBody(event),
                "종목 평가 보고서",
                "instrument-report-event:" + event.getId()
        );
        if (event.getEventType() == StockInstrumentReportEventType.UPDATE) {
            latestAnalystFact(event.getSymbol())
                    .flatMap(fact -> stockNewsPublicationRepository.findByFactId(fact.getId()))
                    .ifPresentOrElse(
                            publication -> correct(publication.getId(), request, event.getCreatedBy()),
                            () -> create(request, event.getCreatedBy())
                    );
        } else {
            create(request, event.getCreatedBy());
        }
    }

    @Transactional
    public void publishCorporateAction(StockCorporateAction action, String createdBy) {
        if (action == null || action.getId() == null) {
            throw new IllegalArgumentException("Saved corporate action is required");
        }
        ObjectNode payload = objectMapper.valueToTree(corporateActionPayload(action));
        publishSourceFact(
                "corporate-action:" + action.getId() + ":announced",
                factType(action.getActionType()),
                action.getSymbol(),
                StockMarketFactSourceType.ISSUER_DISCLOSURE,
                StockMarketFactDirection.NEUTRAL,
                corporateActionMateriality(action),
                payload,
                action.getCreatedAt(),
                corporateActionHeadline(action),
                corporateActionSummary(action),
                corporateActionSummary(action),
                "기업 공시",
                createdBy
        );
    }

    private MarketNewsResponse createNewLineage(
            MarketNewsCreateRequest request,
            String createdBy,
            LocalDateTime now,
            String idempotencyKey
    ) {
        StockMarketFact fact = saveFact(
                UUID.randomUUID().toString(),
                1,
                request,
                null,
                idempotencyKey,
                now
        );
        StockNewsPublication publication = savePublication(
                fact,
                request.publicationType(),
                request,
                createdBy,
                now
        );
        return toResponse(publication, fact);
    }

    private java.util.Optional<StockMarketFact> latestAnalystFact(String symbol) {
        return stockMarketFactRepository
                .findTopByFactTypeAndScopeTypeAndScopeKeyAndSourceTypeOrderByCreatedAtDescIdDesc(
                        StockMarketFactType.ANALYST_OPINION,
                        StockMarketFactScopeType.SYMBOL,
                        MarketTextNormalizer.symbol(symbol),
                        StockMarketFactSourceType.ANALYST_REPORT
                );
    }

    private void putNullable(ObjectNode payload, String field, String value) {
        if (value == null) {
            payload.putNull(field);
        } else {
            payload.put(field, value);
        }
    }

    private StockMarketFactDirection reportDirection(Integer score) {
        if (score == null || score == 5 || score == 6) {
            return StockMarketFactDirection.NEUTRAL;
        }
        return score >= 7 ? StockMarketFactDirection.POSITIVE : StockMarketFactDirection.NEGATIVE;
    }

    private double reportMateriality(Integer score) {
        return score == null ? 0.0 : Math.clamp(Math.abs(score - 5.5) / 4.5, 0.0, 1.0);
    }

    private String analystReportBody(StockInstrumentReportEvent event) {
        StringBuilder body = new StringBuilder(event.getSummary());
        if (event.getRiseReason() != null && !event.getRiseReason().isBlank()) {
            body.append("\n\n상승 요인: ").append(event.getRiseReason());
        }
        if (event.getFallReason() != null && !event.getFallReason().isBlank()) {
            body.append("\n\n하락 요인: ").append(event.getFallReason());
        }
        return body.toString();
    }

    private StockMarketFactType factType(StockCorporateActionType actionType) {
        return switch (actionType) {
            case INITIAL_ISSUE -> StockMarketFactType.INITIAL_ISSUE;
            case PAID_IN_CAPITAL_INCREASE -> StockMarketFactType.CAPITAL_INCREASE;
            case STOCK_SPLIT -> StockMarketFactType.STOCK_SPLIT;
            case CASH_DIVIDEND -> StockMarketFactType.CASH_DIVIDEND;
            case BONUS_ISSUE -> StockMarketFactType.BONUS_ISSUE;
            case STOCK_DIVIDEND -> StockMarketFactType.STOCK_DIVIDEND;
            case DELISTING -> StockMarketFactType.DELISTING;
        };
    }

    private Map<String, Object> corporateActionPayload(StockCorporateAction action) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("corporateActionId", action.getId());
        payload.put("actionType", action.getActionType().name());
        payload.put("shareQuantity", action.getShareQuantity());
        payload.put("issuePrice", action.getIssuePrice());
        payload.put("dividendAmount", action.getDividendAmount());
        payload.put("splitFrom", action.getSplitFrom());
        payload.put("splitTo", action.getSplitTo());
        payload.put("exRightsDate", action.getExRightsDate());
        payload.put("recordDate", action.getRecordDate());
        payload.put("paymentDate", action.getPaymentDate());
        payload.put("listingDate", action.getListingDate());
        payload.put("delistingDate", action.getDelistingDate());
        payload.put("description", action.getDescription());
        return payload;
    }

    private String corporateActionHeadline(StockCorporateAction action) {
        return action.getSymbol() + " " + switch (action.getActionType()) {
            case INITIAL_ISSUE -> "신규 발행 공시";
            case PAID_IN_CAPITAL_INCREASE -> "유상증자 결정";
            case STOCK_SPLIT -> "주식분할 결정";
            case CASH_DIVIDEND -> "현금배당 결정";
            case BONUS_ISSUE -> "무상증자 결정";
            case STOCK_DIVIDEND -> "주식배당 결정";
            case DELISTING -> "상장폐지 예정 공시";
        };
    }

    private String corporateActionSummary(StockCorporateAction action) {
        String description = MarketTextNormalizer.text(action.getDescription());
        return description.isBlank()
                ? corporateActionHeadline(action) + "가 등록되었습니다."
                : description;
    }

    private double corporateActionMateriality(StockCorporateAction action) {
        return action.getActionType() == StockCorporateActionType.INITIAL_ISSUE ? 1.0 : 0.7;
    }

    private StockMarketFact saveFact(
            String lineageKey,
            int revisionNo,
            MarketNewsCreateRequest request,
            Long correctsFactId,
            String idempotencyKey,
            LocalDateTime now
    ) {
        String scopeKey = normalizedScopeKey(request.scopeType(), request.scopeKey());
        LocalDateTime occurredAt = request.occurredAt() == null ? now : request.occurredAt();
        LocalDateTime embargoUntil = request.embargoUntil() == null ? occurredAt : request.embargoUntil();
        if (embargoUntil.isBefore(occurredAt)) {
            throw StockException.badRequest("Embargo time must not precede occurrence time");
        }
        StockMarketFact fact = StockMarketFact.create(
                lineageKey,
                revisionNo,
                request.factType(),
                request.scopeType(),
                scopeKey,
                request.sourceType(),
                request.certainty(),
                request.direction(),
                request.materiality(),
                writePayload(request.payload()),
                occurredAt,
                embargoUntil,
                correctsFactId,
                idempotencyKey,
                GENERATOR_VERSION,
                null,
                now
        );
        return stockMarketFactRepository.save(fact);
    }

    private StockNewsPublication savePublication(
            StockMarketFact fact,
            StockNewsPublicationType publicationType,
            MarketNewsCreateRequest request,
            String createdBy,
            LocalDateTime now
    ) {
        StockNewsPublication publication = StockNewsPublication.create(
                fact.getId(),
                publicationType,
                MarketTextNormalizer.text(request.headline()),
                MarketTextNormalizer.text(request.summary()),
                MarketTextNormalizer.text(request.body()),
                MarketTextNormalizer.text(request.sourceLabel()),
                fact.getEmbargoUntil(),
                now,
                MarketTextNormalizer.text(createdBy)
        );
        return stockNewsPublicationRepository.save(publication);
    }

    private void requireCreateRequest(MarketNewsCreateRequest request) {
        if (request == null) {
            throw StockException.badRequest("Market news is required");
        }
        if (request.payload() == null || request.payload().isNull() || !request.payload().isObject()) {
            throw StockException.badRequest("Market fact payload must be a JSON object");
        }
        normalizedScopeKey(request.scopeType(), request.scopeKey());
        if (request.publicationType() == StockNewsPublicationType.CORRECTION
                || request.publicationType() == StockNewsPublicationType.RETRACTION) {
            throw StockException.badRequest("Use the correction or retraction endpoint");
        }
        validateAdminPublicationNumbers(request);
    }

    private void validateAdminPublicationNumbers(MarketNewsCreateRequest request) {
        if (request.sourceType() != StockMarketFactSourceType.ADMIN_STRUCTURED_FACT) {
            return;
        }
        Set<String> payloadNumbers = new HashSet<>();
        collectPayloadNumbers(request.payload(), payloadNumbers);
        String article = String.join("\n", request.headline(), request.summary(), request.body())
                .replaceAll("(?i)" + Pattern.quote(request.scopeKey()), "");
        Matcher matcher = NUMBER_PATTERN.matcher(article);
        while (matcher.find()) {
            String articleNumber = normalizeNumber(matcher.group());
            if (!payloadNumbers.contains(articleNumber)) {
                throw StockException.badRequest(
                        "Publication number is not present in the structured fact payload: " + matcher.group()
                );
            }
        }
    }

    private void collectPayloadNumbers(JsonNode node, Set<String> numbers) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isNumber()) {
            numbers.add(normalizeNumber(node.asText()));
            return;
        }
        if (node.isTextual()) {
            Matcher matcher = NUMBER_PATTERN.matcher(node.asText());
            while (matcher.find()) {
                numbers.add(normalizeNumber(matcher.group()));
            }
            return;
        }
        node.elements().forEachRemaining(child -> collectPayloadNumbers(child, numbers));
    }

    private String normalizeNumber(String value) {
        String normalized = value.replace(",", "").replace("%", "");
        try {
            return new BigDecimal(normalized).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException exception) {
            throw StockException.badRequest("Publication contains an invalid number: " + value);
        }
    }

    private void requireSameLineageScope(StockMarketFact originalFact, MarketNewsCreateRequest request) {
        String requestedScopeKey = normalizedScopeKey(request.scopeType(), request.scopeKey());
        if (originalFact.getFactType() != request.factType()
                || originalFact.getScopeType() != request.scopeType()
                || !originalFact.getScopeKey().equals(requestedScopeKey)
                || originalFact.getSourceType() != request.sourceType()) {
            throw StockException.badRequest("A correction cannot change fact type, scope, or source");
        }
    }

    private String normalizedScopeKey(StockMarketFactScopeType scopeType, String scopeKey) {
        if (scopeType == null) {
            throw StockException.badRequest("Market fact scope is required");
        }
        String normalized = scopeType == StockMarketFactScopeType.SYMBOL
                ? MarketTextNormalizer.symbol(scopeKey)
                : MarketTextNormalizer.text(scopeKey).toUpperCase();
        if (normalized.isBlank()) {
            throw StockException.badRequest("Market fact scope key is required");
        }
        if (scopeType == StockMarketFactScopeType.SYMBOL) {
            requireOrderBookSymbol(normalized);
        }
        return normalized;
    }

    private String requireOrderBookSymbol(String symbol) {
        String normalized = MarketTextNormalizer.symbol(symbol);
        if (normalized.isBlank() || !stockOrderBookInstrumentRepository.existsById(normalized)) {
            throw StockException.notFound("Unknown order book symbol: " + normalized);
        }
        return normalized;
    }

    private StockNewsPublication requirePublication(long publicationId) {
        return stockNewsPublicationRepository.findById(publicationId)
                .orElseThrow(() -> StockException.notFound("Market news publication not found: " + publicationId));
    }

    private StockMarketFact requireFact(long factId) {
        return stockMarketFactRepository.findById(factId)
                .orElseThrow(() -> StockException.notFound("Market fact not found: " + factId));
    }

    private StockMarketFact requireLatestFactForUpdate(StockMarketFact requestedFact) {
        StockMarketFact latest = stockMarketFactRepository
                .findFirstByLineageKeyOrderByRevisionNoDesc(requestedFact.getLineageKey())
                .orElseThrow(() -> StockException.notFound(
                        "Market fact lineage not found: " + requestedFact.getLineageKey()
                ));
        if (!latest.getId().equals(requestedFact.getId())) {
            throw StockException.conflict(
                    "Market news revision is stale; reload the latest publication before changing it"
            );
        }
        return latest;
    }

    private MarketNewsResponse responseForFact(StockMarketFact fact) {
        StockNewsPublication publication = stockNewsPublicationRepository.findByFactId(fact.getId())
                .orElseThrow(() -> StockException.notFound("Market news publication not found for fact: " + fact.getId()));
        return toResponse(publication, fact);
    }

    private List<MarketNewsResponse> toResponses(List<StockNewsPublication> publications) {
        Map<Long, StockMarketFact> factsById = stockMarketFactRepository.findAllById(
                        publications.stream().map(StockNewsPublication::getFactId).toList()
                ).stream()
                .collect(Collectors.toMap(StockMarketFact::getId, Function.identity()));
        return publications.stream()
                .map(publication -> toResponse(publication, factsById.get(publication.getFactId())))
                .toList();
    }

    private MarketNewsResponse toResponse(StockNewsPublication publication, StockMarketFact fact) {
        if (fact == null) {
            throw StockException.notFound("Market fact not found for publication: " + publication.getId());
        }
        return new MarketNewsResponse(
                publication.getId(),
                fact.getId(),
                fact.getLineageKey(),
                fact.getRevisionNo(),
                fact.getFactType(),
                fact.getScopeType(),
                fact.getScopeKey(),
                fact.getSourceType(),
                fact.getCertainty(),
                fact.getDirection(),
                fact.getMateriality(),
                readPayload(fact.getPayloadJson()),
                fact.getOccurredAt(),
                fact.getEmbargoUntil(),
                fact.getStatus(),
                publication.getPublicationType(),
                publication.getHeadline(),
                publication.getSummary(),
                publication.getBody(),
                publication.getSourceLabel(),
                publication.getStatus(),
                publication.getPublishedAt(),
                publication.getCreatedBy(),
                publication.getCreatedAt()
        );
    }

    private String writePayload(JsonNode payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw StockException.badRequest("Market fact payload is not valid JSON");
        }
    }

    private JsonNode readPayload(String payloadJson) {
        try {
            return objectMapper.readTree(payloadJson);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored market fact payload is invalid", exception);
        }
    }

    private int normalizeLimit(Integer limit) {
        return Math.clamp(limit == null ? 50 : limit, 1, 100);
    }

    private String normalizedIdempotencyKey(String value) {
        String normalized = MarketTextNormalizer.text(value);
        if (normalized.isBlank()) {
            throw StockException.badRequest("Market news idempotency key is required");
        }
        return normalized;
    }
}
