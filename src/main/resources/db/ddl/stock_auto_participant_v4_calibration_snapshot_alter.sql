USE STOCK_SERVICE;

/*
 * Immutable completed-day V4 calibration read model.
 *
 * The post-close report job is the only writer. Admin polling and policy
 * scheduling read these bounded rows and never rescan the order hot table.
 */

CREATE TABLE IF NOT EXISTS stock_auto_participant_v4_calibration_snapshot (
  close_run_id BIGINT NOT NULL,
  simulation_trade_date DATE NOT NULL,
  contract_version BIGINT NOT NULL,
  policy_version BIGINT NOT NULL,
  target_symbol_count INT NOT NULL,
  observed_symbol_count INT NOT NULL,
  engine_participant_count INT NOT NULL,
  represented_participant_count BIGINT NOT NULL,
  population_weight DECIMAL(12,4) NOT NULL,
  observed_participant_state_count INT NOT NULL,
  active_participant_count INT NOT NULL,
  participant_identity_mismatch_count INT NOT NULL,
  target_daily_volume BIGINT NOT NULL,
  observed_daily_volume BIGINT NOT NULL,
  daily_volume_gap BIGINT NOT NULL,
  volume_attainment_rate DECIMAL(18,8) NOT NULL,
  target_daily_turnover_lower DECIMAL(24,2) NOT NULL,
  target_daily_turnover_upper DECIMAL(24,2) NOT NULL,
  observed_daily_turnover DECIMAL(24,2) NOT NULL,
  turnover_band_status VARCHAR(20) NOT NULL,
  market_execution_count BIGINT NOT NULL,
  market_submitted_order_count BIGINT NOT NULL,
  market_cancelled_order_count BIGINT NOT NULL,
  session_close_cancelled_order_count BIGINT NOT NULL,
  auto_submitted_order_count BIGINT NOT NULL,
  auto_cancelled_order_count BIGINT NOT NULL,
  basis_order_contract_violation_count BIGINT NOT NULL,
  reference_capacity_mismatch_count INT NOT NULL,
  share_structure_mismatch_count INT NOT NULL,
  next_revision_allowed BIT NOT NULL,
  blocker_codes VARCHAR(2000) NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (close_run_id),
  UNIQUE KEY uk_stock_auto_v4_calibration_date (
    simulation_trade_date, contract_version, policy_version
  ),
  KEY idx_stock_auto_v4_calibration_basis (
    contract_version, policy_version, simulation_trade_date, close_run_id
  ),
  CONSTRAINT chk_stock_auto_v4_calibration_identity CHECK (
    close_run_id > 0 AND contract_version > 0 AND policy_version > 0
  ),
  CONSTRAINT chk_stock_auto_v4_calibration_counts CHECK (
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
    AND reference_capacity_mismatch_count >= 0
    AND share_structure_mismatch_count >= 0
  ),
  CONSTRAINT chk_stock_auto_v4_calibration_turnover CHECK (
    target_daily_turnover_lower > 0
    AND target_daily_turnover_upper >= target_daily_turnover_lower
    AND observed_daily_turnover >= 0
  ),
  CONSTRAINT chk_stock_auto_v4_calibration_band CHECK (
    turnover_band_status IN ('BELOW', 'WITHIN', 'ABOVE')
  )
);

SET @v4_calibration_add_active_participant_count_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'active_participant_count'
  ),
  'SELECT 1',
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN active_participant_count INT NOT NULL DEFAULT 0
     AFTER observed_participant_state_count'
);
PREPARE v4_calibration_add_active_participant_count_stmt
  FROM @v4_calibration_add_active_participant_count_sql;
EXECUTE v4_calibration_add_active_participant_count_stmt;
DEALLOCATE PREPARE v4_calibration_add_active_participant_count_stmt;

