USE STOCK_SERVICE;

SET @stock_institution_portfolio_build_columns = CONCAT_WS(', ',
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_portfolio'
         AND column_name = 'build_horizon_days') = 0,
     'ADD COLUMN build_horizon_days INT NOT NULL DEFAULT 20 AFTER decision_interval_minutes',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_portfolio'
         AND column_name = 'build_participation_rate') = 0,
     'ADD COLUMN build_participation_rate DECIMAL(8,6) NOT NULL DEFAULT 0.080000 AFTER build_horizon_days',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_portfolio'
         AND column_name = 'rebalance_horizon_days') = 0,
     'ADD COLUMN rebalance_horizon_days INT NOT NULL DEFAULT 10 AFTER build_participation_rate',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_portfolio'
         AND column_name = 'passive_expiry_escalation_count') = 0,
     'ADD COLUMN passive_expiry_escalation_count INT NOT NULL DEFAULT 3 AFTER rebalance_horizon_days',
     NULL)
);
SET @stock_institution_portfolio_build_columns_sql = IF(
  @stock_institution_portfolio_build_columns = '',
  'SELECT 1',
  CONCAT(
    'ALTER TABLE stock_institution_portfolio ',
    @stock_institution_portfolio_build_columns
  )
);
PREPARE stock_institution_portfolio_build_columns_stmt
  FROM @stock_institution_portfolio_build_columns_sql;
EXECUTE stock_institution_portfolio_build_columns_stmt;
DEALLOCATE PREPARE stock_institution_portfolio_build_columns_stmt;

SET @stock_institution_decision_program_columns = CONCAT_WS(', ',
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'target_quantity') = 0,
     'ADD COLUMN target_quantity BIGINT NOT NULL DEFAULT 0 AFTER gated_quantity',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'execution_program_generation') = 0,
     'ADD COLUMN execution_program_generation BIGINT NOT NULL DEFAULT 0 AFTER target_quantity',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'program_remaining_quantity') = 0,
     'ADD COLUMN program_remaining_quantity BIGINT NOT NULL DEFAULT 0 AFTER execution_program_generation',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'program_committed_quantity') = 0,
     'ADD COLUMN program_committed_quantity BIGINT NOT NULL DEFAULT 0 AFTER program_remaining_quantity',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'residual_target_amount') = 0,
     'ADD COLUMN residual_target_amount DECIMAL(19,2) NOT NULL DEFAULT 0.00 AFTER program_committed_quantity',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'execution_urgency_rate') = 0,
     'ADD COLUMN execution_urgency_rate DECIMAL(8,6) NOT NULL DEFAULT 0.000000 AFTER residual_target_amount',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'effective_participation_rate') = 0,
     'ADD COLUMN effective_participation_rate DECIMAL(8,6) NOT NULL DEFAULT 0.000000 AFTER execution_urgency_rate',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'intraday_market_volume') = 0,
     'ADD COLUMN intraday_market_volume BIGINT NOT NULL DEFAULT 0 AFTER effective_participation_rate',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'pov_headroom_quantity') = 0,
     'ADD COLUMN pov_headroom_quantity BIGINT NOT NULL DEFAULT 0 AFTER intraday_market_volume',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'scheduled_daily_quantity') = 0,
     'ADD COLUMN scheduled_daily_quantity BIGINT NOT NULL DEFAULT 0 AFTER pov_headroom_quantity',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'schedule_headroom_quantity') = 0,
     'ADD COLUMN schedule_headroom_quantity BIGINT NOT NULL DEFAULT 0 AFTER scheduled_daily_quantity',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'program_schedule_trade_date') = 0,
     'ADD COLUMN program_schedule_trade_date DATE NULL AFTER schedule_headroom_quantity',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'execution_program_status') = 0,
     'ADD COLUMN execution_program_status VARCHAR(30) NOT NULL DEFAULT ''COMPLETED'' AFTER program_schedule_trade_date',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'program_started_trade_date') = 0,
     'ADD COLUMN program_started_trade_date DATE NULL AFTER execution_program_status',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_decision_item'
         AND column_name = 'program_target_completion_date') = 0,
     'ADD COLUMN program_target_completion_date DATE NULL AFTER program_started_trade_date',
     NULL)
);
SET @stock_institution_decision_program_columns_sql = IF(
  @stock_institution_decision_program_columns = '',
  'SELECT 1',
  CONCAT(
    'ALTER TABLE stock_institution_decision_item ',
    @stock_institution_decision_program_columns
  )
);
PREPARE stock_institution_decision_program_columns_stmt
  FROM @stock_institution_decision_program_columns_sql;
