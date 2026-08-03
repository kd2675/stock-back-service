USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_scaled_market_contract (
  contract_version BIGINT NOT NULL AUTO_INCREMENT,
  reference_market VARCHAR(40) NOT NULL,
  reference_date DATE NOT NULL,
  baseline_close_run_id BIGINT NULL,
  baseline_business_date DATE NULL,
  market_scale_rate DECIMAL(12,8) NOT NULL,
  target_mature_symbol_count INT NOT NULL,
  target_issued_shares BIGINT NOT NULL,
  target_market_capitalization DECIMAL(24,2) NOT NULL,
  target_daily_volume BIGINT NOT NULL,
  target_daily_turnover_lower DECIMAL(24,2) NOT NULL,
  target_daily_turnover_upper DECIMAL(24,2) NOT NULL,
  effective_business_date DATE NULL,
  share_rebase_plan_id BIGINT NULL,
  price_capital_rebase_plan_id BIGINT NULL,
  role_capacity_plan_id BIGINT NULL,
  status VARCHAR(20) NOT NULL,
  change_reason VARCHAR(500) NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL,
  schedule_reason VARCHAR(500) NULL,
  scheduled_by VARCHAR(64) NULL,
  scheduled_at DATETIME NULL,
  activated_at DATETIME NULL,
  retired_at DATETIME NULL,
  PRIMARY KEY (contract_version),
  KEY idx_stock_scaled_market_contract_effective (
    status, effective_business_date, contract_version
  ),
  CONSTRAINT chk_stock_scaled_market_contract_reference CHECK (
    reference_market <> ''
  ),
  CONSTRAINT chk_stock_scaled_market_contract_baseline CHECK (
    (baseline_close_run_id IS NULL AND baseline_business_date IS NULL)
    OR (baseline_close_run_id > 0 AND baseline_business_date IS NOT NULL)
  ),
  CONSTRAINT chk_stock_scaled_market_contract_scale CHECK (
    market_scale_rate > 0 AND market_scale_rate <= 1
  ),
  CONSTRAINT chk_stock_scaled_market_contract_targets CHECK (
    target_mature_symbol_count > 0
    AND target_issued_shares > 0
    AND target_market_capitalization > 0
    AND target_daily_volume > 0
    AND target_daily_turnover_lower > 0
    AND target_daily_turnover_upper >= target_daily_turnover_lower
  ),
  CONSTRAINT chk_stock_scaled_market_contract_status CHECK (
    status IN ('DRAFT', 'SCHEDULED', 'ACTIVE', 'RETIRED')
  ),
  CONSTRAINT chk_stock_scaled_market_contract_dates CHECK (
    (status = 'DRAFT' AND effective_business_date IS NULL AND activated_at IS NULL)
    OR (
      status IN ('SCHEDULED', 'ACTIVE', 'RETIRED')
      AND effective_business_date IS NOT NULL
      AND (status = 'SCHEDULED' OR activated_at IS NOT NULL)
    )
  ),
  CONSTRAINT chk_stock_scaled_market_contract_retired CHECK (
    (status = 'RETIRED' AND retired_at IS NOT NULL)
    OR (status <> 'RETIRED' AND retired_at IS NULL)
  ),
  CONSTRAINT chk_stock_scaled_market_contract_schedule CHECK (
    (
      status = 'DRAFT'
      AND share_rebase_plan_id IS NULL
      AND price_capital_rebase_plan_id IS NULL
      AND role_capacity_plan_id IS NULL
      AND schedule_reason IS NULL
      AND scheduled_by IS NULL
      AND scheduled_at IS NULL
    )
    OR (
      status <> 'DRAFT'
      AND share_rebase_plan_id > 0
      AND price_capital_rebase_plan_id > 0
      AND role_capacity_plan_id > 0
      AND schedule_reason <> ''
      AND scheduled_by <> ''
      AND scheduled_at IS NOT NULL
    )
  ),
  CONSTRAINT chk_stock_scaled_market_contract_audit CHECK (
    change_reason <> '' AND created_by <> ''
  )
);

