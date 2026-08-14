package stock.back.service.market.biz;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.common.exception.StockException;
import stock.back.service.market.vo.ScaledMarketPopulationExpansionRequest;
import stock.back.service.market.vo.ScaledMarketPopulationExpansionResponse;
import web.common.core.utils.DeterministicSeed;

@Service
public class ScaledMarketPopulationExpansionService {

    private static final String AUTO_PARTICIPANT = "AUTO_PARTICIPANT";
    private static final String INSTITUTIONAL_INVESTOR =
            "INSTITUTIONAL_INVESTOR";
    private static final String MARKET_ROLE_TRANSFER =
            "MARKET_ROLE_TRANSFER";
    private static final String SYSTEM_CUSTODY_USER_KEY =
            "stock-system-custody";
    private static final int MAX_AUTO_PARTICIPANTS = 150_000;
    private static final int REQUIRED_REAL_SECONDS_PER_SIMULATION_DAY = 43_200;
    private static final int MAX_INSTITUTION_PORTFOLIOS = 100;
    private static final int EXPECTED_AUTO_PROFILE_COUNT = 27;
    private static final long REPRESENTED_RETAIL_POPULATION = 150_000L;
    /**
     * One percent of the Bank of Korea 2025 year-end household and nonprofit
     * assets in resident-issued shares and equity interests (KRW 1,227.069tn).
     */
    private static final BigDecimal SCALED_HOUSEHOLD_RESIDENT_EQUITY_AUM =
            new BigDecimal("12270690000000.00");
    private static final String LEGACY_PROFILE_COHORT_MODEL =
            "PROFILE_COHORT_EXECUTION_SHARDS";
    private static final String ACTUAL_ACCOUNT_PROFILE_COHORT_MODEL =
            "ACTUAL_ACCOUNT_PROFILE_PARTITIONS";
    private static final BigDecimal ZERO_MONEY =
            BigDecimal.ZERO.setScale(2);

    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final NamedParameterJdbcTemplate namedParameterJdbcTemplate;
    private final ObjectMapper objectMapper;
    private final SimulationClockService simulationClockService;
    private final SimulationMarketSessionService marketSessionService;
    private final MarketLedgerFreezeGuard marketLedgerFreezeGuard;

