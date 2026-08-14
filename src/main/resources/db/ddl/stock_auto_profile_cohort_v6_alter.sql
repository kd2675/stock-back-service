USE STOCK_SERVICE;

SET @account_status_check_exists := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_account'
     AND constraint_name = 'chk_stock_account_status_valid'
);
SET @account_status_check_sql := IF(
  @account_status_check_exists > 0,
  'ALTER TABLE stock_account DROP CHECK chk_stock_account_status_valid',
  'SELECT 1'
);
PREPARE account_status_check_stmt FROM @account_status_check_sql;
EXECUTE account_status_check_stmt;
DEALLOCATE PREPARE account_status_check_stmt;

ALTER TABLE stock_account
  ADD CONSTRAINT chk_stock_account_status_valid CHECK (
    CASE `status`
      WHEN 'PREPARING' THEN 1
      WHEN 'ACTIVE' THEN 1
      WHEN 'DETACHED' THEN 1
      WHEN 'CLOSED' THEN 1
      ELSE 0
    END = 1
  );

SET @population_target_aum_exists := (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_market_population_expansion'
     AND column_name = 'target_auto_participant_aum'
);
SET @population_target_aum_sql := IF(
  @population_target_aum_exists = 0,
  'ALTER TABLE stock_market_population_expansion ADD COLUMN target_auto_participant_aum DECIMAL(24,2) NULL AFTER target_institution_portfolio_count',
  'SELECT 1'
);
PREPARE population_target_aum_stmt FROM @population_target_aum_sql;
EXECUTE population_target_aum_stmt;
DEALLOCATE PREPARE population_target_aum_stmt;

SET @population_source_work_exists := (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_market_population_expansion'
     AND column_name = 'source_work_count'
);
SET @population_source_work_sql := IF(
  @population_source_work_exists = 0,
  'ALTER TABLE stock_market_population_expansion ADD COLUMN source_work_count INT NOT NULL DEFAULT 0 AFTER status',
  'SELECT 1'
);
PREPARE population_source_work_stmt FROM @population_source_work_sql;
EXECUTE population_source_work_stmt;
DEALLOCATE PREPARE population_source_work_stmt;

SET @population_completed_work_exists := (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_market_population_expansion'
     AND column_name = 'completed_source_work_count'
);
SET @population_completed_work_sql := IF(
  @population_completed_work_exists = 0,
  'ALTER TABLE stock_market_population_expansion ADD COLUMN completed_source_work_count INT NOT NULL DEFAULT 0 AFTER source_work_count',
  'SELECT 1'
);
PREPARE population_completed_work_stmt FROM @population_completed_work_sql;
EXECUTE population_completed_work_stmt;
DEALLOCATE PREPARE population_completed_work_stmt;

SET @population_failure_message_exists := (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_market_population_expansion'
     AND column_name = 'failure_message'
);
SET @population_failure_message_sql := IF(
  @population_failure_message_exists = 0,
  'ALTER TABLE stock_market_population_expansion ADD COLUMN failure_message VARCHAR(1000) NULL AFTER completed_source_work_count',
  'SELECT 1'
);
PREPARE population_failure_message_stmt FROM @population_failure_message_sql;
EXECUTE population_failure_message_stmt;
DEALLOCATE PREPARE population_failure_message_stmt;

ALTER TABLE stock_market_population_expansion
  MODIFY COLUMN completed_at DATETIME NULL;

SET @population_status_check_exists := (
  SELECT COUNT(*) FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_market_population_expansion'
     AND constraint_name = 'chk_stock_market_population_expansion_status'
);
SET @population_status_check_sql := IF(
  @population_status_check_exists > 0,
  'ALTER TABLE stock_market_population_expansion DROP CHECK chk_stock_market_population_expansion_status',
  'SELECT 1'
);
PREPARE population_status_check_stmt FROM @population_status_check_sql;
EXECUTE population_status_check_stmt;
DEALLOCATE PREPARE population_status_check_stmt;

SET @population_progress_check_exists := (
  SELECT COUNT(*) FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_market_population_expansion'
     AND constraint_name = 'chk_stock_market_population_expansion_progress'
);
SET @population_progress_check_sql := IF(
  @population_progress_check_exists > 0,
  'ALTER TABLE stock_market_population_expansion DROP CHECK chk_stock_market_population_expansion_progress',
  'SELECT 1'
);
PREPARE population_progress_check_stmt FROM @population_progress_check_sql;
EXECUTE population_progress_check_stmt;
DEALLOCATE PREPARE population_progress_check_stmt;

