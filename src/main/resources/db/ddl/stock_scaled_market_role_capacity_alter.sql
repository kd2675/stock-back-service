USE STOCK_SERVICE;

/*
 * Adds the third structural rebase stage. The migration intentionally fails
 * if a non-DRAFT scaled-market contract already exists without a pinned role
 * capacity plan; such a contract must not be silently activated with stale
 * automatic-market, LP, or institution limits.
 */
SET @stock_add_scaled_role_capacity_plan = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND column_name = 'role_capacity_plan_id'
  ) = 0,
  'ALTER TABLE stock_scaled_market_contract
     ADD COLUMN role_capacity_plan_id BIGINT NULL
     AFTER price_capital_rebase_plan_id',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_role_capacity_plan;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_scaled_contract_schedule_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_contract'
       AND constraint_name =
           'chk_stock_scaled_market_contract_schedule'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_scaled_market_contract
     DROP CHECK chk_stock_scaled_market_contract_schedule',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_scaled_contract_schedule_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_contract
  ADD CONSTRAINT chk_stock_scaled_market_contract_schedule CHECK (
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
  );

SET @stock_drop_scaled_rebase_stage_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_plan'
       AND constraint_name = 'chk_stock_scaled_rebase_plan_stage'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_scaled_market_rebase_plan
     DROP CHECK chk_stock_scaled_rebase_plan_stage',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_scaled_rebase_stage_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_rebase_plan
  ADD CONSTRAINT chk_stock_scaled_rebase_plan_stage CHECK (
    rebase_stage IN (
      'SHARE_STRUCTURE', 'PRICE_CAPITAL', 'MARKET_ROLE_CAPACITY'
    )
  );

SET @stock_drop_scaled_rebase_target_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_plan'
       AND constraint_name = 'chk_stock_scaled_rebase_plan_target'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_scaled_market_rebase_plan
     DROP CHECK chk_stock_scaled_rebase_plan_target',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_scaled_rebase_target_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_rebase_plan
  ADD CONSTRAINT chk_stock_scaled_rebase_plan_target CHECK (
    target_numeric_value > 0
    AND target_numeric_unit IN (
      'SHARES', 'WEIGHTED_PRICE_KRW', 'DAILY_VOLUME'
    )
  );

CREATE TABLE IF NOT EXISTS stock_scaled_market_role_capacity_plan (
  plan_id BIGINT NOT NULL,
  price_capital_plan_id BIGINT NOT NULL,
  target_liquidity_mandate_count INT NOT NULL,
  target_auto_market_config_count INT NULL,
  target_institution_portfolio_count INT NOT NULL,
  target_institution_mandate_count INT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id),
  UNIQUE KEY uk_stock_scaled_role_price_plan (
    price_capital_plan_id
  ),
  CONSTRAINT chk_stock_scaled_role_capacity_counts CHECK (
    price_capital_plan_id > 0
    AND target_liquidity_mandate_count > 0
    AND target_institution_portfolio_count > 0
    AND target_institution_mandate_count =
        target_institution_portfolio_count
        * target_liquidity_mandate_count
  )
);

SET @stock_add_scaled_role_auto_market_count = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_role_capacity_plan'
       AND column_name = 'target_auto_market_config_count'
  ) = 0,
  'ALTER TABLE stock_scaled_market_role_capacity_plan
     ADD COLUMN target_auto_market_config_count INT NULL
     AFTER target_liquidity_mandate_count',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_role_auto_market_count;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

UPDATE stock_scaled_market_role_capacity_plan
   SET target_auto_market_config_count =
       target_liquidity_mandate_count
 WHERE target_auto_market_config_count IS NULL;

ALTER TABLE stock_scaled_market_role_capacity_plan
  MODIFY COLUMN target_auto_market_config_count INT NOT NULL;

SET @stock_drop_scaled_role_capacity_counts_check = IF(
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
PREPARE stock_stmt FROM @stock_drop_scaled_role_capacity_counts_check;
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
  );

CREATE TABLE IF NOT EXISTS stock_scaled_market_auto_market_capacity_plan (
  plan_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_enabled BOOLEAN NOT NULL,
  source_max_order_quantity INT NOT NULL,
  target_max_order_quantity INT NOT NULL,
  source_order_ttl_seconds INT NOT NULL,
  source_tradable_shares BIGINT NOT NULL,
  target_tradable_shares BIGINT NOT NULL,
  max_order_float_rate DECIMAL(16,10) NOT NULL,
  target_daily_volume BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, symbol),
  CONSTRAINT chk_stock_scaled_auto_market_capacity_source CHECK (
    source_enabled = TRUE
    AND source_max_order_quantity > 0
    AND source_order_ttl_seconds > 0
    AND source_tradable_shares > 0
  ),
  CONSTRAINT chk_stock_scaled_auto_market_capacity_target CHECK (
    target_max_order_quantity > 0
    AND target_max_order_quantity <= target_tradable_shares
    AND target_tradable_shares > 0
    AND target_daily_volume > 0
    AND max_order_float_rate > 0
    AND max_order_float_rate <= 1
  )
);

