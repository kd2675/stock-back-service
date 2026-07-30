USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_market_reference_volume_quality_snapshot (
  simulation_trade_date DATE NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  observed_daily_volume BIGINT NOT NULL,
  candidate_reference_daily_volume BIGINT NOT NULL,
  approved_reference_daily_volume BIGINT NOT NULL,
  previous_approved_reference_daily_volume BIGINT NULL,
  model_version VARCHAR(20) NOT NULL,
  quality_status VARCHAR(20) NOT NULL,
  calibration_id VARCHAR(80) NOT NULL,
  rollout_stage SMALLINT NOT NULL,
  completed_history_days INT NOT NULL,
  excluded_history_days INT NOT NULL,
  reference_frozen BOOLEAN NOT NULL DEFAULT FALSE,
  calculated_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (simulation_trade_date, symbol),
  KEY idx_stock_market_reference_quality_symbol_date (
    symbol, simulation_trade_date
  ),
  CONSTRAINT chk_stock_market_reference_quality_quantity CHECK (
    observed_daily_volume >= 0
    AND candidate_reference_daily_volume > 0
    AND approved_reference_daily_volume > 0
    AND (
      previous_approved_reference_daily_volume IS NULL
      OR previous_approved_reference_daily_volume > 0
    )
  ),
  CONSTRAINT chk_stock_market_reference_quality_status CHECK (
    quality_status IN ('APPROVED', 'PROVISIONAL', 'DEGRADED', 'EXCLUDED')
  ),
  CONSTRAINT chk_stock_market_reference_quality_history CHECK (
    rollout_stage BETWEEN 0 AND 5
    AND completed_history_days BETWEEN 0 AND 20
    AND excluded_history_days BETWEEN 0 AND 60
  )
);

SET @market_reference_source_constraint_exists := EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND constraint_name = 'chk_stock_market_reference_volume_source'
);
SET @market_reference_drop_source_constraint_sql := IF(
    @market_reference_source_constraint_exists,
    'ALTER TABLE stock_market_reference_volume_snapshot
       DROP CHECK chk_stock_market_reference_volume_source',
    'SELECT 1'
);
PREPARE market_reference_drop_source_constraint_stmt
    FROM @market_reference_drop_source_constraint_sql;
EXECUTE market_reference_drop_source_constraint_stmt;
DEALLOCATE PREPARE market_reference_drop_source_constraint_stmt;

ALTER TABLE stock_market_reference_volume_snapshot
  ADD CONSTRAINT chk_stock_market_reference_volume_source CHECK (
    CASE source
      WHEN 'FLOAT_FALLBACK' THEN 1
      WHEN 'COMPLETED_20_DAY_MEDIAN' THEN 1
      WHEN 'ON_DEMAND_FLOAT_FALLBACK' THEN 1
      WHEN 'STAGE_FROZEN' THEN 1
      WHEN 'DAILY_RISE_CAPPED' THEN 1
      ELSE 0
    END = 1
  );