ALTER TABLE stock_market_population_expansion
  ADD CONSTRAINT chk_stock_market_population_expansion_status CHECK (
    status IN ('PREPARING', 'APPLYING', 'COMPLETED', 'FAILED')
  ),
  ADD CONSTRAINT chk_stock_market_population_expansion_progress CHECK (
    source_work_count >= 0
    AND completed_source_work_count >= 0
    AND completed_source_work_count <= source_work_count
  );

-- Profile-cohort execution model: 150,000 represented investors are separated
-- from the bounded set of internal accounting/order execution accounts.
CREATE TABLE IF NOT EXISTS stock_auto_profile_population_contract (
  contract_version BIGINT NOT NULL,
  represented_population_count BIGINT NOT NULL,
  execution_account_count INT NOT NULL,
  target_scaled_household_equity_aum DECIMAL(24,2) NOT NULL,
  manual_participant_aum_snapshot DECIMAL(24,2) NOT NULL,
  target_auto_participant_aum DECIMAL(24,2) NOT NULL,
  model_contract VARCHAR(40) NOT NULL,
  effective_business_date DATE NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (contract_version),
  CONSTRAINT chk_stock_auto_profile_population_counts CHECK (
    represented_population_count > 0
    AND execution_account_count > 0
    AND represented_population_count >= execution_account_count
  ),
  CONSTRAINT chk_stock_auto_profile_population_capital CHECK (
    target_scaled_household_equity_aum > 0
    AND manual_participant_aum_snapshot >= 0
    AND target_auto_participant_aum > 0
    AND target_auto_participant_aum
        = target_scaled_household_equity_aum - manual_participant_aum_snapshot
  ),
  CONSTRAINT chk_stock_auto_profile_population_model CHECK (
    model_contract IN (
      'PROFILE_COHORT_EXECUTION_SHARDS',
      'ACTUAL_ACCOUNT_PROFILE_PARTITIONS'
    )
  )
);

CREATE TABLE IF NOT EXISTS stock_auto_profile_cohort (
  profile_type VARCHAR(40) NOT NULL,
  represented_population_count BIGINT NOT NULL,
  execution_account_count INT NOT NULL,
  target_aum DECIMAL(24,2) NOT NULL,
  target_partition_count INT NOT NULL,
  attention_scale DECIMAL(12,6) NOT NULL DEFAULT 1.000000,
  policy_version BIGINT NOT NULL DEFAULT 1,
  enabled BIT NOT NULL DEFAULT true,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (profile_type),
  CONSTRAINT chk_stock_auto_profile_cohort_population CHECK (
    represented_population_count >= execution_account_count
    AND execution_account_count > 0
    AND target_partition_count > 0
  ),
  CONSTRAINT chk_stock_auto_profile_cohort_capital CHECK (target_aum >= 0),
  CONSTRAINT chk_stock_auto_profile_cohort_attention CHECK (
    attention_scale > 0 AND attention_scale <= 1000
  ),
  CONSTRAINT chk_stock_auto_profile_cohort_version CHECK (policy_version > 0)
);

SET @profile_population_model_check_exists := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_auto_profile_population_contract'
     AND constraint_name = 'chk_stock_auto_profile_population_model'
);
SET @profile_population_model_check_sql := IF(
  @profile_population_model_check_exists > 0,
  'ALTER TABLE stock_auto_profile_population_contract DROP CHECK chk_stock_auto_profile_population_model',
  'SELECT 1'
);
PREPARE profile_population_model_check_stmt
  FROM @profile_population_model_check_sql;
EXECUTE profile_population_model_check_stmt;
DEALLOCATE PREPARE profile_population_model_check_stmt;

ALTER TABLE stock_auto_profile_population_contract
  ADD CONSTRAINT chk_stock_auto_profile_population_model CHECK (
    model_contract IN (
      'PROFILE_COHORT_EXECUTION_SHARDS',
      'ACTUAL_ACCOUNT_PROFILE_PARTITIONS'
    )
  );

SET @cohort_represented_population_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_cohort'
     AND column_name = 'represented_population_count'
);
SET @cohort_represented_population_sql := IF(
  @cohort_represented_population_exists = 0,
  'ALTER TABLE stock_auto_profile_cohort ADD COLUMN represented_population_count BIGINT NULL AFTER profile_type',
  'SELECT 1'
);
PREPARE cohort_represented_population_stmt
  FROM @cohort_represented_population_sql;