CREATE TABLE IF NOT EXISTS stock_scaled_market_lp_capacity_plan (
  plan_id BIGINT NOT NULL,
  mandate_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_policy_version BIGINT NOT NULL,
  target_policy_version BIGINT NOT NULL,
  source_reference_daily_volume BIGINT NOT NULL,
  target_reference_daily_volume BIGINT NOT NULL,
  source_max_order_quantity BIGINT NOT NULL,
  target_max_order_quantity BIGINT NOT NULL,
  source_target_inventory_quantity BIGINT NOT NULL,
  target_target_inventory_quantity BIGINT NOT NULL,
  source_inventory_band_quantity BIGINT NOT NULL,
  target_inventory_band_quantity BIGINT NOT NULL,
  source_daily_loss_limit_amount DECIMAL(19,2) NOT NULL,
  target_daily_loss_limit_amount DECIMAL(19,2) NOT NULL,
  source_tradable_shares BIGINT NOT NULL,
  target_tradable_shares BIGINT NOT NULL,
  source_holding_quantity BIGINT NOT NULL,
  source_reserved_quantity BIGINT NOT NULL,
  source_account_nav DECIMAL(24,2) NOT NULL,
  target_account_nav DECIMAL(24,2) NOT NULL,
  inventory_band_float_rate DECIMAL(16,10) NOT NULL,
  daily_loss_nav_rate DECIMAL(16,10) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, mandate_id),
  UNIQUE KEY uk_stock_scaled_lp_capacity_symbol (
    plan_id, symbol
  ),
  KEY idx_stock_scaled_lp_capacity_account (
    plan_id, account_id, symbol
  ),
  CONSTRAINT chk_stock_scaled_lp_capacity_version CHECK (
    source_policy_version > 0
    AND target_policy_version = source_policy_version + 1
  ),
  CONSTRAINT chk_stock_scaled_lp_capacity_volume CHECK (
    source_reference_daily_volume > 0
    AND target_reference_daily_volume > 0
    AND source_max_order_quantity > 0
    AND target_max_order_quantity > 0
    AND target_max_order_quantity <= target_inventory_band_quantity
  ),
  CONSTRAINT chk_stock_scaled_lp_capacity_inventory CHECK (
    source_target_inventory_quantity >= 0
    AND target_target_inventory_quantity >= 0
    AND source_inventory_band_quantity > 0
    AND target_inventory_band_quantity > 0
    AND source_tradable_shares > 0
    AND target_tradable_shares > 0
    AND source_holding_quantity >= 0
    AND source_reserved_quantity >= 0
    AND source_reserved_quantity <= source_holding_quantity
    AND target_target_inventory_quantity
        + target_inventory_band_quantity <= target_tradable_shares
  ),
  CONSTRAINT chk_stock_scaled_lp_capacity_risk CHECK (
    source_daily_loss_limit_amount > 0
    AND target_daily_loss_limit_amount > 0
    AND source_account_nav > 0
    AND target_account_nav > 0
    AND inventory_band_float_rate > 0
    AND inventory_band_float_rate <= 1
    AND daily_loss_nav_rate > 0
    AND daily_loss_nav_rate <= 0.1000000000
  )
);

SET @stock_add_scaled_lp_source_holding = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_lp_capacity_plan'
       AND column_name = 'source_holding_quantity'
  ) = 0,
  'ALTER TABLE stock_scaled_market_lp_capacity_plan
     ADD COLUMN source_holding_quantity BIGINT NULL
     AFTER target_tradable_shares',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_lp_source_holding;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_lp_source_reserved = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_lp_capacity_plan'
       AND column_name = 'source_reserved_quantity'
  ) = 0,
  'ALTER TABLE stock_scaled_market_lp_capacity_plan
     ADD COLUMN source_reserved_quantity BIGINT NULL
     AFTER source_holding_quantity',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_lp_source_reserved;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

UPDATE stock_scaled_market_lp_capacity_plan planned
JOIN stock_scaled_market_role_capacity_plan header
  ON header.plan_id = planned.plan_id
JOIN stock_scaled_market_rebase_holding_plan holding_plan
  ON holding_plan.plan_id = header.price_capital_plan_id
 AND holding_plan.account_id = planned.account_id
 AND holding_plan.symbol = planned.symbol
   SET planned.source_holding_quantity = holding_plan.target_quantity,
       planned.source_reserved_quantity = 0
 WHERE planned.source_holding_quantity IS NULL
    OR planned.source_reserved_quantity IS NULL;

