USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_market_reference_volume_snapshot (
  simulation_trade_date DATE NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  reference_daily_volume BIGINT NOT NULL,
  observed_daily_volume BIGINT NULL,
  observed_business_date DATE NULL,
  target_daily_volume BIGINT NULL,
  target_contract_version BIGINT NULL,
  tradable_shares BIGINT NOT NULL,
  source VARCHAR(40) NOT NULL,
  completed_history_days INT NOT NULL,
  calculated_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (simulation_trade_date, symbol),
  KEY idx_stock_market_reference_volume_symbol_date (
    symbol, simulation_trade_date
  ),
  CONSTRAINT chk_stock_market_reference_volume_quantity CHECK (
    reference_daily_volume > 0
    AND (observed_daily_volume IS NULL OR observed_daily_volume >= 0)
    AND (target_daily_volume IS NULL OR target_daily_volume > 0)
    AND tradable_shares > 0
    AND completed_history_days BETWEEN 0 AND 20
  ),
  CONSTRAINT chk_stock_market_reference_volume_observed CHECK (
    (observed_daily_volume IS NULL AND observed_business_date IS NULL)
    OR (observed_daily_volume IS NOT NULL AND observed_business_date IS NOT NULL)
  ),
  CONSTRAINT chk_stock_market_reference_volume_target CHECK (
    (target_daily_volume IS NULL AND target_contract_version IS NULL)
    OR (target_daily_volume IS NOT NULL AND target_contract_version IS NOT NULL)
  ),
  CONSTRAINT chk_stock_market_reference_volume_source CHECK (
    CASE source
      WHEN 'FLOAT_FALLBACK' THEN 1
      WHEN 'COMPLETED_20_DAY_ADV' THEN 1
      WHEN 'ON_DEMAND_FLOAT_FALLBACK' THEN 1
      WHEN 'LATEST_COMPLETED_DAY' THEN 1
      WHEN 'NEW_LISTING_BOOTSTRAP' THEN 1
      WHEN 'ON_DEMAND_NEW_LISTING_BOOTSTRAP' THEN 1
      WHEN 'EXTERNAL_SCALED_TARGET' THEN 1
      ELSE 0
    END = 1
  )
);