EXECUTE cohort_represented_population_stmt;
DEALLOCATE PREPARE cohort_represented_population_stmt;

SET @cohort_execution_account_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_cohort'
     AND column_name = 'execution_account_count'
);
SET @cohort_execution_account_sql := IF(
  @cohort_execution_account_exists = 0,
  'ALTER TABLE stock_auto_profile_cohort ADD COLUMN execution_account_count INT NULL AFTER represented_population_count',
  'SELECT 1'
);
PREPARE cohort_execution_account_stmt FROM @cohort_execution_account_sql;
EXECUTE cohort_execution_account_stmt;
DEALLOCATE PREPARE cohort_execution_account_stmt;

SET @legacy_cohort_population_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_cohort'
     AND column_name = 'account_population_count'
);
SET @legacy_cohort_population_sql := IF(
  @legacy_cohort_population_exists > 0,
  'UPDATE stock_auto_profile_cohort SET execution_account_count = COALESCE(execution_account_count, account_population_count), represented_population_count = COALESCE(represented_population_count, account_population_count * 100)',
  'UPDATE stock_auto_profile_cohort SET execution_account_count = COALESCE(execution_account_count, 1), represented_population_count = COALESCE(represented_population_count, 100)'
);
PREPARE legacy_cohort_population_stmt FROM @legacy_cohort_population_sql;
EXECUTE legacy_cohort_population_stmt;
DEALLOCATE PREPARE legacy_cohort_population_stmt;

SET @cohort_population_check_exists := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_auto_profile_cohort'
     AND constraint_name = 'chk_stock_auto_profile_cohort_population'
);
SET @cohort_population_check_sql := IF(
  @cohort_population_check_exists > 0,
  'ALTER TABLE stock_auto_profile_cohort DROP CHECK chk_stock_auto_profile_cohort_population',
  'SELECT 1'
);
PREPARE cohort_population_check_stmt FROM @cohort_population_check_sql;
EXECUTE cohort_population_check_stmt;
DEALLOCATE PREPARE cohort_population_check_stmt;

SET @cohort_attention_check_exists := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_auto_profile_cohort'
     AND constraint_name = 'chk_stock_auto_profile_cohort_attention'
);
SET @cohort_attention_check_sql := IF(
  @cohort_attention_check_exists > 0,
  'ALTER TABLE stock_auto_profile_cohort DROP CHECK chk_stock_auto_profile_cohort_attention',
  'SELECT 1'
);
PREPARE cohort_attention_check_stmt FROM @cohort_attention_check_sql;
EXECUTE cohort_attention_check_stmt;
DEALLOCATE PREPARE cohort_attention_check_stmt;

UPDATE stock_auto_profile_cohort
   SET attention_scale = represented_population_count / execution_account_count
 WHERE execution_account_count > 0;

ALTER TABLE stock_auto_profile_cohort
  MODIFY COLUMN represented_population_count BIGINT NOT NULL,
  MODIFY COLUMN execution_account_count INT NOT NULL,
  ADD CONSTRAINT chk_stock_auto_profile_cohort_population CHECK (
    represented_population_count >= execution_account_count
    AND execution_account_count > 0
    AND target_partition_count > 0
  ),
  ADD CONSTRAINT chk_stock_auto_profile_cohort_attention CHECK (
    attention_scale > 0 AND attention_scale <= 1000
  );

CREATE TABLE IF NOT EXISTS stock_auto_profile_symbol_config (
  profile_type VARCHAR(40) NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  enabled BIT NOT NULL,
  intensity INT NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (profile_type, symbol),
  KEY idx_stock_auto_profile_symbol_enabled (enabled, symbol, profile_type),
  CONSTRAINT chk_stock_auto_profile_symbol_intensity CHECK (
    intensity between 1 and 10
  )
);

INSERT INTO stock_auto_profile_symbol_config(
  profile_type, symbol, enabled, intensity, updated_at
)
SELECT DISTINCT participant.profile_type,
       market.symbol,
       true,
       5,
       CURRENT_TIMESTAMP
  FROM stock_auto_participant participant
 CROSS JOIN stock_auto_market_config market
 WHERE participant.withdrawn_at IS NULL
   AND market.enabled = true
ON DUPLICATE KEY UPDATE
  profile_type = VALUES(profile_type);

