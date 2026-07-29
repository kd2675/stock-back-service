USE STOCK_SERVICE;

-- The V3 schedule is a rebuildable projection. Remove the independent guard
-- clock before changing nullable attention-only wakeups.
SET @stock_profile_only_schedule_check_exists := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_auto_participant_order_schedule'
     AND constraint_name = 'chk_stock_auto_order_schedule_next_run'
     AND constraint_type = 'CHECK'
);

SET @stock_profile_only_drop_schedule_check_sql := IF(
  @stock_profile_only_schedule_check_exists > 0,
  'ALTER TABLE stock_auto_participant_order_schedule DROP CHECK chk_stock_auto_order_schedule_next_run',
  'SELECT 1'
);

PREPARE stock_profile_only_drop_schedule_check_stmt
  FROM @stock_profile_only_drop_schedule_check_sql;
EXECUTE stock_profile_only_drop_schedule_check_stmt;
DEALLOCATE PREPARE stock_profile_only_drop_schedule_check_stmt;

ALTER TABLE stock_auto_participant_order_schedule
  MODIFY COLUMN next_run_at DATETIME NULL;

UPDATE stock_auto_participant_order_schedule
   SET next_run_at = next_attention_at,
       lease_until = NULL,
       lease_owner = NULL,
       updated_at = CURRENT_TIMESTAMP;

SET @stock_profile_only_guard_column_exists := (
  SELECT COUNT(*)
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_order_schedule'
     AND column_name = 'next_guard_at'
);

SET @stock_profile_only_drop_guard_column_sql := IF(
  @stock_profile_only_guard_column_exists > 0,
  'ALTER TABLE stock_auto_participant_order_schedule DROP COLUMN next_guard_at',
  'SELECT 1'
);

PREPARE stock_profile_only_drop_guard_column_stmt
  FROM @stock_profile_only_drop_guard_column_sql;
EXECUTE stock_profile_only_drop_guard_column_stmt;
DEALLOCATE PREPARE stock_profile_only_drop_guard_column_stmt;

ALTER TABLE stock_auto_participant_order_schedule
  ADD CONSTRAINT chk_stock_auto_order_schedule_next_run
  CHECK (next_run_at <=> next_attention_at);

-- Pre-cutover orders may have been created by the removed guard source. Mark
-- every open auto-participant order as expired without touching reservations;
-- the normal expiry service will cancel it transactionally and return cash,
-- holdings, and funding-budget reservations. The execution engine independently
-- rejects expires_at <= businessEffectiveAt at its final row-lock revalidation.
SET @stock_profile_only_liquidation_plan_exists := (
  SELECT COUNT(*)
    FROM information_schema.tables
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_liquidation_plan'
);

SET @stock_profile_only_expire_guard_orders_sql := IF(
  @stock_profile_only_liquidation_plan_exists > 0,
  'UPDATE stock_order order_row JOIN stock_account account_row ON account_row.id = order_row.account_id JOIN stock_auto_participant participant ON participant.user_key = account_row.user_key SET order_row.expires_at = order_row.created_at WHERE order_row.market_type = ''ORDER_BOOK'' AND order_row.status IN (''PENDING'', ''PARTIALLY_FILLED'') AND order_row.quantity > order_row.filled_quantity',
  'SELECT 1'
);

PREPARE stock_profile_only_expire_guard_orders_stmt
  FROM @stock_profile_only_expire_guard_orders_sql;
EXECUTE stock_profile_only_expire_guard_orders_stmt;
DEALLOCATE PREPARE stock_profile_only_expire_guard_orders_stmt;

-- Liquidation plans belonged to the removed independent order source. Position
-- exits remain profile decisions and use the normal order path.
DROP TABLE IF EXISTS stock_auto_participant_liquidation_plan;