ALTER TABLE stock_scaled_market_lp_capacity_plan
  MODIFY COLUMN source_holding_quantity BIGINT NOT NULL,
  MODIFY COLUMN source_reserved_quantity BIGINT NOT NULL;

SET @stock_drop_scaled_lp_capacity_inventory_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_lp_capacity_plan'
       AND constraint_name = 'chk_stock_scaled_lp_capacity_inventory'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_scaled_market_lp_capacity_plan
     DROP CHECK chk_stock_scaled_lp_capacity_inventory',
  'SELECT 1'
);
PREPARE stock_stmt
  FROM @stock_drop_scaled_lp_capacity_inventory_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_lp_capacity_plan
  ADD CONSTRAINT chk_stock_scaled_lp_capacity_inventory CHECK (
    source_target_inventory_quantity >= 0
    AND target_target_inventory_quantity >= 0
    AND source_inventory_band_quantity > 0
    AND target_inventory_band_quantity > 0
    AND source_tradable_shares > 0
    AND target_tradable_shares > 0
    AND source_holding_quantity >= 0
    AND source_reserved_quantity >= 0
    AND source_reserved_quantity <= source_holding_quantity
    AND target_target_inventory_quantity
        + target_inventory_band_quantity <= target_tradable_shares
  );

CREATE TABLE IF NOT EXISTS stock_scaled_market_institution_capacity_plan (
  plan_id BIGINT NOT NULL,
  portfolio_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  portfolio_code VARCHAR(64) NOT NULL,
  investment_style VARCHAR(40) NOT NULL,
  source_policy_version BIGINT NOT NULL,
  target_policy_version BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_mandate_id BIGINT NULL,
  source_base_symbol_weight DECIMAL(8,6) NULL,
  target_base_symbol_weight DECIMAL(8,6) NOT NULL,
  source_max_portfolio_allocation_rate DECIMAL(8,6) NULL,
  target_max_portfolio_allocation_rate DECIMAL(8,6) NOT NULL,
  source_reference_daily_volume BIGINT NULL,
  target_reference_daily_volume BIGINT NOT NULL,
  source_daily_participation_rate DECIMAL(8,6) NULL,
  target_daily_participation_rate DECIMAL(8,6) NOT NULL,
  target_min_portfolio_allocation_rate DECIMAL(8,6) NOT NULL,
  target_price_pressure_sensitivity DECIMAL(8,6) NOT NULL,
  target_momentum_sensitivity DECIMAL(8,6) NOT NULL,
  target_value_sensitivity DECIMAL(8,6) NOT NULL,
  target_report_sensitivity DECIMAL(8,6) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, portfolio_id, symbol),
  KEY idx_stock_scaled_institution_capacity_symbol (
    plan_id, symbol, portfolio_id
  ),
  CONSTRAINT chk_stock_scaled_institution_capacity_version CHECK (
    source_policy_version > 0
    AND target_policy_version = source_policy_version + 1
  ),
  CONSTRAINT chk_stock_scaled_institution_capacity_source CHECK (
    (
      source_mandate_id IS NULL
      AND source_base_symbol_weight IS NULL
      AND source_max_portfolio_allocation_rate IS NULL
      AND source_reference_daily_volume IS NULL
      AND source_daily_participation_rate IS NULL
    )
    OR (
      source_mandate_id > 0
      AND source_base_symbol_weight > 0
      AND source_max_portfolio_allocation_rate > 0
      AND source_reference_daily_volume > 0
      AND source_daily_participation_rate > 0
    )
  ),
  CONSTRAINT chk_stock_scaled_institution_capacity_target CHECK (
    target_base_symbol_weight > 0
    AND target_base_symbol_weight <= 1
    AND target_min_portfolio_allocation_rate >= 0
    AND target_max_portfolio_allocation_rate
        >= target_min_portfolio_allocation_rate
    AND target_max_portfolio_allocation_rate <= 1
    AND target_reference_daily_volume > 0
    AND target_daily_participation_rate > 0
    AND target_daily_participation_rate <= 0.200000
  ),
  CONSTRAINT chk_stock_scaled_institution_capacity_sensitivity CHECK (
    target_price_pressure_sensitivity BETWEEN -1 AND 1
    AND target_momentum_sensitivity BETWEEN -1 AND 1
    AND target_value_sensitivity BETWEEN -1 AND 1
    AND target_report_sensitivity BETWEEN -1 AND 1
  )
);

SELECT COUNT(*) AS invalid_scaled_market_role_capacity_contract_count
  FROM stock_scaled_market_contract
 WHERE (
         status = 'DRAFT'
         AND role_capacity_plan_id IS NOT NULL
       )
    OR (
         status <> 'DRAFT'
         AND (
           role_capacity_plan_id IS NULL
           OR role_capacity_plan_id <= 0
         )
       );
