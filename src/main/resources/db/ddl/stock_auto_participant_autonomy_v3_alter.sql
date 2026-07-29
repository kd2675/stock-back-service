-- Auto-participant V3 autonomy contract.
-- Voluntary attention, profile evaluation, and execution retry are independent clocks.

USE STOCK_SERVICE;

SET @schedule_profile_clock_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_order_schedule'
       AND column_name = 'next_profile_evaluation_at'
);
SET @schedule_profile_clock_sql := IF(
    @schedule_profile_clock_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_order_schedule
       ADD COLUMN next_profile_evaluation_at DATETIME NULL AFTER next_attention_at'
);
PREPARE schedule_profile_clock_stmt FROM @schedule_profile_clock_sql;
EXECUTE schedule_profile_clock_stmt;
DEALLOCATE PREPARE schedule_profile_clock_stmt;

SET @schedule_retry_clock_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_order_schedule'
       AND column_name = 'next_execution_retry_at'
);
SET @schedule_retry_clock_sql := IF(
    @schedule_retry_clock_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_order_schedule
       ADD COLUMN next_execution_retry_at DATETIME NULL AFTER next_profile_evaluation_at'
);
PREPARE schedule_retry_clock_stmt FROM @schedule_retry_clock_sql;
EXECUTE schedule_retry_clock_stmt;
DEALLOCATE PREPARE schedule_retry_clock_stmt;

SET @schedule_next_run_check_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_order_schedule'
       AND constraint_name = 'chk_stock_auto_order_schedule_next_run'
       AND constraint_type = 'CHECK'
);
SET @schedule_next_run_check_current := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints table_constraint
      JOIN information_schema.check_constraints check_constraint
        ON check_constraint.constraint_schema = table_constraint.constraint_schema
       AND check_constraint.constraint_name = table_constraint.constraint_name
     WHERE table_constraint.table_schema = DATABASE()
       AND table_constraint.table_name = 'stock_auto_participant_order_schedule'
       AND table_constraint.constraint_name = 'chk_stock_auto_order_schedule_next_run'
       AND table_constraint.constraint_type = 'CHECK'
       AND LOWER(check_constraint.check_clause) LIKE '%next_profile_evaluation_at%'
       AND LOWER(check_constraint.check_clause) LIKE '%next_execution_retry_at%'
);
SET @schedule_drop_next_run_check_sql := IF(
    @schedule_next_run_check_exists AND NOT @schedule_next_run_check_current,
    'ALTER TABLE stock_auto_participant_order_schedule
       DROP CHECK chk_stock_auto_order_schedule_next_run',
    'SELECT 1'
);
PREPARE schedule_drop_next_run_check_stmt FROM @schedule_drop_next_run_check_sql;
EXECUTE schedule_drop_next_run_check_stmt;
DEALLOCATE PREPARE schedule_drop_next_run_check_stmt;

UPDATE stock_auto_participant_order_schedule
   SET next_run_at = CASE
       WHEN next_attention_at IS NULL
        AND next_profile_evaluation_at IS NULL
        AND next_execution_retry_at IS NULL THEN NULL
       ELSE LEAST(
           COALESCE(next_attention_at, '9999-12-31 23:59:59'),
           COALESCE(next_profile_evaluation_at, '9999-12-31 23:59:59'),
           COALESCE(next_execution_retry_at, '9999-12-31 23:59:59')
       )
   END;

SET @schedule_add_next_run_check_sql := IF(
    @schedule_next_run_check_current,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_order_schedule
       ADD CONSTRAINT chk_stock_auto_order_schedule_next_run CHECK (
         (
           next_run_at IS NULL
           AND next_attention_at IS NULL
           AND next_profile_evaluation_at IS NULL
           AND next_execution_retry_at IS NULL
         )
         OR (
           next_run_at IS NOT NULL
           AND (
             next_run_at <=> next_attention_at
             OR next_run_at <=> next_profile_evaluation_at
             OR next_run_at <=> next_execution_retry_at
           )
           AND (next_attention_at IS NULL OR next_run_at <= next_attention_at)
           AND (next_profile_evaluation_at IS NULL OR next_run_at <= next_profile_evaluation_at)
           AND (next_execution_retry_at IS NULL OR next_run_at <= next_execution_retry_at)
         )
       )'
);
PREPARE schedule_add_next_run_check_stmt FROM @schedule_add_next_run_check_sql;
EXECUTE schedule_add_next_run_check_stmt;
DEALLOCATE PREPARE schedule_add_next_run_check_stmt;

