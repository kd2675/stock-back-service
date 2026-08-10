package stock.back.service.market.biz;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.test.util.ReflectionTestUtils;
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

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MarketNewsServiceTest {

    @Mock
    private StockMarketFactRepository factRepository;

    @Mock
    private StockNewsPublicationRepository publicationRepository;

    @Mock
    private StockOrderBookInstrumentRepository instrumentRepository;

    @Mock
    private SimulationClockService simulationClockService;

    private MarketNewsService service;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final LocalDateTime now = LocalDateTime.of(2028, 1, 4, 10, 0);

    @BeforeEach
    void setUp() {
        service = new MarketNewsService(
                factRepository,
                publicationRepository,
                instrumentRepository,
                simulationClockService,
                objectMapper
        );
    }

    private void stubCreateDependencies() {
        when(simulationClockService.currentMarketDateTime()).thenReturn(now);
        when(instrumentRepository.existsById("DEMO001")).thenReturn(true);
        when(factRepository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        AtomicLong factId = new AtomicLong(1L);
        AtomicLong publicationId = new AtomicLong(10L);
        when(factRepository.save(any(StockMarketFact.class))).thenAnswer(invocation -> {
            StockMarketFact fact = invocation.getArgument(0);
            if (fact.getId() == null) {
                ReflectionTestUtils.setField(fact, "id", factId.getAndIncrement());
            }
            return fact;
        });
        when(publicationRepository.save(any(StockNewsPublication.class))).thenAnswer(invocation -> {
            StockNewsPublication publication = invocation.getArgument(0);
            ReflectionTestUtils.setField(publication, "id", publicationId.getAndIncrement());
            return publication;
        });
    }

    @Test
    void create_futureEmbargo_keepsPublicationScheduledWithoutFutureLeak() {
        stubCreateDependencies();
        LocalDateTime embargoUntil = now.plusHours(2);

        var response = service.create(request(embargoUntil), "admin-user");

        assertThat(response.publicationStatus()).isEqualTo(StockNewsPublicationStatus.SCHEDULED);
        assertThat(response.publishedAt()).isNull();
        assertThat(response.embargoUntil()).isEqualTo(embargoUntil);
    }

    @Test
    void create_dueFact_publishesAtSimulationTime() {
        stubCreateDependencies();
        var response = service.create(request(now), "admin-user");

        assertThat(response.publicationStatus()).isEqualTo(StockNewsPublicationStatus.PUBLISHED);
        assertThat(response.publishedAt()).isEqualTo(now);
    }

    @Test
    void create_adminArticleContainsUnknownNumber_rejectsPublication() {
        when(instrumentRepository.existsById("DEMO001")).thenReturn(true);
        MarketNewsCreateRequest request = request(now);
        MarketNewsCreateRequest mismatched = new MarketNewsCreateRequest(
                request.factType(),
                request.scopeType(),
                request.scopeKey(),
                request.sourceType(),
                request.certainty(),
                request.direction(),
                request.materiality(),
                request.payload(),
                request.occurredAt(),
                request.embargoUntil(),
                request.publicationType(),
                request.headline(),
                request.summary(),
                "계약금은 2,000,000원입니다.",
                request.sourceLabel(),
                request.idempotencyKey()
        );

        assertThatThrownBy(() -> service.create(mismatched, "admin-user"))
                .hasMessageContaining("2,000,000");
    }

    private MarketNewsCreateRequest request(LocalDateTime embargoUntil) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("contractAmount", 1_000_000L);
        return new MarketNewsCreateRequest(
                StockMarketFactType.LARGE_CONTRACT,
                StockMarketFactScopeType.SYMBOL,
                "DEMO001",
                StockMarketFactSourceType.ADMIN_STRUCTURED_FACT,
                StockMarketFactCertainty.CONFIRMED,
                StockMarketFactDirection.POSITIVE,
                0.6,
                payload,
                now,
                embargoUntil,
                StockNewsPublicationType.DISCLOSURE,
                "대규모 계약 체결",
                "구조화된 계약 사실입니다.",
                "구조화된 계약 사실입니다.",
                "관리자 공시",
                "test-news-1"
        );
    }
}
