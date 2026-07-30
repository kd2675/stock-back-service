USE STOCK_SERVICE;

-- Stage-based V3 rollout contract:
-- * explicit execution objectives
-- * one authoritative fatigue calculation fed by cumulative ledgers
-- * a 3,000 second default TTL for newly created auto-market configs
-- * backward-compatible policy JSON enrichment

ALTER TABLE stock_auto_market_config
  MODIFY COLUMN order_ttl_seconds INT NOT NULL DEFAULT 3000;

SET @behavior_rare_large_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_daily_behavior_state'
       AND column_name = 'rare_large_order_count'
);
SET @behavior_add_rare_large_sql := IF(
    @behavior_rare_large_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       ADD COLUMN rare_large_order_count BIGINT NOT NULL DEFAULT 0
       AFTER submitted_notional'
);
PREPARE behavior_add_rare_large_stmt FROM @behavior_add_rare_large_sql;
EXECUTE behavior_add_rare_large_stmt;
DEALLOCATE PREPARE behavior_add_rare_large_stmt;

SET @behavior_observed_submitted_count_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_daily_behavior_state'
       AND column_name = 'observed_submitted_order_count'
);
SET @behavior_add_observed_submitted_count_sql := IF(
    @behavior_observed_submitted_count_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       ADD COLUMN observed_submitted_order_count BIGINT NOT NULL DEFAULT 0
       AFTER rare_large_order_count'
);
PREPARE behavior_add_observed_submitted_count_stmt
    FROM @behavior_add_observed_submitted_count_sql;
EXECUTE behavior_add_observed_submitted_count_stmt;
DEALLOCATE PREPARE behavior_add_observed_submitted_count_stmt;

SET @behavior_observed_submitted_notional_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_daily_behavior_state'
       AND column_name = 'observed_submitted_notional'
);
SET @behavior_add_observed_submitted_notional_sql := IF(
    @behavior_observed_submitted_notional_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       ADD COLUMN observed_submitted_notional DECIMAL(24,2) NOT NULL DEFAULT 0.00
       AFTER observed_submitted_order_count'
);
PREPARE behavior_add_observed_submitted_notional_stmt
    FROM @behavior_add_observed_submitted_notional_sql;
EXECUTE behavior_add_observed_submitted_notional_stmt;
DEALLOCATE PREPARE behavior_add_observed_submitted_notional_stmt;

SET @behavior_observed_rare_large_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_daily_behavior_state'
       AND column_name = 'observed_rare_large_order_count'
);
SET @behavior_add_observed_rare_large_sql := IF(
    @behavior_observed_rare_large_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_daily_behavior_state
       ADD COLUMN observed_rare_large_order_count BIGINT NOT NULL DEFAULT 0
       AFTER observed_submitted_notional'
);
PREPARE behavior_add_observed_rare_large_stmt
    FROM @behavior_add_observed_rare_large_sql;
EXECUTE behavior_add_observed_rare_large_stmt;
DEALLOCATE PREPARE behavior_add_observed_rare_large_stmt;

SET @order_objective_check_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_order'
       AND constraint_name = 'chk_stock_order_decision_urgency'
       AND constraint_type = 'CHECK'
);
SET @order_drop_objective_check_sql := IF(
    @order_objective_check_exists,
    'ALTER TABLE stock_order DROP CHECK chk_stock_order_decision_urgency',
    'SELECT 1'
);
PREPARE order_drop_objective_check_stmt FROM @order_drop_objective_check_sql;
EXECUTE order_drop_objective_check_stmt;
DEALLOCATE PREPARE order_drop_objective_check_stmt;

ALTER TABLE stock_order
  ADD CONSTRAINT chk_stock_order_decision_urgency CHECK (
    decision_urgency IS NULL OR CASE `decision_urgency`
      WHEN 'VOLUNTARY' THEN 1
      WHEN 'RISK_REDUCTION' THEN 1
      WHEN 'MANDATORY_CLOSE' THEN 1
      WHEN 'OPERATIONAL_QUOTE' THEN 1
      WHEN 'POSITION_TARGET' THEN 1
      WHEN 'POSITION_EXIT' THEN 1
      WHEN 'PORTFOLIO_REBALANCE' THEN 1
      WHEN 'TAKE_PROFIT' THEN 1
      WHEN 'STOP_LOSS' THEN 1
      WHEN 'HOLDING_PERIOD_EXIT' THEN 1
      WHEN 'SESSION_CLOSE' THEN 1
      WHEN 'PRICE_LIMIT_EXIT' THEN 1
      WHEN 'FUNDING_ACCUMULATION' THEN 1
      ELSE 0
    END = 1
  );

SET @retry_objective_check_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_execution_retry'
       AND constraint_name = 'chk_stock_auto_execution_retry_objective'
       AND constraint_type = 'CHECK'
);
SET @retry_drop_objective_check_sql := IF(
    @retry_objective_check_exists,
    'ALTER TABLE stock_auto_participant_execution_retry
       DROP CHECK chk_stock_auto_execution_retry_objective',
    'SELECT 1'
);
PREPARE retry_drop_objective_check_stmt FROM @retry_drop_objective_check_sql;
EXECUTE retry_drop_objective_check_stmt;
DEALLOCATE PREPARE retry_drop_objective_check_stmt;

ALTER TABLE stock_auto_participant_execution_retry
  ADD CONSTRAINT chk_stock_auto_execution_retry_objective CHECK (
    execution_objective IN (
      'POSITION_TARGET', 'POSITION_EXIT',
      'PORTFOLIO_REBALANCE', 'TAKE_PROFIT', 'STOP_LOSS',
      'HOLDING_PERIOD_EXIT', 'SESSION_CLOSE', 'PRICE_LIMIT_EXIT',
      'FUNDING_ACCUMULATION'
    )
  );

UPDATE stock_auto_participant_policy_revision
   SET policy_json = JSON_SET(
       policy_json,
       '$.voluntaryAttentionScale',
       COALESCE(JSON_EXTRACT(policy_json, '$.voluntaryAttentionScale'), 1.0),
       '$.executionInterceptOffset',
       COALESCE(JSON_EXTRACT(policy_json, '$.executionInterceptOffset'), 0.0),
       '$.profileFollowThroughScale',
       COALESCE(JSON_EXTRACT(policy_json, '$.profileFollowThroughScale'), 1.0),
       '$.ordinaryChildNotionalRate',
       COALESCE(JSON_EXTRACT(policy_json, '$.ordinaryChildNotionalRate'), 0.003),
       '$.dailyEmergencyTurnoverRate',
       COALESCE(JSON_EXTRACT(policy_json, '$.dailyEmergencyTurnoverRate'), 2.0),
       '$.policyCalibrationId',
       COALESCE(JSON_EXTRACT(policy_json, '$.policyCalibrationId'), 'V3_BASELINE'),
       '$.flowScaleTarget',
       COALESCE(JSON_EXTRACT(policy_json, '$.flowScaleTarget'), 1.0),
       '$.rolloutStage',
       COALESCE(JSON_EXTRACT(policy_json, '$.rolloutStage'), 0)
   )
 WHERE JSON_UNQUOTE(JSON_EXTRACT(policy_json, '$.model')) = 'V3';
