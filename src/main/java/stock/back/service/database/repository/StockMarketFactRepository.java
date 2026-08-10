package stock.back.service.database.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import stock.back.service.database.entity.StockMarketFact;
import stock.back.service.database.entity.StockMarketFactScopeType;
import stock.back.service.database.entity.StockMarketFactSourceType;
import stock.back.service.database.entity.StockMarketFactType;

import java.util.Optional;

public interface StockMarketFactRepository extends JpaRepository<StockMarketFact, Long> {

    Optional<StockMarketFact> findByIdempotencyKey(String idempotencyKey);

    Optional<StockMarketFact> findTopByLineageKeyOrderByRevisionNoDesc(String lineageKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<StockMarketFact> findFirstByLineageKeyOrderByRevisionNoDesc(String lineageKey);

    Optional<StockMarketFact> findTopByFactTypeAndScopeTypeAndScopeKeyAndSourceTypeOrderByCreatedAtDescIdDesc(
            StockMarketFactType factType,
            StockMarketFactScopeType scopeType,
            String scopeKey,
            StockMarketFactSourceType sourceType
    );
}
