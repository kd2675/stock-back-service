USE STOCK_SERVICE;

SET @stock_order_post_only_exists = (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_order'
     AND column_name = 'post_only'
);
SET @stock_order_post_only_sql = IF(
  @stock_order_post_only_exists = 0,
  'ALTER TABLE stock_order ADD COLUMN post_only BOOLEAN NOT NULL DEFAULT FALSE AFTER decision_urgency',
  'SELECT 1'
);
PREPARE stock_order_post_only_stmt FROM @stock_order_post_only_sql;
EXECUTE stock_order_post_only_stmt;
DEALLOCATE PREPARE stock_order_post_only_stmt;

SET @stock_order_post_only_guard_index_exists = (
  SELECT COUNT(*)
    FROM information_schema.statistics
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_order'
     AND index_name = 'idx_stock_order_post_only_guard'
);
SET @stock_order_post_only_guard_index_sql = IF(
  @stock_order_post_only_guard_index_exists = 0,
  'ALTER TABLE stock_order ADD INDEX idx_stock_order_post_only_guard (symbol, side, market_type, order_type, status, limit_price, created_at, id)',
  'SELECT 1'
);
PREPARE stock_order_post_only_guard_index_stmt
  FROM @stock_order_post_only_guard_index_sql;
EXECUTE stock_order_post_only_guard_index_stmt;
DEALLOCATE PREPARE stock_order_post_only_guard_index_stmt;

SET @stock_order_cancel_reason_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_order'
     AND constraint_name = 'chk_stock_order_cancel_reason'
     AND constraint_type = 'CHECK'
);
SET @stock_order_cancel_reason_drop_sql = IF(
  @stock_order_cancel_reason_check_exists > 0,
  'ALTER TABLE stock_order DROP CHECK chk_stock_order_cancel_reason',
  'SELECT 1'
);
PREPARE stock_order_cancel_reason_drop_stmt
  FROM @stock_order_cancel_reason_drop_sql;
EXECUTE stock_order_cancel_reason_drop_stmt;
DEALLOCATE PREPARE stock_order_cancel_reason_drop_stmt;

ALTER TABLE stock_order
  ADD CONSTRAINT chk_stock_order_cancel_reason CHECK (
    cancel_reason IS NULL OR CASE `cancel_reason`
      WHEN 'TTL_EXPIRED' THEN 1
      WHEN 'REPRICE' THEN 1
      WHEN 'ADMIN_CANCELLED' THEN 1
      WHEN 'PARTICIPANT_WITHDRAWAL' THEN 1
      WHEN 'SESSION_CLOSE' THEN 1
      WHEN 'POLICY_CHANGE' THEN 1
      WHEN 'RISK_REDUCTION' THEN 1
      WHEN 'ROLE_SUSPENDED' THEN 1
      WHEN 'POST_ONLY_WOULD_TAKE' THEN 1
      ELSE 0
    END = 1
  );
