package stock.back.service.database.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Getter
@Entity
@Table(name = "stock_market_fact")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StockMarketFact {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "lineage_key", nullable = false, length = 100)
    private String lineageKey;

    @Column(name = "revision_no", nullable = false)
    private int revisionNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "fact_type", nullable = false, length = 40)
    private StockMarketFactType factType;

    @Enumerated(EnumType.STRING)
    @Column(name = "scope_type", nullable = false, length = 20)
    private StockMarketFactScopeType scopeType;

    @Column(name = "scope_key", nullable = false, length = 40)
    private String scopeKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_type", nullable = false, length = 40)
    private StockMarketFactSourceType sourceType;

    @Enumerated(EnumType.STRING)
    @Column(name = "certainty", nullable = false, length = 20)
    private StockMarketFactCertainty certainty;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, length = 20)
    private StockMarketFactDirection direction;

    @Column(name = "materiality", nullable = false)
    private double materiality;

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    private String payloadJson;

    @Column(name = "occurred_at", nullable = false)
    private LocalDateTime occurredAt;

    @Column(name = "embargo_until", nullable = false)
    private LocalDateTime embargoUntil;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private StockMarketFactStatus status;

    @Column(name = "corrects_fact_id")
    private Long correctsFactId;

    @Column(name = "idempotency_key", nullable = false, length = 160)
    private String idempotencyKey;

    @Column(name = "generator_version", nullable = false, length = 40)
    private String generatorVersion;

    @Column(name = "generator_seed")
    private Long generatorSeed;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public static StockMarketFact create(
            String lineageKey,
            int revisionNo,
            StockMarketFactType factType,
            StockMarketFactScopeType scopeType,
            String scopeKey,
            StockMarketFactSourceType sourceType,
            StockMarketFactCertainty certainty,
            StockMarketFactDirection direction,
            double materiality,
            String payloadJson,
            LocalDateTime occurredAt,
            LocalDateTime embargoUntil,
            Long correctsFactId,
            String idempotencyKey,
            String generatorVersion,
            Long generatorSeed,
            LocalDateTime createdAt
    ) {
        StockMarketFact fact = new StockMarketFact();
        fact.lineageKey = lineageKey;
        fact.revisionNo = revisionNo;
        fact.factType = factType;
        fact.scopeType = scopeType;
        fact.scopeKey = scopeKey;
        fact.sourceType = sourceType;
        fact.certainty = certainty;
        fact.direction = direction;
        fact.materiality = Math.clamp(materiality, 0.0, 1.0);
        fact.payloadJson = payloadJson;
        fact.occurredAt = occurredAt;
        fact.embargoUntil = embargoUntil;
        fact.status = StockMarketFactStatus.ACTIVE;
        fact.correctsFactId = correctsFactId;
        fact.idempotencyKey = idempotencyKey;
        fact.generatorVersion = generatorVersion;
        fact.generatorSeed = generatorSeed;
        fact.createdAt = createdAt;
        return fact;
    }

    public void markCorrected() {
        status = StockMarketFactStatus.CORRECTED;
    }

    public void markRetracted() {
        status = StockMarketFactStatus.RETRACTED;
    }
}
