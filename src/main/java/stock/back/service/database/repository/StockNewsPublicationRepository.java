package stock.back.service.database.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import stock.back.service.database.entity.StockNewsPublication;
import stock.back.service.database.entity.StockNewsPublicationStatus;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface StockNewsPublicationRepository extends JpaRepository<StockNewsPublication, Long> {

    Optional<StockNewsPublication> findByFactId(Long factId);

    List<StockNewsPublication> findByStatusAndPublishedAtLessThanEqualOrderByPublishedAtDescIdDesc(
            StockNewsPublicationStatus status,
            LocalDateTime publishedAt,
            Pageable pageable
    );

    @Query("""
            select publication
              from StockNewsPublication publication, StockMarketFact fact
             where publication.factId = fact.id
               and publication.status = :status
               and publication.publishedAt <= :publishedAt
               and (fact.scopeType = stock.back.service.database.entity.StockMarketFactScopeType.MARKET
                    or fact.scopeKey = :symbol)
             order by publication.publishedAt desc, publication.id desc
            """)
    List<StockNewsPublication> findPublishedForSymbol(
            @Param("symbol") String symbol,
            @Param("status") StockNewsPublicationStatus status,
            @Param("publishedAt") LocalDateTime publishedAt,
            Pageable pageable
    );
}
