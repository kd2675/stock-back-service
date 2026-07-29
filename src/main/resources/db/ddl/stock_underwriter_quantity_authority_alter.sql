USE STOCK_SERVICE;

SET @stock_underwriting_supply_usage_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_underwriting_daily_supply_state'
     AND constraint_name = 'chk_stock_underwriting_supply_usage'
     AND constraint_type = 'CHECK'
);
SET @stock_underwriting_supply_usage_drop_sql = IF(
  @stock_underwriting_supply_usage_check_exists > 0,
  'ALTER TABLE stock_underwriting_daily_supply_state DROP CHECK chk_stock_underwriting_supply_usage',
  'SELECT 1'
);
PREPARE stock_underwriting_supply_usage_drop_stmt
  FROM @stock_underwriting_supply_usage_drop_sql;
EXECUTE stock_underwriting_supply_usage_drop_stmt;
DEALLOCATE PREPARE stock_underwriting_supply_usage_drop_stmt;

ALTER TABLE stock_underwriting_daily_supply_state
  ADD CONSTRAINT chk_stock_underwriting_supply_usage CHECK (
    submitted_quantity >= 0
    AND submitted_amount >= 0
    AND submitted_quantity <= submission_quantity_limit
    AND generated_order_count >= 0
    AND cancelled_order_count >= 0
  );
