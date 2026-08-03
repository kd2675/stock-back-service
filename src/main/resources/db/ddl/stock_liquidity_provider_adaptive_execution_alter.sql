USE STOCK_SERVICE;

SET @stock_lp_volume_check_drop_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.check_constraints
     WHERE constraint_schema = DATABASE()
       AND constraint_name = 'chk_stock_liquidity_mandate_volume'
  ),
  'ALTER TABLE stock_liquidity_mandate DROP CHECK chk_stock_liquidity_mandate_volume',
  'SELECT 1'
);
PREPARE stock_lp_volume_check_drop_stmt FROM @stock_lp_volume_check_drop_sql;
EXECUTE stock_lp_volume_check_drop_stmt;
DEALLOCATE PREPARE stock_lp_volume_check_drop_stmt;

ALTER TABLE stock_liquidity_mandate
  ADD CONSTRAINT chk_stock_liquidity_mandate_volume CHECK (
    max_order_quantity > 0
    AND reference_daily_volume > 0
    AND target_open_participation_rate > 0
    AND target_open_participation_rate <= 0.100000
    AND max_open_participation_rate >= target_open_participation_rate
    AND max_open_participation_rate <= 0.200000
    AND max_single_order_participation_rate > 0
    AND max_single_order_participation_rate <= target_open_participation_rate
    AND external_depth_levels BETWEEN 1 AND 10
    AND max_external_depth_participation_rate > 0
    AND max_external_depth_participation_rate <= 0.250000
    AND daily_execution_participation_rate > 0
    AND daily_execution_participation_rate <= 1.000000
    AND daily_submission_multiplier BETWEEN 1 AND 10
  );