    public ScaledMarketPopulationExpansionService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            SimulationClockService simulationClockService,
            SimulationMarketSessionService marketSessionService,
            MarketLedgerFreezeGuard marketLedgerFreezeGuard
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = JdbcClient.create(jdbcTemplate);
        this.namedParameterJdbcTemplate =
                new NamedParameterJdbcTemplate(jdbcTemplate);
        this.objectMapper = objectMapper;
        this.simulationClockService = simulationClockService;
        this.marketSessionService = marketSessionService;
        this.marketLedgerFreezeGuard = marketLedgerFreezeGuard;
    }

    @Transactional(transactionManager = "pubJdbcTransactionManager")
    public ScaledMarketPopulationExpansionResponse expand(
            ScaledMarketPopulationExpansionRequest request,
            String createdBy
    ) {
        validateRequest(request);
        String actor = normalizeActor(createdBy);
        String reason = normalizeReason(request.changeReason());
        LocalDate effectiveBusinessDate =
                marketLedgerFreezeGuard.acquireJdbcPreOpenMutationPermit(
                        "scaled-market population expansion"
                );
        var clockSnapshot = simulationClockService.currentSnapshot();
        LocalDateTime now = clockSnapshot.simulationDateTime();
        ActiveContract contract = lockActiveContract();
        requireActiveAutoAccountIdentityMatches();
        ScaledMarketPopulationExpansionResponse completed =
                findCompleted(
                        contract.contractVersion(),
                        request.targetAutoParticipantCount(),
                        request.targetInstitutionPortfolioCount()
                );
        if (completed != null) {
            if ("COMPLETED".equals(completed.status())) {
                requireCompletedRuntimeMatches(completed);
                requireCompletedCapitalMatches(
                        contract.contractVersion(),
                        request.targetAutoParticipantAum()
                );
                if (!profileCohortContractMatches(
                        contract.contractVersion(),
                        completed.targetAutoParticipantCount(),
                        completed.targetAutoParticipantAum()
                )) {
                    throw StockException.conflict(
                            "Completed population expansion is missing its immutable profile-cohort contract"
                    );
                }
            }
            return completed;
        }

        requireSupportedSimulationRate(
                request.targetAutoParticipantCount(),
                clockSnapshot.realSecondsPerSimulationDay()
        );

        BigDecimal manualParticipantAum = currentManualParticipantMarketAum();
        BigDecimal targetAutoParticipantAum = resolveTargetAutoParticipantAum(
                request.targetAutoParticipantAum(),
                manualParticipantAum
        );

        int sourceAutoCount = activeAutoParticipantCount();
        int sourceInstitutionCount = activeInstitutionPortfolioCount();
        boolean expandInstitutions = request.targetInstitutionPortfolioCount()
                > sourceInstitutionCount;
        List<InstitutionSource> institutionSources = expandInstitutions
                ? lockInstitutionSources()
                : List.of();
        requireExpandableCounts(request, sourceAutoCount, sourceInstitutionCount);
        RoleCapacityHeader roleCapacityHeader = lockRoleCapacityHeader(
                contract.roleCapacityPlanId()
        );
        requireRoleCapacityMatchesRuntime(
                roleCapacityHeader,
                expandInstitutions
                        ? institutionSources.stream()
                                .map(InstitutionSource::portfolioId)
                                .toList()
                        : activeInstitutionPortfolioIds(),
                sourceInstitutionCount
        );

        List<AutoSource> autoSources = lockAutoSources();
        List<Long> sourceAccountIds = new ArrayList<>();
        autoSources.stream().map(AutoSource::accountId)
                .forEach(sourceAccountIds::add);
        if (expandInstitutions) {
            institutionSources.stream().map(InstitutionSource::accountId)
                    .forEach(sourceAccountIds::add);
        }
        CustodyAccount custodyAccount = lockSystemCustodyAccount();
        sourceAccountIds.add(custodyAccount.accountId());
        requireTransferReady(sourceAccountIds);

        List<AssetTransferDraft> transfers = new ArrayList<>();

        if (request.targetAutoParticipantCount() == MAX_AUTO_PARTICIPANTS) {
            requirePreparedAutoAumMatchesTarget(
                    autoSources,
                    targetAutoParticipantAum
            );
            updatePopulationCapitalContract(
                    contract,
                    targetAutoParticipantAum,
                    now
            );
        } else {
            normalizeAutoParticipantAum(
                    autoSources,
                    custodyAccount,
                    targetAutoParticipantAum,
                    contract,
                    effectiveBusinessDate,
                    actor,
                    now,
                    transfers
            );
        }
        autoSources = lockAutoSources();
        AssetTotals autoBefore = totals(autoSources.stream()
                .map(AutoSource::accountId)
                .toList());
        AssetTotals institutionBefore = totals(activeInstitutionAccountIds());
        BigDecimal recurringCashBefore = totalRecurringCash();
        BigDecimal institutionBuildParticipationBefore =
                totalInstitutionBuildParticipation();
        BigDecimal institutionMandateParticipationBefore =
                totalInstitutionMandateParticipation();

        if (request.targetAutoParticipantCount() == MAX_AUTO_PARTICIPANTS) {
            if (expandInstitutions) {
                throw StockException.conflict(
                        "The 150000-account preparation keeps institution portfolios unchanged"
                );
            }
            long expansionId = insertPreparedExpansion(
                    contract.contractVersion(),
                    autoSources.size(),
                    request.targetAutoParticipantCount(),
                    sourceInstitutionCount,
                    request.targetInstitutionPortfolioCount(),
                    targetAutoParticipantAum,
                    autoBefore,
                    institutionBefore,
                    effectiveBusinessDate,
                    reason,
                    actor,
                    now
            );
            insertPopulationExpansionWork(
                    expansionId,
                    autoSources,
                    request.targetAutoParticipantCount(),
                    now
            );
            snapshotPopulationExpansionHoldings(expansionId, autoSources);
            insertAssetTransfers(
                    expansionId,
                    transfers,
                    effectiveBusinessDate,
                    now
            );
            return requireCompleted(expansionId);
        }

        expandAutoParticipants(
                autoSources,
                request.targetAutoParticipantCount(),
                effectiveBusinessDate,
                actor,
                now,
                transfers
        );
        if (expandInstitutions) {
            expandInstitutionPortfolios(
                    contract,
                    institutionSources,
                    request.targetInstitutionPortfolioCount(),
                    effectiveBusinessDate,
                    actor,
                    reason,
                    now,
                    transfers
            );
        }

        List<AutoSource> expandedAutoSources = lockAutoSources();
        configureProfileCohorts(
                expandedAutoSources,
                contract.contractVersion(),
                effectiveBusinessDate,
                manualParticipantAum,
                targetAutoParticipantAum,
                now
        );

        updatePopulationContract(
                contract.contractVersion(),
                request.targetAutoParticipantCount(),
                now
        );
        if (expandInstitutions) {
            updateRoleCapacityHeader(
                    contract.roleCapacityPlanId(),
                    request.targetInstitutionPortfolioCount()
            );
        }

        requireFinalReconciliation(
                request,
                contract.contractVersion(),
                targetAutoParticipantAum,
                autoBefore,
                institutionBefore,
                recurringCashBefore,
                institutionBuildParticipationBefore,
                institutionMandateParticipationBefore,
                roleCapacityHeader.liquidityMandateCount()
        );

        long expansionId = insertExpansion(
                contract.contractVersion(),
                autoSources.size(),
                request.targetAutoParticipantCount(),
                sourceInstitutionCount,
                request.targetInstitutionPortfolioCount(),
                targetAutoParticipantAum,
                autoBefore,
                institutionBefore,
                effectiveBusinessDate,
                reason,
                actor,
                now
        );
        insertAssetTransfers(
                expansionId,
                transfers,
                effectiveBusinessDate,
                now
        );
        return requireCompleted(expansionId);
    }

    @Transactional(
            readOnly = true,
            timeout = 10,
            transactionManager = "pubJdbcTransactionManager"
    )
    public ScaledMarketPopulationExpansionResponse get(long expansionId) {
        if (expansionId <= 0L) {
            throw StockException.badRequest(
                    "Population expansion id must be positive"
            );
        }
        return requireCompleted(expansionId);
    }

    private void validateRequest(
            ScaledMarketPopulationExpansionRequest request
    ) {
        if (request == null
                || request.targetAutoParticipantCount() <= 0
                || request.targetAutoParticipantCount()
                > MAX_AUTO_PARTICIPANTS
                || request.targetInstitutionPortfolioCount() <= 0
                || request.targetInstitutionPortfolioCount()
                > MAX_INSTITUTION_PORTFOLIOS
                || (request.targetAutoParticipantAum() != null
                && request.targetAutoParticipantAum().signum() <= 0)
                ) {
            throw StockException.badRequest(
                    "Target automatic-participant accounts must be 1-150000 and target "
                            + "institution portfolios must be 1-100; optional "
                            + "auto-participant AUM must be positive"
            );
        }
    }

    private void requireSupportedSimulationRate(
            int targetAutoParticipantCount,
            int realSecondsPerSimulationDay
    ) {
        if (targetAutoParticipantCount >= 1_500
                && realSecondsPerSimulationDay
                < REQUIRED_REAL_SECONDS_PER_SIMULATION_DAY) {
            throw StockException.conflict(
                    "The 150000-account runtime requires at least 43200 real seconds per simulation day: current="
                            + realSecondsPerSimulationDay
            );
        }
    }

    private BigDecimal resolveTargetAutoParticipantAum(
            BigDecimal requestedTargetAum,
            BigDecimal manualParticipantAum
    ) {
        BigDecimal manualAum = money(manualParticipantAum);
        BigDecimal target = money(
                SCALED_HOUSEHOLD_RESIDENT_EQUITY_AUM.subtract(manualAum)
        );
        if (target.signum() <= 0) {
            throw StockException.conflict(
                    "The 1/100 scaled household resident-equity AUM must exceed the active manual-participant AUM: scaled="
                            + SCALED_HOUSEHOLD_RESIDENT_EQUITY_AUM
                            + ", manual=" + manualAum
            );
        }
        if (requestedTargetAum != null
                && money(requestedTargetAum).compareTo(target) != 0) {
            throw StockException.conflict(
                    "Automatic-program AUM is derived from the 1/100 household resident-equity AUM minus active manual-participant AUM: expected="
                            + target + ", requested=" + money(requestedTargetAum)
            );
        }
        return target;
    }

    private BigDecimal currentManualParticipantMarketAum() {
        return money(jdbcClient.sql(
                        """
                        select coalesce(sum(account.cash_balance), 0)
                               + coalesce((
                                   select sum(holding.quantity * coalesce(
                                       price.current_price, holding.average_price, 0
                                   ))
                                     from stock_holding holding
                                     join stock_account holding_account
                                       on holding_account.id = holding.account_id
                                      and holding_account.status = 'ACTIVE'
                                      and holding_account.participant_category = 'MANUAL_PARTICIPANT'
                                     left join stock_price price on price.symbol = holding.symbol
                               ), 0) as total_aum
                          from stock_account account
                         where account.status = 'ACTIVE'
                           and account.participant_category = 'MANUAL_PARTICIPANT'
                        """
                )
                .query(BigDecimal.class)
                .single());
    }

    private String normalizeActor(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank()) {
            return "SYSTEM";
        }
        return trimToLength(normalized, 64);
    }

    private void requireCompletedCapitalMatches(
            long contractVersion,
            BigDecimal requestedTargetAum
    ) {
        if (requestedTargetAum == null) {
            return;
        }
        Map<String, Object> capital = jdbcClient.sql(
                        """
                        select target_auto_participant_aum as target_aum,
                               capital_basis
                          from stock_auto_participant_population_contract
                         where contract_version = :contractVersion
                        """
                )
                .param("contractVersion", contractVersion)
                .query()
                .singleRow();
        BigDecimal targetAum = money(
                (BigDecimal) capital.get("target_aum")
        );
        if (targetAum.compareTo(money(requestedTargetAum)) != 0
                || !"EXTERNAL_REFERENCE".equals(
                capital.get("capital_basis")
        )) {
            throw StockException.conflict(
                    "The completed population expansion used a different "
                            + "capital contract; run an explicit capital "
                            + "normalization before retrying"
            );
        }
    }

    private String normalizeReason(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank()) {
            return "Preserve role assets while expanding market participants";
        }
        return trimToLength(normalized, 500);
    }

    private ActiveContract lockActiveContract() {
        return jdbcClient.sql(
                        """
                        select contract_version, role_capacity_plan_id,
                               target_market_capitalization
                          from stock_scaled_market_contract
                         where status = 'ACTIVE'
                         for update
                        """
                )
                .query((rs, rowNum) -> new ActiveContract(
                        rs.getLong("contract_version"),
                        rs.getLong("role_capacity_plan_id"),
                        rs.getBigDecimal("target_market_capitalization")
                ))
                .optional()
                .filter(contract -> contract.roleCapacityPlanId() > 0L)
                .orElseThrow(() -> StockException.conflict(
                        "Exactly one ACTIVE scaled-market contract with a "
                                + "role-capacity plan is required"
                ));
    }

    private ScaledMarketPopulationExpansionResponse findCompleted(
            long contractVersion,
            int targetAutoCount,
            int targetInstitutionCount
    ) {
        return jdbcClient.sql(
                        expansionSelect()
                                + " where contract_version = :contractVersion"
                                + " and target_auto_participant_count = :autoCount"
                                + " and target_institution_portfolio_count = :institutionCount"
                )
                .param("contractVersion", contractVersion)
                .param("autoCount", targetAutoCount)
                .param("institutionCount", targetInstitutionCount)
                .query(this::mapExpansion)
                .optional()
                .orElse(null);
    }

    private ScaledMarketPopulationExpansionResponse requireCompleted(
            long expansionId
    ) {
        return jdbcClient.sql(
                        expansionSelect()
                                + " where expansion_id = :expansionId"
                )
                .param("expansionId", expansionId)
                .query(this::mapExpansion)
                .optional()
                .orElseThrow(() -> StockException.notFound(
                        "Population expansion not found: " + expansionId
                ));
    }

    private void requireActiveAutoAccountIdentityMatches() {
        Map<String, Object> mismatches = jdbcClient.sql(
                        """
                        select (
                                   select count(*)
                                     from stock_auto_participant participant
                                     left join stock_account account
                                       on account.user_key = participant.user_key
                                      and account.status = 'ACTIVE'
                                      and account.participant_category = 'AUTO_PARTICIPANT'
                                    where participant.enabled = true
                                      and participant.withdrawn_at is null
                                      and account.id is null
                               ) as participant_without_account,
                               (
                                   select count(*)
                                     from stock_account account
                                     left join stock_auto_participant participant
                                       on participant.user_key = account.user_key
                                      and participant.enabled = true
                                      and participant.withdrawn_at is null
                                    where account.status = 'ACTIVE'
                                      and account.participant_category = 'AUTO_PARTICIPANT'
                                      and participant.user_key is null
                               ) as account_without_participant
                        """
                )
                .query()
                .singleRow();
        long participantWithoutAccount = ((Number) mismatches.get(
                "participant_without_account"
        )).longValue();
        long accountWithoutParticipant = ((Number) mismatches.get(
                "account_without_participant"
        )).longValue();
        if (participantWithoutAccount != 0L || accountWithoutParticipant != 0L) {
            throw StockException.conflict(
                    "Automatic-participant identity must be exactly one-to-one before population expansion: "
                            + "participantWithoutActiveAccount=" + participantWithoutAccount
                            + ", activeAccountWithoutParticipant=" + accountWithoutParticipant
            );
        }
    }

    private String expansionSelect() {
        return """
                select expansion_id, contract_version,
                       source_auto_participant_count,
                       target_auto_participant_count,
                       source_institution_portfolio_count,
                       target_institution_portfolio_count,
                       target_auto_participant_aum,
                       auto_cash_amount, auto_holding_quantity,
                       auto_holding_cost_amount,
                       institution_cash_amount,
                       institution_holding_quantity,
                       institution_holding_cost_amount,
                       effective_business_date, status, source_work_count,
                       completed_source_work_count, failure_message, change_reason,
                       created_by, created_at, completed_at
                  from stock_market_population_expansion
                """;
    }

    private ScaledMarketPopulationExpansionResponse mapExpansion(
            java.sql.ResultSet rs,
            int rowNum
    ) throws java.sql.SQLException {
        return new ScaledMarketPopulationExpansionResponse(
                rs.getLong("expansion_id"),
                rs.getLong("contract_version"),
                rs.getInt("source_auto_participant_count"),
                rs.getInt("target_auto_participant_count"),
                rs.getInt("source_institution_portfolio_count"),
                rs.getInt("target_institution_portfolio_count"),
                rs.getBigDecimal("target_auto_participant_aum"),
                rs.getBigDecimal("auto_cash_amount"),
                rs.getLong("auto_holding_quantity"),
                rs.getBigDecimal("auto_holding_cost_amount"),
                rs.getBigDecimal("institution_cash_amount"),
                rs.getLong("institution_holding_quantity"),
                rs.getBigDecimal("institution_holding_cost_amount"),
                rs.getObject("effective_business_date", LocalDate.class),
                rs.getString("status"),
                rs.getInt("source_work_count"),
                rs.getInt("completed_source_work_count"),
                rs.getString("failure_message"),
                rs.getString("change_reason"),
                rs.getString("created_by"),
                rs.getObject("created_at", LocalDateTime.class),
                rs.getObject("completed_at", LocalDateTime.class)
        );
    }

    private void requireCompletedRuntimeMatches(
            ScaledMarketPopulationExpansionResponse completed
    ) {
        int autoCount = activeAutoParticipantCount();
        int institutionCount = activeInstitutionPortfolioCount();
        if (autoCount != completed.targetAutoParticipantCount()
                || institutionCount
                != completed.targetInstitutionPortfolioCount()) {
            throw StockException.conflict(
                    "Completed population expansion no longer matches runtime counts"
            );
        }
    }

    private List<AutoSource> lockAutoSources() {
        return jdbcClient.sql(
                        """
                        select participant.user_key,
                               participant.display_name,
                               participant.profile_type,
                               participant.behavior_seed,
                               participant.recurring_cash_amount,
                               participant.recurring_cash_interval_value,
                               participant.recurring_cash_interval_unit,
                               account.id as account_id,
                               account.cash_balance
                          from stock_auto_participant participant
                          join stock_account account
                            on account.user_key = participant.user_key
                           and account.status = 'ACTIVE'
                           and account.participant_category = 'AUTO_PARTICIPANT'
                         where participant.enabled = true
                           and participant.withdrawn_at is null
                         order by participant.user_key
                         for update
                        """
                )
                .query((rs, rowNum) -> new AutoSource(
                        rs.getString("user_key"),
                        rs.getString("display_name"),
                        rs.getString("profile_type"),
                        rs.getObject("behavior_seed", Long.class),
                        rs.getBigDecimal("recurring_cash_amount"),
                        rs.getBigDecimal("recurring_cash_interval_value"),
                        rs.getString("recurring_cash_interval_unit"),
                        rs.getLong("account_id"),
                        rs.getBigDecimal("cash_balance")
                ))
                .list();
    }

    private List<InstitutionSource> lockInstitutionSources() {
        return jdbcClient.sql(
                        """
                        select portfolio.id as portfolio_id,
                               portfolio.participant_id,
                               portfolio.account_id,
                               portfolio.portfolio_code,
                               portfolio.display_name,
                               portfolio.investment_style,
                               portfolio.next_decision_at,
                               portfolio.decision_interval_minutes,
                               portfolio.policy_version,
                               portfolio.build_participation_rate,
                               participant.participant_code,
                               participant.display_name as participant_name,
                               account.cash_balance
                          from stock_institution_portfolio portfolio
                          join stock_market_participant participant
                            on participant.id = portfolio.participant_id
                           and participant.status = 'ACTIVE'
                           and participant.participant_type =
                               'INSTITUTIONAL_INVESTOR'
                          join stock_account account
                            on account.id = portfolio.account_id
                           and account.status = 'ACTIVE'
                           and account.participant_category =
                               'INSTITUTIONAL_INVESTOR'
                         where portfolio.execution_mode = 'LIVE'
                           and portfolio.status = 'ACTIVE'
                         order by portfolio.portfolio_code
                         for update
                        """
                )
                .query((rs, rowNum) -> new InstitutionSource(
                        rs.getLong("portfolio_id"),
                        rs.getLong("participant_id"),
                        rs.getLong("account_id"),
                        rs.getString("portfolio_code"),
                        rs.getString("display_name"),
                        rs.getString("investment_style"),
                        rs.getObject("next_decision_at", LocalDateTime.class),
                        rs.getInt("decision_interval_minutes"),
                        rs.getLong("policy_version"),
                        rs.getBigDecimal("build_participation_rate"),
                        rs.getString("participant_code"),
                        rs.getString("participant_name"),
                        rs.getBigDecimal("cash_balance")
                ))
                .list();
    }

    private void requireExpandableCounts(
            ScaledMarketPopulationExpansionRequest request,
            int currentAutoCount,
            int currentInstitutionCount
    ) {
        if (currentAutoCount <= 0
                || currentInstitutionCount <= 0
                || request.targetAutoParticipantCount()
                <= currentAutoCount
                || request.targetInstitutionPortfolioCount()
                < currentInstitutionCount) {
            throw StockException.conflict(
                    "Auto-participant target must exceed the current population, "
                            + "and the institution target must not decrease"
            );
        }
        if (request.targetInstitutionPortfolioCount() > currentInstitutionCount
                && request.targetInstitutionPortfolioCount()
                % currentInstitutionCount != 0) {
            throw StockException.badRequest(
                    "Institution target must be an exact multiple of the current portfolio count"
            );
        }
        if (request.targetAutoParticipantCount() >= EXPECTED_AUTO_PROFILE_COUNT
                && activeAutoProfileCount() != EXPECTED_AUTO_PROFILE_COUNT) {
            throw StockException.conflict(
                    "Actual-account expansion requires all 27 profiles"
            );
        }
        Integer contractedAutoCount = jdbcClient.sql(
                        """
                        select population.engine_participant_count
                          from stock_scaled_market_contract contract
                          join stock_auto_participant_population_contract population
                            on population.contract_version =
                               contract.contract_version
                         where contract.status = 'ACTIVE'
                        """
                )
                .query(Integer.class)
                .single();
        if (contractedAutoCount == null
                || contractedAutoCount != currentAutoCount) {
            throw StockException.conflict(
                    "Current auto participants do not match the ACTIVE population contract"
            );
        }
    }

    private RoleCapacityHeader lockRoleCapacityHeader(long planId) {
        return jdbcClient.sql(
                        """
                        select target_liquidity_mandate_count,
                               target_institution_portfolio_count,
                               target_institution_mandate_count
                          from stock_scaled_market_role_capacity_plan
                         where plan_id = :planId
                         for update
                        """
                )
                .param("planId", planId)
                .query((rs, rowNum) -> new RoleCapacityHeader(
                        rs.getInt("target_liquidity_mandate_count"),
                        rs.getInt("target_institution_portfolio_count"),
                        rs.getInt("target_institution_mandate_count")
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "ACTIVE role-capacity plan is missing"
                ));
    }

    private void requireRoleCapacityMatchesRuntime(
            RoleCapacityHeader header,
            List<Long> portfolioIds,
            int currentInstitutionCount
    ) {
        int expectedMandates = Math.multiplyExact(
                currentInstitutionCount,
                header.liquidityMandateCount()
        );
        if (header.institutionPortfolioCount()
                != currentInstitutionCount
                || header.institutionMandateCount() != expectedMandates) {
            throw StockException.conflict(
                    "Institution runtime does not match the ACTIVE role-capacity plan"
            );
        }
        if (portfolioIds.size() != currentInstitutionCount) {
            throw StockException.conflict(
                    "Institution portfolio ids do not match the runtime count"
            );
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource()
                .addValue("portfolioIds", portfolioIds)
                .addValue(
                        "expectedPerPortfolio",
                        header.liquidityMandateCount()
                );
        Integer mismatchedPortfolios = namedParameterJdbcTemplate.queryForObject(
                """
                select count(*)
                  from (
                       select portfolio.id
                         from stock_institution_portfolio portfolio
                         left join stock_institution_symbol_mandate mandate
                           on mandate.portfolio_id = portfolio.id
                          and mandate.enabled = true
                        where portfolio.id in (:portfolioIds)
                        group by portfolio.id
                       having count(mandate.id) <> :expectedPerPortfolio
                  ) mismatch
                """,
                parameters,
                Integer.class
        );
        if (mismatchedPortfolios == null || mismatchedPortfolios != 0) {
            throw StockException.conflict(
                    "Institution mandate coverage does not match the ACTIVE role-capacity plan"
            );
        }
    }

    private void requireTransferReady(List<Long> accountIds) {
        if (accountIds.isEmpty()) {
            throw StockException.conflict(
                    "Population expansion requires source accounts"
            );
        }
        MapSqlParameterSource parameters = new MapSqlParameterSource(
                "accountIds",
                accountIds
        );
        Map<String, Object> blockers = namedParameterJdbcTemplate.queryForMap(
                """
                select (
                    select count(*)
                      from stock_order
                     where account_id in (:accountIds)
                       and status in ('PENDING', 'PARTIALLY_FILLED')
                       and quantity > filled_quantity
                ) as open_orders,
                (
                    select count(*)
                      from stock_holding
                     where account_id in (:accountIds)
                       and reserved_quantity > 0
                ) as reserved_holdings,
                (
                    select count(*)
                      from stock_auto_participant_order_intent
                     where account_id in (:accountIds)
                       and status = 'ACTIVE'
                ) as active_auto_intents,
                (
                    select count(*)
                      from stock_institution_order_intent
                     where account_id in (:accountIds)
                       and status in ('PENDING', 'SUBMITTED')
                ) as active_institution_intents,
                (
                    select count(*)
                      from stock_institution_execution_program program
                      join stock_institution_portfolio portfolio
                        on portfolio.id = program.portfolio_id
                     where portfolio.account_id in (:accountIds)
                       and program.status in (
                           'ACTIVE', 'WAITING_MINIMUM_LOT'
                       )
                       and program.committed_quantity > 0
                ) as committed_institution_programs,
                (
                    select count(*)
                      from stock_corporate_action_entitlement
                     where account_id in (:accountIds)
                       and status in (
                           'ANNOUNCED', 'PARTIALLY_SUBSCRIBED', 'SUBSCRIBED'
                       )
                ) as active_entitlements,
                (
                    select count(*)
                      from stock_auto_participant_funding_budget
                     where account_id in (:accountIds)
                       and reserved_amount > 0
                ) as reserved_funding
                """,
                parameters
        );
        boolean blocked = blockers.values().stream()
                .map(value -> (Number) value)
                .anyMatch(value -> value.longValue() != 0L);
        if (blocked) {
            throw StockException.conflict(
                    "Population expansion requires zero open orders, reservations, "
                            + "active intents/programs, and pending entitlements: "
                            + blockers
            );
        }
    }

    private AssetTotals totals(List<Long> accountIds) {
        if (accountIds.isEmpty()) {
            return new AssetTotals(ZERO_MONEY, 0L, ZERO_MONEY);
        }
        return jdbcClient.sql(
                        """
                        select coalesce(sum(account.cash_balance), 0) as cash,
                               coalesce((
                                   select sum(holding.quantity)
                                     from stock_holding holding
                                    where holding.account_id in (:accountIds)
                               ), 0) as holding_quantity,
                               coalesce((
                                   select sum(
                                       holding.quantity
                                       * holding.average_price
                                   )
                                     from stock_holding holding
                                    where holding.account_id in (:accountIds)
                               ), 0) as holding_cost
                          from stock_account account
                         where account.id in (:accountIds)
                        """
                )
                .param("accountIds", accountIds)
                .query((rs, rowNum) -> new AssetTotals(
                        money(rs.getBigDecimal("cash")),
                        rs.getLong("holding_quantity"),
                        money(rs.getBigDecimal("holding_cost"))
                ))
                .single();
    }

    private CustodyAccount lockSystemCustodyAccount() {
        return jdbcClient.sql(
                        """
                        select id, cash_balance
                          from stock_account
                         where user_key = :userKey
                           and status = 'ACTIVE'
                           and participant_category = 'SYSTEM_CUSTODY'
                         for update
                        """
                )
                .param("userKey", SYSTEM_CUSTODY_USER_KEY)
                .query((rs, rowNum) -> new CustodyAccount(
                        rs.getLong("id"),
                        money(rs.getBigDecimal("cash_balance"))
                ))
                .optional()
                .orElseThrow(() -> StockException.conflict(
                        "Active default SYSTEM_CUSTODY account is required "
                                + "for auto-participant AUM normalization"
                ));
    }

    private void normalizeAutoParticipantAum(
            List<AutoSource> sources,
            CustodyAccount custody,
            BigDecimal targetAum,
            ActiveContract contract,
            LocalDate effectiveBusinessDate,
            String actor,
            LocalDateTime now,
            List<AssetTransferDraft> transfers
    ) {
        List<Long> accountIds = sources.stream()
                .map(AutoSource::accountId)
                .toList();
        List<AutoHoldingMarketRow> holdings = jdbcClient.sql(
                        """
                        select holding.account_id, holding.symbol,
                               holding.quantity, holding.reserved_quantity,
                               holding.average_price, price.current_price
                          from stock_holding holding
                          left join stock_price price
                            on price.symbol = holding.symbol
                         where holding.account_id in (:accountIds)
                           and holding.quantity > 0
                         order by holding.account_id, holding.symbol
                         for update
                        """
                )
                .param("accountIds", accountIds)
                .query((rs, rowNum) -> new AutoHoldingMarketRow(
                        rs.getLong("account_id"),
                        rs.getString("symbol"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity"),
                        money(rs.getBigDecimal("average_price")),
                        rs.getBigDecimal("current_price") == null
                                ? null
                                : money(rs.getBigDecimal("current_price"))
                ))
                .list();
        if (holdings.stream().anyMatch(row -> row.currentPrice() == null
                || row.currentPrice().signum() <= 0)) {
            throw StockException.conflict(
                    "Auto-participant AUM normalization requires a positive current price for every holding"
            );
        }
        if (holdings.stream().anyMatch(row -> row.reservedQuantity() != 0L)) {
            throw StockException.conflict(
                    "Auto-participant AUM normalization requires zero reserved holdings"
            );
        }
        BigDecimal sourceCash = sources.stream()
                .map(AutoSource::cashBalance)
                .map(this::money)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal sourceHoldingMarketValue = holdings.stream()
                .map(AutoHoldingMarketRow::marketValue)
                .reduce(ZERO_MONEY, BigDecimal::add);
        BigDecimal sourceAum = money(
                sourceCash.add(sourceHoldingMarketValue)
        );
        if (targetAum.compareTo(sourceAum) > 0) {
            throw StockException.badRequest(
                    "Auto-participant AUM normalization cannot create capital: target="
                            + targetAum + ", current=" + sourceAum
            );
        }
        BigDecimal scale = targetAum.divide(
                sourceAum,
                18,
                RoundingMode.DOWN
        );
        BigDecimal retainedHoldingMarketValue = ZERO_MONEY;
        for (AutoHoldingMarketRow holding : holdings) {
            long retainedQuantity = BigDecimal.valueOf(holding.quantity())
                    .multiply(scale)
                    .setScale(0, RoundingMode.DOWN)
                    .longValueExact();
            long transferredQuantity = Math.subtractExact(
                    holding.quantity(),
                    retainedQuantity
            );
            retainedHoldingMarketValue = money(
                    retainedHoldingMarketValue.add(
                            holding.currentPrice().multiply(
                                    BigDecimal.valueOf(retainedQuantity)
                            )
                    )
            );
            if (transferredQuantity <= 0L) {
                continue;
            }
            updateSourceHoldingQuantity(
                    holding,
                    retainedQuantity,
                    now
            );
            mergeCustodyHolding(
                    custody.accountId(),
                    holding,
                    transferredQuantity,
                    now
            );
            transfers.add(new AssetTransferDraft(
                    AUTO_PARTICIPANT,
                    holding.accountId(),
                    custody.accountId(),
                    holding.symbol(),
                    transferredQuantity,
                    holding.averagePrice(),
                    money(holding.averagePrice().multiply(
                            BigDecimal.valueOf(transferredQuantity)
                    ))
            ));
        }
        BigDecimal targetCash = money(
                targetAum.subtract(retainedHoldingMarketValue)
        );
        if (targetCash.signum() < 0 || targetCash.compareTo(sourceCash) > 0) {
            throw StockException.conflict(
                    "Auto-participant holdings cannot reconcile to target AUM "
                            + "without creating cash: targetCash=" + targetCash
                            + ", sourceCash=" + sourceCash
            );
        }
        List<BigDecimal> cashAllocations = allocateProportionalMoney(
                sources.stream().map(AutoSource::cashBalance).toList(),
                targetCash,
                "auto-aum-normalization-cash"
        );
        BigDecimal custodyCashIncrease = ZERO_MONEY;
        for (int index = 0; index < sources.size(); index++) {
            AutoSource source = sources.get(index);
            BigDecimal nextCash = cashAllocations.get(index);
            BigDecimal withdrawn = money(
                    source.cashBalance().subtract(nextCash)
            );
            int updated = jdbcTemplate.update(
                    """
                    update stock_account
                       set cash_balance = ?, updated_at = ?
                     where id = ? and cash_balance = ?
                    """,
                    nextCash,
                    now,
                    source.accountId(),
                    source.cashBalance()
            );
            if (updated != 1) {
                throw StockException.conflict(
                        "Auto-participant cash changed during AUM normalization"
                );
            }
            if (withdrawn.signum() > 0) {
                insertCashFlow(
                        source.accountId(),
                        "WITHDRAW",
                        withdrawn,
                        effectiveBusinessDate,
                        actor,
                        now
                );
                custodyCashIncrease = custodyCashIncrease.add(withdrawn);
            }
            if (source.recurringCashAmount() != null) {
                jdbcTemplate.update(
                        """
                        update stock_auto_participant
                           set recurring_cash_amount = ?, updated_at = ?
                         where user_key = ?
                        """,
                        source.recurringCashAmount()
                                .multiply(scale)
                                .setScale(2, RoundingMode.HALF_UP),
                        now,
                        source.userKey()
                );
            }
        }
        custodyCashIncrease = money(custodyCashIncrease);
        if (custodyCashIncrease.signum() > 0) {
            int updated = jdbcTemplate.update(
                    """
                    update stock_account
                       set cash_balance = cash_balance + ?, updated_at = ?
                     where id = ? and cash_balance = ?
                    """,
                    custodyCashIncrease,
                    now,
                    custody.accountId(),
                    custody.cashBalance()
            );
            if (updated != 1) {
                throw StockException.conflict(
                        "SYSTEM_CUSTODY cash changed during AUM normalization"
                );
            }
            insertCashFlow(
                    custody.accountId(),
                    "DEPOSIT",
                    custodyCashIncrease,
                    effectiveBusinessDate,
                    actor,
                    now
            );
        }
        updatePopulationCapitalContract(contract, targetAum, now);
    }

    private void requirePreparedAutoAumMatchesTarget(
            List<AutoSource> sources,
            BigDecimal targetAum
    ) {
        BigDecimal currentAum = findAutoAumByAccount(
                sources.stream().map(AutoSource::accountId).toList()
        ).values().stream().reduce(ZERO_MONEY, BigDecimal::add);
        if (money(currentAum).compareTo(money(targetAum)) != 0) {
            throw StockException.conflict(
                    "The 150000-account preparation never rebases live assets. "
                            + "Complete the price-capital rebase first: current="
                            + money(currentAum) + ", target=" + money(targetAum)
            );
        }
    }

    private void updateSourceHoldingQuantity(
            AutoHoldingMarketRow holding,
            long quantity,
            LocalDateTime now
    ) {
        int updated = jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = ?, updated_at = ?
                 where account_id = ? and symbol = ?
                   and quantity = ? and reserved_quantity = 0
                """,
                quantity,
                now,
                holding.accountId(),
                holding.symbol(),
                holding.quantity()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Auto-participant holding changed during AUM normalization: "
                            + holding.accountId() + "/" + holding.symbol()
            );
        }
    }

    private void mergeCustodyHolding(
            long custodyAccountId,
            AutoHoldingMarketRow source,
            long quantity,
            LocalDateTime now
    ) {
        List<HoldingSource> existing = jdbcClient.sql(
                        """
                        select symbol, quantity, reserved_quantity,
                               average_price
                          from stock_holding
                         where account_id = :accountId and symbol = :symbol
                         for update
                        """
                )
                .param("accountId", custodyAccountId)
                .param("symbol", source.symbol())
                .query((rs, rowNum) -> new HoldingSource(
                        rs.getString("symbol"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity"),
                        rs.getBigDecimal("average_price")
                ))
                .list();
        if (existing.isEmpty()) {
            jdbcTemplate.update(
                    """
                    insert into stock_holding(
                        account_id, symbol, quantity, reserved_quantity,
                        average_price, updated_at
                    ) values (?, ?, ?, 0, ?, ?)
                    """,
                    custodyAccountId,
                    source.symbol(),
                    quantity,
                    source.averagePrice(),
                    now
            );
            return;
        }
        HoldingSource current = existing.getFirst();
        if (current.reservedQuantity() != 0L) {
            throw StockException.conflict(
                    "SYSTEM_CUSTODY holding is reserved: " + source.symbol()
            );
        }
        long nextQuantity = Math.addExact(current.quantity(), quantity);
        BigDecimal nextAveragePrice = money(
                current.averagePrice()
                        .multiply(BigDecimal.valueOf(current.quantity()))
                        .add(source.averagePrice().multiply(
                                BigDecimal.valueOf(quantity)
                        ))
                        .divide(
                                BigDecimal.valueOf(nextQuantity),
                                2,
                                RoundingMode.HALF_UP
                        )
        );
        jdbcTemplate.update(
                """
                update stock_holding
                   set quantity = ?, average_price = ?, updated_at = ?
                 where account_id = ? and symbol = ?
                """,
                nextQuantity,
                nextAveragePrice,
                now,
                custodyAccountId,
                source.symbol()
        );
    }

    private List<BigDecimal> allocateProportionalMoney(
            List<BigDecimal> sourceValues,
            BigDecimal target,
            String namespace
    ) {
        List<BigInteger> weights = sourceValues.stream()
                .map(this::money)
                .map(value -> value.movePointRight(2).toBigIntegerExact())
                .toList();
        BigInteger totalWeight = weights.stream()
                .reduce(BigInteger.ZERO, BigInteger::add);
        if (totalWeight.signum() == 0) {
            return splitAutoMoney(target, sourceValues.size(), namespace);
        }
        BigInteger targetUnits = money(target).movePointRight(2)
                .toBigIntegerExact();
        List<BigInteger> allocations = new ArrayList<>(weights.size());
        List<BigInteger> remainders = new ArrayList<>(weights.size());
        BigInteger allocated = BigInteger.ZERO;
        for (BigInteger weight : weights) {
            BigInteger[] division = targetUnits.multiply(weight)
                    .divideAndRemainder(totalWeight);
            allocations.add(division[0]);
            remainders.add(division[1]);
            allocated = allocated.add(division[0]);
        }
        int residual = targetUnits.subtract(allocated).intValueExact();
        List<Integer> priority = new ArrayList<>();
        for (int index = 0; index < weights.size(); index++) {
            priority.add(index);
        }
        priority.sort(Comparator
                .comparing((Integer index) -> remainders.get(index))
                .reversed()
                .thenComparingInt(Integer::intValue));
        for (int index = 0; index < residual; index++) {
            int targetIndex = priority.get(index);
            allocations.set(
                    targetIndex,
                    allocations.get(targetIndex).add(BigInteger.ONE)
            );
        }
        return allocations.stream()
                .map(units -> new BigDecimal(units, 2))
                .toList();
    }

    private void updatePopulationCapitalContract(
            ActiveContract contract,
            BigDecimal targetAum,
            LocalDateTime now
    ) {
        BigDecimal targetRate = targetAum.divide(
                money(contract.targetMarketCapitalization()),
                8,
                RoundingMode.HALF_UP
        );
        int updated = jdbcTemplate.update(
                """
                update stock_auto_participant_population_contract
                   set target_auto_participant_aum = ?,
                       target_auto_participant_aum_rate = ?,
                       capital_basis = 'EXTERNAL_REFERENCE',
                       updated_at = ?
                 where contract_version = ?
                """,
                targetAum,
                targetRate,
                now,
                contract.contractVersion()
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "Auto-participant population capital contract could not be updated"
            );
        }
    }

    private void expandAutoParticipants(
            List<AutoSource> sources,
            int targetCount,
            LocalDate effectiveBusinessDate,
            String actor,
            LocalDateTime now,
            List<AssetTransferDraft> transfers
    ) {
        List<Integer> groupSizes = autoGroupSizes(sources, targetCount);
        for (int sourceIndex = 0;
             sourceIndex < sources.size();
             sourceIndex++) {
            AutoSource source = sources.get(sourceIndex);
            int groupSize = groupSizes.get(sourceIndex);
            List<BigDecimal> cashAllocations = splitAutoMoney(
                    source.cashBalance(),
                    groupSize,
                    source.userKey() + ":cash"
            );
            List<BigDecimal> recurringAllocations =
                    source.recurringCashAmount() == null
                            ? List.of()
                            : splitAutoMoney(
                                    source.recurringCashAmount(),
                                    groupSize,
                                    source.userKey() + ":recurring-cash"
                            );
            jdbcTemplate.update(
                    """
                    update stock_account
                       set cash_balance = ?, updated_at = ?
                     where id = ?
                       and cash_balance = ?
                    """,
                    cashAllocations.getFirst(),
                    now,
                    source.accountId(),
                    source.cashBalance()
            );
            if (!recurringAllocations.isEmpty()) {
                jdbcTemplate.update(
                        """
                        update stock_auto_participant
                           set recurring_cash_amount = ?, updated_at = ?
                         where user_key = ?
                        """,
                        recurringAllocations.getFirst(),
                        now,
                        source.userKey()
                );
            }
            List<ChildAccount> children = new ArrayList<>();
            for (int childIndex = 1;
                 childIndex < groupSize;
                 childIndex++) {
                String childUserKey = autoChildUserKey(
                        source.accountId(),
                        childIndex + 1
                );
                String childDisplayName = appendSuffix(
                        source.displayName(),
                        " 분할 " + (childIndex + 1),
                        80
                );
                BigDecimal recurringAmount = recurringAllocations.isEmpty()
                        ? null
                        : recurringAllocations.get(childIndex);
                insertAutoParticipant(
                        childUserKey,
                        childDisplayName,
                        source,
                        recurringAmount,
                        now
                );
                long childAccountId = insertAutoAccount(
                        childUserKey,
                        cashAllocations.get(childIndex),
                        now
                );
                children.add(new ChildAccount(
                        childAccountId,
                        childUserKey,
                        cashAllocations.get(childIndex),
                        childIndex
                ));
                cloneAutoPerformanceState(
                        source.accountId(),
                        childAccountId,
                        now
                );
                cloneAutoNewsPerceptions(
                        source.accountId(),
                        childAccountId,
                        now
                );
            }
            transferCash(
                    source.accountId(),
                    children,
                    effectiveBusinessDate,
                    actor,
                    now
            );
            splitFundingBudgets(
                    source.accountId(),
                    children,
                    groupSize,
                    now
            );
            splitHoldings(
                    AUTO_PARTICIPANT,
                    source.accountId(),
                    children,
                    groupSize,
                    effectiveBusinessDate,
                    now,
                    transfers,
                    true
            );
        }
    }

    private void insertAutoParticipant(
            String userKey,
            String displayName,
            AutoSource source,
            BigDecimal recurringAmount,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                insert into stock_auto_participant(
                    user_key, display_name, enabled, profile_type,
                    behavior_seed, recurring_cash_amount,
                    recurring_cash_interval_value,
                    recurring_cash_interval_unit,
                    created_at, updated_at, withdrawn_at
                ) values (?, ?, true, ?, ?, ?, ?, ?, ?, ?, null)
                """,
                userKey,
                displayName,
                source.profileType(),
                DeterministicSeed.fromUtf8(userKey),
                recurringAmount,
                source.recurringCashIntervalValue(),
                source.recurringCashIntervalUnit(),
                now,
                now
        );
    }

    private long insertAutoAccount(
            String userKey,
            BigDecimal cash,
            LocalDateTime now
    ) {
        return insertWithGeneratedKey(
                """
                insert into stock_account(
                    user_key, account_code, status, participant_category,
                    self_trade_group_id, cash_balance, created_at, updated_at
                ) values (?, null, 'ACTIVE', 'AUTO_PARTICIPANT', ?, ?, ?, ?)
                """,
                statement -> {
                    statement.setString(1, userKey);
                    statement.setString(2, "AUTO:" + userKey);
                    statement.setBigDecimal(3, cash);
                    statement.setObject(4, now);
                    statement.setObject(5, now);
                }
        );
    }

    private void cloneAutoPerformanceState(
            long sourceAccountId,
            long childAccountId,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_performance_state(
                    account_id, recent_profitable_trading_days,
                    recent_closed_trading_days,
                    last_seen_business_date, updated_at
                )
                select ?, recent_profitable_trading_days,
                       recent_closed_trading_days,
                       last_seen_business_date, ?
                  from stock_auto_participant_performance_state
                 where account_id = ?
                """,
                childAccountId,
                now,
                sourceAccountId
        );
    }

    private void cloneAutoNewsPerceptions(
            long sourceAccountId,
            long childAccountId,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                insert into stock_auto_participant_news_perception(
                    publication_id, account_id,
                    scheduled_perception_at, perceived_at, state,
                    perceived_pressure, decision_epoch,
                    created_at, updated_at
                )
                select publication_id, ?, scheduled_perception_at,
                       perceived_at, state, perceived_pressure,
                       decision_epoch, ?, ?
                  from stock_auto_participant_news_perception
                 where account_id = ?
                   and state in ('PENDING', 'PERCEIVED')
                """,
                childAccountId,
                now,
                now,
                sourceAccountId
        );
    }

    private void splitFundingBudgets(
            long sourceAccountId,
            List<ChildAccount> children,
            int groupSize,
            LocalDateTime now
    ) {
        List<FundingBudget> budgets = jdbcClient.sql(
                        """
                        select id, budget_type, source_key, source_symbol,
                               corporate_action_id,
                               corporate_action_entitlement_id,
                               granted_amount, available_amount,
                               reserved_amount, spent_amount,
                               expires_business_date, status, created_at
                          from stock_auto_participant_funding_budget
                         where account_id = :accountId
                           and status = 'ACTIVE'
                         order by id
                         for update
                        """
                )
                .param("accountId", sourceAccountId)
                .query((rs, rowNum) -> new FundingBudget(
                        rs.getLong("id"),
                        rs.getString("budget_type"),
                        rs.getString("source_key"),
                        rs.getString("source_symbol"),
                        rs.getObject("corporate_action_id", Long.class),
                        rs.getObject(
                                "corporate_action_entitlement_id",
                                Long.class
                        ),
                        rs.getBigDecimal("granted_amount"),
                        rs.getBigDecimal("available_amount"),
                        rs.getBigDecimal("reserved_amount"),
                        rs.getBigDecimal("spent_amount"),
                        rs.getObject("expires_business_date", LocalDate.class),
                        rs.getString("status"),
                        rs.getObject("created_at", LocalDateTime.class)
                ))
                .list();
        for (FundingBudget budget : budgets) {
            if (budget.reservedAmount().signum() != 0) {
                throw StockException.conflict(
                        "Reserved auto funding budget cannot be split: "
                                + budget.budgetId()
                );
            }
            List<BigDecimal> availableAllocations = splitMoney(
                    budget.availableAmount(),
                    groupSize
            );
            BigDecimal sourceGranted = availableAllocations.getFirst()
                    .add(budget.spentAmount())
                    .setScale(2);
            jdbcTemplate.update(
                    """
                    update stock_auto_participant_funding_budget
                       set granted_amount = ?, available_amount = ?,
                           updated_at = ?
                     where id = ?
                    """,
                    sourceGranted,
                    availableAllocations.getFirst(),
                    now,
                    budget.budgetId()
            );
            for (int index = 0; index < children.size(); index++) {
                BigDecimal childAvailable =
                        availableAllocations.get(index + 1);
                if (childAvailable.signum() == 0) {
                    continue;
                }
                ChildAccount child = children.get(index);
                jdbcTemplate.update(
                        """
                        insert into stock_auto_participant_funding_budget(
                            account_id, budget_type, source_key,
                            source_symbol, corporate_action_id,
                            corporate_action_entitlement_id,
                            granted_amount, available_amount,
                            reserved_amount, spent_amount,
                            expires_business_date, status,
                            created_at, updated_at
                        ) values (?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, ?, ?, ?)
                        """,
                        child.accountId(),
                        budget.budgetType(),
                        budget.sourceKey(),
                        budget.sourceSymbol(),
                        budget.corporateActionId(),
                        budget.corporateActionEntitlementId(),
                        childAvailable,
                        childAvailable,
                        budget.expiresBusinessDate(),
                        budget.status(),
                        budget.createdAt(),
                        now
                );
            }
        }
    }

    private void expandInstitutionPortfolios(
            ActiveContract contract,
            List<InstitutionSource> sources,
            int targetCount,
            LocalDate effectiveBusinessDate,
            String actor,
            String reason,
            LocalDateTime now,
            List<AssetTransferDraft> transfers
    ) {
        int groupSize = targetCount / sources.size();
        LocalDateTime marketOpen = effectiveBusinessDate.atTime(
                marketSessionService.openTime()
        );
        cancelOpenInstitutionPrograms(
                sources.stream().map(InstitutionSource::portfolioId).toList(),
                now
        );
        for (int sourceIndex = 0;
             sourceIndex < sources.size();
             sourceIndex++) {
            InstitutionSource source = sources.get(sourceIndex);
            List<BigDecimal> cashAllocations = splitMoney(
                    source.cashBalance(),
                    groupSize
            );
            List<BigDecimal> buildRates = splitRate(
                    source.buildParticipationRate(),
                    groupSize,
                    6
            );
            List<InstitutionMandate> mandates = lockInstitutionMandates(
                    source.portfolioId()
            );
            if (mandates.isEmpty()) {
                throw StockException.conflict(
                        "Institution portfolio has no mandates: "
                                + source.portfolioCode()
                );
            }
            Map<String, List<BigDecimal>> mandateRates =
                    new LinkedHashMap<>();
            for (InstitutionMandate mandate : mandates) {
                mandateRates.put(
                        mandate.symbol(),
                        splitRate(
                                mandate.dailyParticipationRate(),
                                groupSize,
                                6
                        )
                );
            }

            long targetPolicyVersion = Math.addExact(
                    source.policyVersion(),
                    1L
            );
            LocalDateTime sourceNextDecisionAt = institutionDecisionAt(
                    marketOpen,
                    source.decisionIntervalMinutes(),
                    Math.multiplyExact(sourceIndex, groupSize),
                    targetCount
            );
            jdbcTemplate.update(
                    """
                    update stock_account
                       set cash_balance = ?, updated_at = ?
                     where id = ?
                       and cash_balance = ?
                    """,
                    cashAllocations.getFirst(),
                    now,
                    source.accountId(),
                    source.cashBalance()
            );
            jdbcTemplate.update(
                    """
                    update stock_institution_portfolio
                       set build_participation_rate = ?,
                           next_decision_at = ?, policy_version = ?,
                           updated_at = ?
                     where id = ?
                       and policy_version = ?
                    """,
                    buildRates.getFirst(),
                    sourceNextDecisionAt,
                    targetPolicyVersion,
                    now,
                    source.portfolioId(),
                    source.policyVersion()
            );
            for (InstitutionMandate mandate : mandates) {
                jdbcTemplate.update(
                        """
                        update stock_institution_symbol_mandate
                           set daily_participation_rate = ?, updated_at = ?
                         where id = ?
                        """,
                        mandateRates.get(mandate.symbol()).getFirst(),
                        now,
                        mandate.mandateId()
                );
            }
            retireInstitutionPolicy(source.portfolioCode(), now);
            insertInstitutionPolicy(
                    source,
                    source.portfolioCode(),
                    source.displayName(),
                    targetPolicyVersion,
                    cashAllocations.getFirst(),
                    buildRates.getFirst(),
                    ratesForIndex(mandateRates, 0),
                    effectiveBusinessDate,
                    actor,
                    reason,
                    now
            );
            updateSourceInstitutionCapacityPlan(
                    contract.roleCapacityPlanId(),
                    source,
                    targetPolicyVersion,
                    mandates,
                    mandateRates,
                    now
            );

            List<ChildAccount> children = new ArrayList<>();
            for (int childIndex = 1;
                 childIndex < groupSize;
                 childIndex++) {
                int splitOrdinal = childIndex + 1;
                String portfolioCode = uniqueInstitutionCode(
                        source.portfolioCode(),
                        splitOrdinal,
                        64
                );
                String participantCode = uniqueInstitutionCode(
                        source.participantCode(),
                        splitOrdinal,
                        64
                );
                String accountCode = uniqueInstitutionCode(
                        "INST-" + source.portfolioCode(),
                        splitOrdinal,
                        32
                );
                String userKey = uniqueInstitutionCode(
                        "stock-institution-"
                                + source.portfolioCode()
                                .toLowerCase(Locale.ROOT)
                                .replace('_', '-'),
                        splitOrdinal,
                        64
                ).toLowerCase(Locale.ROOT);
                String displayName = appendSuffix(
                        source.displayName(),
                        " 분할 " + splitOrdinal,
                        120
                );
                String selfTradeGroup = "INSTITUTION:" + portfolioCode;
                long participantId = insertInstitutionParticipant(
                        participantCode,
                        displayName,
                        selfTradeGroup,
                        now
                );
                long accountId = insertInstitutionAccount(
                        userKey,
                        accountCode,
                        selfTradeGroup,
                        cashAllocations.get(childIndex),
                        now
                );
                insertInstitutionParticipantAccount(
                        participantId,
                        accountId,
                        portfolioCode,
                        effectiveBusinessDate,
                        now
                );
                LocalDateTime nextDecisionAt = institutionDecisionAt(
                        marketOpen,
                        source.decisionIntervalMinutes(),
                        Math.addExact(
                                Math.multiplyExact(sourceIndex, groupSize),
                                childIndex
                        ),
                        targetCount
                );
                long portfolioId = cloneInstitutionPortfolio(
                        source,
                        participantId,
                        accountId,
                        portfolioCode,
                        displayName,
                        buildRates.get(childIndex),
                        nextDecisionAt,
                        targetPolicyVersion,
                        now
                );
                Map<String, Long> mandateIds = cloneInstitutionMandates(
                        source.portfolioId(),
                        portfolioId,
                        ratesForIndex(mandateRates, childIndex),
                        now
                );
                insertInstitutionPolicy(
                        source,
                        portfolioCode,
                        displayName,
                        targetPolicyVersion,
                        cashAllocations.get(childIndex),
                        buildRates.get(childIndex),
                        ratesForIndex(mandateRates, childIndex),
                        effectiveBusinessDate,
                        actor,
                        reason,
                        now
                );
                cloneInstitutionCapacityPlan(
                        contract.roleCapacityPlanId(),
                        source,
                        portfolioId,
                        accountId,
                        portfolioCode,
                        targetPolicyVersion,
                        mandateIds,
                        ratesForIndex(mandateRates, childIndex),
                        now
                );
                children.add(new ChildAccount(
                        accountId,
                        userKey,
                        cashAllocations.get(childIndex),
                        childIndex
                ));
            }
            transferCash(
                    source.accountId(),
                    children,
                    effectiveBusinessDate,
                    actor,
                    now
            );
            splitHoldings(
                    INSTITUTIONAL_INVESTOR,
                    source.accountId(),
                    children,
                    groupSize,
                    effectiveBusinessDate,
                    now,
                    transfers,
                    false
            );
        }
    }

    private void cancelOpenInstitutionPrograms(
            List<Long> portfolioIds,
            LocalDateTime now
    ) {
        if (portfolioIds.isEmpty()) {
            return;
        }
        namedParameterJdbcTemplate.update(
                """
                update stock_institution_execution_program
                   set status = 'CANCELLED', completed_at = :now,
                       version = version + 1, updated_at = :now
                 where portfolio_id in (:portfolioIds)
                   and status in ('ACTIVE', 'WAITING_MINIMUM_LOT')
                   and committed_quantity = 0
                """,
                new MapSqlParameterSource()
                        .addValue("portfolioIds", portfolioIds)
                        .addValue("now", now)
        );
    }

    private LocalDateTime institutionDecisionAt(
            LocalDateTime marketOpen,
            int intervalMinutes,
            int ordinal,
            int totalCount
    ) {
        long offsetMinutes = Math.max(
                0L,
                (long) intervalMinutes * ordinal / totalCount
        );
        return marketOpen.plusMinutes(offsetMinutes);
    }

    private List<InstitutionMandate> lockInstitutionMandates(
            long portfolioId
    ) {
        return jdbcClient.sql(
                        """
                        select id, symbol, daily_participation_rate
                          from stock_institution_symbol_mandate
                         where portfolio_id = :portfolioId
                           and enabled = true
                         order by symbol
                         for update
                        """
                )
                .param("portfolioId", portfolioId)
                .query((rs, rowNum) -> new InstitutionMandate(
                        rs.getLong("id"),
                        rs.getString("symbol"),
                        rs.getBigDecimal("daily_participation_rate")
                ))
                .list();
    }

    private long insertInstitutionParticipant(
            String participantCode,
            String displayName,
            String selfTradeGroup,
            LocalDateTime now
    ) {
        return insertWithGeneratedKey(
                """
                insert into stock_market_participant(
                    participant_code, display_name, participant_type,
                    status, self_trade_group_id, created_at, updated_at
                ) values (?, ?, 'INSTITUTIONAL_INVESTOR', 'ACTIVE', ?, ?, ?)
                """,
                statement -> {
                    statement.setString(1, participantCode);
                    statement.setString(2, displayName);
                    statement.setString(3, selfTradeGroup);
                    statement.setObject(4, now);
                    statement.setObject(5, now);
                }
        );
    }

    private long insertInstitutionAccount(
            String userKey,
            String accountCode,
            String selfTradeGroup,
            BigDecimal cash,
            LocalDateTime now
    ) {
        return insertWithGeneratedKey(
                """
                insert into stock_account(
                    user_key, account_code, status, participant_category,
                    self_trade_group_id, cash_balance,
                    created_at, updated_at
                ) values (?, ?, 'ACTIVE', 'INSTITUTIONAL_INVESTOR', ?, ?, ?, ?)
                """,
                statement -> {
                    statement.setString(1, userKey);
                    statement.setString(2, accountCode);
                    statement.setString(3, selfTradeGroup);
                    statement.setBigDecimal(4, cash);
                    statement.setObject(5, now);
                    statement.setObject(6, now);
                }
        );
    }

    private void insertInstitutionParticipantAccount(
            long participantId,
            long accountId,
            String portfolioCode,
            LocalDate effectiveBusinessDate,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                insert into stock_market_participant_account(
                    participant_id, account_id, account_role, desk_code,
                    effective_from, effective_to, status,
                    created_at, updated_at
                ) values (?, ?, 'INSTITUTIONAL_INVESTOR', ?, ?, null,
                          'ACTIVE', ?, ?)
                """,
                participantId,
                accountId,
                "INSTITUTION:" + portfolioCode,
                effectiveBusinessDate,
                now,
                now
        );
    }

    private long cloneInstitutionPortfolio(
            InstitutionSource source,
            long participantId,
            long accountId,
            String portfolioCode,
            String displayName,
            BigDecimal buildParticipationRate,
            LocalDateTime nextDecisionAt,
            long policyVersion,
            LocalDateTime now
    ) {
        return insertWithGeneratedKey(
                """
                insert into stock_institution_portfolio(
                    participant_id, account_id, portfolio_code, display_name,
                    investment_style, execution_mode, status,
                    base_stock_allocation_rate, min_stock_allocation_rate,
                    max_stock_allocation_rate, primary_regime_weight,
                    asset_preference_sensitivity,
                    volatility_sensitivity, entry_threshold_rate,
                    exit_threshold_rate, daily_turnover_limit_rate,
                    max_decision_turnover_rate, decision_interval_minutes,
                    build_horizon_days, build_participation_rate,
                    rebalance_horizon_days,
                    passive_expiry_escalation_count,
                    next_decision_at, policy_version, created_at, updated_at
                )
                select ?, ?, ?, ?, investment_style, execution_mode, status,
                       base_stock_allocation_rate,
                       min_stock_allocation_rate,
                       max_stock_allocation_rate, primary_regime_weight,
                       asset_preference_sensitivity,
                       volatility_sensitivity, entry_threshold_rate,
                       exit_threshold_rate, daily_turnover_limit_rate,
                       max_decision_turnover_rate, decision_interval_minutes,
                       build_horizon_days, ?, rebalance_horizon_days,
                       passive_expiry_escalation_count,
                       ?, ?, ?, ?
                  from stock_institution_portfolio
                 where id = ?
                """,
                statement -> {
                    int index = 1;
                    statement.setLong(index++, participantId);
                    statement.setLong(index++, accountId);
                    statement.setString(index++, portfolioCode);
                    statement.setString(index++, displayName);
                    statement.setBigDecimal(index++, buildParticipationRate);
                    statement.setObject(index++, nextDecisionAt);
                    statement.setLong(index++, policyVersion);
                    statement.setObject(index++, now);
                    statement.setObject(index++, now);
                    statement.setLong(index, source.portfolioId());
                }
        );
    }

    private Map<String, Long> cloneInstitutionMandates(
            long sourcePortfolioId,
            long targetPortfolioId,
            Map<String, BigDecimal> dailyRates,
            LocalDateTime now
    ) {
        List<MandateCloneSource> sources = jdbcClient.sql(
                        """
                        select symbol, base_symbol_weight,
                               min_portfolio_allocation_rate,
                               max_portfolio_allocation_rate,
                               price_pressure_sensitivity,
                               momentum_sensitivity, value_sensitivity,
                               report_sensitivity, reference_daily_volume,
                               enabled
                          from stock_institution_symbol_mandate
                         where portfolio_id = :portfolioId
                         order by symbol
                        """
                )
                .param("portfolioId", sourcePortfolioId)
                .query((rs, rowNum) -> new MandateCloneSource(
                        rs.getString("symbol"),
                        rs.getBigDecimal("base_symbol_weight"),
                        rs.getBigDecimal("min_portfolio_allocation_rate"),
                        rs.getBigDecimal("max_portfolio_allocation_rate"),
                        rs.getBigDecimal("price_pressure_sensitivity"),
                        rs.getBigDecimal("momentum_sensitivity"),
                        rs.getBigDecimal("value_sensitivity"),
                        rs.getBigDecimal("report_sensitivity"),
                        rs.getLong("reference_daily_volume"),
                        rs.getBoolean("enabled")
                ))
                .list();
        Map<String, Long> ids = new LinkedHashMap<>();
        for (MandateCloneSource source : sources) {
            Long mandateId = insertWithGeneratedKey(
                    """
                    insert into stock_institution_symbol_mandate(
                        portfolio_id, symbol, base_symbol_weight,
                        min_portfolio_allocation_rate,
                        max_portfolio_allocation_rate,
                        price_pressure_sensitivity, momentum_sensitivity,
                        value_sensitivity, report_sensitivity,
                        reference_daily_volume, daily_participation_rate,
                        enabled, created_at, updated_at
                    ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    statement -> {
                        int index = 1;
                        statement.setLong(index++, targetPortfolioId);
                        statement.setString(index++, source.symbol());
                        statement.setBigDecimal(
                                index++,
                                source.baseSymbolWeight()
                        );
                        statement.setBigDecimal(
                                index++,
                                source.minPortfolioAllocationRate()
                        );
                        statement.setBigDecimal(
                                index++,
                                source.maxPortfolioAllocationRate()
                        );
                        statement.setBigDecimal(
                                index++,
                                source.pricePressureSensitivity()
                        );
                        statement.setBigDecimal(
                                index++,
                                source.momentumSensitivity()
                        );
                        statement.setBigDecimal(
                                index++,
                                source.valueSensitivity()
                        );
                        statement.setBigDecimal(
                                index++,
                                source.reportSensitivity()
                        );
                        statement.setLong(
                                index++,
                                source.referenceDailyVolume()
                        );
                        statement.setBigDecimal(
                                index++,
                                dailyRates.get(source.symbol())
                        );
                        statement.setBoolean(index++, source.enabled());
                        statement.setObject(index++, now);
                        statement.setObject(index, now);
                    }
            );
            ids.put(source.symbol(), mandateId);
        }
        return Map.copyOf(ids);
    }

    private void retireInstitutionPolicy(
            String portfolioCode,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                update stock_market_policy_version
                   set status = 'RETIRED', updated_at = ?
                 where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                   and scope_key = ?
                   and status = 'ACTIVE'
                """,
                now,
                portfolioCode
        );
    }

    private void insertInstitutionPolicy(
            InstitutionSource source,
            String portfolioCode,
            String displayName,
            long policyVersion,
            BigDecimal cash,
            BigDecimal buildParticipationRate,
            Map<String, BigDecimal> mandateRates,
            LocalDate effectiveBusinessDate,
            String actor,
            String reason,
            LocalDateTime now
    ) {
        String sourceConfig = jdbcClient.sql(
                        """
                        select config_json
                          from stock_market_policy_version
                         where policy_scope = 'INSTITUTIONAL_PORTFOLIO'
                           and scope_key = :scopeKey
                         order by version_no desc
                         limit 1
                        """
                )
                .param("scopeKey", source.portfolioCode())
                .query(String.class)
                .optional()
                .orElse("{}");
        String config = institutionPolicyJson(
                sourceConfig,
                source.portfolioCode(),
                portfolioCode,
                displayName,
                cash,
                buildParticipationRate,
                mandateRates
        );
        jdbcTemplate.update(
                """
                insert into stock_market_policy_version(
                    policy_scope, scope_key, version_no,
                    effective_business_date, status, config_json,
                    change_reason, changed_by, created_at, updated_at
                ) values (
                    'INSTITUTIONAL_PORTFOLIO', ?, ?, ?, 'ACTIVE', ?,
                    ?, ?, ?, ?
                )
                """,
                portfolioCode,
                policyVersion,
                effectiveBusinessDate,
                config,
                reason,
                actor,
                now,
                now
        );
    }

    private String institutionPolicyJson(
            String sourceConfig,
            String sourcePortfolioCode,
            String targetPortfolioCode,
            String displayName,
            BigDecimal cash,
            BigDecimal buildParticipationRate,
            Map<String, BigDecimal> mandateRates
    ) {
        try {
            JsonNode parsed = objectMapper.readTree(sourceConfig);
            ObjectNode root = parsed instanceof ObjectNode objectNode
                    ? objectNode.deepCopy()
                    : objectMapper.createObjectNode();
            root.put("portfolioCode", targetPortfolioCode);
            root.put("displayName", displayName);
            root.put("splitFromPortfolioCode", sourcePortfolioCode);
            root.put("initialCash", cash);
            root.put("buildParticipationRate", buildParticipationRate);
            JsonNode mandates = root.get("mandates");
            if (mandates instanceof ArrayNode arrayNode) {
                for (JsonNode mandate : arrayNode) {
                    if (mandate instanceof ObjectNode mandateObject) {
                        String symbol = mandateObject.path("symbol").asText();
                        BigDecimal rate = mandateRates.get(symbol);
                        if (rate != null) {
                            mandateObject.put(
                                    "dailyParticipationRate",
                                    rate
                            );
                        }
                    }
                }
            }
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                    "Institution policy JSON could not be split",
                    exception
            );
        }
    }

    private void updateSourceInstitutionCapacityPlan(
            long planId,
            InstitutionSource source,
            long targetPolicyVersion,
            List<InstitutionMandate> mandates,
            Map<String, List<BigDecimal>> mandateRates,
            LocalDateTime now
    ) {
        for (InstitutionMandate mandate : mandates) {
            int updated = jdbcTemplate.update(
                    """
                    update stock_scaled_market_institution_capacity_plan
                       set source_policy_version = ?,
                           target_policy_version = ?,
                           source_mandate_id = ?,
                           source_daily_participation_rate = ?,
                           target_daily_participation_rate = ?,
                           created_at = ?
                     where plan_id = ?
                       and portfolio_id = ?
                       and symbol = ?
                    """,
                    source.policyVersion(),
                    targetPolicyVersion,
                    mandate.mandateId(),
                    mandate.dailyParticipationRate(),
                    mandateRates.get(mandate.symbol()).getFirst(),
                    now,
                    planId,
                    source.portfolioId(),
                    mandate.symbol()
            );
            if (updated != 1) {
                throw StockException.conflict(
                        "Pinned institution capacity is missing for "
                                + source.portfolioCode()
                                + "/"
                                + mandate.symbol()
                );
            }
        }
    }

    private void cloneInstitutionCapacityPlan(
            long planId,
            InstitutionSource source,
            long portfolioId,
            long accountId,
            String portfolioCode,
            long targetPolicyVersion,
            Map<String, Long> mandateIds,
            Map<String, BigDecimal> dailyRates,
            LocalDateTime now
    ) {
        for (Map.Entry<String, Long> entry : mandateIds.entrySet()) {
            int inserted = jdbcTemplate.update(
                    """
                    insert into stock_scaled_market_institution_capacity_plan(
                        plan_id, portfolio_id, account_id, portfolio_code,
                        investment_style, source_policy_version,
                        target_policy_version, symbol, source_mandate_id,
                        source_base_symbol_weight,
                        target_base_symbol_weight,
                        source_max_portfolio_allocation_rate,
                        target_max_portfolio_allocation_rate,
                        source_reference_daily_volume,
                        target_reference_daily_volume,
                        source_daily_participation_rate,
                        target_daily_participation_rate,
                        target_min_portfolio_allocation_rate,
                        target_price_pressure_sensitivity,
                        target_momentum_sensitivity,
                        target_value_sensitivity,
                        target_report_sensitivity, created_at
                    )
                    select plan_id, ?, ?, ?, investment_style,
                           ?, ?, symbol, ?,
                           target_base_symbol_weight,
                           target_base_symbol_weight,
                           target_max_portfolio_allocation_rate,
                           target_max_portfolio_allocation_rate,
                           target_reference_daily_volume,
                           target_reference_daily_volume,
                           ?, ?, target_min_portfolio_allocation_rate,
                           target_price_pressure_sensitivity,
                           target_momentum_sensitivity,
                           target_value_sensitivity,
                           target_report_sensitivity, ?
                      from stock_scaled_market_institution_capacity_plan
                     where plan_id = ?
                       and portfolio_id = ?
                       and symbol = ?
                    """,
                    portfolioId,
                    accountId,
                    portfolioCode,
                    source.policyVersion(),
                    targetPolicyVersion,
                    entry.getValue(),
                    dailyRates.get(entry.getKey()),
                    dailyRates.get(entry.getKey()),
                    now,
                    planId,
                    source.portfolioId(),
                    entry.getKey()
            );
            if (inserted != 1) {
                throw StockException.conflict(
                        "Institution capacity clone failed for "
                                + portfolioCode
                                + "/"
                                + entry.getKey()
                );
            }
        }
    }

    private void transferCash(
            long sourceAccountId,
            List<ChildAccount> children,
            LocalDate effectiveBusinessDate,
            String actor,
            LocalDateTime now
    ) {
        BigDecimal transferred = children.stream()
                .map(ChildAccount::cash)
                .reduce(ZERO_MONEY, BigDecimal::add)
                .setScale(2);
        if (transferred.signum() > 0) {
            insertCashFlow(
                    sourceAccountId,
                    "WITHDRAW",
                    transferred,
                    effectiveBusinessDate,
                    actor,
                    now
            );
        }
        for (ChildAccount child : children) {
            if (child.cash().signum() > 0) {
                insertCashFlow(
                        child.accountId(),
                        "DEPOSIT",
                        child.cash(),
                        effectiveBusinessDate,
                        actor,
                        now
                );
            }
        }
    }

    private void insertCashFlow(
            long accountId,
            String flowType,
            BigDecimal amount,
            LocalDate effectiveBusinessDate,
            String actor,
            LocalDateTime now
    ) {
        jdbcTemplate.update(
                """
                insert into stock_account_cash_flow(
                    account_id, flow_type, amount, reason, created_by,
                    corporate_action_id, corporate_action_entitlement_id,
                    effective_business_date, created_at
                ) values (?, ?, ?, ?, ?, null, null, ?, ?)
                """,
                accountId,
                flowType,
                amount,
                MARKET_ROLE_TRANSFER,
                actor,
                effectiveBusinessDate,
                now
        );
    }

    private void splitHoldings(
            String participantCategory,
            long sourceAccountId,
            List<ChildAccount> children,
            int groupSize,
            LocalDate effectiveBusinessDate,
            LocalDateTime now,
            List<AssetTransferDraft> transfers,
            boolean clonePositionState
    ) {
        List<HoldingSource> holdings = jdbcClient.sql(
                        """
                        select symbol, quantity, reserved_quantity,
                               average_price
                          from stock_holding
                         where account_id = :accountId
                         order by symbol
                         for update
                        """
                )
                .param("accountId", sourceAccountId)
                .query((rs, rowNum) -> new HoldingSource(
                        rs.getString("symbol"),
                        rs.getLong("quantity"),
                        rs.getLong("reserved_quantity"),
                        rs.getBigDecimal("average_price")
                ))
                .list();
        for (HoldingSource holding : holdings) {
            if (holding.reservedQuantity() != 0L) {
                throw StockException.conflict(
                        "Reserved holding cannot be split: "
                                + sourceAccountId
                                + "/"
                                + holding.symbol()
                );
            }
            List<Long> allocations = splitQuantity(
                    participantCategory,
                    holding.quantity(),
                    groupSize,
                    sourceAccountId,
                    holding.symbol()
            );
            jdbcTemplate.update(
                    """
                    update stock_holding
                       set quantity = ?, updated_at = ?
                     where account_id = ? and symbol = ?
                    """,
                    allocations.getFirst(),
                    now,
                    sourceAccountId,
                    holding.symbol()
            );
            for (int index = 0; index < children.size(); index++) {
                long quantity = allocations.get(index + 1);
                if (quantity <= 0L) {
                    continue;
                }
                ChildAccount child = children.get(index);
                jdbcTemplate.update(
                        """
                        insert into stock_holding(
                            account_id, symbol, quantity,
                            reserved_quantity, average_price, updated_at
                        ) values (?, ?, ?, 0, ?, ?)
                        """,
                        child.accountId(),
                        holding.symbol(),
                        quantity,
                        holding.averagePrice(),
                        now
                );
                transfers.add(new AssetTransferDraft(
                        participantCategory,
                        sourceAccountId,
                        child.accountId(),
                        holding.symbol(),
                        quantity,
                        holding.averagePrice(),
                        money(
                                holding.averagePrice().multiply(
                                        BigDecimal.valueOf(quantity)
                                )
                        )
                ));
                if (clonePositionState) {
                    cloneAutoPositionState(
                            sourceAccountId,
                            child.accountId(),
                            holding.symbol(),
                            effectiveBusinessDate,
                            holding.averagePrice(),
                            now
                    );
                }
            }
        }
    }

    private void cloneAutoPositionState(
            long sourceAccountId,
            long childAccountId,
            String symbol,
            LocalDate effectiveBusinessDate,
            BigDecimal averagePrice,
            LocalDateTime now
    ) {
        int inserted = jdbcTemplate.update(
                """
                insert into stock_auto_participant_position_state(
                    account_id, symbol, position_opened_business_date,
                    holding_trading_days, average_down_rounds,
                    last_average_down_business_date, peak_close_price,
                    last_seen_business_date, updated_at
                )
                select ?, symbol, position_opened_business_date,
                       holding_trading_days, average_down_rounds,
                       last_average_down_business_date, peak_close_price,
                       last_seen_business_date, ?
                  from stock_auto_participant_position_state
                 where account_id = ? and symbol = ?
                """,
                childAccountId,
                now,
                sourceAccountId,
                symbol
        );
        if (inserted == 0) {
            jdbcTemplate.update(
                    """
                    insert into stock_auto_participant_position_state(
                        account_id, symbol, position_opened_business_date,
                        holding_trading_days, average_down_rounds,
                        last_average_down_business_date, peak_close_price,
                        last_seen_business_date, updated_at
                    ) values (?, ?, ?, 1, 0, null, ?, ?, ?)
                    """,
                    childAccountId,
                    symbol,
                    effectiveBusinessDate,
                    averagePrice,
                    effectiveBusinessDate,
                    now
            );
        }
    }

    private void configureProfileCohorts(
            List<AutoSource> sources,
            long contractVersion,
            LocalDate effectiveBusinessDate,
            BigDecimal manualParticipantAum,
            BigDecimal targetAutoParticipantAum,
            LocalDateTime now
    ) {
        long distinctProfiles = sources.stream()
                .map(AutoSource::profileType)
                .distinct()
                .count();
        if (sources.size() >= EXPECTED_AUTO_PROFILE_COUNT
                && distinctProfiles != EXPECTED_AUTO_PROFILE_COUNT) {
            throw StockException.conflict(
                    "Automatic-program execution accounts must cover all 27 profiles: actual="
                            + distinctProfiles
            );
        }

        List<Long> accountIds = sources.stream().map(AutoSource::accountId).toList();
        Map<Long, BigDecimal> aumByAccount = findAutoAumByAccount(accountIds);
        Map<String, CohortAllocation> cohortAllocations = new LinkedHashMap<>();
        for (AutoSource source : sources) {
            BigDecimal accountAum = aumByAccount.getOrDefault(source.accountId(), ZERO_MONEY);
            cohortAllocations.compute(
                    source.profileType(),
                    (ignored, current) -> current == null
                            ? new CohortAllocation(1, accountAum)
                            : new CohortAllocation(
                                    current.accountCount() + 1,
                                    current.targetAum().add(accountAum)
                            )
            );
        }
        Map<String, Long> representedPopulation = allocateRepresentedPopulation(
                cohortAllocations
        );

        jdbcTemplate.update("update stock_auto_profile_cohort set enabled = false, updated_at = ?", now);
        for (Map.Entry<String, CohortAllocation> entry : cohortAllocations.entrySet()) {
            CohortAllocation allocation = entry.getValue();
            long policyVersion = activeProfilePolicyVersion(entry.getKey());
            jdbcTemplate.update(
                    """
                    insert into stock_auto_profile_cohort(
                        profile_type, represented_population_count,
                        execution_account_count, target_aum,
                        target_partition_count, attention_scale, policy_version,
                        enabled, updated_at
                    ) values (?, ?, ?, ?, ?, ?, ?, true, ?)
                    on duplicate key update
                        represented_population_count = values(represented_population_count),
                        execution_account_count = values(execution_account_count),
                        target_aum = values(target_aum),
                        target_partition_count = values(target_partition_count),
                        attention_scale = values(attention_scale),
                        policy_version = values(policy_version),
                        enabled = true,
                        updated_at = values(updated_at)
                    """,
                    entry.getKey(),
                    representedPopulation.get(entry.getKey()),
                    allocation.accountCount(),
                    money(allocation.targetAum()),
                    recommendedPartitionCount(entry.getKey(), allocation.accountCount()),
                    BigDecimal.valueOf(representedPopulation.get(entry.getKey()))
                            .divide(
                                    BigDecimal.valueOf(allocation.accountCount()),
                                    6,
                                    RoundingMode.HALF_UP
                            ),
                    policyVersion,
                    now
            );
        }

        jdbcTemplate.update(
                """
                insert into stock_auto_profile_population_contract(
                    contract_version, represented_population_count,
                    execution_account_count, target_scaled_household_equity_aum,
                    manual_participant_aum_snapshot,
                    target_auto_participant_aum, model_contract,
                    effective_business_date, created_at, updated_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                on duplicate key update
                    represented_population_count = values(represented_population_count),
                    execution_account_count = values(execution_account_count),
                    target_scaled_household_equity_aum = values(target_scaled_household_equity_aum),
                    manual_participant_aum_snapshot = values(manual_participant_aum_snapshot),
                    target_auto_participant_aum = values(target_auto_participant_aum),
                    model_contract = values(model_contract),
                    effective_business_date = values(effective_business_date),
                    updated_at = values(updated_at)
                """,
                contractVersion,
                REPRESENTED_RETAIL_POPULATION,
                sources.size(),
                money(SCALED_HOUSEHOLD_RESIDENT_EQUITY_AUM),
                money(manualParticipantAum),
                money(targetAutoParticipantAum),
                LEGACY_PROFILE_COHORT_MODEL,
                effectiveBusinessDate,
                now,
                now
        );

        jdbcTemplate.update(
                """
                insert into stock_auto_profile_symbol_config(
                    profile_type, symbol, enabled, intensity, updated_at
                )
                select participant.profile_type,
                       market.symbol,
                       true,
                       5,
                       ?
                  from stock_auto_participant participant
                  join stock_account account
                    on account.user_key = participant.user_key
                   and account.status = 'ACTIVE'
                   and account.participant_category = 'AUTO_PARTICIPANT'
                  cross join stock_auto_market_config market
                 where participant.enabled = true
                   and participant.withdrawn_at is null
                   and market.enabled = true
                 group by participant.profile_type, market.symbol
                on duplicate key update
                    profile_type = values(profile_type)
                """,
                now
        );
    }

    private Map<String, Long> allocateRepresentedPopulation(
            Map<String, CohortAllocation> cohorts
    ) {
        long executionAccounts = cohorts.values().stream()
                .mapToLong(CohortAllocation::accountCount)
                .sum();
        if (executionAccounts <= 0L
                || executionAccounts > REPRESENTED_RETAIL_POPULATION) {
            throw StockException.conflict(
                    "Execution-account population must be between 1 and the represented population"
            );
        }
        Map<String, Long> allocated = new LinkedHashMap<>();
        List<RepresentedPopulationRemainder> remainders = new ArrayList<>();
        long floorTotal = 0L;
        for (Map.Entry<String, CohortAllocation> entry : cohorts.entrySet()) {
            long numerator = Math.multiplyExact(
                    REPRESENTED_RETAIL_POPULATION,
                    entry.getValue().accountCount()
            );
            long floor = numerator / executionAccounts;
            allocated.put(entry.getKey(), floor);
            floorTotal = Math.addExact(floorTotal, floor);
            remainders.add(new RepresentedPopulationRemainder(
                    entry.getKey(),
                    numerator % executionAccounts
            ));
        }
        remainders.sort(Comparator
                .comparingLong(RepresentedPopulationRemainder::remainder)
                .reversed()
                .thenComparing(RepresentedPopulationRemainder::profileType));
        long remaining = REPRESENTED_RETAIL_POPULATION - floorTotal;
        for (int index = 0; index < remaining; index++) {
            RepresentedPopulationRemainder remainder = remainders.get(index);
            allocated.compute(remainder.profileType(), (key, value) -> value + 1L);
        }
        return Map.copyOf(allocated);
    }

    private Map<Long, BigDecimal> findAutoAumByAccount(List<Long> accountIds) {
        if (accountIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, BigDecimal> result = new LinkedHashMap<>();
        for (int start = 0; start < accountIds.size(); start += 500) {
            int end = Math.min(accountIds.size(), start + 500);
            jdbcClient.sql(
                            """
                            select account.id as account_id,
                                   account.cash_balance + coalesce(sum(
                                       holding.quantity * coalesce(price.current_price, holding.average_price)
                                   ), 0) as aum
                              from stock_account account
                              left join stock_holding holding on holding.account_id = account.id
                              left join stock_price price on price.symbol = holding.symbol
                             where account.id in (:accountIds)
                             group by account.id, account.cash_balance
                            """
                    )
                    .param("accountIds", accountIds.subList(start, end))
                    .query((rs, rowNum) -> Map.entry(
                            rs.getLong("account_id"),
                            money(rs.getBigDecimal("aum"))
                    ))
                    .list()
                    .forEach(entry -> result.put(entry.getKey(), entry.getValue()));
        }
        return Map.copyOf(result);
    }

    private int recommendedPartitionCount(String profileType, int accountCount) {
        int targetAccountsPerPartition = switch (profileType) {
            case "SCALPER", "DAY_TRADER", "NOISE_TRADER", "MOMENTUM_FOLLOWER",
                    "FOMO_BUYER", "PANIC_SELLER" -> 32;
            case "SWING_TRADER", "NEWS_REACTIVE", "HERD_FOLLOWER", "OVERCONFIDENT",
                    "CONTRARIAN", "STOP_LOSS_TRADER", "DIP_BUYER", "PROFIT_LOCKER" -> 64;
            default -> 128;
        };
        int maximumPartitions = switch (profileType) {
            case "SCALPER", "DAY_TRADER", "NOISE_TRADER", "MOMENTUM_FOLLOWER",
                    "FOMO_BUYER", "PANIC_SELLER" -> 64;
            case "SWING_TRADER", "NEWS_REACTIVE", "HERD_FOLLOWER", "OVERCONFIDENT",
                    "CONTRARIAN", "STOP_LOSS_TRADER", "DIP_BUYER", "PROFIT_LOCKER" -> 32;
            default -> 8;
        };
        int requiredPartitions = Math.ceilDiv(
                Math.max(1, accountCount),
                targetAccountsPerPartition
        );
        return Math.clamp(requiredPartitions, 1, maximumPartitions);
    }

    private long activeProfilePolicyVersion(String profileType) {
        Long value = jdbcClient.sql(
                        """
                        select max(version_no)
                          from stock_market_policy_version
                         where policy_scope = 'AUTO_PARTICIPANT'
                           and scope_key = :profileType
                           and status = 'ACTIVE'
                        """
                )
                .param("profileType", profileType)
                .query(Long.class)
                .optional()
                .orElse(null);
        return value == null || value <= 0L ? 1L : value;
    }

    private void updatePopulationContract(
            long contractVersion,
            int targetAutoCount,
            LocalDateTime now
    ) {
        int updated = jdbcTemplate.update(
                """
                update stock_auto_participant_population_contract
                   set engine_participant_count = ?,
                       updated_at = ?
                 where contract_version = ?
                """,
                targetAutoCount,
                now,
                contractVersion
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "ACTIVE population contract could not be updated"
            );
        }
    }

    private void updateRoleCapacityHeader(
            long roleCapacityPlanId,
            int targetInstitutionCount
    ) {
        int updated = jdbcTemplate.update(
                """
                update stock_scaled_market_role_capacity_plan
                   set target_institution_portfolio_count = ?,
                       target_institution_mandate_count =
                           ? * target_liquidity_mandate_count
                 where plan_id = ?
                """,
                targetInstitutionCount,
                targetInstitutionCount,
                roleCapacityPlanId
        );
        if (updated != 1) {
            throw StockException.conflict(
                    "ACTIVE role-capacity header could not be updated"
            );
        }
    }

    private void requireFinalReconciliation(
            ScaledMarketPopulationExpansionRequest request,
            long contractVersion,
            BigDecimal targetAutoParticipantAum,
            AssetTotals autoBefore,
            AssetTotals institutionBefore,
            BigDecimal recurringCashBefore,
            BigDecimal institutionBuildParticipationBefore,
            BigDecimal institutionMandateParticipationBefore,
            int mandatesPerInstitution
    ) {
        List<Long> autoAccountIds = activeAutoAccountIds();
        List<Long> institutionAccountIds = activeInstitutionAccountIds();
        AssetTotals autoAfter = totals(autoAccountIds);
        AssetTotals institutionAfter = totals(institutionAccountIds);
        int expectedInstitutionMandateCount = Math.multiplyExact(
                request.targetInstitutionPortfolioCount(),
                mandatesPerInstitution
        );
        boolean matches = activeAutoParticipantCount()
                == request.targetAutoParticipantCount()
                && activeInstitutionPortfolioCount()
                == request.targetInstitutionPortfolioCount()
                && activeInstitutionMandateCount()
                == expectedInstitutionMandateCount
                && autoBefore.equals(autoAfter)
                && institutionBefore.equals(institutionAfter)
                && recurringCashBefore.compareTo(totalRecurringCash()) == 0
                && institutionBuildParticipationBefore.compareTo(
                totalInstitutionBuildParticipation()
        ) == 0
                && institutionMandateParticipationBefore.compareTo(
                totalInstitutionMandateParticipation()
        ) == 0
                && profileCohortContractMatches(
                        contractVersion,
                        request.targetAutoParticipantCount(),
                        targetAutoParticipantAum
                );
        if (!matches) {
            throw new IllegalStateException(
                    "Population expansion did not preserve participant counts, "
                            + "role assets, recurring cash, or institution participation capacity"
            );
        }
    }

    private boolean profileCohortContractMatches(
            long contractVersion,
            int expectedAccountCount,
            BigDecimal expectedTargetAum
    ) {
        Map<String, Object> values = jdbcClient.sql(
                        """
                        select (select count(*) from stock_auto_profile_cohort where enabled = true) as profile_count,
                               (select coalesce(sum(represented_population_count), 0)
                                  from stock_auto_profile_cohort where enabled = true) as represented_population,
                               (select coalesce(sum(execution_account_count), 0)
                                  from stock_auto_profile_cohort where enabled = true) as execution_accounts,
                               (select coalesce(sum(target_aum), 0)
                                  from stock_auto_profile_cohort where enabled = true) as cohort_target_aum,
                               (select count(*)
                                  from stock_auto_profile_population_contract contract
                                 where contract.contract_version = :contractVersion
                                   and contract.represented_population_count = :representedPopulation
                                   and contract.execution_account_count = :executionAccountCount
                                   and contract.target_auto_participant_aum = :targetAutoParticipantAum
                                   and contract.model_contract = :modelContract) as contract_count
                        """
                )
                .param("contractVersion", contractVersion)
                .param("representedPopulation", REPRESENTED_RETAIL_POPULATION)
                .param("executionAccountCount", expectedAccountCount)
                .param("targetAutoParticipantAum", money(expectedTargetAum))
                .param(
                        "modelContract",
                        expectedAccountCount == MAX_AUTO_PARTICIPANTS
                                ? ACTUAL_ACCOUNT_PROFILE_COHORT_MODEL
                                : LEGACY_PROFILE_COHORT_MODEL
                )
                .query()
                .singleRow();
        int profileCount = ((Number) values.get("profile_count")).intValue();
        return profileCount == activeAutoProfileCount()
                && ((Number) values.get("represented_population")).longValue()
                == REPRESENTED_RETAIL_POPULATION
                && ((Number) values.get("execution_accounts")).intValue()
                == expectedAccountCount
                && money((BigDecimal) values.get("cohort_target_aum"))
                        .compareTo(money(expectedTargetAum)) == 0
                && ((Number) values.get("contract_count")).intValue() == 1;
    }

    private int activeAutoParticipantCount() {
        return jdbcClient.sql(
                        """
                        select count(*)
                          from stock_auto_participant participant
                          join stock_account account
                            on account.user_key = participant.user_key
                           and account.status = 'ACTIVE'
                           and account.participant_category =
                               'AUTO_PARTICIPANT'
                         where participant.enabled = true
                           and participant.withdrawn_at is null
                        """
                )
                .query(Integer.class)
                .single();
    }

    private int activeAutoProfileCount() {
        return jdbcClient.sql(
                        """
                        select count(distinct participant.profile_type)
                          from stock_auto_participant participant
                          join stock_account account
                            on account.user_key = participant.user_key
                           and account.status = 'ACTIVE'
                           and account.participant_category = 'AUTO_PARTICIPANT'
                         where participant.enabled = true
                           and participant.withdrawn_at is null
                        """
                )
                .query(Integer.class)
                .single();
    }

    private int activeInstitutionPortfolioCount() {
        return jdbcClient.sql(
                        """
                        select count(*)
                          from stock_institution_portfolio
                         where execution_mode = 'LIVE'
                           and status = 'ACTIVE'
                        """
                )
                .query(Integer.class)
                .single();
    }

    private int activeInstitutionMandateCount() {
        return jdbcClient.sql(
                        """
                        select count(*)
                          from stock_institution_symbol_mandate mandate
                          join stock_institution_portfolio portfolio
                            on portfolio.id = mandate.portfolio_id
                           and portfolio.execution_mode = 'LIVE'
                           and portfolio.status = 'ACTIVE'
                         where mandate.enabled = true
                        """
                )
                .query(Integer.class)
                .single();
    }

    private List<Long> activeInstitutionPortfolioIds() {
        return jdbcClient.sql(
                        """
                        select id
                          from stock_institution_portfolio
                         where execution_mode = 'LIVE'
                           and status = 'ACTIVE'
                         order by id
                        """
                )
                .query(Long.class)
                .list();
    }

    private List<Long> activeAutoAccountIds() {
        return jdbcClient.sql(
                        """
                        select account.id
                          from stock_auto_participant participant
                          join stock_account account
                            on account.user_key = participant.user_key
                           and account.status = 'ACTIVE'
                           and account.participant_category =
                               'AUTO_PARTICIPANT'
                         where participant.enabled = true
                           and participant.withdrawn_at is null
                         order by account.id
                        """
                )
                .query(Long.class)
                .list();
    }

    private List<Long> activeInstitutionAccountIds() {
        return jdbcClient.sql(
                        """
                        select account_id
                          from stock_institution_portfolio
                         where execution_mode = 'LIVE'
                           and status = 'ACTIVE'
                         order by account_id
                        """
                )
                .query(Long.class)
                .list();
    }

    private BigDecimal totalRecurringCash() {
        return money(jdbcClient.sql(
                        """
                        select coalesce(sum(recurring_cash_amount), 0)
                          from stock_auto_participant
                         where enabled = true and withdrawn_at is null
                        """
                )
                .query(BigDecimal.class)
                .single());
    }

    private BigDecimal totalInstitutionBuildParticipation() {
        return rate(jdbcClient.sql(
                        """
                        select coalesce(sum(build_participation_rate), 0)
                          from stock_institution_portfolio
                         where execution_mode = 'LIVE' and status = 'ACTIVE'
                        """
                )
                .query(BigDecimal.class)
                .single());
    }

    private BigDecimal totalInstitutionMandateParticipation() {
        return rate(jdbcClient.sql(
                        """
                        select coalesce(sum(mandate.daily_participation_rate), 0)
                          from stock_institution_symbol_mandate mandate
                          join stock_institution_portfolio portfolio
                            on portfolio.id = mandate.portfolio_id
                           and portfolio.execution_mode = 'LIVE'
                           and portfolio.status = 'ACTIVE'
                         where mandate.enabled = true
                        """
                )
                .query(BigDecimal.class)
                .single());
    }

    private long insertExpansion(
            long contractVersion,
            int sourceAutoCount,
            int targetAutoCount,
            int sourceInstitutionCount,
            int targetInstitutionCount,
            BigDecimal targetAutoParticipantAum,
            AssetTotals auto,
            AssetTotals institution,
            LocalDate effectiveBusinessDate,
            String reason,
            String actor,
            LocalDateTime now
    ) {
        return insertWithGeneratedKey(
                """
                insert into stock_market_population_expansion(
                    contract_version,
                    source_auto_participant_count,
                    target_auto_participant_count,
                    source_institution_portfolio_count,
                    target_institution_portfolio_count,
                    target_auto_participant_aum,
                    auto_cash_amount, auto_holding_quantity,
                    auto_holding_cost_amount,
                    institution_cash_amount,
                    institution_holding_quantity,
                    institution_holding_cost_amount,
                    effective_business_date, status, source_work_count,
                    completed_source_work_count, failure_message, change_reason,
                    created_by, created_at, completed_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'COMPLETED', 0, 0, null,
                    ?, ?, ?, ?
                )
                """,
                statement -> {
                    int index = 1;
                    statement.setLong(index++, contractVersion);
                    statement.setInt(index++, sourceAutoCount);
                    statement.setInt(index++, targetAutoCount);
                    statement.setInt(index++, sourceInstitutionCount);
                    statement.setInt(index++, targetInstitutionCount);
                    statement.setBigDecimal(index++, money(targetAutoParticipantAum));
                    statement.setBigDecimal(index++, auto.cash());
                    statement.setLong(index++, auto.holdingQuantity());
                    statement.setBigDecimal(index++, auto.holdingCost());
                    statement.setBigDecimal(index++, institution.cash());
                    statement.setLong(
                            index++,
                            institution.holdingQuantity()
                    );
                    statement.setBigDecimal(
                            index++,
                            institution.holdingCost()
                    );
                    statement.setObject(index++, effectiveBusinessDate);
                    statement.setString(index++, reason);
                    statement.setString(index++, actor);
                    statement.setObject(index++, now);
                    statement.setObject(index, now);
                }
        );
    }

    private long insertPreparedExpansion(
            long contractVersion,
            int sourceAutoCount,
            int targetAutoCount,
            int sourceInstitutionCount,
            int targetInstitutionCount,
            BigDecimal targetAutoParticipantAum,
            AssetTotals auto,
            AssetTotals institution,
            LocalDate effectiveBusinessDate,
            String reason,
            String actor,
            LocalDateTime now
    ) {
        return insertWithGeneratedKey(
                """
                insert into stock_market_population_expansion(
                    contract_version,
                    source_auto_participant_count,
                    target_auto_participant_count,
                    source_institution_portfolio_count,
                    target_institution_portfolio_count,
                    target_auto_participant_aum,
                    auto_cash_amount, auto_holding_quantity,
                    auto_holding_cost_amount,
                    institution_cash_amount,
                    institution_holding_quantity,
                    institution_holding_cost_amount,
                    effective_business_date, status, source_work_count,
                    completed_source_work_count, failure_message, change_reason,
                    created_by, created_at, completed_at
                ) values (
                    ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PREPARING', ?, 0,
                    null, ?, ?, ?, null
                )
                """,
                statement -> {
                    int index = 1;
                    statement.setLong(index++, contractVersion);
                    statement.setInt(index++, sourceAutoCount);
                    statement.setInt(index++, targetAutoCount);
                    statement.setInt(index++, sourceInstitutionCount);
                    statement.setInt(index++, targetInstitutionCount);
                    statement.setBigDecimal(index++, money(targetAutoParticipantAum));
                    statement.setBigDecimal(index++, auto.cash());
                    statement.setLong(index++, auto.holdingQuantity());
                    statement.setBigDecimal(index++, auto.holdingCost());
                    statement.setBigDecimal(index++, institution.cash());
                    statement.setLong(index++, institution.holdingQuantity());
                    statement.setBigDecimal(index++, institution.holdingCost());
                    statement.setObject(index++, effectiveBusinessDate);
                    statement.setInt(index++, Math.subtractExact(targetAutoCount, sourceAutoCount));
                    statement.setString(index++, reason);
                    statement.setString(index++, actor);
                    statement.setObject(index, now);
                }
        );
    }

    private void insertPopulationExpansionWork(
            long expansionId,
            List<AutoSource> sources,
            int targetCount,
            LocalDateTime now
    ) {
        List<Integer> groupSizes = autoGroupSizes(sources, targetCount);
        jdbcTemplate.batchUpdate(
                """
                insert into stock_market_population_expansion_work(
                    expansion_id, source_account_id, source_user_key,
                    profile_type, target_group_size, generated_child_count,
                    source_cash_amount, source_recurring_cash_amount,
                    recurring_cash_interval_value,
                    recurring_cash_interval_unit, status, failure_message,
                    updated_at
                ) values (?, ?, ?, ?, ?, 0, ?, ?, ?, ?, 'PREPARING', null, ?)
                """,
                new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement statement, int index)
                            throws SQLException {
                        AutoSource source = sources.get(index);
                        statement.setLong(1, expansionId);
                        statement.setLong(2, source.accountId());
                        statement.setString(3, source.userKey());
                        statement.setString(4, source.profileType());
                        statement.setInt(5, groupSizes.get(index));
                        statement.setBigDecimal(6, money(source.cashBalance()));
                        statement.setBigDecimal(7, source.recurringCashAmount());
                        statement.setBigDecimal(8, source.recurringCashIntervalValue());
                        statement.setString(9, source.recurringCashIntervalUnit());
                        statement.setObject(10, now);
                    }

                    @Override
                    public int getBatchSize() {
                        return sources.size();
                    }
                }
        );
    }

    private void snapshotPopulationExpansionHoldings(
            long expansionId,
            List<AutoSource> sources
    ) {
        List<Long> accountIds = sources.stream()
                .map(AutoSource::accountId)
                .toList();
        if (accountIds.isEmpty()) {
            return;
        }
        int inserted = namedParameterJdbcTemplate.update(
                """
                insert into stock_market_population_expansion_holding(
                    expansion_id, source_account_id, symbol, quantity,
                    reserved_quantity, average_price
                )
                select :expansionId, holding.account_id, holding.symbol,
                       holding.quantity, holding.reserved_quantity,
                       holding.average_price
                  from stock_holding holding
                 where holding.account_id in (:accountIds)
                """,
                new MapSqlParameterSource()
                        .addValue("expansionId", expansionId)
                        .addValue("accountIds", accountIds)
        );
        long expected = jdbcClient.sql(
                        """
                        select count(*)
                          from stock_holding
                         where account_id in (:accountIds)
                        """
                )
                .param("accountIds", accountIds)
                .query(Long.class)
                .single();
        if (inserted != expected) {
            throw new IllegalStateException(
                    "Population holding snapshot mismatch: expected="
                            + expected + ", actual=" + inserted
            );
        }
    }

    private void insertAssetTransfers(
            long expansionId,
            List<AssetTransferDraft> transfers,
            LocalDate effectiveBusinessDate,
            LocalDateTime now
    ) {
        if (transfers.isEmpty()) {
            return;
        }
        transfers.forEach(this::validateAssetTransfer);
        jdbcTemplate.batchUpdate(
                """
                insert into stock_account_asset_transfer(
                    expansion_id, participant_category,
                    source_account_id, target_account_id, symbol,
                    quantity, average_price, transfer_amount,
                    effective_business_date, created_at
                ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                transfers,
                500,
                (statement, transfer) -> {
                    int index = 1;
                    statement.setLong(index++, expansionId);
                    statement.setString(
                            index++,
                            transfer.participantCategory()
                    );
                    statement.setLong(index++, transfer.sourceAccountId());
                    statement.setLong(index++, transfer.targetAccountId());
                    statement.setString(index++, transfer.symbol());
                    statement.setLong(index++, transfer.quantity());
                    statement.setBigDecimal(index++, transfer.averagePrice());
                    statement.setBigDecimal(index++, transfer.transferAmount());
                    statement.setObject(index++, effectiveBusinessDate);
                    statement.setObject(index, now);
                }
        );
    }

    private void validateAssetTransfer(AssetTransferDraft transfer) {
        if (!AUTO_PARTICIPANT.equals(transfer.participantCategory())
                && !INSTITUTIONAL_INVESTOR.equals(
                transfer.participantCategory()
        )) {
            throw new IllegalStateException(
                    "Unsupported asset-transfer participant category"
            );
        }
        if (transfer.sourceAccountId() <= 0
                || transfer.targetAccountId() <= 0
                || transfer.sourceAccountId() == transfer.targetAccountId()) {
            throw new IllegalStateException(
                    "Asset transfer requires distinct persisted accounts"
            );
        }
        if (transfer.symbol() == null || transfer.symbol().isBlank()
                || transfer.quantity() <= 0
                || transfer.averagePrice() == null
                || transfer.averagePrice().signum() <= 0
                || transfer.transferAmount() == null
                || transfer.transferAmount().signum() <= 0) {
            throw new IllegalStateException(
                    "Asset transfer requires positive holding values"
            );
        }
        BigDecimal expectedAmount = money(
                transfer.averagePrice().multiply(
                        BigDecimal.valueOf(transfer.quantity())
                )
        );
        if (expectedAmount.compareTo(money(transfer.transferAmount())) != 0) {
            throw new IllegalStateException(
                    "Asset transfer amount does not match quantity and price"
            );
        }
    }

    private List<Integer> autoGroupSizes(
            List<AutoSource> sources,
            int targetCount
    ) {
        int sourceCount = sources.size();
        int base = targetCount / sourceCount;
        int residual = targetCount % sourceCount;
        List<Integer> result = new ArrayList<>(
                java.util.Collections.nCopies(sourceCount, base)
        );
        if (residual == 0) {
            return List.copyOf(result);
        }

        Map<String, List<Integer>> indexesByProfile = new LinkedHashMap<>();
        for (int index = 0; index < sources.size(); index++) {
            indexesByProfile.computeIfAbsent(
                    sources.get(index).profileType(),
                    ignored -> new ArrayList<>()
            ).add(index);
        }
        Map<String, Integer> extrasByProfile = new LinkedHashMap<>();
        List<ProfileRemainder> remainders = new ArrayList<>();
        int allocated = 0;
        for (Map.Entry<String, List<Integer>> entry
                : indexesByProfile.entrySet()) {
            int numerator = Math.multiplyExact(
                    residual,
                    entry.getValue().size()
            );
            int extras = numerator / sourceCount;
            extrasByProfile.put(entry.getKey(), extras);
            allocated += extras;
            remainders.add(new ProfileRemainder(
                    entry.getKey(),
                    numerator % sourceCount
            ));
        }
        remainders.sort(
                Comparator.comparingInt(ProfileRemainder::remainder)
                        .reversed()
                        .thenComparing(ProfileRemainder::profileType)
        );
        for (int index = 0; index < residual - allocated; index++) {
            String profile = remainders.get(index).profileType();
            extrasByProfile.compute(
                    profile,
                    (ignored, current) -> current + 1
            );
        }
        for (Map.Entry<String, List<Integer>> entry
                : indexesByProfile.entrySet()) {
            List<Integer> indexes = new ArrayList<>(entry.getValue());
            indexes.sort((left, right) -> Long.compareUnsigned(
                    DeterministicSeed.fromUtf8(
                            sources.get(left).userKey()
                                    + ":population-split"
                    ),
                    DeterministicSeed.fromUtf8(
                            sources.get(right).userKey()
                                    + ":population-split"
                    )
            ));
            int profileExtras = extrasByProfile.get(entry.getKey());
            for (int index = 0; index < profileExtras; index++) {
                int sourceIndex = indexes.get(index);
                result.set(sourceIndex, result.get(sourceIndex) + 1);
            }
        }
        return List.copyOf(result);
    }

    private List<BigDecimal> splitMoney(BigDecimal value, int count) {
        BigDecimal normalized = money(value);
        BigInteger cents = normalized.movePointRight(2).toBigIntegerExact();
        BigInteger[] division = cents.divideAndRemainder(
                BigInteger.valueOf(count)
        );
        List<BigDecimal> result = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            BigInteger allocation = division[0].add(
                    index < division[1].intValueExact()
                            ? BigInteger.ONE
                            : BigInteger.ZERO
            );
            result.add(new BigDecimal(allocation, 2));
        }
        return List.copyOf(result);
    }

    private List<BigDecimal> splitAutoMoney(
            BigDecimal value,
            int count,
            String namespace
    ) {
        BigInteger cents = money(value).movePointRight(2).toBigIntegerExact();
        return splitWeightedUnits(cents, count, namespace).stream()
                .map(units -> new BigDecimal(units, 2))
                .toList();
    }

    private List<Long> splitQuantity(
            String participantCategory,
            long value,
            int count,
            long sourceAccountId,
            String symbol
    ) {
        if (AUTO_PARTICIPANT.equals(participantCategory)) {
            return splitWeightedUnits(
                    BigInteger.valueOf(value),
                    count,
                    sourceAccountId + ":holding:" + symbol
            ).stream().map(BigInteger::longValueExact).toList();
        }
        long base = value / count;
        long residual = value % count;
        List<Long> result = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            result.add(base + (index < residual ? 1L : 0L));
        }
        return List.copyOf(result);
    }

    private List<BigInteger> splitWeightedUnits(
            BigInteger value,
            int count,
            String namespace
    ) {
        if (value == null || value.signum() < 0 || count <= 0) {
            throw new IllegalArgumentException(
                    "Weighted asset allocation requires non-negative units and a positive count"
            );
        }
        if (value.signum() == 0) {
            return List.copyOf(java.util.Collections.nCopies(
                    count,
                    BigInteger.ZERO
            ));
        }
        List<BigInteger> weights = new ArrayList<>(count);
        BigInteger totalWeight = BigInteger.ZERO;
        for (int index = 0; index < count; index++) {
            long seed = DeterministicSeed.fromUtf8(
                    namespace + ":weight:" + index
            );
            long weight = 1_000L + Long.remainderUnsigned(seed, 9_001L);
            BigInteger normalizedWeight = BigInteger.valueOf(weight);
            weights.add(normalizedWeight);
            totalWeight = totalWeight.add(normalizedWeight);
        }

        List<BigInteger> allocations = new ArrayList<>(count);
        List<BigInteger> remainders = new ArrayList<>(count);
        BigInteger allocated = BigInteger.ZERO;
        for (BigInteger weight : weights) {
            BigInteger[] division = value.multiply(weight)
                    .divideAndRemainder(totalWeight);
            allocations.add(division[0]);
            remainders.add(division[1]);
            allocated = allocated.add(division[0]);
        }

        int residual = value.subtract(allocated).intValueExact();
        List<Integer> priority = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            priority.add(index);
        }
        priority.sort((left, right) -> {
            int remainderOrder = remainders.get(right)
                    .compareTo(remainders.get(left));
            if (remainderOrder != 0) {
                return remainderOrder;
            }
            long leftSeed = DeterministicSeed.fromUtf8(
                    namespace + ":remainder:" + left
            );
            long rightSeed = DeterministicSeed.fromUtf8(
                    namespace + ":remainder:" + right
            );
            return Long.compareUnsigned(leftSeed, rightSeed);
        });
        for (int index = 0; index < residual; index++) {
            int allocationIndex = priority.get(index);
            allocations.set(
                    allocationIndex,
                    allocations.get(allocationIndex).add(BigInteger.ONE)
            );
        }
        return List.copyOf(allocations);
    }

    private List<BigDecimal> splitRate(
            BigDecimal value,
            int count,
            int scale
    ) {
        BigDecimal normalized = value.setScale(scale, RoundingMode.UNNECESSARY);
        BigInteger units = normalized.movePointRight(scale)
                .toBigIntegerExact();
        BigInteger[] division = units.divideAndRemainder(
                BigInteger.valueOf(count)
        );
        List<BigDecimal> result = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            BigInteger allocation = division[0].add(
                    index < division[1].intValueExact()
                            ? BigInteger.ONE
                            : BigInteger.ZERO
            );
            result.add(new BigDecimal(allocation, scale));
        }
        if (result.stream().anyMatch(rate -> rate.signum() <= 0)) {
            throw StockException.conflict(
                    "Institution participation rate is too small to split"
            );
        }
        return List.copyOf(result);
    }

    private Map<String, BigDecimal> ratesForIndex(
            Map<String, List<BigDecimal>> rates,
            int index
    ) {
        return rates.entrySet().stream().collect(Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> entry.getValue().get(index)
        ));
    }

    private String autoChildUserKey(long sourceAccountId, int ordinal) {
        return "stock-auto-split-" + sourceAccountId + "-" + ordinal;
    }

    private String uniqueInstitutionCode(
            String source,
            int ordinal,
            int maxLength
    ) {
        String suffix = "_S" + ordinal;
        return trimToLength(source, maxLength - suffix.length()) + suffix;
    }

    private String appendSuffix(
            String source,
            String suffix,
            int maxLength
    ) {
        return trimToLength(source, maxLength - suffix.length()) + suffix;
    }

    private String trimToLength(String value, int maxLength) {
        String normalized = value == null ? "" : value.trim();
        return normalized.length() <= maxLength
                ? normalized
                : normalized.substring(0, maxLength);
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value)
                .setScale(2, RoundingMode.UNNECESSARY);
    }

    private BigDecimal rate(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value)
                .setScale(6, RoundingMode.UNNECESSARY);
    }

    private long insertWithGeneratedKey(
            String sql,
            StatementBinder binder
    ) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        int inserted = jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(
                    sql,
                    Statement.RETURN_GENERATED_KEYS
            );
            binder.bind(statement);
            return statement;
        }, keyHolder);
        if (inserted != 1 || keyHolder.getKey() == null) {
            throw new IllegalStateException(
                    "Population expansion insert did not return one id"
            );
        }
        return keyHolder.getKey().longValue();
    }

    @FunctionalInterface
    private interface StatementBinder {
        void bind(PreparedStatement statement) throws java.sql.SQLException;
    }

    private record ActiveContract(
            long contractVersion,
            long roleCapacityPlanId,
            BigDecimal targetMarketCapitalization
    ) {
    }

    private record CustodyAccount(
            long accountId,
            BigDecimal cashBalance
    ) {
    }

    private record RoleCapacityHeader(
            int liquidityMandateCount,
            int institutionPortfolioCount,
            int institutionMandateCount
    ) {
    }

    private record AutoSource(
            String userKey,
            String displayName,
            String profileType,
            Long behaviorSeed,
            BigDecimal recurringCashAmount,
            BigDecimal recurringCashIntervalValue,
            String recurringCashIntervalUnit,
            long accountId,
            BigDecimal cashBalance
    ) {
    }

    private record InstitutionSource(
            long portfolioId,
            long participantId,
            long accountId,
            String portfolioCode,
            String displayName,
            String investmentStyle,
            LocalDateTime nextDecisionAt,
            int decisionIntervalMinutes,
            long policyVersion,
            BigDecimal buildParticipationRate,
            String participantCode,
            String participantName,
            BigDecimal cashBalance
    ) {
    }

    private record InstitutionMandate(
            long mandateId,
            String symbol,
            BigDecimal dailyParticipationRate
    ) {
    }

    private record MandateCloneSource(
            String symbol,
            BigDecimal baseSymbolWeight,
            BigDecimal minPortfolioAllocationRate,
            BigDecimal maxPortfolioAllocationRate,
            BigDecimal pricePressureSensitivity,
            BigDecimal momentumSensitivity,
            BigDecimal valueSensitivity,
            BigDecimal reportSensitivity,
            long referenceDailyVolume,
            boolean enabled
    ) {
    }

    private record ChildAccount(
            long accountId,
            String userKey,
            BigDecimal cash,
            int allocationIndex
    ) {
    }

    private record HoldingSource(
            String symbol,
            long quantity,
            long reservedQuantity,
            BigDecimal averagePrice
    ) {
    }

    private record AutoHoldingMarketRow(
            long accountId,
            String symbol,
            long quantity,
            long reservedQuantity,
            BigDecimal averagePrice,
            BigDecimal currentPrice
    ) {
        private BigDecimal marketValue() {
            return currentPrice.multiply(BigDecimal.valueOf(quantity));
        }
    }

    private record FundingBudget(
            long budgetId,
            String budgetType,
            String sourceKey,
            String sourceSymbol,
            Long corporateActionId,
            Long corporateActionEntitlementId,
            BigDecimal grantedAmount,
            BigDecimal availableAmount,
            BigDecimal reservedAmount,
            BigDecimal spentAmount,
            LocalDate expiresBusinessDate,
            String status,
            LocalDateTime createdAt
    ) {
    }

    private record AssetTotals(
            BigDecimal cash,
            long holdingQuantity,
            BigDecimal holdingCost
    ) {
    }

    private record AssetTransferDraft(
            String participantCategory,
            long sourceAccountId,
            long targetAccountId,
            String symbol,
            long quantity,
            BigDecimal averagePrice,
            BigDecimal transferAmount
    ) {
    }

    private record ProfileRemainder(
            String profileType,
            int remainder
    ) {
    }

    private record CohortAllocation(
            int accountCount,
            BigDecimal targetAum
    ) {
    }

    private record RepresentedPopulationRemainder(
            String profileType,
            long remainder
    ) {
    }
}
