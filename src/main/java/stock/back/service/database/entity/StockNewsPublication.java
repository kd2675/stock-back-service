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
@Table(name = "stock_news_publication")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StockNewsPublication {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "fact_id", nullable = false)
    private Long factId;

    @Enumerated(EnumType.STRING)
    @Column(name = "publication_type", nullable = false, length = 30)
    private StockNewsPublicationType publicationType;

    @Column(name = "headline", nullable = false, length = 200)
    private String headline;

    @Column(name = "summary", nullable = false, length = 1500)
    private String summary;

    @Column(name = "body", nullable = false, columnDefinition = "TEXT")
    private String body;

    @Column(name = "source_label", nullable = false, length = 100)
    private String sourceLabel;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private StockNewsPublicationStatus status;

    @Column(name = "published_at")
    private LocalDateTime publishedAt;

    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    public static StockNewsPublication create(
            Long factId,
            StockNewsPublicationType publicationType,
            String headline,
            String summary,
            String body,
            String sourceLabel,
            LocalDateTime embargoUntil,
            LocalDateTime currentMarketDateTime,
            String createdBy
    ) {
        StockNewsPublication publication = new StockNewsPublication();
        publication.factId = factId;
        publication.publicationType = publicationType;
        publication.headline = headline;
        publication.summary = summary;
        publication.body = body;
        publication.sourceLabel = sourceLabel;
        boolean publishNow = !embargoUntil.isAfter(currentMarketDateTime);
        publication.status = publishNow
                ? StockNewsPublicationStatus.PUBLISHED
                : StockNewsPublicationStatus.SCHEDULED;
        publication.publishedAt = publishNow ? currentMarketDateTime : null;
        publication.createdBy = createdBy;
        publication.createdAt = currentMarketDateTime;
        return publication;
    }

    public void publish(LocalDateTime publishedAt) {
        if (status == StockNewsPublicationStatus.SCHEDULED) {
            status = StockNewsPublicationStatus.PUBLISHED;
            this.publishedAt = publishedAt;
        }
    }

    public void retract() {
        status = StockNewsPublicationStatus.RETRACTED;
    }
}
