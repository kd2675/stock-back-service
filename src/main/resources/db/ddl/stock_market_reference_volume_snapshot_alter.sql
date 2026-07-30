USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_market_reference_volume_snapshot (
  simulation_trade_date DATE NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  reference_daily_volume BIGINT NOT NULL,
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
    AND tradable_shares > 0
    AND completed_history_days BETWEEN 0 AND 20
  ),
  CONSTRAINT chk_stock_market_reference_volume_source CHECK (
    CASE source
      WHEN 'FLOAT_FALLBACK' THEN 1
      WHEN 'COMPLETED_20_DAY_MEDIAN' THEN 1
      WHEN 'ON_DEMAND_FLOAT_FALLBACK' THEN 1
      WHEN 'STAGE_FROZEN' THEN 1
      WHEN 'DAILY_RISE_CAPPED' THEN 1
      ELSE 0
    END = 1
  )
);
