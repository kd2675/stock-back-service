USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_scaled_market_rebase_plan (
  plan_id BIGINT NOT NULL AUTO_INCREMENT,
  contract_version BIGINT NOT NULL,
  rebase_stage VARCHAR(30) NOT NULL,
  source_close_run_id BIGINT NOT NULL,
  source_business_date DATE NOT NULL,
  source_state_version BIGINT NOT NULL,
  effective_business_date DATE NULL,
  status VARCHAR(20) NOT NULL,
  target_numeric_value DECIMAL(24,8) NOT NULL,
  target_numeric_unit VARCHAR(30) NOT NULL,
  change_reason VARCHAR(500) NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL,
  scheduled_at DATETIME NULL,
  scheduled_by VARCHAR(64) NULL,
  applied_at DATETIME NULL,
  failed_at DATETIME NULL,
  failure_message VARCHAR(1000) NULL,
  PRIMARY KEY (plan_id),
  KEY idx_stock_scaled_rebase_plan_contract (
    contract_version, rebase_stage, status, plan_id
  ),
  KEY idx_stock_scaled_rebase_plan_effective (
    status, effective_business_date, plan_id
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_stage CHECK (
    rebase_stage IN (
      'SHARE_STRUCTURE', 'PRICE_CAPITAL', 'MARKET_ROLE_CAPACITY'
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_status CHECK (
    status IN (
      'DRAFT', 'SCHEDULED', 'APPLYING', 'APPLIED', 'FAILED', 'CANCELLED'
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_source CHECK (
    source_close_run_id > 0 AND source_state_version >= 0
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_target CHECK (
    target_numeric_value > 0
    AND target_numeric_unit IN (
      'SHARES', 'WEIGHTED_PRICE_KRW', 'DAILY_VOLUME'
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_dates CHECK (
    (status = 'DRAFT' AND effective_business_date IS NULL AND scheduled_at IS NULL)
    OR (
      status IN ('SCHEDULED', 'APPLYING', 'APPLIED', 'FAILED', 'CANCELLED')
      AND effective_business_date IS NOT NULL
      AND scheduled_at IS NOT NULL
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_terminal CHECK (
    (status = 'APPLIED' AND applied_at IS NOT NULL AND failed_at IS NULL)
    OR (status = 'FAILED' AND failed_at IS NOT NULL AND applied_at IS NULL)
    OR (
      status NOT IN ('APPLIED', 'FAILED')
      AND applied_at IS NULL
      AND failed_at IS NULL
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_failure CHECK (
    (status = 'FAILED' AND failure_message IS NOT NULL AND failure_message <> '')
    OR (status <> 'FAILED' AND failure_message IS NULL)
  ),
  CONSTRAINT chk_stock_scaled_rebase_plan_audit CHECK (
    change_reason <> '' AND created_by <> ''
  )
);

SET @stock_add_scaled_rebase_scheduled_by = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_plan'
       AND column_name = 'scheduled_by'
  ) = 0,
  'ALTER TABLE stock_scaled_market_rebase_plan
     ADD COLUMN scheduled_by VARCHAR(64) NULL AFTER scheduled_at',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_rebase_scheduled_by;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

CREATE TABLE IF NOT EXISTS stock_scaled_market_rebase_symbol_plan (
  plan_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_issued_shares BIGINT NOT NULL,
  source_tradable_shares BIGINT NOT NULL,
  source_reference_price DECIMAL(19,2) NOT NULL,
  source_initial_price DECIMAL(19,2) NULL,
  source_previous_close DECIMAL(19,2) NULL,
  source_price_provider VARCHAR(40) NULL,
  source_price_time DATETIME NULL,
  source_holding_quantity BIGINT NOT NULL,
  source_holder_count BIGINT NOT NULL,
  source_reserved_quantity BIGINT NOT NULL,
  source_underwriter_quantity BIGINT NOT NULL,
  target_issued_shares BIGINT NOT NULL,
  target_tradable_shares BIGINT NOT NULL,
  target_reference_price DECIMAL(19,2) NOT NULL,
  target_market_capitalization DECIMAL(24,2) NOT NULL,
  issued_share_delta BIGINT NOT NULL,
  tradable_share_delta BIGINT NOT NULL,
  current_holding_reconciled BIT NOT NULL,
  current_structure_matches_source BIT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, symbol),
  KEY idx_stock_scaled_rebase_symbol_lookup (symbol, plan_id),
  CONSTRAINT chk_stock_scaled_rebase_symbol_source CHECK (
    source_issued_shares > 0
    AND source_tradable_shares >= 0
    AND source_tradable_shares <= source_issued_shares
    AND source_reference_price > 0
    AND source_holding_quantity >= 0
    AND source_holder_count >= 0
    AND source_reserved_quantity >= 0
    AND source_underwriter_quantity >= 0
  ),
  CONSTRAINT chk_stock_scaled_rebase_symbol_price_source CHECK (
    (
      source_initial_price IS NULL
      AND source_previous_close IS NULL
      AND source_price_provider IS NULL
      AND source_price_time IS NULL
    )
    OR (
      source_initial_price > 0
      AND source_previous_close >= 0
      AND source_price_provider IS NOT NULL
      AND source_price_provider <> ''
      AND source_price_time IS NOT NULL
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_symbol_target CHECK (
    target_issued_shares > 0
    AND target_tradable_shares > 0
    AND target_tradable_shares <= target_issued_shares
    AND target_reference_price > 0
    AND target_market_capitalization > 0
  ),
  CONSTRAINT chk_stock_scaled_rebase_symbol_delta CHECK (
    target_issued_shares - source_issued_shares = issued_share_delta
    AND target_tradable_shares - source_tradable_shares = tradable_share_delta
  )
);

SET @stock_scaled_rebase_symbol_initial_price = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_symbol_plan'
       AND column_name = 'source_initial_price'
  ) = 0,
  'ALTER TABLE stock_scaled_market_rebase_symbol_plan
     ADD COLUMN source_initial_price DECIMAL(19,2) NULL
     AFTER source_reference_price',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_symbol_initial_price;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_scaled_rebase_symbol_previous_close = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_symbol_plan'
       AND column_name = 'source_previous_close'
  ) = 0,
  'ALTER TABLE stock_scaled_market_rebase_symbol_plan
     ADD COLUMN source_previous_close DECIMAL(19,2) NULL
     AFTER source_initial_price',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_symbol_previous_close;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_scaled_rebase_symbol_provider = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_symbol_plan'
       AND column_name = 'source_price_provider'
  ) = 0,
  'ALTER TABLE stock_scaled_market_rebase_symbol_plan
     ADD COLUMN source_price_provider VARCHAR(40) NULL
     AFTER source_previous_close',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_symbol_provider;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_scaled_rebase_symbol_price_time = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_symbol_plan'
       AND column_name = 'source_price_time'
  ) = 0,
  'ALTER TABLE stock_scaled_market_rebase_symbol_plan
     ADD COLUMN source_price_time DATETIME NULL
     AFTER source_price_provider',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_symbol_price_time;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_scaled_rebase_symbol_price_check_exists = (
  SELECT COUNT(*)
    FROM information_schema.check_constraints
   WHERE constraint_schema = DATABASE()
     AND constraint_name =
         'chk_stock_scaled_rebase_symbol_price_source'
);
SET @stock_scaled_rebase_symbol_price_check_add = IF(
  @stock_scaled_rebase_symbol_price_check_exists = 0,
  'ALTER TABLE stock_scaled_market_rebase_symbol_plan
     ADD CONSTRAINT chk_stock_scaled_rebase_symbol_price_source CHECK (
       (
         source_initial_price IS NULL
         AND source_previous_close IS NULL
         AND source_price_provider IS NULL
         AND source_price_time IS NULL
       )
       OR (
         source_initial_price > 0
         AND source_previous_close >= 0
         AND source_price_provider IS NOT NULL
         AND source_price_provider <> ''''
         AND source_price_time IS NOT NULL
       )
     )',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_symbol_price_check_add;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

CREATE TABLE IF NOT EXISTS stock_scaled_market_rebase_holding_plan (
  plan_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  allocation_bucket VARCHAR(32) NOT NULL,
  source_quantity BIGINT NOT NULL,
  target_quantity BIGINT NOT NULL,
  quantity_delta BIGINT NOT NULL,
  source_reserved_quantity BIGINT NOT NULL,
  source_average_price DECIMAL(19,2) NOT NULL,
  target_average_price DECIMAL(19,2) NOT NULL,
  remainder_rank BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, account_id, symbol),
  KEY idx_stock_scaled_rebase_holding_symbol (
    plan_id, symbol, allocation_bucket, remainder_rank, account_id
  ),
  CONSTRAINT chk_stock_scaled_rebase_holding_bucket CHECK (
    allocation_bucket IN ('TRADABLE', 'LOCKED', 'UNCHANGED_NEW_LISTING')
  ),
  CONSTRAINT chk_stock_scaled_rebase_holding_quantity CHECK (
    source_quantity >= 0
    AND target_quantity >= 0
    AND target_quantity - source_quantity = quantity_delta
    AND source_reserved_quantity = 0
  ),
  CONSTRAINT chk_stock_scaled_rebase_holding_price CHECK (
    source_average_price > 0 AND target_average_price > 0
  ),
  CONSTRAINT chk_stock_scaled_rebase_holding_rank CHECK (
    remainder_rank >= 0
  )
);

ALTER TABLE stock_scaled_market_rebase_holding_plan
  MODIFY COLUMN allocation_bucket VARCHAR(32) NOT NULL;

CREATE TABLE IF NOT EXISTS stock_scaled_market_rebase_capital_cohort_plan (
  plan_id BIGINT NOT NULL,
  participant_category VARCHAR(30) NOT NULL,
  capital_basis VARCHAR(40) NOT NULL,
  current_account_count BIGINT NOT NULL,
  baseline_account_count BIGINT NOT NULL,
  source_cash DECIMAL(24,2) NOT NULL,
  baseline_cash DECIMAL(24,2) NOT NULL,
  baseline_holding_market_value DECIMAL(24,2) NOT NULL,
  baseline_aum DECIMAL(24,2) NOT NULL,
  baseline_market_capitalization DECIMAL(24,2) NOT NULL,
  target_aum_rate DECIMAL(16,10) NULL,
  target_aum DECIMAL(24,2) NOT NULL,
  target_holding_market_value DECIMAL(24,2) NOT NULL,
  target_cash DECIMAL(24,2) NOT NULL,
  cash_delta DECIMAL(24,2) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, participant_category),
  CONSTRAINT chk_stock_scaled_rebase_capital_category CHECK (
    participant_category IN (
      'MANUAL_PARTICIPANT', 'AUTO_PARTICIPANT',
      'INSTITUTIONAL_INVESTOR', 'LIQUIDITY_PROVIDER',
      'ISSUE_UNDERWRITER', 'SYSTEM_CUSTODY'
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_capital_basis CHECK (
    capital_basis IN (
      'PRESERVE_BASELINE_AUM_RATE',
      'PRESERVE_BASELINE_AUM',
      'CONTRACT_TARGET_AUM',
      'PRESERVE_SOURCE_CASH'
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_capital_counts CHECK (
    current_account_count > 0
    AND baseline_account_count >= 0
    AND baseline_account_count <= current_account_count
  ),
  CONSTRAINT chk_stock_scaled_rebase_capital_source CHECK (
    source_cash >= 0
    AND baseline_cash >= 0
    AND baseline_holding_market_value >= 0
    AND baseline_aum = baseline_cash + baseline_holding_market_value
    AND baseline_market_capitalization > 0
  ),
  CONSTRAINT chk_stock_scaled_rebase_capital_target CHECK (
    target_aum >= 0
    AND target_holding_market_value >= 0
    AND target_cash >= 0
    AND target_aum = target_holding_market_value + target_cash
    AND target_cash - source_cash = cash_delta
  ),
  CONSTRAINT chk_stock_scaled_rebase_capital_rate CHECK (
    (
      capital_basis = 'PRESERVE_SOURCE_CASH'
      AND target_aum_rate IS NULL
      AND target_cash = source_cash
    )
    OR (
      capital_basis = 'PRESERVE_BASELINE_AUM'
      AND target_aum_rate IS NULL
    )
    OR (
      capital_basis IN (
        'PRESERVE_BASELINE_AUM_RATE', 'CONTRACT_TARGET_AUM'
      )
      AND target_aum_rate IS NOT NULL
      AND target_aum_rate >= 0
    )
  )
);

CREATE TABLE IF NOT EXISTS stock_scaled_market_rebase_account_plan (
  plan_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  account_status VARCHAR(20) NOT NULL,
  participant_category VARCHAR(30) NOT NULL,
  baseline_snapshot_present BIT NOT NULL,
  source_cash_balance DECIMAL(19,2) NOT NULL,
  baseline_cash_balance DECIMAL(19,2) NOT NULL,
  baseline_holding_market_value DECIMAL(24,2) NOT NULL,
  baseline_aum DECIMAL(24,2) NOT NULL,
  target_holding_market_value DECIMAL(24,2) NOT NULL,
  target_cash_balance DECIMAL(19,2) NOT NULL,
  cash_delta DECIMAL(19,2) NOT NULL,
  allocation_basis VARCHAR(30) NOT NULL,
  allocation_weight DECIMAL(24,2) NOT NULL,
  remainder_rank BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, account_id),
  KEY idx_stock_scaled_rebase_account_category (
    plan_id, participant_category, remainder_rank, account_id
  ),
  CONSTRAINT chk_stock_scaled_rebase_account_status CHECK (
    account_status IN ('ACTIVE', 'DETACHED')
  ),
  CONSTRAINT chk_stock_scaled_rebase_account_category CHECK (
    participant_category IN (
      'MANUAL_PARTICIPANT', 'AUTO_PARTICIPANT',
      'INSTITUTIONAL_INVESTOR', 'LIQUIDITY_PROVIDER',
      'ISSUE_UNDERWRITER', 'SYSTEM_CUSTODY'
    )
  ),
  CONSTRAINT chk_stock_scaled_rebase_account_values CHECK (
    source_cash_balance >= 0
    AND baseline_cash_balance >= 0
    AND baseline_holding_market_value >= 0
    AND baseline_aum = baseline_cash_balance + baseline_holding_market_value
    AND target_holding_market_value >= 0
    AND target_cash_balance >= 0
    AND target_cash_balance - source_cash_balance = cash_delta
    AND allocation_weight >= 0
    AND remainder_rank >= 0
  ),
  CONSTRAINT chk_stock_scaled_rebase_account_basis CHECK (
    allocation_basis IN (
      'BASELINE_CASH', 'CURRENT_CASH', 'EQUAL',
      'PRESERVE_SOURCE_CASH'
    )
  )
);

SET @stock_scaled_rebase_cash_reason_exists = (
  SELECT COUNT(*)
    FROM information_schema.check_constraints
   WHERE constraint_schema = DATABASE()
     AND constraint_name = 'chk_stock_account_cash_flow_reason'
);
SET @stock_scaled_rebase_cash_reason_drop = IF(
  @stock_scaled_rebase_cash_reason_exists > 0,
  'ALTER TABLE stock_account_cash_flow
     DROP CHECK chk_stock_account_cash_flow_reason',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_cash_reason_drop;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_account_cash_flow
  ADD CONSTRAINT chk_stock_account_cash_flow_reason CHECK (
    CASE `reason`
      WHEN 'OPENING_GRANT' THEN 1
      WHEN 'ADMIN_DEPOSIT' THEN 1
      WHEN 'ADMIN_WITHDRAW' THEN 1
      WHEN 'DIVIDEND_PAYMENT' THEN 1
      WHEN 'CAPITAL_INCREASE_SUBSCRIPTION' THEN 1
      WHEN 'AUTO_PROFILE_RECURRING_DEPOSIT' THEN 1
      WHEN 'AUTO_PARTICIPANT_RECURRING_DEPOSIT' THEN 1
      WHEN 'MARKET_ROLE_TRANSFER' THEN 1
      WHEN 'SCALED_MARKET_REBASE' THEN 1
      ELSE 0
    END = 1
  );

SET @stock_scaled_rebase_capital_basis_exists = (
  SELECT COUNT(*)
    FROM information_schema.check_constraints
   WHERE constraint_schema = DATABASE()
     AND constraint_name = 'chk_stock_scaled_rebase_capital_basis'
);
SET @stock_scaled_rebase_capital_basis_drop = IF(
  @stock_scaled_rebase_capital_basis_exists > 0,
  'ALTER TABLE stock_scaled_market_rebase_capital_cohort_plan
     DROP CHECK chk_stock_scaled_rebase_capital_basis',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_capital_basis_drop;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_rebase_capital_cohort_plan
  ADD CONSTRAINT chk_stock_scaled_rebase_capital_basis CHECK (
    capital_basis IN (
      'PRESERVE_BASELINE_AUM_RATE',
      'PRESERVE_BASELINE_AUM',
      'CONTRACT_TARGET_AUM',
      'PRESERVE_SOURCE_CASH'
    )
  );

SET @stock_scaled_rebase_capital_rate_exists = (
  SELECT COUNT(*)
    FROM information_schema.check_constraints
   WHERE constraint_schema = DATABASE()
     AND constraint_name = 'chk_stock_scaled_rebase_capital_rate'
);
SET @stock_scaled_rebase_capital_rate_drop = IF(
  @stock_scaled_rebase_capital_rate_exists > 0,
  'ALTER TABLE stock_scaled_market_rebase_capital_cohort_plan
     DROP CHECK chk_stock_scaled_rebase_capital_rate',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_scaled_rebase_capital_rate_drop;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_rebase_capital_cohort_plan
  ADD CONSTRAINT chk_stock_scaled_rebase_capital_rate CHECK (
    (
      capital_basis = 'PRESERVE_SOURCE_CASH'
      AND target_aum_rate IS NULL
      AND target_cash = source_cash
    )
    OR (
      capital_basis = 'PRESERVE_BASELINE_AUM'
      AND target_aum_rate IS NULL
    )
    OR (
      capital_basis IN (
        'PRESERVE_BASELINE_AUM_RATE', 'CONTRACT_TARGET_AUM'
      )
      AND target_aum_rate IS NOT NULL
      AND target_aum_rate >= 0
    )
  );

SELECT
    table_name,
    table_rows
FROM information_schema.tables
WHERE table_schema = DATABASE()
  AND table_name IN (
    'stock_scaled_market_rebase_plan',
    'stock_scaled_market_rebase_symbol_plan',
    'stock_scaled_market_rebase_holding_plan',
    'stock_scaled_market_rebase_capital_cohort_plan',
    'stock_scaled_market_rebase_account_plan'
  )
ORDER BY table_name;