EXECUTE stock_institution_decision_program_columns_stmt;
DEALLOCATE PREPARE stock_institution_decision_program_columns_stmt;

SET @stock_institution_intent_program_columns = CONCAT_WS(', ',
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_order_intent'
         AND column_name = 'execution_urgency_rate') = 0,
     'ADD COLUMN execution_urgency_rate DECIMAL(8,6) NOT NULL DEFAULT 0.000000 AFTER execution_aggression_pressure',
     NULL),
  IF((SELECT COUNT(*) FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name = 'stock_institution_order_intent'
         AND column_name = 'execution_program_generation') = 0,
     'ADD COLUMN execution_program_generation BIGINT NULL AFTER policy_version',
     NULL)
);
SET @stock_institution_intent_program_columns_sql = IF(
  @stock_institution_intent_program_columns = '',
  'SELECT 1',
  CONCAT(
    'ALTER TABLE stock_institution_order_intent ',
    @stock_institution_intent_program_columns
  )
);
PREPARE stock_institution_intent_program_columns_stmt
  FROM @stock_institution_intent_program_columns_sql;
EXECUTE stock_institution_intent_program_columns_stmt;
DEALLOCATE PREPARE stock_institution_intent_program_columns_stmt;

CREATE TABLE IF NOT EXISTS stock_institution_execution_program (
  portfolio_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  policy_version BIGINT NOT NULL,
  program_generation BIGINT NOT NULL,
  side VARCHAR(10) NOT NULL,
  status VARCHAR(30) NOT NULL,
  arrival_price DECIMAL(19,2) NOT NULL,
  target_quantity BIGINT NOT NULL,
  remaining_quantity BIGINT NOT NULL,
  committed_quantity BIGINT NOT NULL,
  target_amount DECIMAL(19,2) NOT NULL,
  residual_target_amount DECIMAL(19,2) NOT NULL,
  cumulative_filled_quantity BIGINT NOT NULL DEFAULT 0,
  cumulative_filled_amount DECIMAL(19,2) NOT NULL DEFAULT 0.00,
  started_trade_date DATE NULL,
  target_completion_date DATE NULL,
  urgency_rate DECIMAL(8,6) NOT NULL,
  effective_participation_rate DECIMAL(8,6) NOT NULL,
  intraday_market_volume BIGINT NOT NULL,
  pov_headroom_quantity BIGINT NOT NULL,
  scheduled_daily_quantity BIGINT NOT NULL,
  schedule_headroom_quantity BIGINT NOT NULL,
  schedule_trade_date DATE NOT NULL,
  last_decision_run_id BIGINT NULL,
  last_order_id BIGINT NULL,
  last_order_status VARCHAR(30) NULL,
  consecutive_passive_expiry_count INT NOT NULL DEFAULT 0,
  completed_at DATETIME NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (portfolio_id, symbol),
  KEY idx_stock_institution_execution_program_status (
    status, target_completion_date, portfolio_id, symbol
  ),
  KEY idx_stock_institution_execution_program_order (last_order_id),
  CONSTRAINT chk_stock_institution_execution_program_side CHECK (
    CASE side WHEN 'BUY' THEN 1 WHEN 'SELL' THEN 1 WHEN 'HOLD' THEN 1 ELSE 0 END = 1
  ),
  CONSTRAINT chk_stock_institution_execution_program_status CHECK (
    CASE status
      WHEN 'ACTIVE' THEN 1
      WHEN 'WAITING_MINIMUM_LOT' THEN 1
      WHEN 'COMPLETED' THEN 1
      WHEN 'CANCELLED' THEN 1
      ELSE 0
    END = 1
  ),
  CONSTRAINT chk_stock_institution_execution_program_quantity CHECK (
    target_quantity >= 0
    AND remaining_quantity >= 0
    AND committed_quantity >= 0
    AND committed_quantity <= target_quantity
    AND cumulative_filled_quantity >= 0
    AND cumulative_filled_quantity + remaining_quantity + committed_quantity
        <= target_quantity
  ),
  CONSTRAINT chk_stock_institution_execution_program_amount CHECK (
    arrival_price >= 0
    AND
    target_amount >= 0
    AND residual_target_amount >= 0
    AND cumulative_filled_amount >= 0
  ),
  CONSTRAINT chk_stock_institution_execution_program_rate CHECK (
    urgency_rate BETWEEN 0 AND 1
    AND effective_participation_rate BETWEEN 0 AND 0.200000
    AND intraday_market_volume >= 0
    AND pov_headroom_quantity >= 0
    AND scheduled_daily_quantity >= 0
    AND schedule_headroom_quantity BETWEEN 0 AND scheduled_daily_quantity
    AND consecutive_passive_expiry_count >= 0
  ),
  CONSTRAINT chk_stock_institution_execution_program_version CHECK (
    policy_version > 0 AND program_generation > 0 AND version >= 0
  )
);

