USE STOCK_SERVICE;

/*
 * Adds an audited, replay-safe path for moving already distributed shares
 * from a manual or underwriting account into the symbol's dedicated LP
 * account through the real order book. Normal LP quotes remain post-only;
 * only orders linked to one distribution plan may take the pinned source
 * sell order.
 */
SET @stock_add_role_transfer_plan_id = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_order_strategy_origin'
       AND column_name = 'role_transfer_plan_id'
  ) = 0,
  'ALTER TABLE stock_order_strategy_origin
     ADD COLUMN role_transfer_plan_id BIGINT NULL
     AFTER underwriting_contract_id',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_role_transfer_plan_id;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_role_transfer_plan_index = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.statistics
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_order_strategy_origin'
       AND index_name = 'idx_stock_order_strategy_role_transfer'
  ) = 0,
  'ALTER TABLE stock_order_strategy_origin
     ADD KEY idx_stock_order_strategy_role_transfer (
       role_transfer_plan_id, order_id
     )',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_role_transfer_plan_index;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_order_strategy_owner_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_order_strategy_origin'
       AND constraint_name = 'chk_stock_order_strategy_owner'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_order_strategy_origin
     DROP CHECK chk_stock_order_strategy_owner',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_order_strategy_owner_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_order_strategy_origin
  ADD CONSTRAINT chk_stock_order_strategy_owner CHECK (
    (
      origin_type = 'INSTITUTIONAL_INVESTOR'
      AND portfolio_id IS NOT NULL
      AND decision_run_id IS NOT NULL
      AND liquidity_mandate_id IS NULL
      AND underwriting_contract_id IS NULL
      AND role_transfer_plan_id IS NULL
    )
    OR (
      origin_type = 'LIQUIDITY_PROVIDER'
      AND portfolio_id IS NULL
      AND decision_run_id IS NULL
      AND liquidity_mandate_id IS NOT NULL
      AND underwriting_contract_id IS NULL
      AND (
        role_transfer_plan_id IS NULL
        OR role_transfer_plan_id > 0
      )
    )
    OR (
      origin_type = 'ISSUE_UNDERWRITER'
      AND portfolio_id IS NULL
      AND decision_run_id IS NULL
      AND liquidity_mandate_id IS NULL
      AND underwriting_contract_id IS NOT NULL
      AND role_transfer_plan_id IS NULL
    )
  );

