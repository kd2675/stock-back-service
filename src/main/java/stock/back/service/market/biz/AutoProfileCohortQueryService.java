package stock.back.service.market.biz;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import stock.back.service.market.vo.AutoProfileCohortResponse;
import stock.back.service.market.vo.AutoProfilePopulationContractResponse;

@Service
public class AutoProfileCohortQueryService {

    private final JdbcClient jdbcClient;

    public AutoProfileCohortQueryService(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Transactional(readOnly = true, transactionManager = "pubJdbcTransactionManager")
    public List<AutoProfileCohortResponse> getCohorts() {
        return jdbcClient.sql(
                        """
                        with account_summary as (
                            select participant.profile_type,
                                   count(*) as active_account_count,
                                   sum(account.cash_balance) as cash_amount
                              from stock_auto_participant participant
                              join stock_account account
                                on account.user_key = participant.user_key
                               and account.status = 'ACTIVE'
                               and account.participant_category = 'AUTO_PARTICIPANT'
                             where participant.enabled = true
                               and participant.withdrawn_at is null
                             group by participant.profile_type
                        ), holding_summary as (
                            select participant.profile_type,
                                   sum(holding.quantity * coalesce(
                                       price.current_price, holding.average_price, 0
                                   )) as holding_market_value
                              from stock_auto_participant participant
                              join stock_account account
                                on account.user_key = participant.user_key
                               and account.status = 'ACTIVE'
                               and account.participant_category = 'AUTO_PARTICIPANT'
                              join stock_holding holding on holding.account_id = account.id
                              left join stock_price price on price.symbol = holding.symbol
                             where participant.enabled = true
                               and participant.withdrawn_at is null
                             group by participant.profile_type
                        )
                        select cohort.profile_type,
                               cohort.represented_population_count,
                               cohort.execution_account_count,
                               cohort.target_aum,
                               cohort.target_partition_count,
                               cohort.attention_scale,
                               cohort.policy_version,
                               coalesce(account.active_account_count, 0) as active_account_count,
                               coalesce(account.cash_amount, 0) as cash_amount,
                               coalesce(holding.holding_market_value, 0) as holding_market_value,
                               coalesce(account.cash_amount, 0)
                                   + coalesce(holding.holding_market_value, 0) as actual_aum,
                               runtime.last_evaluated_at,
                               runtime.last_order_at,
                               runtime.last_router_evaluated_at,
                               runtime.last_selected_at,
                               runtime.last_activation_score,
                               runtime.last_activation_reason,
                               runtime.last_market_fingerprint,
                               coalesce(runtime.activation_count, 0) as activation_count,
                               cohort.enabled,
                               cohort.updated_at
                          from stock_auto_profile_cohort cohort
                          left join account_summary account on account.profile_type = cohort.profile_type
                          left join holding_summary holding on holding.profile_type = cohort.profile_type
                          left join stock_auto_profile_runtime_state runtime
                            on runtime.profile_type = cohort.profile_type
                         order by cohort.profile_type
                        """
                )
                .query((rs, rowNum) -> new AutoProfileCohortResponse(
                        rs.getString("profile_type"),
                        rs.getLong("represented_population_count"),
                        rs.getInt("execution_account_count"),
                        money(rs.getBigDecimal("target_aum")),
                        rs.getInt("target_partition_count"),
                        rs.getBigDecimal("attention_scale"),
                        rs.getLong("policy_version"),
                        rs.getLong("active_account_count"),
                        money(rs.getBigDecimal("cash_amount")),
                        money(rs.getBigDecimal("holding_market_value")),
                        money(rs.getBigDecimal("actual_aum")),
                        rs.getObject("last_evaluated_at", java.time.LocalDateTime.class),
                        rs.getObject("last_order_at", java.time.LocalDateTime.class),
                        rs.getObject("last_router_evaluated_at", java.time.LocalDateTime.class),
                        rs.getObject("last_selected_at", java.time.LocalDateTime.class),
                        rs.getBigDecimal("last_activation_score"),
                        rs.getString("last_activation_reason"),
                        rs.getString("last_market_fingerprint"),
                        rs.getLong("activation_count"),
                        rs.getBoolean("enabled"),
                        rs.getObject("updated_at", java.time.LocalDateTime.class)
                ))
                .list();
    }

    @Transactional(readOnly = true, transactionManager = "pubJdbcTransactionManager")
    public AutoProfilePopulationContractResponse getActivePopulationContract() {
        return jdbcClient.sql(
                        """
                        select profile_contract.contract_version,
                               profile_contract.represented_population_count,
                               profile_contract.execution_account_count,
                               profile_contract.target_scaled_household_equity_aum,
                               profile_contract.manual_participant_aum_snapshot,
                               profile_contract.target_auto_participant_aum,
                               profile_contract.model_contract,
                               profile_contract.effective_business_date,
                               profile_contract.updated_at
                          from stock_scaled_market_contract market_contract
                          join stock_auto_profile_population_contract profile_contract
                            on profile_contract.contract_version = market_contract.contract_version
                         where market_contract.status = 'ACTIVE'
                        """
                )
                .query((rs, rowNum) -> new AutoProfilePopulationContractResponse(
                        rs.getLong("contract_version"),
                        rs.getLong("represented_population_count"),
                        rs.getInt("execution_account_count"),
                        money(rs.getBigDecimal("target_scaled_household_equity_aum")),
                        money(rs.getBigDecimal("manual_participant_aum_snapshot")),
                        money(rs.getBigDecimal("target_auto_participant_aum")),
                        rs.getString("model_contract"),
                        rs.getObject("effective_business_date", java.time.LocalDate.class),
                        rs.getObject("updated_at", java.time.LocalDateTime.class)
                ))
                .optional()
                .orElseThrow(() -> new IllegalStateException(
                        "Exactly one active automatic-profile population contract is required"
                ));
    }

    private BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value)
                .setScale(2, RoundingMode.HALF_UP);
    }
}
