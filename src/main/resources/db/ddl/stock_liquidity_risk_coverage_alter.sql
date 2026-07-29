USE STOCK_SERVICE;

SET @stock_lp_opening_inventory_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'opening_inventory_quantity'
);
SET @stock_lp_opening_inventory_sql = IF(
  @stock_lp_opening_inventory_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN opening_inventory_quantity BIGINT NOT NULL DEFAULT 0 AFTER risk_profit',
  'SELECT 1'
);
PREPARE stock_lp_opening_inventory_stmt FROM @stock_lp_opening_inventory_sql;
EXECUTE stock_lp_opening_inventory_stmt;
DEALLOCATE PREPARE stock_lp_opening_inventory_stmt;

SET @stock_lp_opening_mark_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'opening_inventory_mark_price'
);
SET @stock_lp_opening_mark_sql = IF(
  @stock_lp_opening_mark_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN opening_inventory_mark_price DECIMAL(19,2) NOT NULL DEFAULT 0.00 AFTER opening_inventory_quantity',
  'SELECT 1'
);
PREPARE stock_lp_opening_mark_stmt FROM @stock_lp_opening_mark_sql;
EXECUTE stock_lp_opening_mark_stmt;
DEALLOCATE PREPARE stock_lp_opening_mark_stmt;

SET @stock_lp_market_move_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'inventory_market_move_profit'
);
SET @stock_lp_market_move_sql = IF(
  @stock_lp_market_move_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN inventory_market_move_profit DECIMAL(19,2) NOT NULL DEFAULT 0.00 AFTER opening_inventory_mark_price',
  'SELECT 1'
);
PREPARE stock_lp_market_move_stmt FROM @stock_lp_market_move_sql;
EXECUTE stock_lp_market_move_stmt;
DEALLOCATE PREPARE stock_lp_market_move_stmt;

SET @stock_lp_controllable_profit_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'controllable_risk_profit'
);
SET @stock_lp_controllable_profit_sql = IF(
  @stock_lp_controllable_profit_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN controllable_risk_profit DECIMAL(19,2) NOT NULL DEFAULT 0.00 AFTER inventory_market_move_profit',
  'SELECT 1'
);
PREPARE stock_lp_controllable_profit_stmt FROM @stock_lp_controllable_profit_sql;
EXECUTE stock_lp_controllable_profit_stmt;
DEALLOCATE PREPARE stock_lp_controllable_profit_stmt;

SET @stock_lp_eligible_seconds_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'eligible_regular_seconds'
);
SET @stock_lp_eligible_seconds_sql = IF(
  @stock_lp_eligible_seconds_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN eligible_regular_seconds BIGINT NOT NULL DEFAULT 0 AFTER limit_breached',
  'SELECT 1'
);
PREPARE stock_lp_eligible_seconds_stmt FROM @stock_lp_eligible_seconds_sql;
EXECUTE stock_lp_eligible_seconds_stmt;
DEALLOCATE PREPARE stock_lp_eligible_seconds_stmt;

SET @stock_lp_bid_seconds_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'bid_covered_seconds'
);
SET @stock_lp_bid_seconds_sql = IF(
  @stock_lp_bid_seconds_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN bid_covered_seconds BIGINT NOT NULL DEFAULT 0 AFTER eligible_regular_seconds',
  'SELECT 1'
);
PREPARE stock_lp_bid_seconds_stmt FROM @stock_lp_bid_seconds_sql;
EXECUTE stock_lp_bid_seconds_stmt;
DEALLOCATE PREPARE stock_lp_bid_seconds_stmt;

SET @stock_lp_ask_seconds_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'ask_covered_seconds'
);
SET @stock_lp_ask_seconds_sql = IF(
  @stock_lp_ask_seconds_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN ask_covered_seconds BIGINT NOT NULL DEFAULT 0 AFTER bid_covered_seconds',
  'SELECT 1'
);
PREPARE stock_lp_ask_seconds_stmt FROM @stock_lp_ask_seconds_sql;
EXECUTE stock_lp_ask_seconds_stmt;
DEALLOCATE PREPARE stock_lp_ask_seconds_stmt;

SET @stock_lp_two_sided_seconds_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'two_sided_covered_seconds'
);
SET @stock_lp_two_sided_seconds_sql = IF(
  @stock_lp_two_sided_seconds_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN two_sided_covered_seconds BIGINT NOT NULL DEFAULT 0 AFTER ask_covered_seconds',
  'SELECT 1'
);
PREPARE stock_lp_two_sided_seconds_stmt FROM @stock_lp_two_sided_seconds_sql;
EXECUTE stock_lp_two_sided_seconds_stmt;
DEALLOCATE PREPARE stock_lp_two_sided_seconds_stmt;

SET @stock_lp_last_coverage_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'last_coverage_observed_at'
);
SET @stock_lp_last_coverage_sql = IF(
  @stock_lp_last_coverage_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN last_coverage_observed_at DATETIME NULL AFTER two_sided_covered_seconds',
  'SELECT 1'
);
PREPARE stock_lp_last_coverage_stmt FROM @stock_lp_last_coverage_sql;
EXECUTE stock_lp_last_coverage_stmt;
DEALLOCATE PREPARE stock_lp_last_coverage_stmt;

