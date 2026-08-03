USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_scaled_market_role_redistribution_plan (
  plan_id BIGINT NOT NULL AUTO_INCREMENT,
  contract_version BIGINT NOT NULL,
  role_capacity_plan_id BIGINT NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',
  open_slot TINYINT NULL DEFAULT 1,
  source_business_date DATE NOT NULL,
  source_state_version BIGINT NOT NULL,
  target_cash_buffer DECIMAL(24,2) NOT NULL,
  target_transfer_quantity BIGINT NOT NULL,
  target_transfer_amount DECIMAL(24,2) NOT NULL,
  source_lp_account_count INT NOT NULL,
  source_lp_opening_cash DECIMAL(24,2) NOT NULL,
  source_lp_capital_withdrawal DECIMAL(24,2) NOT NULL,
  recipient_account_count INT NOT NULL,
  recipient_opening_cash DECIMAL(24,2) NOT NULL,
  recipient_opening_aum DECIMAL(24,2) NOT NULL,
  theoretical_minimum_capital_transfer DECIMAL(24,2) NOT NULL,
  planned_capital_transfer DECIMAL(24,2) NOT NULL,
  capital_rounding_excess DECIMAL(24,2) NOT NULL,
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
  UNIQUE KEY uk_stock_scaled_role_redistribution_open_slot (
    open_slot
  ),
  UNIQUE KEY uk_stock_scaled_role_redistribution_capacity (
    role_capacity_plan_id
  ),
  KEY idx_stock_scaled_role_redistribution_due (
    status, effective_business_date, plan_id
  ),
  KEY idx_stock_scaled_role_redistribution_contract (
    contract_version, status, plan_id
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_status CHECK (
    status IN ('DRAFT', 'SCHEDULED', 'ACTIVE', 'COMPLETED', 'FAILED')
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_open_slot CHECK (
    (
      status IN ('DRAFT', 'SCHEDULED', 'ACTIVE')
      AND open_slot = 1
    )
    OR (
      status IN ('COMPLETED', 'FAILED')
      AND open_slot IS NULL
    )
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_source CHECK (
    contract_version > 0
    AND role_capacity_plan_id > 0
    AND source_state_version >= 0
    AND source_lp_account_count > 0
    AND source_lp_opening_cash >= source_lp_capital_withdrawal
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_target CHECK (
    target_cash_buffer > 0
    AND target_transfer_quantity > 0
    AND target_transfer_amount > 0
    AND recipient_account_count > 0
    AND recipient_opening_cash >= 0
    AND recipient_opening_aum > 0
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_capital CHECK (
    theoretical_minimum_capital_transfer >= 0
    AND planned_capital_transfer >= theoretical_minimum_capital_transfer
    AND source_lp_capital_withdrawal = planned_capital_transfer
    AND capital_rounding_excess =
        planned_capital_transfer
        - theoretical_minimum_capital_transfer
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_schedule CHECK (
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
  CONSTRAINT chk_stock_scaled_role_redistribution_reason CHECK (
    state_reason <> ''
    AND change_reason <> ''
    AND created_by <> ''
  )
);

CREATE TABLE IF NOT EXISTS stock_scaled_market_role_redistribution_symbol_plan (
  plan_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_lp_account_id BIGINT NOT NULL,
  source_lp_participant_id BIGINT NOT NULL,
  source_lp_mandate_id BIGINT NOT NULL,
  source_lp_policy_version BIGINT NOT NULL,
  source_lp_self_trade_group_id VARCHAR(80) NOT NULL,
  source_holding_quantity BIGINT NOT NULL,
  source_reserved_quantity BIGINT NOT NULL,
  target_inventory_quantity BIGINT NOT NULL,
  target_inventory_band_quantity BIGINT NOT NULL,
  target_final_quantity BIGINT NOT NULL,
  target_transfer_quantity BIGINT NOT NULL,
  reference_price DECIMAL(19,2) NOT NULL,
  target_transfer_amount DECIMAL(24,2) NOT NULL,
  source_opening_cash DECIMAL(19,2) NOT NULL,
  source_capital_withdrawal DECIMAL(19,2) NOT NULL,
  source_target_cash DECIMAL(19,2) NOT NULL,
  capital_remainder_rank BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, symbol),
  UNIQUE KEY uk_stock_scaled_role_redistribution_lp_account (
    plan_id, source_lp_account_id
  ),
  KEY idx_stock_scaled_role_redistribution_lp_mandate (
    plan_id, source_lp_mandate_id
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_symbol_source CHECK (
    symbol <> ''
    AND source_lp_account_id > 0
    AND source_lp_participant_id > 0
    AND source_lp_mandate_id > 0
    AND source_lp_policy_version > 0
    AND source_lp_self_trade_group_id <> ''
    AND source_holding_quantity > 0
    AND source_reserved_quantity >= 0
    AND source_reserved_quantity <= source_holding_quantity
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_symbol_quantity CHECK (
    target_inventory_quantity >= 0
    AND target_inventory_band_quantity > 0
    AND target_final_quantity
        + target_inventory_band_quantity >= target_inventory_quantity
    AND target_final_quantity <=
        target_inventory_quantity + target_inventory_band_quantity
    AND target_transfer_quantity =
        source_holding_quantity - target_final_quantity
    AND target_transfer_quantity >= 0
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_symbol_amount CHECK (
    reference_price > 0
    AND target_transfer_amount =
        reference_price * target_transfer_quantity
    AND source_opening_cash >= source_capital_withdrawal
    AND source_target_cash =
        source_opening_cash - source_capital_withdrawal
    AND capital_remainder_rank > 0
  )
);

CREATE TABLE IF NOT EXISTS stock_scaled_market_role_redistribution_recipient_plan (
  plan_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  participant_category VARCHAR(40) NOT NULL,
  source_self_trade_group_id VARCHAR(80) NOT NULL,
  source_institution_policy_version BIGINT NOT NULL,
  source_base_stock_allocation_rate DECIMAL(8,6) NOT NULL,
  source_max_stock_allocation_rate DECIMAL(8,6) NOT NULL,
  source_cash DECIMAL(19,2) NOT NULL,
  source_holding_market_value DECIMAL(24,2) NOT NULL,
  source_aum DECIMAL(24,2) NOT NULL,
  allocation_weight DECIMAL(18,12) NOT NULL,
  target_cash_buffer DECIMAL(19,2) NOT NULL,
  base_spendable_cash DECIMAL(19,2) NOT NULL,
  additional_purchase_budget DECIMAL(19,2) NOT NULL,
  target_purchase_budget DECIMAL(19,2) NOT NULL,
  target_purchase_amount DECIMAL(24,2) NOT NULL,
  target_capital_transfer DECIMAL(19,2) NOT NULL,
  target_final_cash DECIMAL(19,2) NOT NULL,
  target_final_aum DECIMAL(24,2) NOT NULL,
  target_final_stock_market_value DECIMAL(24,2) NOT NULL,
  target_final_stock_allocation_rate DECIMAL(18,12) NOT NULL,
  buffer_remainder_rank BIGINT NOT NULL,
  purchase_remainder_rank BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, account_id),
  KEY idx_stock_scaled_role_redistribution_recipient_category (
    plan_id, participant_category, account_id
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_recipient_category CHECK (
    participant_category IN (
      'AUTO_PARTICIPANT', 'INSTITUTIONAL_INVESTOR'
    )
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_recipient_source CHECK (
    account_id > 0
    AND source_self_trade_group_id <> ''
    AND source_institution_policy_version > 0
    AND source_base_stock_allocation_rate >= 0
    AND source_max_stock_allocation_rate
        >= source_base_stock_allocation_rate
    AND source_max_stock_allocation_rate <= 1
    AND source_cash >= 0
    AND source_holding_market_value >= 0
    AND source_aum = source_cash + source_holding_market_value
    AND source_aum > 0
    AND allocation_weight > 0
    AND allocation_weight <= 1
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_recipient_budget CHECK (
    target_cash_buffer >= 0
    AND base_spendable_cash >= 0
    AND additional_purchase_budget >= 0
    AND target_purchase_budget =
        base_spendable_cash + additional_purchase_budget
    AND target_purchase_amount >= 0
    AND target_capital_transfer >= 0
    AND target_final_cash =
        source_cash + target_capital_transfer - target_purchase_amount
    AND target_final_cash >= target_cash_buffer
    AND target_final_aum = source_aum + target_capital_transfer
    AND target_final_stock_market_value =
        source_holding_market_value + target_purchase_amount
    AND target_final_stock_allocation_rate >= 0
    AND target_final_stock_allocation_rate
        <= source_max_stock_allocation_rate
    AND target_final_stock_market_value <=
        target_final_aum * source_max_stock_allocation_rate
    AND buffer_remainder_rank > 0
    AND purchase_remainder_rank > 0
  )
);

/*
 * An earlier reconstruction draft created the recipient plan before the
 * institution-allocation ceilings and final-AUM audit columns existed.
 * Those rows cannot be reconstructed safely from aggregate plan data, so an
 * in-place upgrade is allowed only while the recipient ledger is empty.
 */
DROP PROCEDURE IF EXISTS stock_guard_role_redistribution_recipient_upgrade;
DELIMITER //
CREATE PROCEDURE stock_guard_role_redistribution_recipient_upgrade()
BEGIN
  IF (
    (
      SELECT COUNT(*)
        FROM information_schema.columns
       WHERE table_schema = DATABASE()
         AND table_name =
             'stock_scaled_market_role_redistribution_recipient_plan'
         AND column_name IN (
           'source_institution_policy_version',
           'source_base_stock_allocation_rate',
           'source_max_stock_allocation_rate',
           'target_final_aum',
           'target_final_stock_market_value',
           'target_final_stock_allocation_rate'
         )
    ) < 6
    AND EXISTS (
      SELECT 1
        FROM stock_scaled_market_role_redistribution_recipient_plan
       LIMIT 1
    )
  ) THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT =
          'Role redistribution recipient upgrade requires an empty plan ledger';
  END IF;
END//
DELIMITER ;
CALL stock_guard_role_redistribution_recipient_upgrade();
DROP PROCEDURE stock_guard_role_redistribution_recipient_upgrade;

SET @stock_role_recipient_policy_version_sql = (
  SELECT IF(
    COUNT(*) = 0,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       ADD COLUMN source_institution_policy_version BIGINT NOT NULL
       AFTER source_self_trade_group_id',
    'SELECT 1'
  )
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND column_name = 'source_institution_policy_version'
);
PREPARE stock_role_recipient_policy_version_statement
  FROM @stock_role_recipient_policy_version_sql;
EXECUTE stock_role_recipient_policy_version_statement;
DEALLOCATE PREPARE stock_role_recipient_policy_version_statement;

SET @stock_role_recipient_base_rate_sql = (
  SELECT IF(
    COUNT(*) = 0,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       ADD COLUMN source_base_stock_allocation_rate DECIMAL(8,6) NOT NULL
       AFTER source_institution_policy_version',
    'SELECT 1'
  )
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND column_name = 'source_base_stock_allocation_rate'
);
PREPARE stock_role_recipient_base_rate_statement
  FROM @stock_role_recipient_base_rate_sql;
EXECUTE stock_role_recipient_base_rate_statement;
DEALLOCATE PREPARE stock_role_recipient_base_rate_statement;

SET @stock_role_recipient_max_rate_sql = (
  SELECT IF(
    COUNT(*) = 0,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       ADD COLUMN source_max_stock_allocation_rate DECIMAL(8,6) NOT NULL
       AFTER source_base_stock_allocation_rate',
    'SELECT 1'
  )
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND column_name = 'source_max_stock_allocation_rate'
);
PREPARE stock_role_recipient_max_rate_statement
  FROM @stock_role_recipient_max_rate_sql;
EXECUTE stock_role_recipient_max_rate_statement;
DEALLOCATE PREPARE stock_role_recipient_max_rate_statement;

SET @stock_role_recipient_final_aum_sql = (
  SELECT IF(
    COUNT(*) = 0,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       ADD COLUMN target_final_aum DECIMAL(24,2) NOT NULL
       AFTER target_final_cash',
    'SELECT 1'
  )
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND column_name = 'target_final_aum'
);
PREPARE stock_role_recipient_final_aum_statement
  FROM @stock_role_recipient_final_aum_sql;
EXECUTE stock_role_recipient_final_aum_statement;
DEALLOCATE PREPARE stock_role_recipient_final_aum_statement;

SET @stock_role_recipient_final_stock_value_sql = (
  SELECT IF(
    COUNT(*) = 0,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       ADD COLUMN target_final_stock_market_value DECIMAL(24,2) NOT NULL
       AFTER target_final_aum',
    'SELECT 1'
  )
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND column_name = 'target_final_stock_market_value'
);
PREPARE stock_role_recipient_final_stock_value_statement
  FROM @stock_role_recipient_final_stock_value_sql;
EXECUTE stock_role_recipient_final_stock_value_statement;
DEALLOCATE PREPARE stock_role_recipient_final_stock_value_statement;

SET @stock_role_recipient_final_rate_sql = (
  SELECT IF(
    COUNT(*) = 0,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       ADD COLUMN target_final_stock_allocation_rate DECIMAL(18,12) NOT NULL
       AFTER target_final_stock_market_value',
    'SELECT 1'
  )
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND column_name = 'target_final_stock_allocation_rate'
);
PREPARE stock_role_recipient_final_rate_statement
  FROM @stock_role_recipient_final_rate_sql;
EXECUTE stock_role_recipient_final_rate_statement;
DEALLOCATE PREPARE stock_role_recipient_final_rate_statement;

SET @stock_role_recipient_source_check_sql = (
  SELECT IF(
    COUNT(*) = 1,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       DROP CHECK chk_stock_scaled_role_redistribution_recipient_source',
    'SELECT 1'
  )
    FROM information_schema.table_constraints
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND constraint_name =
         'chk_stock_scaled_role_redistribution_recipient_source'
     AND constraint_type = 'CHECK'
);
PREPARE stock_role_recipient_source_check_statement
  FROM @stock_role_recipient_source_check_sql;
EXECUTE stock_role_recipient_source_check_statement;
DEALLOCATE PREPARE stock_role_recipient_source_check_statement;

SET @stock_role_recipient_budget_check_sql = (
  SELECT IF(
    COUNT(*) = 1,
    'ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
       DROP CHECK chk_stock_scaled_role_redistribution_recipient_budget',
    'SELECT 1'
  )
    FROM information_schema.table_constraints
   WHERE table_schema = DATABASE()
     AND table_name =
         'stock_scaled_market_role_redistribution_recipient_plan'
     AND constraint_name =
         'chk_stock_scaled_role_redistribution_recipient_budget'
     AND constraint_type = 'CHECK'
);
PREPARE stock_role_recipient_budget_check_statement
  FROM @stock_role_recipient_budget_check_sql;
EXECUTE stock_role_recipient_budget_check_statement;
DEALLOCATE PREPARE stock_role_recipient_budget_check_statement;

ALTER TABLE stock_scaled_market_role_redistribution_recipient_plan
  ADD CONSTRAINT chk_stock_scaled_role_redistribution_recipient_source CHECK (
    account_id > 0
    AND source_self_trade_group_id <> ''
    AND source_institution_policy_version > 0
    AND source_base_stock_allocation_rate >= 0
    AND source_max_stock_allocation_rate
        >= source_base_stock_allocation_rate
    AND source_max_stock_allocation_rate <= 1
    AND source_cash >= 0
    AND source_holding_market_value >= 0
    AND source_aum = source_cash + source_holding_market_value
    AND source_aum > 0
    AND allocation_weight > 0
    AND allocation_weight <= 1
  ),
  ADD CONSTRAINT chk_stock_scaled_role_redistribution_recipient_budget CHECK (
    target_cash_buffer >= 0
    AND base_spendable_cash >= 0
    AND additional_purchase_budget >= 0
    AND target_purchase_budget =
        base_spendable_cash + additional_purchase_budget
    AND target_purchase_amount >= 0
    AND target_capital_transfer >= 0
    AND target_final_cash =
        source_cash + target_capital_transfer - target_purchase_amount
    AND target_final_cash >= target_cash_buffer
    AND target_final_aum = source_aum + target_capital_transfer
    AND target_final_stock_market_value =
        source_holding_market_value + target_purchase_amount
    AND target_final_stock_allocation_rate >= 0
    AND target_final_stock_allocation_rate
        <= source_max_stock_allocation_rate
    AND target_final_stock_market_value <=
        target_final_aum * source_max_stock_allocation_rate
    AND buffer_remainder_rank > 0
    AND purchase_remainder_rank > 0
  );

CREATE TABLE IF NOT EXISTS stock_scaled_market_role_redistribution_recipient_holding_plan (
  plan_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_quantity BIGINT NOT NULL,
  source_reserved_quantity BIGINT NOT NULL,
  source_average_price DECIMAL(19,2) NOT NULL,
  reference_price DECIMAL(19,2) NOT NULL,
  source_market_value DECIMAL(24,2) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, account_id, symbol),
  KEY idx_stock_scaled_role_redistribution_holding_symbol (
    plan_id, symbol, account_id
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_holding_identity CHECK (
    plan_id > 0
    AND account_id > 0
    AND symbol <> ''
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_holding_quantity CHECK (
    source_quantity >= 0
    AND source_reserved_quantity >= 0
    AND source_reserved_quantity <= source_quantity
    AND source_average_price >= 0
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_holding_value CHECK (
    reference_price > 0
    AND source_market_value = reference_price * source_quantity
  )
);

CREATE TABLE IF NOT EXISTS stock_scaled_market_role_redistribution_allocation_plan (
  plan_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  target_account_id BIGINT NOT NULL,
  target_quantity BIGINT NOT NULL,
  reference_price DECIMAL(19,2) NOT NULL,
  target_amount DECIMAL(24,2) NOT NULL,
  remainder_rank BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (plan_id, symbol, target_account_id),
  KEY idx_stock_scaled_role_redistribution_target_account (
    plan_id, target_account_id, symbol
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_allocation CHECK (
    symbol <> ''
    AND target_account_id > 0
    AND target_quantity > 0
    AND reference_price > 0
    AND target_amount = reference_price * target_quantity
    AND remainder_rank > 0
  )
);

CREATE TABLE IF NOT EXISTS stock_scaled_market_role_redistribution_order_link (
  order_id BIGINT NOT NULL,
  plan_id BIGINT NOT NULL,
  pair_id VARCHAR(64) NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  source_account_id BIGINT NOT NULL,
  target_account_id BIGINT NOT NULL,
  order_account_id BIGINT NOT NULL,
  side VARCHAR(10) NOT NULL,
  submitted_business_date DATE NOT NULL,
  submitted_quantity BIGINT NOT NULL,
  reference_price DECIMAL(19,2) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (order_id),
  UNIQUE KEY uk_stock_scaled_role_redistribution_pair_side (
    pair_id, side
  ),
  KEY idx_stock_scaled_role_redistribution_order_allocation (
    plan_id, symbol, target_account_id, side, order_id
  ),
  KEY idx_stock_scaled_role_redistribution_order_daily (
    plan_id, submitted_business_date, symbol, side, order_id
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_order_identity CHECK (
    plan_id > 0
    AND pair_id <> ''
    AND symbol <> ''
    AND source_account_id > 0
    AND target_account_id > 0
    AND source_account_id <> target_account_id
    AND order_account_id > 0
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_order_side CHECK (
    (
      side = 'SELL'
      AND order_account_id = source_account_id
    )
    OR (
      side = 'BUY'
      AND order_account_id = target_account_id
    )
  ),
  CONSTRAINT chk_stock_scaled_role_redistribution_order_value CHECK (
    submitted_quantity > 0
    AND reference_price > 0
  )
);

SET @stock_role_redistribution_origin_sql = (
  SELECT IF(
    SUM(
      check_constraint.check_clause LIKE '%MARKET_RECONSTRUCTION%'
    ) = 1,
    'SELECT 1',
    CONCAT(
      'ALTER TABLE stock_order ALGORITHM=COPY, LOCK=EXCLUSIVE, ',
      IF(
        COUNT(table_constraint.constraint_name) = 1,
        'DROP CHECK chk_stock_order_origin_type, ',
        ''
      ),
      'ADD CONSTRAINT chk_stock_order_origin_type CHECK (',
      'origin_type IS NULL OR CASE origin_type ',
      'WHEN ''MANUAL_PARTICIPANT'' THEN 1 ',
      'WHEN ''AUTO_PARTICIPANT'' THEN 1 ',
      'WHEN ''INSTITUTIONAL_INVESTOR'' THEN 1 ',
      'WHEN ''LIQUIDITY_PROVIDER'' THEN 1 ',
      'WHEN ''ISSUE_UNDERWRITER'' THEN 1 ',
      'WHEN ''MARKET_RECONSTRUCTION'' THEN 1 ',
      'ELSE 0 END = 1)'
    )
  )
    FROM (SELECT 1) seed
    LEFT JOIN information_schema.table_constraints table_constraint
      ON table_constraint.constraint_schema = DATABASE()
     AND table_constraint.table_name = 'stock_order'
     AND table_constraint.constraint_name = 'chk_stock_order_origin_type'
     AND table_constraint.constraint_type = 'CHECK'
    LEFT JOIN information_schema.check_constraints check_constraint
      ON check_constraint.constraint_schema =
         table_constraint.constraint_schema
     AND check_constraint.constraint_name =
         table_constraint.constraint_name
);
PREPARE stock_role_redistribution_origin_statement
  FROM @stock_role_redistribution_origin_sql;
EXECUTE stock_role_redistribution_origin_statement;
DEALLOCATE PREPARE stock_role_redistribution_origin_statement;
