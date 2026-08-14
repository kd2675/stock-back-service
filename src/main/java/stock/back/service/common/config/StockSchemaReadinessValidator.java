package stock.back.service.common.config;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.sql.DataSource;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Component;

import stock.back.service.database.entity.AutoParticipantProfileType;

@Component
@ConditionalOnProperty(
        name = "stock.schema-readiness.enabled",
        havingValue = "true",
        matchIfMissing = true
)
@Slf4j
public class StockSchemaReadinessValidator implements SmartInitializingSingleton {

    static final String MYSQL_ENFORCED_CHECK_CLAUSES_SQL = """
            select check_constraint.constraint_name,
                   check_constraint.check_clause
              from information_schema.check_constraints check_constraint
              join information_schema.table_constraints table_constraint
                on table_constraint.constraint_schema = check_constraint.constraint_schema
               and table_constraint.constraint_name = check_constraint.constraint_name
               and table_constraint.constraint_type = 'CHECK'
               and table_constraint.enforced = 'YES'
             where check_constraint.constraint_schema = database()
            """;

    private static final Pattern CHECK_LITERAL_PATTERN =
            Pattern.compile("'((?:''|[^'])*)'");
    private static final Set<String> AUTO_PARTICIPANT_PROFILE_CHECK_TOKENS =
            Arrays.stream(AutoParticipantProfileType.values())
                    .map(profileType -> profileType.name().toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet());
    private static final Map<String, Set<String>> FORBIDDEN_LEGACY_COLUMNS = Map.of(
            "stock_auto_participant", Set.of("behavior_evaluation_mode", "behavior_model_version"),
            "stock_auto_participant_share_return", Set.of("underwriter_account_id")
    );
    private static final Set<String> FORBIDDEN_LEGACY_TABLES = Set.of(
            "stock_auto_profile_decision_day_summary",
            "stock_listing_auto_account_config",
            "stock_auto_participant_policy_revision"
    );
    private static final Set<String> FORBIDDEN_LEGACY_CHECKS = Set.of(
            "chk_stock_auto_participant_behavior_evaluation",
            "chk_stock_auto_participant_behavior_rollout_pair",
            "chk_stock_auto_participant_funding_shadow",
            "chk_stock_auto_participant_behavior_model",
            "chk_stock_auto_behavior_values"
    );
    private static final Map<String, Set<String>> FORBIDDEN_CHECK_TOKENS = Map.ofEntries(
            Map.entry("chk_stock_institution_portfolio_mode", Set.of("shadow", "pilot")),
            Map.entry("chk_stock_institution_decision_run_mode", Set.of("shadow", "pilot")),
            Map.entry("chk_stock_liquidity_mandate_mode", Set.of("shadow", "pilot")),
            Map.entry("chk_stock_liquidity_daily_state_status", Set.of("shadow")),
            Map.entry("chk_stock_liquidity_transition_stage", Set.of("shadow_ready")),
            Map.entry("chk_stock_liquidity_transition_activation", Set.of("shadow_ready")),
            Map.entry("chk_stock_auto_profile_inventory_mode", Set.of("target_allocation")),
            Map.entry("chk_stock_underwriting_supply_usage", Set.of("submission_amount_limit"))
    );
    private static final Map<String, Set<String>> REQUIRED_COLUMNS = requiredColumns();
    private static final Map<String, Set<String>> REQUIRED_NOT_NULL_COLUMNS = Map.ofEntries(
            Map.entry("stock_account", Set.of("participant_category")),
            Map.entry("stock_order", Set.of("post_only")),
            Map.entry("portfolio_snapshot", Set.of("pending_subscription_asset", "return_rate_status")),
            Map.entry("stock_corporate_action_entitlement", Set.of("forfeited_share_quantity")),
            Map.entry("stock_close_open_order_snapshot", Set.of("source_order_status")),
            Map.entry("stock_auto_participant_profile_config", Set.of(
                    "behavior_model_version",
                    "decision_frequency_multiplier", "orders_per_decision_multiplier",
                    "pricing_mode", "exit_mode", "inventory_mode"
            )),
            Map.entry("stock_auto_participant_position_state", Set.of(
                    "position_opened_business_date", "holding_trading_days", "average_down_rounds",
                    "peak_close_price", "last_seen_business_date"
            )),
            Map.entry("stock_auto_participant_performance_state", Set.of(
                    "recent_profitable_trading_days", "recent_closed_trading_days", "last_seen_business_date"
            )),
            Map.entry("stock_auto_participant_funding_budget", Set.of(
                    "account_id", "budget_type", "source_key", "granted_amount", "available_amount",
                    "reserved_amount", "spent_amount", "status", "created_at", "updated_at"
            )),
            Map.entry("stock_auto_participant_order_budget", Set.of(
                    "order_id", "budget_id", "allocated_amount", "remaining_reserved_amount",
                    "spent_amount", "released_amount", "created_at", "updated_at"
            )),
            Map.entry("stock_order_strategy_origin", Set.of(
                    "order_id", "origin_type", "participant_id",
                    "policy_version", "created_at"
            )),
            Map.entry("stock_scaled_market_liquidity_distribution_plan", Set.of(
                    "plan_id", "contract_version", "symbol",
                    "source_account_id", "source_participant_category",
                    "target_account_id", "target_liquidity_mandate_id",
                    "target_participant_id", "funding_source_account_id",
                    "status", "target_quantity", "reference_daily_volume",
                    "daily_quantity_limit", "max_order_quantity",
                    "submitted_quantity", "filled_quantity", "filled_amount",
                    "transferred_cash_amount",
                    "state_reason", "change_reason", "created_by",
                    "created_at", "updated_at"
            )),
            Map.entry(
                    "stock_scaled_market_liquidity_distribution_source_order",
                    Set.of("plan_id", "source_order_id", "linked_at")
            ),
            Map.entry("stock_scaled_market_contract", Set.of(
                    "reference_market", "reference_date", "market_scale_rate",
                    "target_mature_symbol_count", "target_issued_shares",
                    "target_market_capitalization", "target_daily_volume",
                    "target_daily_turnover_lower", "target_daily_turnover_upper",
                    "status", "change_reason", "created_by", "created_at"
            )),
            Map.entry("stock_scaled_market_symbol_target", Set.of(
                    "contract_version", "symbol", "target_issued_share_weight",
                    "target_market_cap_weight", "target_issued_shares",
                    "target_tradable_shares", "target_reference_price",
                    "target_market_capitalization", "target_daily_volume",
                    "distributed_tradable_share_rate", "lifecycle_status",
                    "created_at", "updated_at"
            )),
            Map.entry("stock_scaled_market_symbol_maturity_change", Set.of(
                    "change_id", "contract_version", "symbol",
                    "source_lifecycle_status", "target_lifecycle_status",
                    "source_contract_distributed_share_rate",
                    "observed_distributed_share_rate",
                    "source_issued_shares", "source_tradable_shares",
                    "source_underwriter_quantity", "source_close_run_id",
                    "source_business_date", "effective_business_date",
                    "change_reason", "changed_by", "created_at"
            )),
            Map.entry("stock_auto_participant_population_contract", Set.of(
                    "contract_version", "engine_participant_count",
                    "target_auto_submitted_order_count",
                    "target_auto_participant_aum", "target_auto_participant_aum_rate",
                    "capital_basis", "created_at", "updated_at"
            )),
            Map.entry("stock_auto_profile_cohort", Set.of(
                    "profile_type", "represented_population_count",
                    "execution_account_count", "target_aum",
                    "target_partition_count", "attention_scale", "policy_version",
                    "enabled", "updated_at"
            )),
            Map.entry("stock_auto_profile_runtime_state", Set.of(
                    "profile_type", "activation_count",
                    "next_forced_wakeup_at", "created_at", "updated_at"
            )),
            Map.entry("stock_auto_profile_population_contract", Set.of(
                    "contract_version", "represented_population_count",
                    "execution_account_count", "target_scaled_household_equity_aum",
                    "manual_participant_aum_snapshot",
                    "target_auto_participant_aum", "model_contract",
                    "effective_business_date", "created_at", "updated_at"
            )),
            Map.entry("stock_auto_profile_symbol_config", Set.of(
                    "profile_type", "symbol", "enabled", "intensity", "updated_at"
            )),
            Map.entry("stock_auto_participant_v5_runtime_failure", Set.of(
                    "simulation_trade_date", "failed_at", "failure_stage",
                    "failure_class", "error_message", "created_at"
            )),
            Map.entry("stock_auto_participant_v5_calibration_snapshot", Set.of(
                    "close_run_id", "simulation_trade_date", "contract_version",
                    "model_version", "target_symbol_count", "observed_symbol_count",
                    "active_participant_count",
                    "participant_identity_mismatch_count",
                    "target_daily_volume", "observed_daily_volume",
                    "observed_daily_turnover",
                    "auto_quantity_target_lower", "auto_quantity_target_upper",
                    "auto_submitted_quantity", "auto_submission_band_status",
                    "auto_executed_buy_quantity", "auto_executed_sell_quantity",
                    "auto_executed_gross_quantity", "auto_execution_band_status",
                    "target_auto_submitted_order_count",
                    "auto_submitted_order_count_lower",
                    "auto_submitted_order_count_upper",
                    "auto_order_count_band_status",
                    "auto_submitting_participant_count",
                    "auto_cancelled_remaining_quantity",
                    "target_institution_gross_participation_rate",
                    "minimum_institution_buy_participation_rate",
                    "minimum_institution_sell_participation_rate",
                    "institution_buy_quantity", "institution_sell_quantity",
                    "institution_buy_participation_rate",
                    "institution_sell_participation_rate",
                    "institution_gross_participation_rate",
                    "institution_account_side_share_rate",
                    "institution_gross_attainment_rate",
                    "institution_gross_target_attained",
                    "institution_buy_minimum_attained",
                    "institution_sell_minimum_attained",
                    "institution_participation_observed",
                    "calibration_passed",
                    "blocker_codes", "created_at", "updated_at"
            )),
            Map.entry("stock_auto_participant_v5_calibration_symbol_snapshot", Set.of(
                    "close_run_id", "symbol", "calibration_priority",
                    "target_issued_shares", "observed_issued_shares",
                    "target_daily_volume", "observed_daily_volume",
                    "target_daily_turnover", "observed_daily_turnover",
                    "reference_capacity_matched", "share_structure_matched",
                    "created_at"
            )),
            Map.entry("stock_scaled_market_rebase_plan", Set.of(
                    "plan_id", "contract_version", "rebase_stage",
                    "source_close_run_id", "source_business_date",
                    "source_state_version", "status",
                    "target_numeric_value", "target_numeric_unit",
                    "change_reason", "created_by", "created_at"
            )),
            Map.entry("stock_scaled_market_rebase_symbol_plan", Set.of(
                    "plan_id", "symbol", "source_issued_shares",
                    "source_tradable_shares", "source_reference_price",
                    "source_holding_quantity", "source_holder_count",
                    "source_reserved_quantity", "source_underwriter_quantity",
                    "target_issued_shares", "target_tradable_shares",
                    "target_reference_price", "target_market_capitalization",
                    "issued_share_delta", "tradable_share_delta"
            )),
            Map.entry("stock_scaled_market_rebase_holding_plan", Set.of(
                    "plan_id", "account_id", "symbol", "allocation_bucket",
                    "source_quantity", "target_quantity", "quantity_delta",
                    "source_reserved_quantity", "source_average_price",
                    "target_average_price", "remainder_rank", "created_at"
            )),
            Map.entry("stock_scaled_market_rebase_capital_cohort_plan", Set.of(
                    "plan_id", "participant_category", "capital_basis",
                    "current_account_count", "baseline_account_count",
                    "source_cash", "baseline_cash",
                    "baseline_holding_market_value", "baseline_aum",
                    "baseline_market_capitalization",
                    "target_aum", "target_holding_market_value",
                    "target_cash", "cash_delta", "created_at"
            )),
            Map.entry("stock_scaled_market_rebase_account_plan", Set.of(
                    "plan_id", "account_id", "account_status",
                    "participant_category", "baseline_snapshot_present",
                    "source_cash_balance", "baseline_cash_balance",
                    "baseline_holding_market_value", "baseline_aum",
                    "target_holding_market_value", "target_cash_balance",
                    "cash_delta", "allocation_basis", "allocation_weight",
                    "remainder_rank", "created_at"
            )),
            Map.entry("stock_scaled_market_role_capacity_plan", Set.of(
                    "plan_id", "price_capital_plan_id",
                    "target_liquidity_mandate_count",
                    "target_auto_market_config_count",
                    "target_institution_portfolio_count",
                    "target_institution_mandate_count",
                    "target_institution_gross_participation_rate",
                    "minimum_institution_buy_participation_rate",
                    "minimum_institution_sell_participation_rate", "created_at"
            )),
            Map.entry(
                    "stock_scaled_market_auto_market_capacity_plan",
                    Set.of(
                            "plan_id", "symbol", "source_enabled",
                            "source_max_order_quantity",
                            "target_max_order_quantity",
                            "source_order_ttl_seconds",
                            "source_tradable_shares",
                            "target_tradable_shares",
                            "max_order_float_rate",
                            "target_daily_volume", "created_at"
                    )
            ),
            Map.entry("stock_scaled_market_lp_capacity_plan", Set.of(
                    "plan_id", "mandate_id", "account_id", "symbol",
                    "source_policy_version", "target_policy_version",
                    "source_reference_daily_volume",
                    "target_reference_daily_volume",
                    "source_max_order_quantity", "target_max_order_quantity",
                    "source_target_inventory_quantity",
                    "target_target_inventory_quantity",
                    "source_inventory_band_quantity",
                    "target_inventory_band_quantity",
                    "source_daily_loss_limit_amount",
                    "target_daily_loss_limit_amount",
                    "source_tradable_shares", "target_tradable_shares",
                    "source_account_nav", "target_account_nav",
                    "inventory_band_float_rate", "daily_loss_nav_rate",
                    "created_at"
            )),
            Map.entry("stock_scaled_market_institution_capacity_plan", Set.of(
                    "plan_id", "portfolio_id", "account_id",
                    "portfolio_code", "investment_style",
                    "source_policy_version", "target_policy_version",
                    "symbol",
                    "target_base_symbol_weight",
                    "target_max_portfolio_allocation_rate",
                    "target_reference_daily_volume",
                    "target_daily_participation_rate",
                    "target_min_portfolio_allocation_rate",
                    "target_price_pressure_sensitivity",
                    "target_momentum_sensitivity",
                    "target_value_sensitivity",
                    "target_report_sensitivity", "created_at"
            )),
            Map.entry(
                    "stock_scaled_market_role_redistribution_plan",
                    Set.of(
                            "plan_id", "contract_version",
                            "role_capacity_plan_id", "status",
                            "source_business_date",
                            "source_state_version",
                            "target_cash_buffer",
                            "target_transfer_quantity",
                            "target_transfer_amount",
                            "source_lp_account_count",
                            "source_lp_opening_cash",
                            "source_lp_capital_withdrawal",
                            "recipient_account_count",
                            "recipient_opening_cash",
                            "recipient_opening_aum",
                            "theoretical_minimum_capital_transfer",
                            "planned_capital_transfer",
                            "capital_rounding_excess",
                            "state_reason", "change_reason",
                            "created_by", "created_at", "updated_at"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_symbol_plan",
                    Set.of(
                            "plan_id", "symbol",
                            "source_lp_account_id",
                            "source_lp_participant_id",
                            "source_lp_mandate_id",
                            "source_lp_policy_version",
                            "source_lp_self_trade_group_id",
                            "source_holding_quantity",
                            "source_reserved_quantity",
                            "target_inventory_quantity",
                            "target_inventory_band_quantity",
                            "target_final_quantity",
                            "target_transfer_quantity",
                            "reference_price",
                            "target_transfer_amount",
                            "source_opening_cash",
                            "source_capital_withdrawal",
                            "source_target_cash",
                            "capital_remainder_rank", "created_at"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_recipient_plan",
                    Set.of(
                            "plan_id", "account_id",
                            "participant_category",
                            "source_self_trade_group_id",
                            "source_cash",
                            "source_holding_market_value",
                            "source_aum", "allocation_weight",
                            "target_cash_buffer",
                            "base_spendable_cash",
                            "additional_purchase_budget",
                            "target_purchase_budget",
                            "target_purchase_amount",
                            "target_capital_transfer",
                            "target_final_cash",
                            "buffer_remainder_rank",
                            "purchase_remainder_rank", "created_at"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_recipient_holding_plan",
                    Set.of(
                            "plan_id", "account_id", "symbol",
                            "source_quantity",
                            "source_reserved_quantity",
                            "source_average_price",
                            "reference_price",
                            "source_market_value", "created_at"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_allocation_plan",
                    Set.of(
                            "plan_id", "symbol",
                            "target_account_id", "target_quantity",
                            "reference_price", "target_amount",
                            "remainder_rank", "created_at"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_order_link",
                    Set.of(
                            "order_id", "plan_id", "pair_id", "symbol",
                            "source_account_id", "target_account_id",
                            "order_account_id", "side",
                            "submitted_business_date",
                            "submitted_quantity", "reference_price",
                            "created_at"
                    )
            ),
            Map.entry("stock_market_reference_volume_snapshot", Set.of(
                    "simulation_trade_date", "symbol", "reference_daily_volume",
                    "tradable_shares", "source", "completed_history_days",
                    "calculated_at", "created_at", "updated_at"
            )),
            Map.entry("stock_institution_portfolio", Set.of(
                    "participant_id", "account_id", "portfolio_code", "display_name",
                    "investment_style", "execution_mode", "status",
                    "base_stock_allocation_rate", "min_stock_allocation_rate",
                    "max_stock_allocation_rate", "primary_regime_weight",
                    "asset_preference_sensitivity", "volatility_sensitivity",
                    "entry_threshold_rate", "exit_threshold_rate",
                    "daily_turnover_limit_rate", "max_decision_turnover_rate",
                    "decision_interval_minutes", "build_horizon_days",
                    "build_participation_rate", "rebalance_horizon_days",
                    "passive_expiry_escalation_count",
                    "policy_version", "created_at", "updated_at"
            )),
            Map.entry("stock_institution_symbol_mandate", Set.of(
                    "portfolio_id", "symbol", "base_symbol_weight",
                    "min_portfolio_allocation_rate", "max_portfolio_allocation_rate",
                    "price_pressure_sensitivity", "momentum_sensitivity",
                    "value_sensitivity", "report_sensitivity", "reference_daily_volume",
                    "daily_participation_rate", "enabled", "created_at", "updated_at"
            )),
            Map.entry("stock_institution_decision_run", Set.of(
                    "decision_slot", "simulation_trade_date", "portfolio_id",
                    "execution_mode", "policy_version", "deterministic_seed",
                    "status", "created_at"
            )),
            Map.entry("stock_institution_decision_item", Set.of(
                    "decision_run_id", "symbol",
                    "primary_price_pressure", "primary_asset_preference_pressure",
                    "primary_volatility_pressure", "primary_liquidity_pressure",
                    "primary_execution_aggression_pressure", "secondary_price_pressure",
                    "secondary_asset_preference_pressure", "secondary_volatility_pressure",
                    "secondary_liquidity_pressure", "secondary_execution_aggression_pressure",
                    "blended_price_pressure", "blended_asset_preference_pressure",
                    "blended_volatility_pressure", "blended_liquidity_pressure",
                    "blended_execution_aggression_pressure", "return_5_day",
                    "return_20_day", "report_pressure", "current_price",
                    "liquid_asset_amount", "actual_quantity", "open_buy_quantity",
                    "open_sell_quantity", "projected_quantity", "actual_allocation_rate",
                    "projected_allocation_rate", "base_allocation_rate",
                    "target_stock_allocation_rate", "target_allocation_rate",
                    "target_amount", "raw_trade_amount", "gated_trade_amount",
                    "gated_quantity", "target_quantity", "execution_program_generation",
                    "program_remaining_quantity",
                    "program_committed_quantity", "residual_target_amount",
                    "execution_urgency_rate", "effective_participation_rate",
                    "intraday_market_volume", "pov_headroom_quantity",
                    "scheduled_daily_quantity", "schedule_headroom_quantity",
                    "execution_program_status",
                    "action", "decision_reason", "gate_reason",
                    "reference_daily_volume", "remaining_daily_quantity_budget",
                    "remaining_daily_notional_budget", "created_at"
            )),
            Map.entry("stock_institution_daily_budget", Set.of(
                    "simulation_trade_date", "portfolio_id", "symbol",
                    "reference_daily_volume", "gross_quantity_limit", "gross_notional_limit",
                    "planned_buy_quantity", "planned_sell_quantity", "planned_buy_amount",
                    "planned_sell_amount", "submitted_buy_amount", "submitted_sell_amount",
                    "executed_buy_amount", "executed_sell_amount", "policy_version",
                    "version", "created_at", "updated_at"
            )),
            Map.entry("stock_institution_order_intent", Set.of(
                    "decision_run_id", "symbol", "portfolio_id", "participant_id",
                    "account_id", "side", "requested_quantity", "planned_amount",
                    "reference_daily_volume",
                    "execution_aggression_pressure", "execution_urgency_rate",
                    "policy_version", "status",
                    "attempt_count", "submitted_quantity", "created_at", "updated_at"
            )),
            Map.entry("stock_institution_execution_program", Set.of(
                    "portfolio_id", "symbol", "policy_version", "program_generation",
                    "side", "status",
                    "arrival_price",
                    "target_quantity", "remaining_quantity", "committed_quantity",
                    "target_amount", "residual_target_amount",
                    "cumulative_filled_quantity", "cumulative_filled_amount",
                    "urgency_rate",
                    "effective_participation_rate", "intraday_market_volume",
                    "pov_headroom_quantity", "scheduled_daily_quantity",
                    "schedule_headroom_quantity", "schedule_trade_date",
                    "consecutive_passive_expiry_count",
                    "version", "created_at", "updated_at"
            )),
            Map.entry("stock_liquidity_mandate", Set.of(
                    "participant_id", "account_id", "symbol", "mandate_code",
                    "execution_mode", "status", "contract_start_date",
                    "target_spread_ticks", "max_spread_ticks", "max_order_quantity",
                    "reference_daily_volume", "target_open_participation_rate",
                    "max_open_participation_rate", "max_single_order_participation_rate",
                    "external_depth_levels", "max_external_depth_participation_rate",
                    "daily_execution_participation_rate", "daily_submission_multiplier",
                    "target_inventory_quantity", "inventory_band_quantity",
                    "inventory_skew_ticks", "primary_regime_weight",
                    "liquidity_size_sensitivity", "volatility_spread_max_ticks",
                    "price_regime_max_skew_ticks", "passive_only",
                    "minimum_quote_lifetime_seconds", "reprice_threshold_ticks",
                    "order_ttl_seconds",
                    "quote_interval_seconds", "daily_loss_limit_amount",
                    "policy_version", "created_at", "updated_at"
            )),
            Map.entry("stock_liquidity_daily_state", Set.of(
                    "simulation_trade_date", "mandate_id", "reference_daily_volume",
                    "execution_quantity_limit", "submission_quantity_limit",
                    "submitted_buy_quantity", "submitted_sell_quantity",
                    "submitted_buy_amount", "submitted_sell_amount",
                    "cancelled_buy_quantity", "cancelled_sell_quantity",
                    "executed_buy_quantity", "executed_sell_quantity",
                    "executed_buy_amount", "executed_sell_amount", "realized_profit",
                    "unrealized_profit", "opening_net_asset_value",
                    "current_net_asset_value", "risk_profit",
                    "opening_inventory_quantity", "opening_inventory_mark_price",
                    "inventory_market_move_profit",
                    "controllable_risk_profit",
                    "target_buy_open_quantity", "target_sell_open_quantity",
                    "last_open_buy_quantity", "last_open_sell_quantity",
                    "external_buy_depth_quantity", "external_sell_depth_quantity",
                    "last_inventory_quantity", "last_projected_inventory_quantity",
                    "blended_price_pressure", "blended_volatility_pressure",
                    "blended_liquidity_pressure", "state_status", "gate_reason",
                    "quote_run_count", "limit_breached",
                    "eligible_regular_seconds", "bid_covered_seconds",
                    "ask_covered_seconds", "two_sided_covered_seconds",
                    "quote_gap_count",
                    "current_quote_gap_seconds", "max_quote_gap_seconds",
                    "policy_version",
                    "version", "created_at", "updated_at"
            )),
            Map.entry("stock_liquidity_transition", Set.of(
                    "transition_key", "symbol", "mandate_id", "participant_id",
                    "liquidity_account_id", "source_account_id",
                    "stage", "reference_daily_volume", "seed_inventory_quantity",
                    "seed_cash_amount", "transferred_inventory_quantity",
                    "transferred_cash_amount", "effective_business_date",
                    "requested_by", "change_reason", "policy_version",
                    "created_at", "updated_at"
            )),
            Map.entry("stock_underwriting_contract", Set.of(
                    "contract_code", "symbol", "participant_id", "account_id",
                    "total_issue_quantity", "tradable_allocation_quantity",
                    "locked_allocation_quantity", "external_allocation_quantity",
                    "underwritten_quantity", "issue_price", "underwriting_type",
                    "stabilization_quantity_limit", "stabilization_amount_limit",
                    "status", "policy_version", "created_at", "updated_at"
            )),
            Map.entry("stock_underwriting_daily_supply_state", Set.of(
                    "simulation_trade_date", "underwriting_contract_id",
                    "reference_daily_volume", "submission_quantity_limit",
                    "submission_amount_limit", "submitted_quantity", "submitted_amount",
                    "generated_order_count", "cancelled_order_count",
                    "state_status", "gate_reason",
                    "policy_version", "version", "created_at", "updated_at"
            )),
            Map.entry("stock_security_allocation_ledger", Set.of(
                    "idempotency_key", "event_type", "destination_account_id",
                    "symbol", "quantity", "unit_price", "allocation_reason",
                    "tradability_status", "effective_business_date", "created_at"
            )),
            Map.entry("stock_auto_participant_withdrawal", Set.of(
                    "participant_user_key", "account_id", "returned_cash_amount",
                    "returned_share_quantity", "returned_symbol_count", "created_by", "created_at"
            )),
            Map.entry("stock_auto_participant_share_return", Set.of(
                    "withdrawal_id", "symbol", "receiver_account_id",
                    "receiver_role", "transfer_reason",
                    "quantity", "source_average_price", "created_at"
            )),
            Map.entry("stock_post_close_cycle", Set.of("eod_contract_version")),
            Map.entry("stock_post_close_phase_attempt", Set.of("eod_contract_version"))
    );
    private static final Map<String, Set<String>> REQUIRED_CHECK_TOKENS = Map.ofEntries(
            Map.entry("chk_stock_account_participant_category", Set.of(
                    "manual_participant", "auto_participant",
                    "institutional_investor", "liquidity_provider", "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_account_self_trade_group", Set.of("self_trade_group_id")),
            Map.entry("chk_stock_corporate_action_paid_date_order", Set.of("record_date")),
            Map.entry("chk_stock_corporate_action_paid_schedule_required", Set.of("record_date")),
            Map.entry("chk_stock_corporate_action_entitlement_status", Set.of("partially_subscribed")),
            Map.entry("chk_stock_corporate_action_entitlement_finalized_share_limit", Set.of("forfeited_share_quantity")),
            Map.entry("chk_portfolio_snapshot_return_contract", Set.of(
                    "defined", "undefined_zero_contribution", "undefined_negative_contribution", "legacy_unverified"
            )),
            Map.entry("chk_stock_auto_profile_behavior_model", Set.of("v5")),
            Map.entry("chk_stock_auto_participant_profile_type", AUTO_PARTICIPANT_PROFILE_CHECK_TOKENS),
            Map.entry("chk_stock_auto_profile_config_type", AUTO_PARTICIPANT_PROFILE_CHECK_TOKENS),
            Map.entry("chk_stock_auto_profile_decision_frequency", Set.of("decision_frequency_multiplier")),
            Map.entry("chk_stock_auto_profile_orders_per_decision", Set.of("orders_per_decision_multiplier")),
            Map.entry("chk_stock_auto_profile_pricing_mode", Set.of("directional", "passive_post_only")),
            Map.entry("chk_stock_auto_profile_exit_mode", Set.of("signal_driven", "take_profit_first", "hold_losses")),
            Map.entry("chk_stock_auto_profile_inventory_mode", Set.of("signal_driven")),
            Map.entry("chk_stock_auto_behavior_model_version", Set.of("model_version", "5")),
            Map.entry("chk_stock_auto_behavior_config_version", Set.of("participant_config_version")),
            Map.entry("chk_stock_auto_behavior_event_sequence", Set.of("event_sequence")),
            Map.entry("chk_stock_auto_behavior_fatigue", Set.of("fatigue_score")),
            Map.entry("chk_stock_auto_behavior_submission", Set.of(
                    "submitted_order_count", "submitted_notional"
            )),
            Map.entry("chk_stock_auto_behavior_observed", Set.of(
                    "observed_submission_count", "observed_submission_notional",
                    "observed_execution_count",
                    "observed_execution_notional", "observed_cancel_count",
                    "observed_cancel_load"
            )),
            Map.entry("chk_stock_auto_behavior_feedback_cursor", Set.of(
                    "observed_submission_count", "submitted_order_count",
                    "observed_submission_notional", "submitted_notional"
            )),
            Map.entry("chk_stock_auto_behavior_optimistic_version", Set.of("optimistic_version")),
            Map.entry("chk_stock_auto_v5_runtime_failure_identity", Set.of(
                    "failure_stage", "failure_class", "error_message"
            )),
            Map.entry("chk_stock_order_funding_budget_type", Set.of("payday", "dividend")),
            Map.entry("chk_stock_order_cancel_reason", Set.of(
                    "ttl_expired", "reprice", "admin_cancelled",
                    "participant_withdrawal", "session_close", "policy_change",
                    "risk_reduction", "role_suspended", "post_only_would_take",
                    "profile_ttl_expired", "profile_objective_reprice",
                    "profile_partial_fill", "profile_price_drift",
                    "profile_reconsideration"
            )),
            Map.entry("chk_stock_order_auto_behavior_model", Set.of("v3", "v4", "v5")),
            Map.entry("chk_stock_order_v5_auto_metadata", Set.of(
                    "auto_participant", "auto_profile_type", "auto_policy_version",
                    "auto_behavior_event_sequence", "auto_decision_trace",
                    "decision_urgency", "v5", "5"
            )),
            Map.entry("chk_stock_auto_order_schedule_model", Set.of("v5")),
            Map.entry("chk_stock_order_auto_policy_version", Set.of("auto_policy_version")),
            Map.entry("chk_stock_order_auto_event_sequence", Set.of("auto_behavior_event_sequence")),
            Map.entry("chk_stock_order_decision_urgency", Set.of(
                    "voluntary", "risk_reduction", "mandatory_close",
                    "operational_quote", "position_target", "position_exit"
            )),
            Map.entry("chk_stock_order_auto_profile_type", AUTO_PARTICIPANT_PROFILE_CHECK_TOKENS),
            Map.entry("chk_stock_auto_intent_family", Set.of("target", "exit")),
            Map.entry("chk_stock_auto_intent_objective", Set.of(
                    "portfolio_rebalance", "take_profit", "stop_loss",
                    "holding_period_exit", "session_close", "price_limit_exit",
                    "funding_accumulation"
            )),
            Map.entry("chk_stock_auto_intent_status", Set.of(
                    "active", "completed", "superseded", "expired"
            )),
            Map.entry("chk_stock_auto_intent_quantity", Set.of(
                    "target_quantity", "filled_quantity", "open_quantity", "remaining_quantity"
            )),
            Map.entry("chk_stock_auto_intent_child", Set.of(
                    "active_child_order_id", "active_child_quantity",
                    "active_child_filled_quantity"
            )),
            Map.entry("chk_stock_auto_intent_model_version", Set.of("model_version", "5")),
            Map.entry("chk_stock_order_strategy_origin_type", Set.of(
                    "institutional_investor", "liquidity_provider", "issue_underwriter"
            )),
            Map.entry("chk_stock_order_strategy_owner", Set.of(
                    "portfolio_id", "decision_run_id", "liquidity_mandate_id",
                    "underwriting_contract_id", "role_transfer_plan_id"
            )),
            Map.entry("chk_stock_market_participant_type", Set.of(
                    "institutional_investor", "liquidity_provider", "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_market_participant_account_role", Set.of(
                    "institutional_investor", "liquidity_provider", "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_market_policy_scope", Set.of(
                    "global_risk", "auto_participant", "institutional_portfolio",
                    "liquidity_mandate", "underwriting_contract"
            )),
            Map.entry("chk_stock_auto_position_holding_days", Set.of("holding_trading_days")),
            Map.entry("chk_stock_auto_position_average_down_rounds", Set.of("average_down_rounds")),
            Map.entry("chk_stock_auto_performance_recent_days", Set.of(
                    "recent_profitable_trading_days", "recent_closed_trading_days"
            )),
            Map.entry("chk_stock_auto_funding_budget_type", Set.of("payday", "dividend")),
            Map.entry("chk_stock_auto_funding_budget_status", Set.of("active", "exhausted", "expired")),
            Map.entry("chk_stock_auto_funding_budget_amounts", Set.of("available_amount", "reserved_amount", "spent_amount")),
            Map.entry("chk_stock_auto_funding_budget_source", Set.of("corporate_action_id", "corporate_action_entitlement_id")),
            Map.entry("chk_stock_auto_order_budget_amounts", Set.of("remaining_reserved_amount", "spent_amount", "released_amount")),
            Map.entry("chk_stock_institution_portfolio_style", Set.of(
                    "balanced_long_term", "value_contrarian", "momentum", "active_short_term"
            )),
            Map.entry("chk_stock_institution_portfolio_mode", Set.of("live")),
            Map.entry("chk_stock_institution_portfolio_threshold", Set.of(
                    "exit_threshold_rate", "entry_threshold_rate"
            )),
            Map.entry("chk_stock_institution_portfolio_build", Set.of(
                    "build_horizon_days", "build_participation_rate"
            )),
            Map.entry("chk_stock_institution_mandate_sensitivity", Set.of(
                    "price_pressure_sensitivity", "momentum_sensitivity",
                    "value_sensitivity", "report_sensitivity"
            )),
            Map.entry("chk_stock_institution_decision_run_mode", Set.of("live")),
            Map.entry("chk_stock_institution_decision_run_status", Set.of(
                    "claimed", "completed", "failed"
            )),
            Map.entry("chk_stock_institution_decision_item_action", Set.of(
                    "buy", "sell", "hold"
            )),
            Map.entry("chk_stock_institution_decision_item_program_status", Set.of(
                    "active", "waiting_minimum_lot", "completed"
            )),
            Map.entry("chk_stock_institution_decision_item_trade", Set.of(
                    "target_quantity", "execution_program_generation",
                    "program_remaining_quantity",
                    "program_committed_quantity", "residual_target_amount",
                    "execution_urgency_rate", "effective_participation_rate",
                    "intraday_market_volume", "pov_headroom_quantity",
                    "scheduled_daily_quantity", "schedule_headroom_quantity"
            )),
            Map.entry("chk_stock_institution_daily_budget_usage", Set.of(
                    "planned_buy_quantity", "planned_sell_quantity",
                    "gross_quantity_limit", "gross_notional_limit"
            )),
            Map.entry("chk_stock_institution_order_intent_status", Set.of(
                    "pending", "submitted", "rejected", "failed"
            )),
            Map.entry("chk_stock_institution_order_intent_submission", Set.of(
                    "submitted_order_id", "submitted_price", "submitted_quantity", "submitted_at"
            )),
            Map.entry("chk_stock_institution_order_intent_pressure", Set.of(
                    "execution_aggression_pressure", "execution_urgency_rate",
                    "execution_program_generation"
            )),
            Map.entry("chk_stock_institution_execution_program_status", Set.of(
                    "active", "waiting_minimum_lot", "completed", "cancelled"
            )),
            Map.entry("chk_stock_institution_execution_program_quantity", Set.of(
                    "target_quantity", "remaining_quantity", "committed_quantity",
                    "cumulative_filled_quantity"
            )),
            Map.entry("chk_stock_institution_execution_program_amount", Set.of(
                    "arrival_price", "target_amount", "residual_target_amount",
                    "cumulative_filled_amount"
            )),
            Map.entry("chk_stock_institution_execution_program_rate", Set.of(
                    "urgency_rate", "effective_participation_rate",
                    "intraday_market_volume", "pov_headroom_quantity",
                    "scheduled_daily_quantity", "schedule_headroom_quantity"
            )),
            Map.entry("chk_stock_liquidity_mandate_mode", Set.of("live")),
            Map.entry("chk_stock_liquidity_mandate_status", Set.of(
                    "pending", "active", "suspended", "expired"
            )),
            Map.entry("chk_stock_liquidity_mandate_spread", Set.of(
                    "target_spread_ticks", "max_spread_ticks"
            )),
            Map.entry("chk_stock_liquidity_mandate_volume", Set.of(
                    "reference_daily_volume", "target_open_participation_rate",
                    "max_open_participation_rate", "max_single_order_participation_rate",
                    "external_depth_levels", "max_external_depth_participation_rate",
                    "daily_execution_participation_rate", "daily_submission_multiplier"
            )),
            Map.entry("chk_stock_liquidity_mandate_inventory", Set.of(
                    "target_inventory_quantity", "inventory_band_quantity", "inventory_skew_ticks"
            )),
            Map.entry("chk_stock_liquidity_mandate_regime", Set.of(
                    "primary_regime_weight", "liquidity_size_sensitivity",
                    "volatility_spread_max_ticks", "price_regime_max_skew_ticks"
            )),
            Map.entry("chk_stock_liquidity_mandate_timing", Set.of(
                    "minimum_quote_lifetime_seconds", "reprice_threshold_ticks",
                    "order_ttl_seconds", "quote_interval_seconds"
            )),
            Map.entry("chk_stock_liquidity_mandate_loss", Set.of("daily_loss_limit_amount")),
            Map.entry("chk_stock_liquidity_mandate_version", Set.of("policy_version")),
            Map.entry("chk_stock_liquidity_daily_state_limit", Set.of(
                    "reference_daily_volume", "execution_quantity_limit", "submission_quantity_limit"
            )),
            Map.entry("chk_stock_liquidity_daily_state_quantity", Set.of(
                    "submitted_buy_quantity", "submitted_sell_quantity",
                    "submitted_buy_amount", "submitted_sell_amount",
                    "executed_buy_quantity", "executed_sell_quantity",
                    "executed_buy_amount", "executed_sell_amount",
                    "opening_inventory_quantity", "opening_inventory_mark_price"
            )),
            Map.entry("chk_stock_liquidity_daily_state_price", Set.of(
                    "last_bid_price", "last_ask_price"
            )),
            Map.entry("chk_stock_liquidity_daily_state_pressure", Set.of(
                    "blended_price_pressure", "blended_volatility_pressure",
                    "blended_liquidity_pressure"
            )),
            Map.entry("chk_stock_liquidity_daily_state_status", Set.of(
                    "quoting", "exempt", "halted", "error"
            )),
            Map.entry("chk_stock_liquidity_daily_state_version", Set.of(
                    "quote_run_count", "eligible_regular_seconds",
                    "bid_covered_seconds", "ask_covered_seconds",
                    "two_sided_covered_seconds", "quote_gap_count",
                    "current_quote_gap_seconds", "max_quote_gap_seconds",
                    "policy_version", "version"
            )),
            Map.entry("chk_stock_market_reference_volume_quantity", Set.of(
                    "reference_daily_volume", "observed_daily_volume",
                    "target_daily_volume", "tradable_shares", "completed_history_days"
            )),
            Map.entry("chk_stock_market_reference_volume_source", Set.of(
                    "float_fallback", "completed_20_day_adv",
                    "on_demand_float_fallback", "latest_completed_day",
                    "new_listing_bootstrap", "on_demand_new_listing_bootstrap",
                    "external_scaled_target"
            )),
            Map.entry("chk_stock_liquidity_transition_stage", Set.of(
                    "pending_activation", "live_active", "suspended"
            )),
            Map.entry("chk_stock_liquidity_transition_seed", Set.of(
                    "reference_daily_volume", "seed_inventory_quantity", "seed_cash_amount"
            )),
            Map.entry("chk_stock_liquidity_transition_activation", Set.of(
                    "stage", "activated_at"
            )),
            Map.entry("chk_stock_liquidity_transition_audit", Set.of(
                    "transition_key", "requested_by", "change_reason", "policy_version"
            )),
            Map.entry("chk_stock_underwriting_contract_quantity", Set.of(
                    "total_issue_quantity", "tradable_allocation_quantity",
                    "locked_allocation_quantity", "external_allocation_quantity",
                    "underwritten_quantity"
            )),
            Map.entry("chk_stock_underwriting_contract_type", Set.of(
                    "firm_commitment", "best_efforts"
            )),
            Map.entry("chk_stock_underwriting_contract_status", Set.of(
                    "allocated", "stabilizing", "completed", "cancelled"
            )),
            Map.entry("chk_stock_underwriting_supply_limits", Set.of(
                    "reference_daily_volume", "submission_quantity_limit",
                    "submission_amount_limit"
            )),
            Map.entry("chk_stock_underwriting_supply_usage", Set.of(
                    "submitted_quantity", "submitted_amount",
                    "submission_quantity_limit",
                    "generated_order_count", "cancelled_order_count"
            )),
            Map.entry("chk_stock_underwriting_supply_status", Set.of(
                    "active", "gated", "completed", "suspended"
            )),
            Map.entry("chk_stock_security_allocation_event", Set.of(
                    "initial_issue", "capital_increase", "lock_release", "manual_reallocation"
            )),
            Map.entry("chk_stock_security_allocation_reason", Set.of(
                    "initial_float_custody", "initial_float_underwriter",
                    "initial_locked_custody",
                    "public_allocation", "unsold_underwriting",
                    "corporate_action_allocation", "lock_release",
                    "liquidity_seed_transfer"
            )),
            Map.entry("chk_stock_security_allocation_tradability", Set.of(
                    "tradable", "locked"
            )),
            Map.entry("chk_stock_auto_participant_withdrawal_cash", Set.of("returned_cash_amount")),
            Map.entry("chk_stock_auto_participant_withdrawal_shares", Set.of("returned_share_quantity")),
            Map.entry("chk_stock_auto_participant_withdrawal_symbols", Set.of("returned_symbol_count")),
            Map.entry("chk_stock_auto_share_return_quantity", Set.of("quantity")),
            Map.entry("chk_stock_auto_share_return_average_price", Set.of("source_average_price")),
            Map.entry("chk_stock_auto_share_return_receiver_role", Set.of(
                    "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_auto_share_return_reason", Set.of(
                    "issue_underwriter_return", "auto_participant_withdrawal_custody"
            )),
            Map.entry("chk_stock_post_close_cycle_eod_contract", Set.of("eod_contract_version")),
            Map.entry("chk_stock_post_close_phase_attempt_eod_contract", Set.of("eod_contract_version"))
    );
    private static final Map<String, Set<String>> REQUIRED_CANONICAL_CHECK_FRAGMENTS = Map.of(
            "chk_stock_order_v5_auto_metadata", Set.of("origin_typeisnotnull")
    );
    private static final Map<String, Set<String>> REQUIRED_EXACT_CHECK_LITERALS = Map.ofEntries(
            Map.entry("chk_stock_account_status_valid", Set.of(
                    "preparing", "active", "detached", "closed"
            )),
            Map.entry("chk_stock_account_participant_category", Set.of(
                    "manual_participant", "auto_participant", "institutional_investor",
                    "liquidity_provider", "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_close_account_snapshot_participant_category", Set.of(
                    "manual_participant", "auto_participant", "institutional_investor",
                    "liquidity_provider", "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_execution_daily_account_category", Set.of(
                    "manual_participant", "auto_participant", "institutional_investor",
                    "liquidity_provider", "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_order_origin_type", Set.of(
                    "manual_participant", "auto_participant", "institutional_investor",
                    "liquidity_provider", "issue_underwriter",
                    "market_reconstruction"
            )),
            Map.entry("chk_stock_order_cancel_reason", Set.of(
                    "ttl_expired", "reprice", "admin_cancelled",
                    "participant_withdrawal", "session_close", "policy_change",
                    "risk_reduction", "role_suspended", "post_only_would_take",
                    "profile_ttl_expired", "profile_objective_reprice",
                    "profile_partial_fill", "profile_price_drift",
                    "profile_reconsideration"
            )),
            Map.entry("chk_stock_market_reference_volume_source", Set.of(
                    "float_fallback", "completed_20_day_adv",
                    "on_demand_float_fallback", "latest_completed_day",
                    "new_listing_bootstrap", "on_demand_new_listing_bootstrap",
                    "external_scaled_target"
            )),
            Map.entry("chk_stock_auto_share_return_receiver_role", Set.of(
                    "issue_underwriter", "system_custody"
            )),
            Map.entry("chk_stock_auto_share_return_reason", Set.of(
                    "issue_underwriter_return", "auto_participant_withdrawal_custody"
            )),
            Map.entry("chk_stock_auto_profile_behavior_model", Set.of("v5")),
            Map.entry("chk_stock_order_auto_behavior_model", Set.of("v3", "v4", "v5")),
            Map.entry("chk_stock_auto_order_schedule_model", Set.of("v5")),
            Map.entry("chk_stock_auto_profile_pricing_mode", Set.of("directional", "passive_post_only")),
            Map.entry("chk_stock_auto_profile_inventory_mode", Set.of("signal_driven"))
    );
    private static final Map<String, Set<String>> REQUIRED_INDEXES = Map.ofEntries(
            Map.entry("stock_market_population_expansion", Set.of(
                    "uk_stock_market_population_expansion_target",
                    "idx_stock_market_population_expansion_date"
            )),
            Map.entry("stock_market_population_expansion_work", Set.of(
                    "idx_stock_population_work_due"
            )),
            Map.entry("stock_market_population_expansion_account", Set.of(
                    "uk_stock_population_account_target",
                    "uk_stock_population_account_user_key",
                    "idx_stock_population_account_expansion"
            )),
            Map.entry("stock_account_asset_transfer", Set.of(
                    "uk_stock_account_asset_transfer_allocation",
                    "idx_stock_account_asset_transfer_source",
                    "idx_stock_account_asset_transfer_target"
            )),
            Map.entry("stock_account_cash_flow", Set.of(
                    "idx_stock_account_cash_flow_account_id",
                    "idx_stock_account_cash_flow_corporate_action"
            )),
            Map.entry("stock_auto_participant_cash_flow_run", Set.of("idx_stock_auto_participant_cash_flow_run_completed")),
            Map.entry("stock_corporate_action_entitlement", Set.of(
                    "idx_stock_corporate_action_entitlement_action_status_id",
                    "idx_stock_corporate_action_entitlement_account_status"
            )),
            Map.entry("stock_corporate_action", Set.of("idx_stock_corporate_action_entitlement_close")),
            Map.entry("stock_close_account_snapshot", Set.of(
                    "idx_stock_close_account_snapshot_cycle_target",
                    "idx_stock_close_account_snapshot_cycle_reconciliation"
            )),
            Map.entry("stock_close_open_order_snapshot", Set.of(
                    "idx_stock_close_open_order_snapshot_cycle_release_order",
                    "idx_stock_close_open_order_snapshot_cycle_stream"
            )),
            Map.entry("stock_batch_job_signal", Set.of("idx_stock_batch_job_signal_cycle_id")),
            Map.entry("stock_order", Set.of(
                    "idx_stock_order_account_status_created",
                    "idx_stock_order_post_only_guard"
            )),
            Map.entry("stock_market_reference_volume_snapshot", Set.of(
                    "idx_stock_market_reference_volume_symbol_date"
            )),
            Map.entry("stock_scaled_market_contract", Set.of(
                    "idx_stock_scaled_market_contract_effective"
            )),
            Map.entry("stock_scaled_market_symbol_target", Set.of(
                    "idx_stock_scaled_market_symbol_target_lookup"
            )),
            Map.entry("stock_scaled_market_symbol_maturity_change", Set.of(
                    "uk_stock_scaled_symbol_maturity_date",
                    "uk_stock_scaled_symbol_maturity_target",
                    "idx_stock_scaled_symbol_maturity_symbol"
            )),
            Map.entry("stock_auto_participant_v5_calibration_snapshot", Set.of(
                    "uk_stock_auto_v5_calibration_date",
                    "idx_stock_auto_v5_calibration_basis"
            )),
            Map.entry("stock_auto_participant_v5_runtime_failure", Set.of(
                    "idx_stock_auto_v5_runtime_failure_date"
            )),
            Map.entry("stock_auto_participant_v5_order_schedule", Set.of(
                    "idx_stock_auto_order_schedule_retry_due",
                    "idx_stock_auto_order_schedule_evaluation_due",
                    "idx_stock_auto_order_schedule_profile_attention_due"
            )),
            Map.entry("stock_auto_participant_v5_calibration_symbol_snapshot", Set.of(
                    "idx_stock_auto_v5_calibration_symbol"
            )),
            Map.entry("stock_scaled_market_rebase_plan", Set.of(
                    "idx_stock_scaled_rebase_plan_contract",
                    "idx_stock_scaled_rebase_plan_effective"
            )),
            Map.entry("stock_scaled_market_rebase_symbol_plan", Set.of(
                    "idx_stock_scaled_rebase_symbol_lookup"
            )),
            Map.entry("stock_scaled_market_rebase_holding_plan", Set.of(
                    "idx_stock_scaled_rebase_holding_symbol"
            )),
            Map.entry("stock_scaled_market_rebase_account_plan", Set.of(
                    "idx_stock_scaled_rebase_account_category"
            )),
            Map.entry("stock_scaled_market_role_capacity_plan", Set.of(
                    "uk_stock_scaled_role_price_plan"
            )),
            Map.entry("stock_scaled_market_lp_capacity_plan", Set.of(
                    "uk_stock_scaled_lp_capacity_symbol",
                    "idx_stock_scaled_lp_capacity_account"
            )),
            Map.entry(
                    "stock_scaled_market_institution_capacity_plan",
                    Set.of("idx_stock_scaled_institution_capacity_symbol")
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_plan",
                    Set.of(
                            "uk_stock_scaled_role_redistribution_open_slot",
                            "uk_stock_scaled_role_redistribution_capacity",
                            "idx_stock_scaled_role_redistribution_due",
                            "idx_stock_scaled_role_redistribution_contract"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_symbol_plan",
                    Set.of(
                            "uk_stock_scaled_role_redistribution_lp_account",
                            "idx_stock_scaled_role_redistribution_lp_mandate"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_recipient_plan",
                    Set.of(
                            "idx_stock_scaled_role_redistribution_recipient_category"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_recipient_holding_plan",
                    Set.of(
                            "idx_stock_scaled_role_redistribution_holding_symbol"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_allocation_plan",
                    Set.of(
                            "idx_stock_scaled_role_redistribution_target_account"
                    )
            ),
            Map.entry(
                    "stock_scaled_market_role_redistribution_order_link",
                    Set.of(
                            "uk_stock_scaled_role_redistribution_pair_side",
                            "idx_stock_scaled_role_redistribution_order_allocation",
                            "idx_stock_scaled_role_redistribution_order_daily"
                    )
            ),
            Map.entry("stock_market_participant", Set.of(
                    "uk_stock_market_participant_code",
                    "uk_stock_market_participant_self_trade_group",
                    "idx_stock_market_participant_type_status"
            )),
            Map.entry("stock_market_participant_account", Set.of(
                    "uk_stock_market_participant_account",
                    "uk_stock_market_participant_role_desk",
                    "idx_stock_market_participant_account_lookup"
            )),
            Map.entry("stock_market_policy_version", Set.of(
                    "uk_stock_market_policy_version",
                    "idx_stock_market_policy_effective"
            )),
            Map.entry("stock_order_strategy_origin", Set.of(
                    "idx_stock_order_strategy_participant",
                    "idx_stock_order_strategy_decision",
                    "idx_stock_order_strategy_liquidity",
                    "idx_stock_order_strategy_underwriting",
                    "idx_stock_order_strategy_role_transfer"
            )),
            Map.entry("stock_scaled_market_liquidity_distribution_plan", Set.of(
                    "idx_stock_scaled_liquidity_distribution_due",
                    "idx_stock_scaled_liquidity_distribution_symbol",
                    "idx_stock_scaled_liquidity_distribution_accounts",
                    "uk_stock_scaled_liquidity_distribution_open_slot"
            )),
            Map.entry(
                    "stock_scaled_market_liquidity_distribution_source_order",
                    Set.of(
                            "uk_stock_scaled_liquidity_distribution_source_order",
                            "idx_stock_scaled_liquidity_distribution_source_plan"
                    )
            ),
            Map.entry("stock_auto_participant_order_intent", Set.of(
                    "idx_stock_auto_intent_active", "idx_stock_auto_intent_child"
            )),
            Map.entry("stock_post_close_cycle", Set.of(
                    "idx_stock_post_close_cycle_scope_date_status",
                    "idx_stock_post_close_cycle_scope_status_date"
            )),
            Map.entry("stock_post_close_phase_attempt", Set.of("idx_stock_post_close_phase_attempt_cycle_id")),
            Map.entry("stock_auto_participant_position_state", Set.of("idx_stock_auto_position_last_seen")),
            Map.entry("stock_auto_participant_performance_state", Set.of(
                    "idx_stock_auto_performance_last_seen"
            )),
            Map.entry("stock_auto_participant_funding_budget", Set.of(
                    "uk_stock_auto_funding_budget_source",
                    "idx_stock_auto_funding_budget_eligible",
                    "idx_stock_auto_funding_budget_symbol",
                    "idx_stock_auto_funding_budget_action"
            )),
            Map.entry("stock_auto_participant_order_budget", Set.of("idx_stock_auto_order_budget_budget")),
            Map.entry("stock_institution_portfolio", Set.of(
                    "uk_stock_institution_portfolio_code",
                    "uk_stock_institution_portfolio_account",
                    "idx_stock_institution_portfolio_due"
            )),
            Map.entry("stock_institution_symbol_mandate", Set.of(
                    "uk_stock_institution_symbol_mandate",
                    "idx_stock_institution_symbol_mandate_symbol"
            )),
            Map.entry("stock_institution_decision_run", Set.of(
                    "uk_stock_institution_decision_slot",
                    "idx_stock_institution_decision_run_date"
            )),
            Map.entry("stock_institution_decision_item", Set.of(
                    "idx_stock_institution_decision_item_symbol"
            )),
            Map.entry("stock_institution_daily_budget", Set.of(
                    "idx_stock_institution_daily_budget_portfolio",
                    "idx_stock_institution_daily_budget_symbol"
            )),
            Map.entry("stock_institution_order_intent", Set.of(
                    "uk_stock_institution_order_intent_order",
                    "idx_stock_institution_order_intent_pending",
                    "idx_stock_institution_order_intent_portfolio"
            )),
            Map.entry("stock_institution_execution_program", Set.of(
                    "idx_stock_institution_execution_program_status",
                    "idx_stock_institution_execution_program_order"
            )),
            Map.entry("stock_liquidity_mandate", Set.of(
                    "uk_stock_liquidity_mandate_code",
                    "uk_stock_liquidity_mandate_account",
                    "uk_stock_liquidity_mandate_symbol",
                    "idx_stock_liquidity_mandate_due",
                    "idx_stock_liquidity_mandate_participant"
            )),
            Map.entry("stock_liquidity_daily_state", Set.of(
                    "idx_stock_liquidity_daily_state_mandate",
                    "idx_stock_liquidity_daily_state_status"
            )),
            Map.entry("stock_liquidity_transition", Set.of(
                    "uk_stock_liquidity_transition_key",
                    "uk_stock_liquidity_transition_symbol",
                    "uk_stock_liquidity_transition_mandate",
                    "uk_stock_liquidity_transition_account",
                    "idx_stock_liquidity_transition_stage",
                    "idx_stock_liquidity_transition_source"
            )),
            Map.entry("stock_underwriting_contract", Set.of(
                    "uk_stock_underwriting_contract_code",
                    "uk_stock_underwriting_contract_action",
                    "idx_stock_underwriting_contract_symbol",
                    "idx_stock_underwriting_contract_participant",
                    "idx_stock_underwriting_contract_account"
            )),
            Map.entry("stock_underwriting_daily_supply_state", Set.of(
                    "idx_stock_underwriting_supply_contract",
                    "idx_stock_underwriting_supply_status"
            )),
            Map.entry("stock_security_allocation_ledger", Set.of(
                    "uk_stock_security_allocation_idempotency",
                    "idx_stock_security_allocation_symbol",
                    "idx_stock_security_allocation_destination",
                    "idx_stock_security_allocation_contract"
            )),
            Map.entry("stock_auto_participant_withdrawal", Set.of(
                    "uk_stock_auto_participant_withdrawal_user",
                    "idx_stock_auto_participant_withdrawal_account",
                    "idx_stock_auto_participant_withdrawal_created"
            )),
            Map.entry("stock_auto_participant_share_return", Set.of(
                    "idx_stock_auto_share_return_receiver"
            ))
    );

    private final DataSource dataSource;
    private final ObjectProvider<BuildProperties> buildPropertiesProvider;
    private final String schemaVersion;

    public StockSchemaReadinessValidator(
            @Qualifier("pubMasterDatasource") DataSource dataSource,
            ObjectProvider<BuildProperties> buildPropertiesProvider,
            @Value("${STOCK_SCHEMA_VERSION:2026-07-31-auto-participant-v5-cutover}") String schemaVersion
    ) {
        this.dataSource = dataSource;
        this.buildPropertiesProvider = buildPropertiesProvider;
        this.schemaVersion = schemaVersion;
    }

    @Override
    public void afterSingletonsInstantiated() {
        try {
            run(null);
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Stock schema readiness validation failed", ex);
        }
    }

    public void run(ApplicationArguments args) throws Exception {
        List<String> missing = new ArrayList<>();
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData metadata = connection.getMetaData();
            String catalog = connection.getCatalog();
            Map<String, Map<String, Boolean>> columnsByTable =
                    readColumnMetadata(metadata, catalog);
            Map<String, String> checkClauses = readCheckClauses(connection);
            for (Map.Entry<String, Set<String>> requirement : REQUIRED_COLUMNS.entrySet()) {
                Set<String> actualColumns = columnsByTable
                        .getOrDefault(normalize(requirement.getKey()), Map.of())
                        .keySet();
                if (actualColumns.isEmpty()) {
                    missing.add(requirement.getKey() + " table");
                    continue;
                }
                for (String requiredColumn : requirement.getValue()) {
                    if (!actualColumns.contains(requiredColumn)) {
                        missing.add(requirement.getKey() + "." + requiredColumn + " column");
                    }
                }
            }
            for (Map.Entry<String, Set<String>> legacyColumns : FORBIDDEN_LEGACY_COLUMNS.entrySet()) {
                Set<String> actualColumns = columnsByTable
                        .getOrDefault(normalize(legacyColumns.getKey()), Map.of())
                        .keySet();
                for (String forbiddenColumn : legacyColumns.getValue()) {
                    if (actualColumns.contains(forbiddenColumn)) {
                        missing.add(legacyColumns.getKey() + "." + forbiddenColumn + " legacy column removal");
                    }
                }
            }
            for (String forbiddenTable : FORBIDDEN_LEGACY_TABLES) {
                if (!columnsByTable
                        .getOrDefault(normalize(forbiddenTable), Map.of())
                        .isEmpty()) {
                    missing.add(forbiddenTable + " legacy table removal");
                }
            }
            for (Map.Entry<String, Set<String>> requirement : REQUIRED_INDEXES.entrySet()) {
                Set<String> actualIndexes = readIndexes(metadata, catalog, requirement.getKey());
                for (String requiredIndex : requirement.getValue()) {
                    if (!actualIndexes.contains(requiredIndex)) {
                        missing.add(requirement.getKey() + "." + requiredIndex + " index");
                    }
                }
            }
            for (Map.Entry<String, Set<String>> requirement : REQUIRED_NOT_NULL_COLUMNS.entrySet()) {
                Map<String, Boolean> actualColumns = columnsByTable.getOrDefault(
                        normalize(requirement.getKey()),
                        Map.of()
                );
                for (String requiredColumn : requirement.getValue()) {
                    if (Boolean.TRUE.equals(actualColumns.get(normalize(requiredColumn)))) {
                        missing.add(
                                requirement.getKey() + "." + requiredColumn + " NOT NULL constraint"
                        );
                    }
                }
            }
            for (Map.Entry<String, Set<String>> requirement : REQUIRED_CHECK_TOKENS.entrySet()) {
                String checkClause = checkClauses.get(normalize(requirement.getKey()));
                if (checkClause == null) {
                    missing.add(requirement.getKey() + " CHECK constraint");
                    continue;
                }
                String normalizedClause = normalize(checkClause);
                for (String requiredToken : requirement.getValue()) {
                    if (!normalizedClause.contains(normalize(requiredToken))) {
                        missing.add(requirement.getKey() + " CHECK token " + requiredToken);
                    }
                }
            }
            for (Map.Entry<String, Set<String>> requirement
                    : REQUIRED_CANONICAL_CHECK_FRAGMENTS.entrySet()) {
                String checkClause = checkClauses.get(normalize(requirement.getKey()));
                if (checkClause == null) {
                    continue;
                }
                String canonicalClause = canonicalCheckClause(checkClause);
                for (String requiredFragment : requirement.getValue()) {
                    if (!canonicalClause.contains(requiredFragment)) {
                        missing.add(
                                requirement.getKey()
                                        + " CHECK fragment "
                                        + requiredFragment
                        );
                    }
                }
            }
            for (Map.Entry<String, Set<String>> requirement : REQUIRED_EXACT_CHECK_LITERALS.entrySet()) {
                String checkClause = checkClauses.get(normalize(requirement.getKey()));
                if (checkClause == null) {
                    missing.add(requirement.getKey() + " CHECK constraint");
                    continue;
                }
                Set<String> actualLiterals = extractCheckLiterals(checkClause);
                if (!actualLiterals.equals(requirement.getValue())) {
                    missing.add(requirement.getKey() + " exact allowed values");
                }
            }
            for (Map.Entry<String, Set<String>> requirement : FORBIDDEN_CHECK_TOKENS.entrySet()) {
                String checkClause = checkClauses.get(normalize(requirement.getKey()));
                if (checkClause == null) {
                    continue;
                }
                String normalizedClause = normalize(checkClause);
                for (String forbiddenToken : requirement.getValue()) {
                    if (normalizedClause.contains(normalize(forbiddenToken))) {
                        missing.add(
                                requirement.getKey() + " CHECK forbidden token " + forbiddenToken
                        );
                    }
                }
            }
            for (String forbiddenCheck : FORBIDDEN_LEGACY_CHECKS) {
                if (checkClauses.containsKey(normalize(forbiddenCheck))) {
                    missing.add(forbiddenCheck + " legacy CHECK removal");
                }
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "Stock EOD schema is not ready; apply the canonical stock-back-service DDL migrations before restart: "
                            + String.join(", ", missing)
            );
        }
        BuildProperties buildProperties = buildPropertiesProvider.getIfAvailable();
        String buildVersion = buildProperties == null
                ? "unknown"
                : firstNonBlank(buildProperties.get("sha"), buildProperties.getVersion(), "unknown");
        log.info(
                "Stock EOD schema readiness passed: buildVersion={}, schemaVersion={}",
                buildVersion,
                firstNonBlank(schemaVersion, "unapplied")
        );
    }

    private Map<String, Map<String, Boolean>> readColumnMetadata(
            DatabaseMetaData metadata,
            String catalog
    ) throws SQLException {
        Map<String, Map<String, Boolean>> columnsByTable = new LinkedHashMap<>();
        try (ResultSet rows = metadata.getColumns(catalog, null, "%", "%")) {
            while (rows.next()) {
                String tableName = normalize(rows.getString("TABLE_NAME"));
                String columnName = normalize(rows.getString("COLUMN_NAME"));
                boolean nullable =
                        rows.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls;
                columnsByTable
                        .computeIfAbsent(tableName, ignored -> new LinkedHashMap<>())
                        .put(columnName, nullable);
            }
        }
        return columnsByTable;
    }

    private Set<String> readIndexes(
            DatabaseMetaData metadata,
            String catalog,
            String tableName
    ) throws SQLException {
        Set<String> indexes = new LinkedHashSet<>();
        readIndexes(metadata, catalog, tableName, indexes);
        if (indexes.isEmpty()) {
            readIndexes(metadata, catalog, tableName.toUpperCase(Locale.ROOT), indexes);
        }
        return indexes;
    }

    private void readIndexes(
            DatabaseMetaData metadata,
            String catalog,
            String tableName,
            Set<String> indexes
    ) throws SQLException {
        try (ResultSet rows = metadata.getIndexInfo(catalog, null, tableName, false, false)) {
            while (rows.next()) {
                String indexName = rows.getString("INDEX_NAME");
                if (indexName != null) {
                    indexes.add(normalize(indexName));
                }
            }
        }
    }

    private Map<String, String> readCheckClauses(Connection connection) throws SQLException {
        String productName = connection.getMetaData().getDatabaseProductName();
        String normalizedProductName = normalize(productName);
        boolean mysql = normalizedProductName.contains("mysql");
        boolean h2 = normalizedProductName.contains("h2");
        String sql = mysql
                ? MYSQL_ENFORCED_CHECK_CLAUSES_SQL
                : h2
                ? """
                  select "CONSTRAINT_NAME", "CHECK_CLAUSE"
                    from "INFORMATION_SCHEMA"."CHECK_CONSTRAINTS"
                   where lower("CONSTRAINT_SCHEMA") = lower(current_schema)
                  """
                : """
                  select constraint_name, check_clause
                   from information_schema.check_constraints
                   where constraint_schema = current_schema
                  """;
        Map<String, String> clauses = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    clauses.put(
                            normalize(rows.getString(1)),
                            rows.getString(2)
                    );
                }
            }
        }
        return clauses;
    }

    static Set<String> extractCheckLiterals(String checkClause) {
        Set<String> literals = new LinkedHashSet<>();
        String portableCheckClause = checkClause.replace("\\'", "'");
        Matcher matcher = CHECK_LITERAL_PATTERN.matcher(portableCheckClause);
        while (matcher.find()) {
            literals.add(normalize(matcher.group(1).replace("''", "'")));
        }
        return literals;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    private static String canonicalCheckClause(String value) {
        return normalize(value)
                .replace("`", "")
                .replace("\"", "")
                .replaceAll("\\s+", "");
    }

    private String firstNonBlank(String... candidates) {
        for (String candidate : candidates) {
            if (candidate != null && !candidate.isBlank()) {
                return candidate.trim();
            }
        }
        return "unknown";
    }

    private static Map<String, Set<String>> requiredColumns() {
        Map<String, Set<String>> requirements = new LinkedHashMap<>();
        requirements.put("stock_account", Set.of("participant_category", "self_trade_group_id"));
        requirements.put("stock_market_participant", Set.of(
                "id", "participant_code", "display_name", "participant_type", "status",
                "self_trade_group_id", "created_at", "updated_at"
        ));
        requirements.put("stock_market_participant_account", Set.of(
                "id", "participant_id", "account_id", "account_role", "desk_code",
                "effective_from", "effective_to", "status", "created_at", "updated_at"
        ));
        requirements.put("stock_market_policy_version", Set.of(
                "id", "policy_scope", "scope_key", "version_no", "effective_business_date",
                "status", "config_json", "change_reason", "changed_by", "created_at", "updated_at"
        ));
        requirements.put("stock_order_strategy_origin", Set.of(
                "order_id", "origin_type", "participant_id", "portfolio_id",
                "decision_run_id", "liquidity_mandate_id", "underwriting_contract_id",
                "role_transfer_plan_id", "policy_version", "created_at"
        ));
        requirements.put(
                "stock_scaled_market_liquidity_distribution_plan",
                Set.of(
                        "plan_id", "contract_version", "symbol",
                        "source_account_id", "source_participant_category",
                        "target_account_id", "target_liquidity_mandate_id",
                        "target_participant_id", "funding_source_account_id",
                        "status", "open_slot", "target_quantity",
                        "reference_daily_volume",
                        "daily_quantity_limit", "max_order_quantity",
                        "source_opening_quantity",
                        "source_opening_reserved_quantity",
                        "target_opening_quantity", "target_opening_cash",
                        "funding_source_opening_cash", "submitted_quantity",
                        "filled_quantity", "filled_amount",
                        "transferred_cash_amount", "source_business_date",
                        "effective_business_date", "state_reason",
                        "change_reason", "created_by", "created_at",
                        "scheduled_by", "scheduled_at", "activated_at",
                        "completed_at", "failed_at", "failure_message",
                        "updated_at"
                )
        );
        requirements.put(
                "stock_scaled_market_liquidity_distribution_source_order",
                Set.of("plan_id", "source_order_id", "linked_at")
        );
        requirements.put("stock_market_business_state", Set.of(
                "state_id", "active_business_date", "preparing_business_date", "raw_simulation_date", "version"
        ));
        requirements.put("stock_market_session_fence", Set.of(
                "market_type", "symbol", "business_date", "session_epoch", "session_state", "version"
        ));
        requirements.put("stock_auto_participant_cash_flow_run", Set.of(
                "run_key", "operation", "last_account_id", "processed_count",
                "completed_at", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_participant_profile_config", Set.of(
                "behavior_model_version",
                "decision_frequency_multiplier", "orders_per_decision_multiplier",
                "pricing_mode", "exit_mode", "inventory_mode"
        ));
        requirements.put("stock_auto_participant", Set.of(
                "behavior_seed"
        ));
        requirements.put("stock_order", Set.of(
                "origin_type", "self_trade_group_id",
                "funding_budget_type", "expires_at", "auto_review_horizon_seconds",
                "auto_next_review_at", "auto_profile_type", "auto_behavior_model_version",
                "auto_policy_version", "auto_behavior_event_sequence", "auto_decision_trace",
                "auto_intent_id", "decision_urgency",
                "post_only", "cancel_reason"
        ));
        requirements.put("stock_scaled_market_contract", Set.of(
                "contract_version", "reference_market", "reference_date",
                "baseline_close_run_id", "baseline_business_date", "market_scale_rate",
                "target_mature_symbol_count", "target_issued_shares",
                "target_market_capitalization", "target_daily_volume",
                "target_daily_turnover_lower", "target_daily_turnover_upper",
                "effective_business_date", "share_rebase_plan_id",
                "price_capital_rebase_plan_id", "role_capacity_plan_id",
                "status", "change_reason",
                "created_by", "created_at", "schedule_reason", "scheduled_by",
                "scheduled_at", "activated_at", "retired_at"
        ));
        requirements.put("stock_scaled_market_symbol_target", Set.of(
                "contract_version", "symbol", "target_issued_share_weight",
                "target_market_cap_weight", "target_issued_shares",
                "target_tradable_shares", "target_reference_price",
                "target_market_capitalization", "target_daily_volume",
                "pre_rebase_issued_shares",
                "pre_rebase_tradable_shares",
                "pre_rebase_reference_price",
                "distributed_tradable_share_rate", "lifecycle_status",
                "activation_business_date", "created_at", "updated_at"
        ));
        requirements.put("stock_scaled_market_symbol_maturity_change", Set.of(
                "change_id", "contract_version", "symbol",
                "source_lifecycle_status", "target_lifecycle_status",
                "source_contract_distributed_share_rate",
                "observed_distributed_share_rate",
                "source_issued_shares", "source_tradable_shares",
                "source_underwriter_quantity", "source_close_run_id",
                "source_business_date", "effective_business_date",
                "change_reason", "changed_by", "created_at"
        ));
        requirements.put("stock_auto_participant_population_contract", Set.of(
                "contract_version", "engine_participant_count",
                "target_auto_submitted_order_count",
                "target_auto_participant_aum", "target_auto_participant_aum_rate",
                "capital_basis", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_profile_cohort", Set.of(
                "profile_type", "represented_population_count",
                "execution_account_count", "target_aum",
                "target_partition_count", "attention_scale", "policy_version",
                "enabled", "updated_at"
        ));
        requirements.put("stock_auto_profile_runtime_state", Set.of(
                "profile_type", "last_evaluated_at", "last_order_at",
                "last_router_evaluated_at", "last_selected_at",
                "last_activation_score", "last_activation_reason",
                "last_market_fingerprint", "activation_count",
                "next_forced_wakeup_at", "wakeup_cursor_user_key",
                "created_at", "updated_at"
        ));
        requirements.put("stock_auto_profile_population_contract", Set.of(
                "contract_version", "represented_population_count",
                "execution_account_count", "target_scaled_household_equity_aum",
                "manual_participant_aum_snapshot",
                "target_auto_participant_aum", "model_contract",
                "effective_business_date", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_profile_symbol_config", Set.of(
                "profile_type", "symbol", "enabled", "intensity", "updated_at"
        ));
        requirements.put("stock_scaled_market_rebase_plan", Set.of(
                "plan_id", "contract_version", "rebase_stage",
                "source_close_run_id", "source_business_date",
                "source_state_version", "effective_business_date", "status",
                "target_numeric_value", "target_numeric_unit",
                "change_reason", "created_by", "created_at",
                "scheduled_at", "scheduled_by", "applied_at", "failed_at",
                "failure_message"
        ));
        requirements.put("stock_scaled_market_rebase_symbol_plan", Set.of(
                "plan_id", "symbol", "source_issued_shares",
                "source_tradable_shares", "source_reference_price",
                "source_initial_price", "source_previous_close",
                "source_price_provider", "source_price_time",
                "source_holding_quantity", "source_holder_count",
                "source_reserved_quantity", "source_underwriter_quantity",
                "target_issued_shares", "target_tradable_shares",
                "target_reference_price", "target_market_capitalization",
                "issued_share_delta", "tradable_share_delta",
                "current_holding_reconciled",
                "current_structure_matches_source", "created_at"
        ));
        requirements.put("stock_scaled_market_rebase_holding_plan", Set.of(
                "plan_id", "account_id", "symbol", "allocation_bucket",
                "source_quantity", "target_quantity", "quantity_delta",
                "source_reserved_quantity", "source_average_price",
                "target_average_price", "remainder_rank", "created_at"
        ));
        requirements.put(
                "stock_scaled_market_rebase_capital_cohort_plan",
                Set.of(
                        "plan_id", "participant_category", "capital_basis",
                        "current_account_count", "baseline_account_count",
                        "source_cash", "baseline_cash",
                        "baseline_holding_market_value", "baseline_aum",
                        "baseline_market_capitalization", "target_aum_rate",
                        "target_aum", "target_holding_market_value",
                        "target_cash", "cash_delta", "created_at"
                )
        );
        requirements.put("stock_scaled_market_rebase_account_plan", Set.of(
                "plan_id", "account_id", "account_status",
                "participant_category", "baseline_snapshot_present",
                "source_cash_balance", "baseline_cash_balance",
                "baseline_holding_market_value", "baseline_aum",
                "target_holding_market_value", "target_cash_balance",
                "cash_delta", "allocation_basis", "allocation_weight",
                "remainder_rank", "created_at"
        ));
        requirements.put("stock_scaled_market_role_capacity_plan", Set.of(
                "plan_id", "price_capital_plan_id",
                "target_liquidity_mandate_count",
                "target_auto_market_config_count",
                "target_institution_portfolio_count",
                "target_institution_mandate_count",
                "target_institution_gross_participation_rate",
                "minimum_institution_buy_participation_rate",
                "minimum_institution_sell_participation_rate", "created_at"
        ));
        requirements.put(
                "stock_scaled_market_auto_market_capacity_plan",
                Set.of(
                        "plan_id", "symbol", "source_enabled",
                        "source_max_order_quantity",
                        "target_max_order_quantity",
                        "source_order_ttl_seconds",
                        "source_tradable_shares",
                        "target_tradable_shares",
                        "max_order_float_rate",
                        "target_daily_volume", "created_at"
                )
        );
        requirements.put("stock_scaled_market_lp_capacity_plan", Set.of(
                "plan_id", "mandate_id", "account_id", "symbol",
                "source_policy_version", "target_policy_version",
                "source_reference_daily_volume",
                "target_reference_daily_volume",
                "source_max_order_quantity", "target_max_order_quantity",
                "source_target_inventory_quantity",
                "target_target_inventory_quantity",
                "source_inventory_band_quantity",
                "target_inventory_band_quantity",
                "source_daily_loss_limit_amount",
                "target_daily_loss_limit_amount",
                "source_tradable_shares", "target_tradable_shares",
                "source_account_nav", "target_account_nav",
                "inventory_band_float_rate", "daily_loss_nav_rate",
                "created_at"
        ));
        requirements.put(
                "stock_scaled_market_institution_capacity_plan",
                Set.of(
                        "plan_id", "portfolio_id", "account_id",
                        "portfolio_code", "investment_style",
                        "source_policy_version", "target_policy_version",
                        "symbol", "source_mandate_id",
                        "source_base_symbol_weight",
                        "target_base_symbol_weight",
                        "source_max_portfolio_allocation_rate",
                        "target_max_portfolio_allocation_rate",
                        "source_reference_daily_volume",
                        "target_reference_daily_volume",
                        "source_daily_participation_rate",
                        "target_daily_participation_rate",
                        "target_min_portfolio_allocation_rate",
                        "target_price_pressure_sensitivity",
                        "target_momentum_sensitivity",
                        "target_value_sensitivity",
                        "target_report_sensitivity", "created_at"
                )
        );
        requirements.put(
                "stock_scaled_market_role_redistribution_plan",
                Set.of(
                        "plan_id", "contract_version",
                        "role_capacity_plan_id", "status", "open_slot",
                        "source_business_date", "source_state_version",
                        "target_cash_buffer",
                        "target_transfer_quantity",
                        "target_transfer_amount",
                        "source_lp_account_count",
                        "source_lp_opening_cash",
                        "source_lp_capital_withdrawal",
                        "recipient_account_count",
                        "recipient_opening_cash",
                        "recipient_opening_aum",
                        "theoretical_minimum_capital_transfer",
                        "planned_capital_transfer",
                        "capital_rounding_excess",
                        "effective_business_date", "state_reason",
                        "change_reason", "created_by", "created_at",
                        "scheduled_by", "scheduled_at", "activated_at",
                        "completed_at", "failed_at",
                        "failure_message", "updated_at"
                )
        );
        requirements.put(
                "stock_scaled_market_role_redistribution_symbol_plan",
                Set.of(
                        "plan_id", "symbol",
                        "source_lp_account_id",
                        "source_lp_participant_id",
                        "source_lp_mandate_id",
                        "source_lp_policy_version",
                        "source_lp_self_trade_group_id",
                        "source_holding_quantity",
                        "source_reserved_quantity",
                        "target_inventory_quantity",
                        "target_inventory_band_quantity",
                        "target_final_quantity",
                        "target_transfer_quantity",
                        "reference_price", "target_transfer_amount",
                        "source_opening_cash",
                        "source_capital_withdrawal",
                        "source_target_cash",
                        "capital_remainder_rank", "created_at"
                )
        );
        requirements.put(
                "stock_scaled_market_role_redistribution_recipient_plan",
                Set.of(
                        "plan_id", "account_id",
                        "participant_category",
                        "source_self_trade_group_id",
                        "source_institution_policy_version",
                        "source_base_stock_allocation_rate",
                        "source_max_stock_allocation_rate",
                        "source_cash",
                        "source_holding_market_value",
                        "source_aum", "allocation_weight",
                        "target_cash_buffer",
                        "base_spendable_cash",
                        "additional_purchase_budget",
                        "target_purchase_budget",
                        "target_purchase_amount",
                        "target_capital_transfer",
                        "target_final_cash",
                        "target_final_aum",
                        "target_final_stock_market_value",
                        "target_final_stock_allocation_rate",
                        "buffer_remainder_rank",
                        "purchase_remainder_rank", "created_at"
                )
        );
        requirements.put(
                "stock_scaled_market_role_redistribution_recipient_holding_plan",
                Set.of(
                        "plan_id", "account_id", "symbol",
                        "source_quantity",
                        "source_reserved_quantity",
                        "source_average_price",
                        "reference_price",
                        "source_market_value", "created_at"
                )
        );
        requirements.put(
                "stock_scaled_market_role_redistribution_allocation_plan",
                Set.of(
                        "plan_id", "symbol", "target_account_id",
                        "target_quantity", "reference_price",
                        "target_amount", "remainder_rank", "created_at"
                )
        );
        requirements.put(
                "stock_scaled_market_role_redistribution_order_link",
                Set.of(
                        "order_id", "plan_id", "pair_id", "symbol",
                        "source_account_id", "target_account_id",
                        "order_account_id", "side",
                        "submitted_business_date",
                        "submitted_quantity", "reference_price",
                        "created_at"
                )
        );
        requirements.put("stock_market_reference_volume_snapshot", Set.of(
                "simulation_trade_date", "symbol", "reference_daily_volume",
                "observed_daily_volume", "observed_business_date",
                "target_daily_volume", "target_contract_version",
                "tradable_shares", "source", "completed_history_days",
                "calculated_at", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_participant_v5_daily_state", Set.of(
                "simulation_trade_date", "account_id", "user_key", "profile_type",
                "model_version", "participant_config_version", "activity_state", "activity_session",
                "daily_seed", "event_sequence", "fatigue_score", "fatigue_updated_at",
                "submitted_order_count", "submitted_notional",
                "observed_submission_count", "observed_submission_notional",
                "observed_execution_count",
                "observed_execution_notional", "observed_cancel_count", "observed_cancel_load",
                "last_attention_at",
                "last_decision_at", "last_order_at", "last_result_reason", "last_hold_reason",
                "optimistic_version", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_participant_v5_runtime_failure", Set.of(
                "id", "simulation_trade_date", "failed_at", "failure_stage",
                "profile_type", "failure_class", "error_message", "created_at"
        ));
        requirements.put("stock_auto_participant_v5_calibration_snapshot", Set.of(
                "close_run_id", "simulation_trade_date", "contract_version",
                "model_version", "target_symbol_count", "observed_symbol_count",
                "engine_participant_count", "observed_participant_state_count",
                "active_participant_count",
                "participant_identity_mismatch_count",
                "target_daily_volume", "observed_daily_volume", "daily_volume_gap",
                "volume_attainment_rate", "target_daily_turnover_lower",
                "target_daily_turnover_upper", "observed_daily_turnover",
                "turnover_band_status", "market_execution_count",
                "market_submitted_order_count", "market_cancelled_order_count",
                "session_close_cancelled_order_count",
                "auto_submitted_order_count", "auto_cancelled_order_count",
                "auto_quantity_target_lower", "auto_quantity_target_upper",
                "auto_submitted_quantity", "auto_submission_band_status",
                "auto_executed_buy_quantity", "auto_executed_sell_quantity",
                "auto_executed_gross_quantity", "auto_execution_band_status",
                "target_auto_submitted_order_count",
                "auto_submitted_order_count_lower",
                "auto_submitted_order_count_upper",
                "auto_order_count_band_status",
                "auto_submitting_participant_count",
                "auto_cancelled_remaining_quantity",
                "basis_order_contract_violation_count",
                "target_institution_gross_participation_rate",
                "minimum_institution_buy_participation_rate",
                "minimum_institution_sell_participation_rate",
                "institution_buy_quantity", "institution_sell_quantity",
                "institution_buy_participation_rate",
                "institution_sell_participation_rate",
                "institution_gross_participation_rate",
                "institution_account_side_share_rate",
                "institution_gross_attainment_rate",
                "institution_gross_target_attained",
                "institution_buy_minimum_attained",
                "institution_sell_minimum_attained",
                "institution_participation_observed",
                "reference_capacity_mismatch_count",
                "share_structure_mismatch_count", "calibration_passed",
                "blocker_codes", "created_at", "updated_at"
        ));
        requirements.put(
                "stock_auto_participant_v5_calibration_symbol_snapshot",
                Set.of(
                        "close_run_id", "symbol", "calibration_priority",
                        "target_issued_shares", "observed_issued_shares",
                        "target_tradable_shares", "observed_tradable_shares",
                        "target_daily_volume", "observed_daily_volume",
                        "daily_volume_gap", "target_daily_volume_rate",
                        "observed_daily_volume_rate", "volume_attainment_rate",
                        "target_reference_price", "observed_close_price",
                        "target_daily_turnover", "observed_daily_turnover",
                        "execution_count", "reference_capacity_matched",
                        "share_structure_matched", "created_at"
                )
        );
        requirements.put("stock_auto_participant_v5_order_schedule", Set.of(
                "account_id", "user_key", "profile_type", "partition_id", "behavior_model_version",
                "simulation_trade_date", "next_attention_at", "next_profile_evaluation_at",
                "next_execution_retry_at", "next_run_at",
                "last_run_at", "lease_until", "lease_owner", "priority", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_participant_execution_retry", Set.of(
                "source_order_id", "account_id", "symbol", "execution_objective", "side",
                "retry_at", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_participant_order_intent", Set.of(
                "id", "simulation_trade_date", "account_id", "symbol",
                "intent_family", "execution_objective", "side",
                "target_quantity", "filled_quantity", "open_quantity", "remaining_quantity",
                "active_child_order_id", "active_child_quantity",
                "active_child_filled_quantity", "deadline_at", "status",
                "model_version", "behavior_event_sequence", "superseded_by",
                "optimistic_version", "created_at", "updated_at"
        ));
        requirements.put("stock_institution_portfolio", Set.of(
                "id", "participant_id", "account_id", "portfolio_code", "display_name",
                "investment_style", "execution_mode", "status",
                "base_stock_allocation_rate", "min_stock_allocation_rate",
                "max_stock_allocation_rate", "primary_regime_weight",
                "asset_preference_sensitivity", "volatility_sensitivity",
                "entry_threshold_rate", "exit_threshold_rate",
                "daily_turnover_limit_rate", "max_decision_turnover_rate",
                "decision_interval_minutes", "build_horizon_days",
                "build_participation_rate", "rebalance_horizon_days",
                "passive_expiry_escalation_count",
                "next_decision_at", "policy_version",
                "created_at", "updated_at"
        ));
        requirements.put("stock_institution_symbol_mandate", Set.of(
                "id", "portfolio_id", "symbol", "base_symbol_weight",
                "min_portfolio_allocation_rate", "max_portfolio_allocation_rate",
                "price_pressure_sensitivity", "momentum_sensitivity",
                "value_sensitivity", "report_sensitivity", "reference_daily_volume",
                "daily_participation_rate", "enabled", "created_at", "updated_at"
        ));
        requirements.put("stock_institution_decision_run", Set.of(
                "id", "decision_slot", "simulation_trade_date", "portfolio_id",
                "execution_mode", "policy_version", "deterministic_seed",
                "status", "error_message", "created_at", "completed_at"
        ));
        requirements.put("stock_institution_decision_item", Set.of(
                "decision_run_id", "symbol",
                "primary_price_pressure", "primary_asset_preference_pressure",
                "primary_volatility_pressure", "primary_liquidity_pressure",
                "primary_execution_aggression_pressure", "secondary_price_pressure",
                "secondary_asset_preference_pressure", "secondary_volatility_pressure",
                "secondary_liquidity_pressure", "secondary_execution_aggression_pressure",
                "blended_price_pressure", "blended_asset_preference_pressure",
                "blended_volatility_pressure", "blended_liquidity_pressure",
                "blended_execution_aggression_pressure", "return_5_day",
                "return_20_day", "report_pressure", "current_price",
                "liquid_asset_amount", "actual_quantity", "open_buy_quantity",
                "open_sell_quantity", "projected_quantity", "actual_allocation_rate",
                "projected_allocation_rate", "base_allocation_rate",
                "target_stock_allocation_rate", "target_allocation_rate",
                "target_amount", "raw_trade_amount", "gated_trade_amount",
                "gated_quantity", "target_quantity", "execution_program_generation",
                "program_remaining_quantity",
                "program_committed_quantity", "residual_target_amount",
                "execution_urgency_rate", "effective_participation_rate",
                "intraday_market_volume", "pov_headroom_quantity",
                "scheduled_daily_quantity", "schedule_headroom_quantity",
                "program_schedule_trade_date",
                "execution_program_status", "program_started_trade_date",
                "program_target_completion_date",
                "action", "decision_reason", "gate_reason",
                "reference_daily_volume", "remaining_daily_quantity_budget",
                "remaining_daily_notional_budget", "created_at"
        ));
        requirements.put("stock_institution_daily_budget", Set.of(
                "simulation_trade_date", "portfolio_id", "symbol",
                "reference_daily_volume", "gross_quantity_limit", "gross_notional_limit",
                "planned_buy_quantity", "planned_sell_quantity", "planned_buy_amount",
                "planned_sell_amount", "submitted_buy_amount", "submitted_sell_amount",
                "executed_buy_amount", "executed_sell_amount", "policy_version",
                "version", "created_at", "updated_at"
        ));
        requirements.put("stock_institution_order_intent", Set.of(
                "decision_run_id", "symbol", "portfolio_id", "participant_id",
                "account_id", "side", "requested_quantity", "planned_amount",
                "reference_daily_volume",
                "execution_aggression_pressure", "execution_urgency_rate",
                "policy_version", "execution_program_generation", "status",
                "attempt_count", "submitted_order_id", "submitted_price", "submitted_quantity",
                "submission_reason", "created_at", "updated_at", "submitted_at"
        ));
        requirements.put("stock_institution_execution_program", Set.of(
                "portfolio_id", "symbol", "policy_version", "program_generation",
                "side", "status",
                "arrival_price",
                "target_quantity", "remaining_quantity", "committed_quantity",
                "target_amount", "residual_target_amount",
                "cumulative_filled_quantity", "cumulative_filled_amount",
                "started_trade_date", "target_completion_date", "urgency_rate",
                "effective_participation_rate", "intraday_market_volume",
                "pov_headroom_quantity", "scheduled_daily_quantity",
                "schedule_headroom_quantity", "schedule_trade_date",
                "last_decision_run_id", "last_order_id",
                "last_order_status", "consecutive_passive_expiry_count",
                "completed_at", "version", "created_at", "updated_at"
        ));
        requirements.put("stock_liquidity_mandate", Set.of(
                "id", "participant_id", "account_id", "symbol", "mandate_code",
                "execution_mode", "status", "contract_start_date", "contract_end_date",
                "target_spread_ticks", "max_spread_ticks", "max_order_quantity",
                "reference_daily_volume", "target_open_participation_rate",
                "max_open_participation_rate", "max_single_order_participation_rate",
                "external_depth_levels", "max_external_depth_participation_rate",
                "daily_execution_participation_rate", "daily_submission_multiplier",
                "target_inventory_quantity", "inventory_band_quantity",
                "inventory_skew_ticks", "primary_regime_weight",
                "liquidity_size_sensitivity", "volatility_spread_max_ticks",
                "price_regime_max_skew_ticks", "passive_only",
                "minimum_quote_lifetime_seconds", "reprice_threshold_ticks",
                "order_ttl_seconds",
                "quote_interval_seconds", "daily_loss_limit_amount",
                "next_quote_at", "policy_version", "created_at", "updated_at"
        ));
        requirements.put("stock_liquidity_daily_state", Set.of(
                "simulation_trade_date", "mandate_id", "reference_daily_volume",
                "execution_quantity_limit", "submission_quantity_limit",
                "submitted_buy_quantity", "submitted_sell_quantity",
                "submitted_buy_amount", "submitted_sell_amount",
                "cancelled_buy_quantity", "cancelled_sell_quantity",
                "executed_buy_quantity", "executed_sell_quantity",
                "executed_buy_amount", "executed_sell_amount", "realized_profit",
                "unrealized_profit", "opening_net_asset_value",
                "current_net_asset_value", "risk_profit",
                "opening_inventory_quantity", "opening_inventory_mark_price",
                "inventory_market_move_profit",
                "controllable_risk_profit",
                "target_buy_open_quantity", "target_sell_open_quantity",
                "last_open_buy_quantity", "last_open_sell_quantity",
                "external_buy_depth_quantity", "external_sell_depth_quantity",
                "last_bid_price", "last_ask_price", "last_inventory_quantity",
                "last_projected_inventory_quantity", "blended_price_pressure",
                "blended_volatility_pressure", "blended_liquidity_pressure",
                "state_status", "gate_reason", "quote_run_count", "limit_breached",
                "eligible_regular_seconds", "bid_covered_seconds",
                "ask_covered_seconds", "two_sided_covered_seconds",
                "last_coverage_observed_at", "quote_gap_count",
                "current_quote_gap_seconds", "max_quote_gap_seconds",
                "policy_version", "version", "created_at", "updated_at"
        ));
        requirements.put("stock_liquidity_transition", Set.of(
                "id", "transition_key", "symbol", "mandate_id", "participant_id",
                "liquidity_account_id", "source_account_id", "legacy_account_id",
                "stage", "reference_daily_volume", "seed_inventory_quantity",
                "seed_cash_amount", "transferred_inventory_quantity",
                "transferred_cash_amount", "effective_business_date",
                "legacy_disabled_at", "legacy_retired_at", "activated_at", "requested_by",
                "change_reason", "policy_version", "created_at", "updated_at"
        ));
        requirements.put("stock_underwriting_contract", Set.of(
                "id", "contract_code", "corporate_action_id", "symbol",
                "participant_id", "account_id", "total_issue_quantity",
                "tradable_allocation_quantity", "locked_allocation_quantity",
                "external_allocation_quantity", "underwritten_quantity", "issue_price",
                "underwriting_type", "stabilization_start_date", "stabilization_end_date",
                "stabilization_quantity_limit", "stabilization_amount_limit",
                "status", "policy_version", "created_at", "updated_at"
        ));
        requirements.put("stock_underwriting_daily_supply_state", Set.of(
                "simulation_trade_date", "underwriting_contract_id",
                "reference_daily_volume", "submission_quantity_limit",
                "submission_amount_limit", "submitted_quantity", "submitted_amount",
                "generated_order_count", "cancelled_order_count",
                "last_order_price", "state_status", "gate_reason",
                "policy_version", "version", "created_at", "updated_at"
        ));
        requirements.put("stock_security_allocation_ledger", Set.of(
                "id", "idempotency_key", "event_type", "corporate_action_id",
                "underwriting_contract_id", "source_account_id",
                "destination_account_id", "symbol", "quantity", "unit_price",
                "allocation_reason", "tradability_status",
                "effective_business_date", "unlock_business_date", "created_at"
        ));
        requirements.put("stock_auto_participant_position_state", Set.of(
                "account_id", "symbol", "position_opened_business_date", "holding_trading_days",
                "average_down_rounds", "last_average_down_business_date", "peak_close_price",
                "last_seen_business_date", "updated_at"
        ));
        requirements.put("stock_auto_participant_performance_state", Set.of(
                "account_id", "recent_profitable_trading_days", "recent_closed_trading_days",
                "last_seen_business_date", "updated_at"
        ));
        requirements.put("stock_auto_participant_funding_budget", Set.of(
                "id", "account_id", "budget_type", "source_key", "source_symbol",
                "corporate_action_id", "corporate_action_entitlement_id", "granted_amount",
                "available_amount", "reserved_amount", "spent_amount", "expires_business_date",
                "status", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_participant_order_budget", Set.of(
                "order_id", "budget_id", "allocated_amount", "remaining_reserved_amount",
                "spent_amount", "released_amount", "created_at", "updated_at"
        ));
        requirements.put("stock_auto_participant_withdrawal", Set.of(
                "id", "participant_user_key", "account_id", "returned_cash_amount",
                "returned_share_quantity", "returned_symbol_count", "created_by", "created_at"
        ));
        requirements.put("stock_auto_participant_share_return", Set.of(
                "withdrawal_id", "symbol", "receiver_account_id",
                "receiver_role", "transfer_reason",
                "quantity", "source_average_price", "created_at"
        ));
        requirements.put("stock_post_close_cycle", Set.of(
                "id", "business_date", "scope_type", "scope_key", "cycle_kind", "phase", "status",
                "phase_revision", "version", "owner_id", "lease_until", "next_retry_at", "close_run_id",
                "settlement_eligible_at", "attempt_count", "build_version", "schema_version",
                "eod_contract_version"
        ));
        requirements.put("stock_post_close_phase_attempt", Set.of(
                "cycle_id", "phase", "attempt_no", "batch_job_execution_id", "owner_id", "status",
                "error_code", "error_message", "build_version", "schema_version", "eod_contract_version"
        ));
        requirements.put("stock_post_close_readiness_check", Set.of(
                "close_cycle_id", "check_code", "display_order", "check_status",
                "failure_count", "message", "checked_at"
        ));
        requirements.put("stock_post_close_cycle_metric", Set.of(
                "close_cycle_id", "close_run_id", "captured_open_order_count", "cancelled_order_count",
                "released_buy_cash", "released_sell_quantity",
                "settlement_target_account_count", "account_snapshot_count", "holding_snapshot_count",
                "price_snapshot_count", "open_order_summary_count", "reconciliation_mismatch_count",
                "settled_account_count", "settlement_missing_account_count"
        ));
        requirements.put("stock_holding_snapshot", Set.of(
                "close_cycle_id", "close_run_id", "account_id", "symbol", "quantity", "reserved_quantity",
                "average_price", "evaluation_price", "snapshot_at"
        ));
        requirements.put("stock_close_account_snapshot", Set.of(
                "close_cycle_id", "close_run_id", "account_id", "user_key", "account_status",
                "participant_category", "participant_profile_type",
                "settlement_target", "pre_cancel_cash", "pre_cancel_order_reserved_cash",
                "subscription_reserved_cash", "post_cancel_cash", "external_net_cash_flow",
                "cash_flow_watermark_id", "holding_market_value", "holding_quantity",
                "reserved_sell_quantity", "holding_position_count", "reconciliation_status", "snapshot_at"
        ));
        requirements.put("stock_close_price_snapshot", Set.of(
                "close_cycle_id", "close_run_id", "symbol", "close_price", "previous_close", "price_time",
                "price_provider", "last_execution_id", "order_book_symbol", "snapshot_at"
        ));
        requirements.put("stock_close_open_order_summary", Set.of(
                "close_cycle_id", "close_run_id", "symbol", "pre_cancel_open_order_count",
                "pre_cancel_buy_order_count", "pre_cancel_sell_order_count",
                "pre_cancel_remaining_buy_quantity", "pre_cancel_remaining_sell_quantity",
                "pre_cancel_reserved_buy_cash", "pre_cancel_reserved_sell_quantity",
                "post_cancel_open_order_count", "reconciliation_status", "snapshot_at"
        ));
        requirements.put("stock_close_open_order_snapshot", Set.of(
                "close_cycle_id", "close_run_id", "order_id", "account_id", "symbol", "side",
                "source_order_status", "remaining_quantity", "reserved_cash", "captured_at", "released_at"
        ));
        requirements.put("stock_batch_job_signal", Set.of(
                "status", "requested_business_date", "requested_session_epoch", "expected_cycle_id",
                "eligible_at", "next_attempt_at", "attempt_count", "max_attempts", "claim_token",
                "lease_until", "failure_class"
        ));
        requirements.put("stock_corporate_action_processing", Set.of(
                "action_id", "account_scope_key", "action_phase", "effective_business_date",
                "status", "attempt_count", "processed_count", "amount", "quantity"
        ));
        requirements.put("stock_corporate_action", Set.of(
                "record_date", "entitlement_close_cycle_id", "entitlement_close_run_id"
        ));
        requirements.put("stock_corporate_action_entitlement", Set.of(
                "subscribed_share_quantity", "subscribed_cash_amount", "forfeited_share_quantity", "status"
        ));
        requirements.put("stock_account_cash_flow", Set.of(
                "corporate_action_id", "corporate_action_entitlement_id", "effective_business_date"
        ));
        requirements.put("stock_market_population_expansion", Set.of(
                "expansion_id", "contract_version",
                "source_auto_participant_count", "target_auto_participant_count",
                "source_institution_portfolio_count", "target_institution_portfolio_count",
                "auto_cash_amount", "auto_holding_quantity", "auto_holding_cost_amount",
                "institution_cash_amount", "institution_holding_quantity",
                "institution_holding_cost_amount", "effective_business_date", "status",
                "target_auto_participant_aum", "source_work_count",
                "completed_source_work_count", "failure_message", "completed_at"
        ));
        requirements.put("stock_market_population_expansion_work", Set.of(
                "expansion_id", "source_account_id", "source_user_key", "profile_type",
                "target_group_size", "generated_child_count", "source_cash_amount",
                "source_recurring_cash_amount", "recurring_cash_interval_value",
                "recurring_cash_interval_unit", "status", "failure_message", "updated_at"
        ));
        requirements.put("stock_market_population_expansion_account", Set.of(
                "expansion_id", "source_account_id", "child_ordinal", "account_id",
                "user_key", "profile_type", "allocated_cash_amount",
                "allocated_recurring_cash_amount", "created_at"
        ));
        requirements.put("stock_market_population_expansion_holding", Set.of(
                "expansion_id", "source_account_id", "symbol", "quantity",
                "reserved_quantity", "average_price"
        ));
        requirements.put("stock_account_asset_transfer", Set.of(
                "transfer_id", "expansion_id", "source_account_id", "target_account_id",
                "participant_category", "symbol", "quantity", "average_price",
                "transfer_amount", "effective_business_date"
        ));
        requirements.put("portfolio_snapshot", Set.of(
                "close_cycle_id", "close_run_id", "pending_subscription_asset",
                "holding_quantity", "reserved_sell_quantity",
                "holding_position_count", "net_contribution", "total_profit", "return_rate_status",
                "input_hash", "calculation_version", "data_quality_status",
                "source_build_version"
        ));
        requirements.put("stock_execution_daily_account_snapshot", Set.of(
                "close_run_id", "account_id", "execution_amount", "last_executed_at"
        ));
        requirements.put("stock_execution_account_day_summary", Set.of(
                "simulation_trade_date", "account_id", "execution_count", "buy_quantity", "sell_quantity",
                "gross_amount", "buy_gross_amount", "sell_gross_amount", "buy_net_amount", "sell_net_amount",
                "fee_amount", "tax_amount", "realized_profit", "last_executed_at", "updated_at"
        ));
        return Map.copyOf(requirements);
    }
}