SET @stock_add_scaled_baseline_run = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'baseline_close_run_id'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN baseline_close_run_id BIGINT NULL AFTER reference_date',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_baseline_run;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_baseline_date = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'baseline_business_date'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN baseline_business_date DATE NULL AFTER baseline_close_run_id',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_baseline_date;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_baseline_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND constraint_name = 'chk_stock_scaled_market_contract_baseline'
       AND constraint_type = 'CHECK'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD CONSTRAINT chk_stock_scaled_market_contract_baseline CHECK (
       (baseline_close_run_id IS NULL AND baseline_business_date IS NULL)
       OR (baseline_close_run_id > 0 AND baseline_business_date IS NOT NULL)
     )',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_baseline_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

CREATE TABLE IF NOT EXISTS stock_scaled_market_symbol_target (
  contract_version BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  target_issued_share_weight DECIMAL(12,8) NOT NULL,
  target_market_cap_weight DECIMAL(12,8) NOT NULL,
  target_issued_shares BIGINT NOT NULL,
  target_tradable_shares BIGINT NOT NULL,
  target_reference_price DECIMAL(19,2) NOT NULL,
  target_market_capitalization DECIMAL(24,2) NOT NULL,
  target_daily_volume BIGINT NOT NULL,
  pre_rebase_issued_shares BIGINT NULL,
  pre_rebase_tradable_shares BIGINT NULL,
  pre_rebase_reference_price DECIMAL(19,2) NULL,
  distributed_tradable_share_rate DECIMAL(12,8) NOT NULL DEFAULT 0.00000000,
  lifecycle_status VARCHAR(20) NOT NULL,
  activation_business_date DATE NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (contract_version, symbol),
  KEY idx_stock_scaled_market_symbol_target_lookup (
    symbol, contract_version, lifecycle_status
  ),
  CONSTRAINT chk_stock_scaled_market_symbol_target_symbol CHECK (symbol <> ''),
  CONSTRAINT chk_stock_scaled_market_symbol_target_weights CHECK (
    target_issued_share_weight > 0
    AND target_issued_share_weight <= 1
    AND target_market_cap_weight > 0
    AND target_market_cap_weight <= 1
  ),
  CONSTRAINT chk_stock_scaled_market_symbol_target_shares CHECK (
    target_issued_shares > 0
    AND target_tradable_shares > 0
    AND target_tradable_shares <= target_issued_shares
  ),
  CONSTRAINT chk_stock_scaled_market_symbol_target_values CHECK (
    target_reference_price > 0
    AND target_market_capitalization > 0
    AND target_daily_volume > 0
  ),
  CONSTRAINT chk_stock_scaled_market_symbol_target_pre_rebase CHECK (
    (
      pre_rebase_issued_shares IS NULL
      AND pre_rebase_tradable_shares IS NULL
      AND pre_rebase_reference_price IS NULL
    )
    OR (
      pre_rebase_issued_shares > 0
      AND pre_rebase_issued_shares <= target_issued_shares
      AND pre_rebase_tradable_shares > 0
      AND pre_rebase_tradable_shares <= pre_rebase_issued_shares
      AND pre_rebase_tradable_shares <= target_tradable_shares
      AND pre_rebase_reference_price > 0
    )
  ),
  CONSTRAINT chk_stock_scaled_market_symbol_target_distribution CHECK (
    distributed_tradable_share_rate >= 0
    AND distributed_tradable_share_rate <= 1
  ),
  CONSTRAINT chk_stock_scaled_market_symbol_target_lifecycle CHECK (
    lifecycle_status IN ('PREPARING', 'PRE_OPEN', 'MATURE', 'STRESS', 'RETIRED')
  ),
  CONSTRAINT chk_stock_scaled_market_symbol_target_activation CHECK (
    lifecycle_status = 'PREPARING' OR activation_business_date IS NOT NULL
  )
);