CREATE TABLE IF NOT EXISTS stock_auto_participant_execution_retry (
  source_order_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  execution_objective VARCHAR(30) NOT NULL,
  side VARCHAR(10) NOT NULL,
  retry_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (source_order_id),
  KEY idx_stock_auto_execution_retry_due (account_id, retry_at, source_order_id),
  CONSTRAINT chk_stock_auto_execution_retry_objective CHECK (
    execution_objective IN ('POSITION_TARGET', 'POSITION_EXIT')
  ),
  CONSTRAINT chk_stock_auto_execution_retry_side CHECK (
    side IN ('BUY', 'SELL')
  )
);

SET @retry_side_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_execution_retry'
       AND column_name = 'side'
);
SET @retry_add_side_sql := IF(
    @retry_side_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_execution_retry
       ADD COLUMN side VARCHAR(10) NULL AFTER execution_objective'
);
PREPARE retry_add_side_stmt FROM @retry_add_side_sql;
EXECUTE retry_add_side_stmt;
DEALLOCATE PREPARE retry_add_side_stmt;

UPDATE stock_auto_participant_execution_retry retry
LEFT JOIN stock_order source_order
  ON source_order.id = retry.source_order_id
 AND source_order.account_id = retry.account_id
 AND source_order.symbol = retry.symbol
   SET retry.side = source_order.side
 WHERE retry.side IS NULL;

DELETE FROM stock_auto_participant_execution_retry
 WHERE side IS NULL
    OR side NOT IN ('BUY', 'SELL');

SET @retry_side_nullable := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_execution_retry'
       AND column_name = 'side'
       AND is_nullable = 'YES'
);
SET @retry_require_side_sql := IF(
    @retry_side_nullable,
    'ALTER TABLE stock_auto_participant_execution_retry
       MODIFY COLUMN side VARCHAR(10) NOT NULL',
    'SELECT 1'
);
PREPARE retry_require_side_stmt FROM @retry_require_side_sql;
EXECUTE retry_require_side_stmt;
DEALLOCATE PREPARE retry_require_side_stmt;

SET @retry_side_check_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_execution_retry'
       AND constraint_name = 'chk_stock_auto_execution_retry_side'
       AND constraint_type = 'CHECK'
);
SET @retry_add_side_check_sql := IF(
    @retry_side_check_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_execution_retry
       ADD CONSTRAINT chk_stock_auto_execution_retry_side
       CHECK (side IN (''BUY'', ''SELL''))'
);
PREPARE retry_add_side_check_stmt FROM @retry_add_side_check_sql;
EXECUTE retry_add_side_check_stmt;
DEALLOCATE PREPARE retry_add_side_check_stmt;

-- recovery_factor belonged to the deleted global guard. Rebuild the legacy
-- combined value check only when that old column is still part of it.
SET @behavior_values_check_has_recovery := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints table_constraint
      JOIN information_schema.check_constraints check_constraint
        ON check_constraint.constraint_schema = table_constraint.constraint_schema
       AND check_constraint.constraint_name = table_constraint.constraint_name
     WHERE table_constraint.table_schema = DATABASE()
       AND table_constraint.table_name = 'stock_auto_participant_daily_behavior_state'
       AND table_constraint.constraint_name = 'chk_stock_auto_behavior_values'
       AND table_constraint.constraint_type = 'CHECK'
       AND LOWER(check_constraint.check_clause) LIKE '%recovery_factor%'
);
SET @behavior_drop_values_check_sql := IF(
    @behavior_values_check_has_recovery,
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       DROP CHECK chk_stock_auto_behavior_values',
    'SELECT 1'
);
PREPARE behavior_drop_values_check_stmt FROM @behavior_drop_values_check_sql;
EXECUTE behavior_drop_values_check_stmt;
DEALLOCATE PREPARE behavior_drop_values_check_stmt;

SET @behavior_recovery_check_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_daily_behavior_state'
       AND constraint_name = 'chk_stock_auto_behavior_recovery'
       AND constraint_type = 'CHECK'
);
SET @behavior_drop_recovery_check_sql := IF(
    @behavior_recovery_check_exists,
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       DROP CHECK chk_stock_auto_behavior_recovery',
    'SELECT 1'
);
PREPARE behavior_drop_recovery_check_stmt FROM @behavior_drop_recovery_check_sql;
EXECUTE behavior_drop_recovery_check_stmt;
DEALLOCATE PREPARE behavior_drop_recovery_check_stmt;

SET @behavior_recovery_column_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_daily_behavior_state'
       AND column_name = 'recovery_factor'
);
SET @behavior_drop_recovery_column_sql := IF(
    @behavior_recovery_column_exists,
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       DROP COLUMN recovery_factor',
    'SELECT 1'
);
PREPARE behavior_drop_recovery_column_stmt FROM @behavior_drop_recovery_column_sql;
EXECUTE behavior_drop_recovery_column_stmt;
DEALLOCATE PREPARE behavior_drop_recovery_column_stmt;

