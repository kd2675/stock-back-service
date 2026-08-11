USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_market_population_expansion (
  expansion_id BIGINT NOT NULL AUTO_INCREMENT,
  contract_version BIGINT NOT NULL,
  source_auto_participant_count INT NOT NULL,
  target_auto_participant_count INT NOT NULL,
  source_institution_portfolio_count INT NOT NULL,
  target_institution_portfolio_count INT NOT NULL,
  auto_cash_amount DECIMAL(24,2) NOT NULL,
  auto_holding_quantity BIGINT NOT NULL,
  auto_holding_cost_amount DECIMAL(24,2) NOT NULL,
  institution_cash_amount DECIMAL(24,2) NOT NULL,
  institution_holding_quantity BIGINT NOT NULL,
  institution_holding_cost_amount DECIMAL(24,2) NOT NULL,
  effective_business_date DATE NOT NULL,
  status VARCHAR(20) NOT NULL,
  change_reason VARCHAR(500) NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL,
  completed_at DATETIME NOT NULL,
  PRIMARY KEY (expansion_id),
  UNIQUE KEY uk_stock_market_population_expansion_target (
    contract_version,
    target_auto_participant_count,
    target_institution_portfolio_count
  ),
  KEY idx_stock_market_population_expansion_date (
    effective_business_date, expansion_id
  )
);

CREATE TABLE IF NOT EXISTS stock_account_asset_transfer (
  transfer_id BIGINT NOT NULL AUTO_INCREMENT,
  expansion_id BIGINT NOT NULL,
  participant_category VARCHAR(30) NOT NULL,
  source_account_id BIGINT NOT NULL,
  target_account_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  quantity BIGINT NOT NULL,
  average_price DECIMAL(19,2) NOT NULL,
  transfer_amount DECIMAL(24,2) NOT NULL,
  effective_business_date DATE NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (transfer_id),
  UNIQUE KEY uk_stock_account_asset_transfer_allocation (
    expansion_id, source_account_id, target_account_id, symbol
  ),
  KEY idx_stock_account_asset_transfer_source (
    source_account_id, effective_business_date, transfer_id
  ),
  KEY idx_stock_account_asset_transfer_target (
    target_account_id, effective_business_date, transfer_id
  )
);
