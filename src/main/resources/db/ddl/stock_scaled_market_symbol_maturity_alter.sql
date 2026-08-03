USE STOCK_SERVICE;

/*
 * Audits one scaled-market maturity promotion per prepared business date.
 * A promotion changes only the DRAFT target lifecycle; the source market has
 * already completed real underwriter distribution and at least one close.
 */
CREATE TABLE IF NOT EXISTS stock_scaled_market_symbol_maturity_change (
  change_id BIGINT NOT NULL AUTO_INCREMENT,
  contract_version BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_lifecycle_status VARCHAR(20) NOT NULL,
  target_lifecycle_status VARCHAR(20) NOT NULL,
  source_contract_distributed_share_rate DECIMAL(12,8) NOT NULL,
  observed_distributed_share_rate DECIMAL(12,8) NOT NULL,
  source_issued_shares BIGINT NOT NULL,
  source_tradable_shares BIGINT NOT NULL,
  source_underwriter_quantity BIGINT NOT NULL,
  source_close_run_id BIGINT NOT NULL,
  source_business_date DATE NOT NULL,
  effective_business_date DATE NOT NULL,
  change_reason VARCHAR(500) NOT NULL,
  changed_by VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (change_id),
  UNIQUE KEY uk_stock_scaled_symbol_maturity_date (
    contract_version, effective_business_date
  ),
  UNIQUE KEY uk_stock_scaled_symbol_maturity_target (
    contract_version, symbol, target_lifecycle_status
  ),
  KEY idx_stock_scaled_symbol_maturity_symbol (
    symbol, effective_business_date, change_id
  ),
  CONSTRAINT chk_stock_scaled_symbol_maturity_lifecycle CHECK (
    source_lifecycle_status IN ('PREPARING', 'PRE_OPEN', 'STRESS')
    AND target_lifecycle_status = 'MATURE'
  ),
  CONSTRAINT chk_stock_scaled_symbol_maturity_distribution CHECK (
    source_contract_distributed_share_rate >= 0
    AND source_contract_distributed_share_rate <= 1
    AND observed_distributed_share_rate = 1
  ),
  CONSTRAINT chk_stock_scaled_symbol_maturity_source CHECK (
    source_issued_shares > 0
    AND source_tradable_shares > 0
    AND source_tradable_shares <= source_issued_shares
    AND source_underwriter_quantity = 0
    AND source_close_run_id > 0
  ),
  CONSTRAINT chk_stock_scaled_symbol_maturity_audit CHECK (
    symbol <> '' AND change_reason <> '' AND changed_by <> ''
  )
);

SELECT COUNT(*) AS scaled_market_symbol_maturity_table_count
  FROM information_schema.tables
 WHERE table_schema = DATABASE()
   AND table_name = 'stock_scaled_market_symbol_maturity_change';
