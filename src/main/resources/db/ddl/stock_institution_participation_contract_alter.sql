USE STOCK_SERVICE;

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
    AND target_auto_market_config_count =
        target_liquidity_mandate_count
    AND target_institution_portfolio_count > 0
    AND target_institution_mandate_count =
        target_institution_portfolio_count
        * target_liquidity_mandate_count
    AND target_institution_gross_participation_rate > 0
    AND target_institution_gross_participation_rate <= 0.200000
    AND minimum_institution_buy_participation_rate >= 0
    AND minimum_institution_sell_participation_rate >= 0
    AND minimum_institution_buy_participation_rate
        + minimum_institution_sell_participation_rate
        <= target_institution_gross_participation_rate
  );

SET @stock_add_calibration_institution_target = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'target_institution_gross_participation_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN target_institution_gross_participation_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.200000
       AFTER basis_order_contract_violation_count',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_target;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_buy_minimum = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'minimum_institution_buy_participation_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN minimum_institution_buy_participation_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.050000
       AFTER target_institution_gross_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_buy_minimum;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_sell_minimum = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'minimum_institution_sell_participation_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN minimum_institution_sell_participation_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.050000
       AFTER minimum_institution_buy_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_sell_minimum;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_buy_quantity = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_buy_quantity'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_buy_quantity BIGINT NOT NULL DEFAULT 0
       AFTER minimum_institution_sell_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_buy_quantity;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_sell_quantity = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_sell_quantity'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_sell_quantity BIGINT NOT NULL DEFAULT 0
       AFTER institution_buy_quantity',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_sell_quantity;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_buy_rate = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_buy_participation_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_buy_participation_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.00000000
       AFTER institution_sell_quantity',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_buy_rate;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_sell_rate = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_sell_participation_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_sell_participation_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.00000000
       AFTER institution_buy_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_sell_rate;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_gross_rate = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_gross_participation_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_gross_participation_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.00000000
       AFTER institution_sell_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_gross_rate;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_account_share = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_account_side_share_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_account_side_share_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.00000000
       AFTER institution_gross_participation_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_account_share;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_attainment = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_gross_attainment_rate'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_gross_attainment_rate
       DECIMAL(18,8) NOT NULL DEFAULT 0.00000000
       AFTER institution_account_side_share_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_attainment;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_target_attained = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_gross_target_attained'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_gross_target_attained BIT NOT NULL DEFAULT b''0''
       AFTER institution_gross_attainment_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_target_attained;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_buy_attained = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_buy_minimum_attained'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_buy_minimum_attained BIT NOT NULL DEFAULT b''0''
       AFTER institution_gross_target_attained',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_buy_attained;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_sell_attained = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_sell_minimum_attained'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_sell_minimum_attained BIT NOT NULL DEFAULT b''0''
       AFTER institution_buy_minimum_attained',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_sell_attained;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_calibration_institution_observed = IF(
  (
    SELECT COUNT(*) FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'institution_participation_observed'
  ) = 0,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN institution_participation_observed BIT NOT NULL DEFAULT b''0''
       AFTER institution_sell_minimum_attained',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_calibration_institution_observed;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_v4_calibration_counts_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND constraint_name = 'chk_stock_auto_v4_calibration_counts'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     DROP CHECK chk_stock_auto_v4_calibration_counts',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_v4_calibration_counts_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_auto_participant_v4_calibration_snapshot
  ADD CONSTRAINT chk_stock_auto_v4_calibration_counts CHECK (
    target_symbol_count > 0
    AND observed_symbol_count >= 0
    AND engine_participant_count > 0
    AND represented_participant_count >= engine_participant_count
    AND population_weight >= 1
    AND observed_participant_state_count >= 0
    AND active_participant_count >= 0
    AND participant_identity_mismatch_count >= 0
    AND target_daily_volume > 0
    AND observed_daily_volume >= 0
    AND volume_attainment_rate >= 0
    AND market_execution_count >= 0
    AND market_submitted_order_count >= 0
    AND market_cancelled_order_count >= 0
    AND session_close_cancelled_order_count >= 0
    AND auto_submitted_order_count >= 0
    AND auto_cancelled_order_count >= 0
    AND basis_order_contract_violation_count >= 0
    AND target_institution_gross_participation_rate > 0
    AND target_institution_gross_participation_rate <= 0.200000
    AND minimum_institution_buy_participation_rate >= 0
    AND minimum_institution_sell_participation_rate >= 0
    AND minimum_institution_buy_participation_rate
        + minimum_institution_sell_participation_rate
        <= target_institution_gross_participation_rate
    AND institution_buy_quantity >= 0
    AND institution_sell_quantity >= 0
    AND institution_buy_participation_rate >= 0
    AND institution_sell_participation_rate >= 0
    AND institution_gross_participation_rate >= 0
    AND institution_account_side_share_rate >= 0
    AND institution_gross_attainment_rate >= 0
    AND reference_capacity_mismatch_count >= 0
    AND share_structure_mismatch_count >= 0
  );