SET @stock_institution_execution_program_expiry_column_exists = (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_institution_execution_program'
     AND column_name = 'consecutive_passive_expiry_count'
);
SET @stock_institution_execution_program_add_expiry_column_sql = IF(
  @stock_institution_execution_program_expiry_column_exists = 0,
  'ALTER TABLE stock_institution_execution_program ADD COLUMN consecutive_passive_expiry_count INT NOT NULL DEFAULT 0 AFTER last_order_status',
  'SELECT 1'
);
PREPARE stock_institution_execution_program_add_expiry_column_stmt
  FROM @stock_institution_execution_program_add_expiry_column_sql;
EXECUTE stock_institution_execution_program_add_expiry_column_stmt;
DEALLOCATE PREPARE stock_institution_execution_program_add_expiry_column_stmt;

SET @stock_institution_portfolio_build_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_institution_portfolio'
     AND constraint_name = 'chk_stock_institution_portfolio_build'
     AND constraint_type = 'CHECK'
);
SET @stock_institution_portfolio_drop_build_check_sql = IF(
  @stock_institution_portfolio_build_check_exists = 1,
  'ALTER TABLE stock_institution_portfolio DROP CHECK chk_stock_institution_portfolio_build',
  'SELECT 1'
);
PREPARE stock_institution_portfolio_drop_build_check_stmt
  FROM @stock_institution_portfolio_drop_build_check_sql;
EXECUTE stock_institution_portfolio_drop_build_check_stmt;
DEALLOCATE PREPARE stock_institution_portfolio_drop_build_check_stmt;

ALTER TABLE stock_institution_portfolio
  ADD CONSTRAINT chk_stock_institution_portfolio_build CHECK (
    build_horizon_days BETWEEN 1 AND 60
    AND build_participation_rate > 0
    AND build_participation_rate <= 0.200000
    AND rebalance_horizon_days BETWEEN 1 AND 60
    AND passive_expiry_escalation_count BETWEEN 1 AND 20
  );

SET @stock_institution_execution_program_rate_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_institution_execution_program'
     AND constraint_name = 'chk_stock_institution_execution_program_rate'
     AND constraint_type = 'CHECK'
);
SET @stock_institution_execution_program_drop_rate_check_sql = IF(
  @stock_institution_execution_program_rate_check_exists = 1,
  'ALTER TABLE stock_institution_execution_program DROP CHECK chk_stock_institution_execution_program_rate',
  'SELECT 1'
);
PREPARE stock_institution_execution_program_drop_rate_check_stmt
  FROM @stock_institution_execution_program_drop_rate_check_sql;
EXECUTE stock_institution_execution_program_drop_rate_check_stmt;
DEALLOCATE PREPARE stock_institution_execution_program_drop_rate_check_stmt;

ALTER TABLE stock_institution_execution_program
  ADD CONSTRAINT chk_stock_institution_execution_program_rate CHECK (
    urgency_rate BETWEEN 0 AND 1
    AND effective_participation_rate BETWEEN 0 AND 0.200000
    AND intraday_market_volume >= 0
    AND pov_headroom_quantity >= 0
    AND scheduled_daily_quantity >= 0
    AND schedule_headroom_quantity BETWEEN 0 AND scheduled_daily_quantity
    AND consecutive_passive_expiry_count >= 0
  );