SET @v4_calibration_add_participant_mismatch_count_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND column_name = 'participant_identity_mismatch_count'
  ),
  'SELECT 1',
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     ADD COLUMN participant_identity_mismatch_count INT NOT NULL DEFAULT 0
     AFTER active_participant_count'
);
PREPARE v4_calibration_add_participant_mismatch_count_stmt
  FROM @v4_calibration_add_participant_mismatch_count_sql;
EXECUTE v4_calibration_add_participant_mismatch_count_stmt;
DEALLOCATE PREPARE v4_calibration_add_participant_mismatch_count_stmt;

SET @v4_calibration_drop_counts_check_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE constraint_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v4_calibration_snapshot'
       AND constraint_name = 'chk_stock_auto_v4_calibration_counts'
  ),
  'ALTER TABLE stock_auto_participant_v4_calibration_snapshot
     DROP CHECK chk_stock_auto_v4_calibration_counts',
  'SELECT 1'
);
PREPARE v4_calibration_drop_counts_check_stmt
  FROM @v4_calibration_drop_counts_check_sql;
EXECUTE v4_calibration_drop_counts_check_stmt;
DEALLOCATE PREPARE v4_calibration_drop_counts_check_stmt;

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
    AND reference_capacity_mismatch_count >= 0
    AND share_structure_mismatch_count >= 0
  );

CREATE TABLE IF NOT EXISTS stock_auto_participant_v4_calibration_symbol_snapshot (
  close_run_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  calibration_priority INT NOT NULL,
  target_issued_shares BIGINT NOT NULL,
  observed_issued_shares BIGINT NOT NULL,
  target_tradable_shares BIGINT NOT NULL,
  observed_tradable_shares BIGINT NOT NULL,
  target_daily_volume BIGINT NOT NULL,
  observed_daily_volume BIGINT NOT NULL,
  daily_volume_gap BIGINT NOT NULL,
  target_daily_volume_rate DECIMAL(18,8) NOT NULL,
  observed_daily_volume_rate DECIMAL(18,8) NOT NULL,
  volume_attainment_rate DECIMAL(18,8) NOT NULL,
  target_reference_price DECIMAL(19,2) NOT NULL,
  observed_close_price DECIMAL(19,2) NOT NULL,
  target_daily_turnover DECIMAL(24,2) NOT NULL,
  observed_daily_turnover DECIMAL(24,2) NOT NULL,
  execution_count BIGINT NOT NULL,
  reference_capacity_matched BIT NOT NULL,
  share_structure_matched BIT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (close_run_id, symbol),
  KEY idx_stock_auto_v4_calibration_symbol (symbol, close_run_id),
  CONSTRAINT chk_stock_auto_v4_calibration_symbol_identity CHECK (
    close_run_id > 0 AND symbol <> '' AND calibration_priority > 0
  ),
  CONSTRAINT chk_stock_auto_v4_calibration_symbol_counts CHECK (
    target_issued_shares > 0
    AND observed_issued_shares >= 0
    AND target_tradable_shares > 0
    AND target_tradable_shares <= target_issued_shares
    AND observed_tradable_shares >= 0
    AND observed_tradable_shares <= observed_issued_shares
    AND target_daily_volume > 0
    AND observed_daily_volume >= 0
    AND target_daily_volume_rate > 0
    AND observed_daily_volume_rate >= 0
    AND volume_attainment_rate >= 0
    AND execution_count >= 0
  ),
  CONSTRAINT chk_stock_auto_v4_calibration_symbol_amounts CHECK (
    target_reference_price > 0
    AND observed_close_price >= 0
    AND target_daily_turnover > 0
    AND observed_daily_turnover >= 0
  )
);

SELECT
    table_name,
    table_rows
FROM information_schema.tables
WHERE table_schema = DATABASE()
  AND table_name IN (
      'stock_auto_participant_v4_calibration_snapshot',
      'stock_auto_participant_v4_calibration_symbol_snapshot'
  )
ORDER BY table_name;
