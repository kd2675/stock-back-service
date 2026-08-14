USE STOCK_SERVICE;

-- Add low-volume observability for the explainable dynamic profile router.
-- No hot order/execution tables or CHECK constraints are changed.

SET @runtime_router_evaluated_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_runtime_state'
     AND column_name = 'last_router_evaluated_at'
);
SET @runtime_router_evaluated_sql := IF(
  @runtime_router_evaluated_exists = 0,
  'ALTER TABLE stock_auto_profile_runtime_state ADD COLUMN last_router_evaluated_at DATETIME NULL AFTER last_order_at',
  'SELECT 1'
);
PREPARE runtime_router_evaluated_stmt FROM @runtime_router_evaluated_sql;
EXECUTE runtime_router_evaluated_stmt;
DEALLOCATE PREPARE runtime_router_evaluated_stmt;

SET @runtime_selected_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_runtime_state'
     AND column_name = 'last_selected_at'
);
SET @runtime_selected_sql := IF(
  @runtime_selected_exists = 0,
  'ALTER TABLE stock_auto_profile_runtime_state ADD COLUMN last_selected_at DATETIME NULL AFTER last_router_evaluated_at',
  'SELECT 1'
);
PREPARE runtime_selected_stmt FROM @runtime_selected_sql;
EXECUTE runtime_selected_stmt;
DEALLOCATE PREPARE runtime_selected_stmt;

SET @runtime_activation_score_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_runtime_state'
     AND column_name = 'last_activation_score'
);
SET @runtime_activation_score_sql := IF(
  @runtime_activation_score_exists = 0,
  'ALTER TABLE stock_auto_profile_runtime_state ADD COLUMN last_activation_score DECIMAL(9,6) NULL AFTER last_selected_at',
  'SELECT 1'
);
PREPARE runtime_activation_score_stmt FROM @runtime_activation_score_sql;
EXECUTE runtime_activation_score_stmt;
DEALLOCATE PREPARE runtime_activation_score_stmt;

SET @runtime_activation_reason_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_runtime_state'
     AND column_name = 'last_activation_reason'
);
SET @runtime_activation_reason_sql := IF(
  @runtime_activation_reason_exists = 0,
  'ALTER TABLE stock_auto_profile_runtime_state ADD COLUMN last_activation_reason VARCHAR(40) NULL AFTER last_activation_score',
  'SELECT 1'
);
PREPARE runtime_activation_reason_stmt FROM @runtime_activation_reason_sql;
EXECUTE runtime_activation_reason_stmt;
DEALLOCATE PREPARE runtime_activation_reason_stmt;

SET @runtime_market_fingerprint_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_runtime_state'
     AND column_name = 'last_market_fingerprint'
);
SET @runtime_market_fingerprint_sql := IF(
  @runtime_market_fingerprint_exists = 0,
  'ALTER TABLE stock_auto_profile_runtime_state ADD COLUMN last_market_fingerprint VARCHAR(80) NULL AFTER last_activation_reason',
  'SELECT 1'
);
PREPARE runtime_market_fingerprint_stmt FROM @runtime_market_fingerprint_sql;
EXECUTE runtime_market_fingerprint_stmt;
DEALLOCATE PREPARE runtime_market_fingerprint_stmt;

SET @runtime_activation_count_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_profile_runtime_state'
     AND column_name = 'activation_count'
);
SET @runtime_activation_count_sql := IF(
  @runtime_activation_count_exists = 0,
  'ALTER TABLE stock_auto_profile_runtime_state ADD COLUMN activation_count BIGINT NOT NULL DEFAULT 0 AFTER last_market_fingerprint',
  'SELECT 1'
);
PREPARE runtime_activation_count_stmt FROM @runtime_activation_count_sql;
EXECUTE runtime_activation_count_stmt;
DEALLOCATE PREPARE runtime_activation_count_stmt;

-- Split mandatory retry/evaluation discovery from selected-profile attention discovery.
-- These covering indexes prevent unselected overdue attention rows from being scanned
-- on every router cycle when the account population is large.
SET @schedule_retry_due_index_exists := (
  SELECT COUNT(*)
    FROM information_schema.statistics
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_order_schedule'
     AND index_name = 'idx_stock_auto_order_schedule_retry_due'
);
SET @schedule_evaluation_due_index_exists := (
  SELECT COUNT(*)
    FROM information_schema.statistics
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_order_schedule'
     AND index_name = 'idx_stock_auto_order_schedule_evaluation_due'
);
SET @schedule_profile_attention_due_index_exists := (
  SELECT COUNT(*)
    FROM information_schema.statistics
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_order_schedule'
     AND index_name = 'idx_stock_auto_order_schedule_profile_attention_due'
);
SET @schedule_missing_index_clauses := CONCAT_WS(', ',
  IF(
    @schedule_retry_due_index_exists = 0,
    'ADD INDEX idx_stock_auto_order_schedule_retry_due (next_execution_retry_at, lease_until, profile_type, partition_id, account_id)',
    NULL
  ),
  IF(
    @schedule_evaluation_due_index_exists = 0,
    'ADD INDEX idx_stock_auto_order_schedule_evaluation_due (next_profile_evaluation_at, lease_until, profile_type, partition_id, account_id)',
    NULL
  ),
  IF(
    @schedule_profile_attention_due_index_exists = 0,
    'ADD INDEX idx_stock_auto_order_schedule_profile_attention_due (profile_type, next_attention_at, lease_until, partition_id, account_id)',
    NULL
  )
);
SET @schedule_missing_indexes_sql := IF(
  @schedule_missing_index_clauses = '',
  'SELECT 1',
  CONCAT(
    'ALTER TABLE stock_auto_participant_v5_order_schedule ',
    @schedule_missing_index_clauses,
    ', ALGORITHM=INPLACE, LOCK=NONE'
  )
);
PREPARE schedule_missing_indexes_stmt FROM @schedule_missing_indexes_sql;
EXECUTE schedule_missing_indexes_stmt;
DEALLOCATE PREPARE schedule_missing_indexes_stmt;