CREATE TABLE IF NOT EXISTS stock_scaled_market_liquidity_distribution_plan (
  plan_id BIGINT NOT NULL AUTO_INCREMENT,
  contract_version BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_account_id BIGINT NOT NULL,
  source_participant_category VARCHAR(40) NOT NULL,
  target_account_id BIGINT NOT NULL,
  target_liquidity_mandate_id BIGINT NOT NULL,
  target_participant_id BIGINT NOT NULL,
  funding_source_account_id BIGINT NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
  open_slot TINYINT NULL DEFAULT 1,
  target_quantity BIGINT NOT NULL,
  reference_daily_volume BIGINT NOT NULL,
  daily_quantity_limit BIGINT NOT NULL,
  max_order_quantity BIGINT NOT NULL,
  source_opening_quantity BIGINT NOT NULL,
  source_opening_reserved_quantity BIGINT NOT NULL,
  target_opening_quantity BIGINT NOT NULL,
  target_opening_cash DECIMAL(19,2) NOT NULL,
  funding_source_opening_cash DECIMAL(19,2) NOT NULL,
  submitted_quantity BIGINT NOT NULL DEFAULT 0,
  filled_quantity BIGINT NOT NULL DEFAULT 0,
  filled_amount DECIMAL(24,2) NOT NULL DEFAULT 0.00,
  transferred_cash_amount DECIMAL(24,2) NOT NULL DEFAULT 0.00,
  source_business_date DATE NOT NULL,
  effective_business_date DATE NULL,
  state_reason VARCHAR(80) NOT NULL DEFAULT 'DRAFT_CREATED',
  change_reason VARCHAR(500) NOT NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL,
  scheduled_by VARCHAR(64) NULL,
  scheduled_at DATETIME NULL,
  activated_at DATETIME NULL,
  completed_at DATETIME NULL,
  failed_at DATETIME NULL,
  failure_message VARCHAR(1000) NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id),
  KEY idx_stock_scaled_liquidity_distribution_due (
    status, effective_business_date, plan_id
  ),
  KEY idx_stock_scaled_liquidity_distribution_symbol (
    contract_version, symbol, status, plan_id
  ),
  KEY idx_stock_scaled_liquidity_distribution_accounts (
    source_account_id, target_account_id, funding_source_account_id, plan_id
  ),
  UNIQUE KEY uk_stock_scaled_liquidity_distribution_open_slot (
    open_slot
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_status CHECK (
    status IN ('DRAFT', 'SCHEDULED', 'ACTIVE', 'COMPLETED', 'FAILED')
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_open_slot CHECK (
    (
      status IN ('DRAFT', 'SCHEDULED', 'ACTIVE')
      AND open_slot = 1
    )
    OR (
      status IN ('COMPLETED', 'FAILED')
      AND open_slot IS NULL
    )
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_source CHECK (
    source_participant_category IN (
      'MANUAL_PARTICIPANT', 'ISSUE_UNDERWRITER'
    )
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_accounts CHECK (
    contract_version > 0
    AND source_account_id > 0
    AND target_account_id > 0
    AND target_liquidity_mandate_id > 0
    AND target_participant_id > 0
    AND funding_source_account_id > 0
    AND source_account_id <> target_account_id
    AND source_account_id <> funding_source_account_id
    AND target_account_id <> funding_source_account_id
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_quantity CHECK (
    target_quantity > 0
    AND reference_daily_volume > 0
    AND daily_quantity_limit > 0
    AND max_order_quantity > 0
    AND max_order_quantity <= daily_quantity_limit
    AND daily_quantity_limit <= reference_daily_volume
    AND source_opening_quantity >= target_quantity
    AND source_opening_reserved_quantity >= 0
    AND source_opening_reserved_quantity <= source_opening_quantity
    AND submitted_quantity >= 0
    AND filled_quantity >= 0
    AND filled_quantity <= submitted_quantity
    AND filled_quantity <= target_quantity
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_money CHECK (
    target_opening_cash >= 0
    AND funding_source_opening_cash >= 0
    AND filled_amount >= 0
    AND transferred_cash_amount >= 0
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_schedule CHECK (
    (
      status = 'DRAFT'
      AND effective_business_date IS NULL
      AND scheduled_by IS NULL
      AND scheduled_at IS NULL
    )
    OR (
      status <> 'DRAFT'
      AND effective_business_date IS NOT NULL
      AND scheduled_by IS NOT NULL
      AND scheduled_by <> ''
      AND scheduled_at IS NOT NULL
    )
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_reason CHECK (
    symbol <> ''
    AND state_reason <> ''
    AND change_reason <> ''
    AND created_by <> ''
  )
);

SET @stock_add_scaled_liquidity_distribution_open_slot = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_liquidity_distribution_plan'
       AND column_name = 'open_slot'
  ) = 0,
  'ALTER TABLE stock_scaled_market_liquidity_distribution_plan
     ADD COLUMN open_slot TINYINT NULL DEFAULT 1
     AFTER status',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_liquidity_distribution_open_slot;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

UPDATE stock_scaled_market_liquidity_distribution_plan
   SET open_slot = CASE
         WHEN status IN ('DRAFT', 'SCHEDULED', 'ACTIVE') THEN 1
         ELSE NULL
       END
 WHERE NOT (
   (status IN ('DRAFT', 'SCHEDULED', 'ACTIVE') AND open_slot = 1)
   OR (status IN ('COMPLETED', 'FAILED') AND open_slot IS NULL)
 );

SET @stock_add_scaled_liquidity_distribution_open_slot_index = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.statistics
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_liquidity_distribution_plan'
       AND index_name = 'uk_stock_scaled_liquidity_distribution_open_slot'
  ) = 0,
  'ALTER TABLE stock_scaled_market_liquidity_distribution_plan
     ADD UNIQUE KEY uk_stock_scaled_liquidity_distribution_open_slot (
       open_slot
     )',
  'SELECT 1'
);
PREPARE stock_stmt
  FROM @stock_add_scaled_liquidity_distribution_open_slot_index;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_scaled_liquidity_distribution_open_slot_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_liquidity_distribution_plan'
       AND constraint_name =
         'chk_stock_scaled_liquidity_distribution_open_slot'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_scaled_market_liquidity_distribution_plan
     DROP CHECK chk_stock_scaled_liquidity_distribution_open_slot',
  'SELECT 1'
);
PREPARE stock_stmt
  FROM @stock_drop_scaled_liquidity_distribution_open_slot_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_liquidity_distribution_plan
  ADD CONSTRAINT chk_stock_scaled_liquidity_distribution_open_slot CHECK (
    (
      status IN ('DRAFT', 'SCHEDULED', 'ACTIVE')
      AND open_slot = 1
    )
    OR (
      status IN ('COMPLETED', 'FAILED')
      AND open_slot IS NULL
    )
  );

CREATE TABLE IF NOT EXISTS stock_scaled_market_liquidity_distribution_source_order (
  plan_id BIGINT NOT NULL,
  source_order_id BIGINT NOT NULL,
  linked_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, source_order_id),
  UNIQUE KEY uk_stock_scaled_liquidity_distribution_source_order (
    source_order_id
  ),
  KEY idx_stock_scaled_liquidity_distribution_source_plan (
    plan_id, linked_at, source_order_id
  ),
  CONSTRAINT chk_stock_scaled_liquidity_distribution_source_order CHECK (
    plan_id > 0 AND source_order_id > 0
  )
);

SELECT COUNT(*) AS invalid_scaled_liquidity_distribution_plan_count
  FROM stock_scaled_market_liquidity_distribution_plan
 WHERE contract_version <= 0
    OR (
      status IN ('DRAFT', 'SCHEDULED', 'ACTIVE')
      AND (open_slot IS NULL OR open_slot <> 1)
    )
    OR (
      status IN ('COMPLETED', 'FAILED')
      AND open_slot IS NOT NULL
    )
    OR target_quantity <= 0
    OR reference_daily_volume <= 0
    OR daily_quantity_limit <= 0
    OR max_order_quantity <= 0
    OR max_order_quantity > daily_quantity_limit
    OR daily_quantity_limit > reference_daily_volume
    OR filled_quantity > submitted_quantity
    OR filled_quantity > target_quantity;

SELECT COUNT(*) AS invalid_role_transfer_order_origin_count
  FROM stock_order_strategy_origin origin_row
 WHERE origin_row.role_transfer_plan_id IS NOT NULL
   AND (
     origin_row.role_transfer_plan_id <= 0
     OR origin_row.origin_type <> 'LIQUIDITY_PROVIDER'
     OR origin_row.liquidity_mandate_id IS NULL
   );