SET @stock_institution_decision_trade_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_institution_decision_item'
     AND constraint_name = 'chk_stock_institution_decision_item_trade'
     AND constraint_type = 'CHECK'
);
SET @stock_institution_decision_drop_trade_check_sql = IF(
  @stock_institution_decision_trade_check_exists = 1,
  'ALTER TABLE stock_institution_decision_item DROP CHECK chk_stock_institution_decision_item_trade',
  'SELECT 1'
);
PREPARE stock_institution_decision_drop_trade_check_stmt
  FROM @stock_institution_decision_drop_trade_check_sql;
EXECUTE stock_institution_decision_drop_trade_check_stmt;
DEALLOCATE PREPARE stock_institution_decision_drop_trade_check_stmt;

ALTER TABLE stock_institution_decision_item
  ADD CONSTRAINT chk_stock_institution_decision_item_trade CHECK (
    target_amount >= 0
    AND raw_trade_amount >= 0
    AND gated_trade_amount >= 0
    AND gated_trade_amount <= raw_trade_amount
    AND gated_quantity >= 0
    AND target_quantity >= 0
    AND execution_program_generation >= 0
    AND program_remaining_quantity >= 0
    AND program_committed_quantity >= 0
    AND residual_target_amount >= 0
    AND execution_urgency_rate BETWEEN 0 AND 1
    AND effective_participation_rate BETWEEN 0 AND 0.200000
    AND intraday_market_volume >= 0
    AND pov_headroom_quantity >= 0
    AND scheduled_daily_quantity >= 0
    AND schedule_headroom_quantity BETWEEN 0 AND scheduled_daily_quantity
    AND reference_daily_volume > 0
    AND remaining_daily_quantity_budget >= 0
    AND remaining_daily_notional_budget >= 0
  );

SET @stock_institution_decision_program_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_institution_decision_item'
     AND constraint_name = 'chk_stock_institution_decision_item_program_status'
     AND constraint_type = 'CHECK'
);
SET @stock_institution_decision_drop_program_check_sql = IF(
  @stock_institution_decision_program_check_exists = 1,
  'ALTER TABLE stock_institution_decision_item DROP CHECK chk_stock_institution_decision_item_program_status',
  'SELECT 1'
);
PREPARE stock_institution_decision_drop_program_check_stmt
  FROM @stock_institution_decision_drop_program_check_sql;
EXECUTE stock_institution_decision_drop_program_check_stmt;
DEALLOCATE PREPARE stock_institution_decision_drop_program_check_stmt;

ALTER TABLE stock_institution_decision_item
  ADD CONSTRAINT chk_stock_institution_decision_item_program_status CHECK (
    CASE execution_program_status
      WHEN 'ACTIVE' THEN 1
      WHEN 'WAITING_MINIMUM_LOT' THEN 1
      WHEN 'COMPLETED' THEN 1
      ELSE 0
    END = 1
  );

SET @stock_institution_intent_pressure_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_institution_order_intent'
     AND constraint_name = 'chk_stock_institution_order_intent_pressure'
     AND constraint_type = 'CHECK'
);
SET @stock_institution_intent_drop_pressure_check_sql = IF(
  @stock_institution_intent_pressure_check_exists = 1,
  'ALTER TABLE stock_institution_order_intent DROP CHECK chk_stock_institution_order_intent_pressure',
  'SELECT 1'
);
PREPARE stock_institution_intent_drop_pressure_check_stmt
  FROM @stock_institution_intent_drop_pressure_check_sql;
EXECUTE stock_institution_intent_drop_pressure_check_stmt;
DEALLOCATE PREPARE stock_institution_intent_drop_pressure_check_stmt;

ALTER TABLE stock_institution_order_intent
  ADD CONSTRAINT chk_stock_institution_order_intent_pressure CHECK (
    execution_aggression_pressure BETWEEN -1 AND 1
    AND execution_urgency_rate BETWEEN 0 AND 1
    AND (
      execution_program_generation IS NULL
      OR execution_program_generation > 0
    )
  );