CREATE TABLE IF NOT EXISTS stock_auto_participant_population_contract (
  contract_version BIGINT NOT NULL,
  engine_participant_count INT NOT NULL,
  represented_participant_count BIGINT NOT NULL,
  population_weight DECIMAL(12,4) NOT NULL,
  target_auto_participant_aum DECIMAL(24,2) NOT NULL,
  target_auto_participant_aum_rate DECIMAL(12,8) NOT NULL,
  capital_basis VARCHAR(40) NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (contract_version),
  CONSTRAINT chk_stock_auto_population_counts CHECK (
    engine_participant_count > 0
    AND represented_participant_count >= engine_participant_count
    AND population_weight >= 1
    AND represented_participant_count =
        engine_participant_count * population_weight
  ),
  CONSTRAINT chk_stock_auto_population_capital CHECK (
    target_auto_participant_aum > 0
    AND target_auto_participant_aum_rate > 0
    AND target_auto_participant_aum_rate <= 1
  ),
  CONSTRAINT chk_stock_auto_population_basis CHECK (
    capital_basis IN ('PRESERVE_BASELINE_AUM_RATE', 'EXTERNAL_REFERENCE')
  )
);

SET @stock_add_observed_volume = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND column_name = 'observed_daily_volume'
  ) = 0,
  'ALTER TABLE stock_market_reference_volume_snapshot
     ADD COLUMN observed_daily_volume BIGINT NULL AFTER reference_daily_volume',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_observed_volume;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_observed_date = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND column_name = 'observed_business_date'
  ) = 0,
  'ALTER TABLE stock_market_reference_volume_snapshot
     ADD COLUMN observed_business_date DATE NULL AFTER observed_daily_volume',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_observed_date;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_target_volume = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND column_name = 'target_daily_volume'
  ) = 0,
  'ALTER TABLE stock_market_reference_volume_snapshot
     ADD COLUMN target_daily_volume BIGINT NULL AFTER observed_business_date',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_target_volume;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_target_contract = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND column_name = 'target_contract_version'
  ) = 0,
  'ALTER TABLE stock_market_reference_volume_snapshot
     ADD COLUMN target_contract_version BIGINT NULL AFTER target_daily_volume',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_target_contract;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_reference_quantity_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND constraint_name = 'chk_stock_market_reference_volume_quantity'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_market_reference_volume_snapshot
     DROP CHECK chk_stock_market_reference_volume_quantity',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_reference_quantity_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_market_reference_volume_snapshot
  ADD CONSTRAINT chk_stock_market_reference_volume_quantity CHECK (
    reference_daily_volume > 0
    AND (observed_daily_volume IS NULL OR observed_daily_volume >= 0)
    AND (target_daily_volume IS NULL OR target_daily_volume > 0)
    AND tradable_shares > 0
    AND completed_history_days BETWEEN 0 AND 20
  );

SET @stock_add_reference_observed_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND constraint_name = 'chk_stock_market_reference_volume_observed'
       AND constraint_type = 'CHECK'
  ) = 0,
  'ALTER TABLE stock_market_reference_volume_snapshot
     ADD CONSTRAINT chk_stock_market_reference_volume_observed CHECK (
       (observed_daily_volume IS NULL AND observed_business_date IS NULL)
       OR (observed_daily_volume IS NOT NULL AND observed_business_date IS NOT NULL)
     )',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_reference_observed_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_reference_target_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND constraint_name = 'chk_stock_market_reference_volume_target'
       AND constraint_type = 'CHECK'
  ) = 0,
  'ALTER TABLE stock_market_reference_volume_snapshot
     ADD CONSTRAINT chk_stock_market_reference_volume_target CHECK (
       (target_daily_volume IS NULL AND target_contract_version IS NULL)
       OR (target_daily_volume IS NOT NULL AND target_contract_version IS NOT NULL)
     )',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_reference_target_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_reference_source_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_market_reference_volume_snapshot'
       AND constraint_name = 'chk_stock_market_reference_volume_source'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_market_reference_volume_snapshot
     DROP CHECK chk_stock_market_reference_volume_source',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_reference_source_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_market_reference_volume_snapshot
  ADD CONSTRAINT chk_stock_market_reference_volume_source CHECK (
    source IN (
      'FLOAT_FALLBACK',
      'COMPLETED_20_DAY_ADV',
      'ON_DEMAND_FLOAT_FALLBACK',
      'LATEST_COMPLETED_DAY',
      'NEW_LISTING_BOOTSTRAP',
      'ON_DEMAND_NEW_LISTING_BOOTSTRAP',
      'EXTERNAL_SCALED_TARGET'
    )
  );
