package stock.back.service.market.biz;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import stock.back.service.database.entity.AutoParticipantProfileType;
import stock.back.service.database.entity.MarketType;
import stock.back.service.database.entity.OrderStatus;
import stock.back.service.database.entity.StockAutoMarketConfig;
import stock.back.service.database.entity.StockAutoParticipantProfileConfig;
import stock.back.service.database.repository.StockAutoMarketConfigRepository;
import stock.back.service.database.repository.StockAutoParticipantProfileConfigRepository;
import stock.back.service.database.repository.StockAutoParticipantRepository;
import stock.back.service.database.repository.StockOrderRepository;
import stock.back.service.market.vo.AutoMarketConfigResponse;
import stock.back.service.market.vo.AutoMarketDailyRegimeResponse;
import stock.back.service.market.vo.AutoMarketStatusResponse;
import stock.back.service.market.vo.AutoParticipantProfileConfigResponse;

@Service
@RequiredArgsConstructor
public class AutoMarketStatusQueryService {

    private final StockAutoMarketConfigRepository stockAutoMarketConfigRepository;
    private final StockAutoParticipantProfileConfigRepository stockAutoParticipantProfileConfigRepository;
    private final StockAutoParticipantRepository stockAutoParticipantRepository;
    private final StockOrderRepository stockOrderRepository;
    private final AutoMarketStatusDataLoader autoMarketStatusDataLoader;
    private final AutoMarketSummaryStatusQuery autoMarketSummaryStatusQuery;
    private final SimulationClockService simulationClockService;
    private final SimulationMarketSessionService simulationMarketSessionService;

    @Transactional(readOnly = true)
    public AutoMarketStatusResponse getAutoMarketStatus() {
        return getAutoMarketStatus(AutoMarketStatusQueryOptions.of(
                true, true, true, true
        ));
    }

    @Transactional(readOnly = true)
    public AutoMarketStatusResponse getAutoMarketStatus(
            boolean includeConfigs,
            boolean includeParticipantProfileConfigs,
            boolean includeRuntimeMetrics,
            boolean includeSalaryEligibility
    ) {
        return getAutoMarketStatus(AutoMarketStatusQueryOptions.of(
                includeConfigs,
                includeParticipantProfileConfigs,
                includeRuntimeMetrics,
                includeSalaryEligibility
        ));
    }

    private AutoMarketStatusResponse getAutoMarketStatus(AutoMarketStatusQueryOptions options) {
        if (options.summaryOnly()) {
            return withEffectiveSession(autoMarketSummaryStatusQuery.getSummaryStatus(
                    options.includeRuntimeMetrics(),
                    options.includeSalaryEligibility()
            ));
        }
        List<StockAutoMarketConfig> configEntities = options.shouldLoadConfigs()
                ? stockAutoMarketConfigRepository.findAll().stream()
                        .sorted((left, right) -> left.getSymbol().compareTo(right.getSymbol()))
                        .toList()
                : List.of();
        LocalDateTime currentMarketDateTime = simulationClockService.currentMarketDateTime();
        Map<String, AutoMarketDailyRegimeResponse> dailyRegimesBySymbol = options.shouldLoadConfigs()
                ? autoMarketStatusDataLoader.loadDailyRegimesBySymbol(
	                        configEntities.stream().map(StockAutoMarketConfig::getSymbol).toList(),
	                        currentMarketDateTime.toLocalDate(),
	                        resolveRegimePhase(currentMarketDateTime),
	                        currentMarketDateTime
	                )
                : Map.of();
        List<AutoMarketConfigResponse> configs = options.shouldLoadConfigs()
                ? configEntities.stream()
                        .map(config -> AutoMarketStatusResponseMapper.toMarketConfig(config, dailyRegimesBySymbol.get(config.getSymbol())))
                        .toList()
                : List.of();
        List<AutoParticipantProfileConfigResponse> participantProfileConfigs = options.includeParticipantProfileConfigs()
                ? getAutoParticipantProfileConfigs()
                : List.of();
        long configCount = options.shouldLoadConfigs() ? configEntities.size() : stockAutoMarketConfigRepository.count();
        long participantCount = stockAutoParticipantRepository.countByWithdrawnAtIsNull();
        long participantProfileConfigCount = AutoParticipantProfileType.values().length;
        long enabledParticipantCount = stockAutoParticipantRepository.countByEnabledTrueAndWithdrawnAtIsNull();
        long salaryEligibleParticipantCount = options.includeSalaryEligibility()
                ? autoMarketSummaryStatusQuery.countSalaryEligibleAutoParticipants()
                : 0L;
        long enabledConfigCount = options.shouldLoadConfigs()
                ? configEntities.stream().filter(config -> Boolean.TRUE.equals(config.getEnabled())).count()
                : 0L;
        List<OrderStatus> openStatuses = List.of(OrderStatus.PENDING, OrderStatus.PARTIALLY_FILLED);
        long openAutoOrderCount = options.includeRuntimeMetrics() ? stockOrderRepository.countOpenAutoOrders(openStatuses, MarketType.ORDER_BOOK) : 0L;
        long todayAutoExecutionCount = options.includeRuntimeMetrics()
                ? autoMarketSummaryStatusQuery.countTodayAutoExecutions(currentMarketDateTime.toLocalDate())
                : 0L;
        boolean enabled = simulationMarketSessionService.isRegularSession()
                && enabledParticipantCount > 0 && (options.shouldLoadConfigs()
                ? enabledConfigCount > 0
                : stockAutoMarketConfigRepository.existsByEnabledTrue());
        return AutoMarketStatusResponseMapper.toStatus(
                enabled,
                new AutoMarketStatusResponseMapper.AutoMarketStatusCounts(
                        configCount,
                        participantCount,
                        participantProfileConfigCount,
                        enabledParticipantCount,
                        salaryEligibleParticipantCount,
                        openAutoOrderCount,
                        todayAutoExecutionCount
                ),
                configs,
                participantProfileConfigs
        );
    }

    private AutoMarketStatusResponse withEffectiveSession(AutoMarketStatusResponse response) {
        if (simulationMarketSessionService.isRegularSession()) {
            return response;
        }
        return AutoMarketStatusResponseMapper.toStatus(
                false,
                new AutoMarketStatusResponseMapper.AutoMarketStatusCounts(
                        response.configCount(),
                        response.participantCount(),
                        response.participantProfileConfigCount(),
                        response.enabledParticipantCount(),
                        response.salaryEligibleParticipantCount(),
                        response.openAutoOrderCount(),
                        response.todayAutoExecutionCount()
                ),
                response.configs(),
                response.participantProfileConfigs()
        );
    }

    @Transactional(readOnly = true)
    public List<AutoParticipantProfileConfigResponse> getAutoParticipantProfileConfigs() {
        Map<AutoParticipantProfileType, StockAutoParticipantProfileConfig> savedConfigs = stockAutoParticipantProfileConfigRepository.findAllByOrderByProfileTypeAsc()
                .stream()
                .collect(Collectors.toMap(StockAutoParticipantProfileConfig::getProfileType, Function.identity()));
        return Arrays.stream(AutoParticipantProfileType.values())
                .map(profileType -> AutoParticipantProfileConfigResponseMapper.toResponse(profileType, savedConfigs.get(profileType)))
                .toList();
    }

    private String resolveRegimePhase(LocalDateTime currentMarketDateTime) {
        return AutoMarketRegimePhaseResolver.resolve(currentMarketDateTime);
    }

}