SET @behavior_add_values_check_sql := IF(
    @behavior_values_check_has_recovery,
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       ADD CONSTRAINT chk_stock_auto_behavior_values CHECK (
         policy_version > 0
         AND participant_config_version > 0
         AND event_sequence >= 0
         AND fatigue_score >= 0
         AND submitted_order_count >= 0
         AND submitted_notional >= 0
         AND observed_execution_count >= 0
         AND observed_execution_notional >= 0
         AND observed_cancel_count >= 0
         AND optimistic_version >= 0
       )',
    'SELECT 1'
);
PREPARE behavior_add_values_check_stmt FROM @behavior_add_values_check_sql;
EXECUTE behavior_add_values_check_stmt;
DEALLOCATE PREPARE behavior_add_values_check_stmt;

SET @profile_pricing_check_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_profile_config'
       AND constraint_name = 'chk_stock_auto_profile_pricing_mode'
       AND constraint_type = 'CHECK'
);
SET @profile_pricing_check_current := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints table_constraint
      JOIN information_schema.check_constraints check_constraint
        ON check_constraint.constraint_schema = table_constraint.constraint_schema
       AND check_constraint.constraint_name = table_constraint.constraint_name
     WHERE table_constraint.table_schema = DATABASE()
       AND table_constraint.table_name = 'stock_auto_participant_profile_config'
       AND table_constraint.constraint_name = 'chk_stock_auto_profile_pricing_mode'
       AND table_constraint.constraint_type = 'CHECK'
       AND LOWER(check_constraint.check_clause) LIKE '%passive_post_only%'
);
SET @profile_drop_pricing_check_sql := IF(
    @profile_pricing_check_exists AND NOT @profile_pricing_check_current,
    'ALTER TABLE stock_auto_participant_profile_config
       DROP CHECK chk_stock_auto_profile_pricing_mode',
    'SELECT 1'
);
PREPARE profile_drop_pricing_check_stmt FROM @profile_drop_pricing_check_sql;
EXECUTE profile_drop_pricing_check_stmt;
DEALLOCATE PREPARE profile_drop_pricing_check_stmt;

-- Keep every active profile visible and editable in the administrator policy
-- surface. Existing administrator overrides are never overwritten.
INSERT IGNORE INTO stock_auto_participant_profile_config(
    profile_type,
    behavior_model_version,
    news_weight,
    momentum_weight,
    contrarian_weight,
    loss_aversion_weight,
    herding_weight,
    market_making_weight,
    overconfidence_weight,
    noise_weight,
    panic_sell_weight,
    dip_buy_weight,
    order_multiplier,
    decision_frequency_multiplier,
    orders_per_decision_multiplier,
    aggression_multiplier,
    price_pressure_sensitivity,
    order_ttl_multiplier,
    quantity_multiplier,
    holding_patience_weight,
    deep_loss_hold_weight,
    profit_taking_weight,
    pricing_mode,
    exit_mode,
    inventory_mode,
    recurring_deposit_amount,
    recurring_deposit_interval_days,
    recurring_deposit_interval_value,
    recurring_deposit_interval_unit,
    updated_at
) VALUES (
    'DIVIDEND_REINVESTOR',
    'V3',
    0.2000,
    0.0800,
    0.2000,
    0.7000,
    0.0500,
    0.0000,
    0.0000,
    0.0500,
    0.0000,
    0.5000,
    0.8000,
    0.3636,
    0.8000,
    0.7500,
    0.6000,
    2.2000,
    0.6500,
    0.9000,
    0.6500,
    0.0800,
    'DIRECTIONAL',
    'HOLD_LOSSES',
    'SIGNAL_DRIVEN',
    0.00,
    1,
    0.0000,
    'DAY',
    CURRENT_TIMESTAMP
);