SET @stock_lp_gap_count_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'quote_gap_count'
);
SET @stock_lp_gap_count_sql = IF(
  @stock_lp_gap_count_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN quote_gap_count BIGINT NOT NULL DEFAULT 0 AFTER last_coverage_observed_at',
  'SELECT 1'
);
PREPARE stock_lp_gap_count_stmt FROM @stock_lp_gap_count_sql;
EXECUTE stock_lp_gap_count_stmt;
DEALLOCATE PREPARE stock_lp_gap_count_stmt;

SET @stock_lp_current_gap_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'current_quote_gap_seconds'
);
SET @stock_lp_current_gap_sql = IF(
  @stock_lp_current_gap_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN current_quote_gap_seconds BIGINT NOT NULL DEFAULT 0 AFTER quote_gap_count',
  'SELECT 1'
);
PREPARE stock_lp_current_gap_stmt FROM @stock_lp_current_gap_sql;
EXECUTE stock_lp_current_gap_stmt;
DEALLOCATE PREPARE stock_lp_current_gap_stmt;

SET @stock_lp_max_gap_column_exists = (
  SELECT COUNT(*) FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND column_name = 'max_quote_gap_seconds'
);
SET @stock_lp_max_gap_sql = IF(
  @stock_lp_max_gap_column_exists = 0,
  'ALTER TABLE stock_liquidity_daily_state ADD COLUMN max_quote_gap_seconds BIGINT NOT NULL DEFAULT 0 AFTER current_quote_gap_seconds',
  'SELECT 1'
);
PREPARE stock_lp_max_gap_stmt FROM @stock_lp_max_gap_sql;
EXECUTE stock_lp_max_gap_stmt;
DEALLOCATE PREPARE stock_lp_max_gap_stmt;

UPDATE stock_liquidity_daily_state
   SET opening_inventory_quantity = last_inventory_quantity
 WHERE opening_inventory_quantity = 0
   AND last_inventory_quantity > 0;

SET @stock_lp_quantity_check_exists = (
  SELECT COUNT(*) FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND constraint_name = 'chk_stock_liquidity_daily_state_quantity'
     AND constraint_type = 'CHECK'
);
SET @stock_lp_drop_quantity_check_sql = IF(
  @stock_lp_quantity_check_exists > 0,
  'ALTER TABLE stock_liquidity_daily_state DROP CHECK chk_stock_liquidity_daily_state_quantity',
  'SELECT 1'
);
PREPARE stock_lp_drop_quantity_check_stmt FROM @stock_lp_drop_quantity_check_sql;
EXECUTE stock_lp_drop_quantity_check_stmt;
DEALLOCATE PREPARE stock_lp_drop_quantity_check_stmt;

SET @stock_lp_version_check_exists = (
  SELECT COUNT(*) FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_liquidity_daily_state'
     AND constraint_name = 'chk_stock_liquidity_daily_state_version'
     AND constraint_type = 'CHECK'
);
SET @stock_lp_drop_version_check_sql = IF(
  @stock_lp_version_check_exists > 0,
  'ALTER TABLE stock_liquidity_daily_state DROP CHECK chk_stock_liquidity_daily_state_version',
  'SELECT 1'
);
PREPARE stock_lp_drop_version_check_stmt FROM @stock_lp_drop_version_check_sql;
EXECUTE stock_lp_drop_version_check_stmt;
DEALLOCATE PREPARE stock_lp_drop_version_check_stmt;

ALTER TABLE stock_liquidity_daily_state
  ADD CONSTRAINT chk_stock_liquidity_daily_state_quantity CHECK (
    submitted_buy_quantity >= 0
    AND submitted_sell_quantity >= 0
    AND submitted_buy_amount >= 0
    AND submitted_sell_amount >= 0
    AND cancelled_buy_quantity >= 0
    AND cancelled_sell_quantity >= 0
    AND executed_buy_quantity >= 0
    AND executed_sell_quantity >= 0
    AND executed_buy_amount >= 0
    AND executed_sell_amount >= 0
    AND opening_net_asset_value >= 0
    AND current_net_asset_value >= 0
    AND opening_inventory_quantity >= 0
    AND opening_inventory_mark_price >= 0
    AND target_buy_open_quantity >= 0
    AND target_sell_open_quantity >= 0
    AND last_open_buy_quantity >= 0
    AND last_open_sell_quantity >= 0
    AND external_buy_depth_quantity >= 0
    AND external_sell_depth_quantity >= 0
    AND last_inventory_quantity >= 0
    AND last_projected_inventory_quantity >= 0
  ),
  ADD CONSTRAINT chk_stock_liquidity_daily_state_version CHECK (
    quote_run_count >= 0
    AND eligible_regular_seconds >= 0
    AND bid_covered_seconds BETWEEN 0 AND eligible_regular_seconds
    AND ask_covered_seconds BETWEEN 0 AND eligible_regular_seconds
    AND two_sided_covered_seconds BETWEEN 0 AND eligible_regular_seconds
    AND quote_gap_count >= 0
    AND current_quote_gap_seconds >= 0
    AND max_quote_gap_seconds >= current_quote_gap_seconds
    AND policy_version > 0
    AND version >= 0
  );
