USE STOCK_SERVICE;

/*
 * Pins a scheduled scaled-market contract to the exact share and
 * price-capital rebase plans that must be APPLIED before activation.
 * Existing DRAFT contracts remain DRAFT and receive only nullable columns.
 */
SET @stock_add_scaled_share_plan = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'share_rebase_plan_id'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN share_rebase_plan_id BIGINT NULL
     AFTER effective_business_date',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_share_plan;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_price_plan = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'price_capital_rebase_plan_id'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN price_capital_rebase_plan_id BIGINT NULL
     AFTER share_rebase_plan_id',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_price_plan;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_schedule_reason = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'schedule_reason'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN schedule_reason VARCHAR(500) NULL
     AFTER created_at',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_schedule_reason;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_scheduled_by = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'scheduled_by'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN scheduled_by VARCHAR(64) NULL
     AFTER schedule_reason',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_scheduled_by;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_scheduled_at = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'scheduled_at'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN scheduled_at DATETIME NULL
     AFTER scheduled_by',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_scheduled_at;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_schedule_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND constraint_name =
           'chk_stock_scaled_market_contract_schedule'
       AND constraint_type = 'CHECK'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD CONSTRAINT chk_stock_scaled_market_contract_schedule CHECK (
       (
         status = ''DRAFT''
         AND share_rebase_plan_id IS NULL
         AND price_capital_rebase_plan_id IS NULL
         AND schedule_reason IS NULL
         AND scheduled_by IS NULL
         AND scheduled_at IS NULL
       )
       OR (
         status <> ''DRAFT''
         AND share_rebase_plan_id > 0
         AND price_capital_rebase_plan_id > 0
         AND schedule_reason <> ''''
         AND scheduled_by <> ''''
         AND scheduled_at IS NOT NULL
       )
     )',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_schedule_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SELECT
    COUNT(*) AS invalid_scaled_market_contract_schedule_count
  FROM stock_scaled_market_contract
 WHERE (
         status = 'DRAFT'
         AND (
           share_rebase_plan_id IS NOT NULL
           OR price_capital_rebase_plan_id IS NOT NULL
           OR schedule_reason IS NOT NULL
           OR scheduled_by IS NOT NULL
           OR scheduled_at IS NOT NULL
         )
       )
    OR (
         status <> 'DRAFT'
         AND (
           share_rebase_plan_id IS NULL
           OR price_capital_rebase_plan_id IS NULL
           OR schedule_reason IS NULL
           OR schedule_reason = ''
           OR scheduled_by IS NULL
           OR scheduled_by = ''
           OR scheduled_at IS NULL
         )
       );