SET @auto_order_schedule_partition_column_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_order_schedule'
     AND column_name = 'partition_id'
);
SET @auto_order_schedule_partition_column_sql := IF(
  @auto_order_schedule_partition_column_exists = 0,
  'ALTER TABLE stock_auto_participant_v5_order_schedule ADD COLUMN partition_id INT NOT NULL DEFAULT 0 AFTER profile_type',
  'SELECT 1'
);
PREPARE auto_order_schedule_partition_column_stmt
  FROM @auto_order_schedule_partition_column_sql;
EXECUTE auto_order_schedule_partition_column_stmt;
DEALLOCATE PREPARE auto_order_schedule_partition_column_stmt;

SET @auto_order_schedule_partition_index_exists := (
  SELECT COUNT(*)
    FROM information_schema.statistics
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_order_schedule'
     AND index_name = 'idx_stock_auto_order_schedule_profile_partition_due'
);
SET @auto_order_schedule_partition_index_sql := IF(
  @auto_order_schedule_partition_index_exists = 0,
  'ALTER TABLE stock_auto_participant_v5_order_schedule ADD INDEX idx_stock_auto_order_schedule_profile_partition_due (profile_type, partition_id, next_run_at, lease_until, priority, account_id)',
  'SELECT 1'
);
PREPARE auto_order_schedule_partition_index_stmt
  FROM @auto_order_schedule_partition_index_sql;
EXECUTE auto_order_schedule_partition_index_stmt;
DEALLOCATE PREPARE auto_order_schedule_partition_index_stmt;


CREATE TABLE IF NOT EXISTS stock_market_population_expansion_work (
  expansion_id BIGINT NOT NULL,
  source_account_id BIGINT NOT NULL,
  source_user_key VARCHAR(100) NOT NULL,
  profile_type VARCHAR(50) NOT NULL,
  target_group_size INT NOT NULL,
  generated_child_count INT NOT NULL DEFAULT 0,
  source_cash_amount DECIMAL(24,2) NOT NULL,
  source_recurring_cash_amount DECIMAL(24,2) NULL,
  recurring_cash_interval_value DECIMAL(18,4) NULL,
  recurring_cash_interval_unit VARCHAR(20) NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PREPARING',
  failure_message VARCHAR(1000) NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (expansion_id, source_account_id),
  KEY idx_stock_population_work_due (
    expansion_id, status, generated_child_count, source_account_id
  ),
  CONSTRAINT chk_stock_population_work_group CHECK (
    target_group_size > 0
    AND generated_child_count >= 0
    AND generated_child_count < target_group_size
  ),
  CONSTRAINT chk_stock_population_work_status CHECK (
    status IN ('PREPARING', 'APPLYING', 'COMPLETED', 'FAILED')
  )
);

CREATE TABLE IF NOT EXISTS stock_market_population_expansion_account (
  expansion_id BIGINT NOT NULL,
  source_account_id BIGINT NOT NULL,
  child_ordinal INT NOT NULL,
  account_id BIGINT NOT NULL,
  user_key VARCHAR(100) NOT NULL,
  profile_type VARCHAR(50) NOT NULL,
  allocated_cash_amount DECIMAL(24,2) NOT NULL,
  allocated_recurring_cash_amount DECIMAL(24,2) NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (expansion_id, source_account_id, child_ordinal),
  UNIQUE KEY uk_stock_population_account_target (account_id),
  UNIQUE KEY uk_stock_population_account_user_key (user_key),
  KEY idx_stock_population_account_expansion (
    expansion_id, account_id
  ),
  CONSTRAINT chk_stock_population_account_ordinal CHECK (
    child_ordinal > 0
  ),
  CONSTRAINT chk_stock_population_account_amount CHECK (
    allocated_cash_amount >= 0
    AND (
      allocated_recurring_cash_amount IS NULL
      OR allocated_recurring_cash_amount >= 0
    )
  )
);

CREATE TABLE IF NOT EXISTS stock_market_population_expansion_holding (
  expansion_id BIGINT NOT NULL,
  source_account_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  quantity BIGINT NOT NULL,
  reserved_quantity BIGINT NOT NULL,
  average_price DECIMAL(19,2) NOT NULL,
  PRIMARY KEY (expansion_id, source_account_id, symbol),
  CONSTRAINT chk_stock_population_holding_quantity CHECK (
    quantity >= 0 AND reserved_quantity = 0
  ),
  CONSTRAINT chk_stock_population_holding_price CHECK (
    average_price >= 0
  )
);