-- The original V3 rename converted MARKET_MAKER to PASSIVE_LIMIT_TRADER without
-- rewriting a saved legacy default row. Correct only that exact fingerprint so
-- administrator-customized passive policies remain untouched.
UPDATE stock_auto_participant_profile_config
   SET news_weight = 0.1500,
       momentum_weight = 0.0500,
       contrarian_weight = 0.1000,
       loss_aversion_weight = 0.1500,
       herding_weight = 0.0500,
       market_making_weight = 0.4500,
       overconfidence_weight = 0.0500,
       noise_weight = 0.1000,
       panic_sell_weight = 0.0000,
       dip_buy_weight = 0.1000,
       order_multiplier = 0.7000,
       decision_frequency_multiplier = 0.5000,
       orders_per_decision_multiplier = 0.7000,
       aggression_multiplier = 0.2500,
       price_pressure_sensitivity = 0.3000,
       order_ttl_multiplier = 1.4000,
       quantity_multiplier = 0.6500,
       holding_patience_weight = 0.4500,
       deep_loss_hold_weight = 0.2000,
       profit_taking_weight = 0.1500,
       pricing_mode = 'PASSIVE_POST_ONLY',
       exit_mode = 'SIGNAL_DRIVEN',
       inventory_mode = 'SIGNAL_DRIVEN',
       recurring_deposit_amount = 0.00,
       recurring_deposit_interval_days = 1,
       recurring_deposit_interval_value = 0.0000,
       recurring_deposit_interval_unit = 'DAY',
       updated_at = CURRENT_TIMESTAMP
 WHERE profile_type = 'PASSIVE_LIMIT_TRADER'
   AND news_weight = 0.1500
   AND momentum_weight = 0.0500
   AND contrarian_weight = 0.0000
   AND loss_aversion_weight = 0.1000
   AND herding_weight = 0.1000
   AND market_making_weight = 0.9500
   AND overconfidence_weight = 0.0000
   AND noise_weight = 0.0800
   AND panic_sell_weight = 0.0000
   AND dip_buy_weight = 0.0000
   AND order_multiplier = 1.2500
   AND decision_frequency_multiplier = 2.0833
   AND orders_per_decision_multiplier = 1.2500
   AND aggression_multiplier = 0.6500
   AND price_pressure_sensitivity = 0.3000
   AND order_ttl_multiplier = 0.6000
   AND quantity_multiplier = 1.0000
   AND holding_patience_weight = 0.0000
   AND deep_loss_hold_weight = 0.0000
   AND profit_taking_weight = 0.4500
   AND pricing_mode = 'DIRECTIONAL'
   AND exit_mode = 'SIGNAL_DRIVEN'
   AND inventory_mode = 'SIGNAL_DRIVEN'
   AND recurring_deposit_amount = 100000000.00
   AND recurring_deposit_interval_days = 3
   AND recurring_deposit_interval_value = 3.0000
   AND recurring_deposit_interval_unit = 'DAY';

UPDATE stock_auto_participant_profile_config
   SET pricing_mode = 'PASSIVE_POST_ONLY'
 WHERE profile_type = 'PASSIVE_LIMIT_TRADER';

SET @profile_add_pricing_check_sql := IF(
    @profile_pricing_check_current,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_profile_config
       ADD CONSTRAINT chk_stock_auto_profile_pricing_mode CHECK (
         pricing_mode IN (''DIRECTIONAL'', ''PASSIVE_POST_ONLY'')
       )'
);
PREPARE profile_add_pricing_check_stmt FROM @profile_add_pricing_check_sql;
EXECUTE profile_add_pricing_check_stmt;
DEALLOCATE PREPARE profile_add_pricing_check_stmt;

SET @order_objective_check_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_order'
       AND constraint_name = 'chk_stock_order_decision_urgency'
       AND constraint_type = 'CHECK'
);
SET @order_objective_check_current := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints table_constraint
      JOIN information_schema.check_constraints check_constraint
        ON check_constraint.constraint_schema = table_constraint.constraint_schema
       AND check_constraint.constraint_name = table_constraint.constraint_name
     WHERE table_constraint.table_schema = DATABASE()
       AND table_constraint.table_name = 'stock_order'
       AND table_constraint.constraint_name = 'chk_stock_order_decision_urgency'
       AND table_constraint.constraint_type = 'CHECK'
       AND LOWER(check_constraint.check_clause) LIKE '%position_target%'
       AND LOWER(check_constraint.check_clause) LIKE '%position_exit%'
);
SET @order_drop_objective_check_sql := IF(
    @order_objective_check_exists AND NOT @order_objective_check_current,
    'ALTER TABLE stock_order DROP CHECK chk_stock_order_decision_urgency',
    'SELECT 1'
);
PREPARE order_drop_objective_check_stmt FROM @order_drop_objective_check_sql;
EXECUTE order_drop_objective_check_stmt;
DEALLOCATE PREPARE order_drop_objective_check_stmt;

SET @order_add_objective_check_sql := IF(
    @order_objective_check_current,
    'SELECT 1',
    'ALTER TABLE stock_order
       ADD CONSTRAINT chk_stock_order_decision_urgency CHECK (
         decision_urgency IS NULL OR decision_urgency IN (
           ''VOLUNTARY'',
           ''POSITION_TARGET'',
           ''POSITION_EXIT'',
           ''RISK_REDUCTION'',
           ''MANDATORY_CLOSE'',
           ''OPERATIONAL_QUOTE''
         )
       )'
);
PREPARE order_add_objective_check_stmt FROM @order_add_objective_check_sql;
EXECUTE order_add_objective_check_stmt;
DEALLOCATE PREPARE order_add_objective_check_stmt;
