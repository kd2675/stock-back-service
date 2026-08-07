USE STOCK_SERVICE;

-- Adds the role-capacity contract used by institution pacing. V5 calibration
-- tables already contain their immutable institution observations in stock_all.sql.
SET @stock_add_institution_gross_target = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_role_capacity_plan'
       AND column_name = 'target_institution_gross_participation_rate'
  ) = 0,
  'ALTER TABLE stock_scaled_market_role_capacity_plan
     ADD COLUMN target_institution_gross_participation_rate
       DECIMAL(8,6) NOT NULL DEFAULT 0.200000
       AFTER target_institution_mandate_count',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_institution_gross_target;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_institution_buy_minimum = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_role_capacity_plan'
       AND column_name = 'minimum_institution_buy_participation_rate'
  ) = 0,
  'ALTER TABLE stock_scaled_market_role_capacity_plan
     ADD COLUMN minimum_institution_buy_participation_rate
       DECIMAL(8,6) NOT NULL DEFAULT 0.050000
       AFTER target_institution_gross_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_institution_buy_minimum;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_institution_sell_minimum = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_role_capacity_plan'
       AND column_name = 'minimum_institution_sell_participation_rate'
  ) = 0,
  'ALTER TABLE stock_scaled_market_role_capacity_plan
     ADD COLUMN minimum_institution_sell_participation_rate
       DECIMAL(8,6) NOT NULL DEFAULT 0.050000
       AFTER minimum_institution_buy_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_institution_sell_minimum;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_role_capacity_count_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_role_capacity_plan'
       AND constraint_name = 'chk_stock_scaled_role_capacity_counts'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_scaled_market_role_capacity_plan
     DROP CHECK chk_stock_scaled_role_capacity_counts',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_role_capacity_count_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_role_capacity_plan
  ADD CONSTRAINT chk_stock_scaled_role_capacity_counts CHECK (
    price_capital_plan_id > 0
    AND target_liquidity_mandate_count > 0
    AND target_auto_market_config_count = target_liquidity_mandate_count
    AND target_institution_portfolio_count > 0
    AND target_institution_mandate_count =
        target_institution_portfolio_count * target_liquidity_mandate_count
    AND target_institution_gross_participation_rate > 0
    AND target_institution_gross_participation_rate <= 0.200000
    AND minimum_institution_buy_participation_rate >= 0
    AND minimum_institution_sell_participation_rate >= 0
    AND minimum_institution_buy_participation_rate
        + minimum_institution_sell_participation_rate
        <= target_institution_gross_participation_rate
  );
