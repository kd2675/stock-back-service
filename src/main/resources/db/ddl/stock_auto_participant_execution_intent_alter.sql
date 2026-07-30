USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_auto_participant_execution_intent (
  id BIGINT NOT NULL AUTO_INCREMENT,
  simulation_trade_date DATE NOT NULL,
  policy_version BIGINT NOT NULL,
  intent_epoch BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  intent_family VARCHAR(20) NOT NULL,
  execution_objective VARCHAR(30) NOT NULL,
  decision_reason VARCHAR(50) NOT NULL,
  side VARCHAR(10) NOT NULL,
  target_position_quantity BIGINT NULL,
  target_quantity BIGINT NOT NULL,
  filled_quantity BIGINT NOT NULL DEFAULT 0,
  open_quantity BIGINT NOT NULL DEFAULT 0,
  remaining_quantity BIGINT NOT NULL,
  execution_urgency DECIMAL(8,6) NOT NULL DEFAULT 0.000000,
  deadline_at DATETIME NOT NULL,
  attempt_count INT NOT NULL DEFAULT 0,
  max_attempts INT NOT NULL DEFAULT 20,
  next_child_at DATETIME NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'ACTIVE',
  superseded_by_id BIGINT NULL,
  active_child_order_id BIGINT NULL,
  active_identity VARCHAR(160) NULL,
  optimistic_version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  completed_at DATETIME NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stock_auto_execution_intent_active (active_identity),
  KEY idx_stock_auto_execution_intent_due (
    account_id, next_child_at, status, id
  ),
  KEY idx_stock_auto_execution_intent_history (
    simulation_trade_date, account_id, symbol, id
  ),
  CONSTRAINT chk_stock_auto_execution_intent_family CHECK (
    intent_family IN ('PORTFOLIO', 'FUNDING', 'EXIT')
  ),
  CONSTRAINT chk_stock_auto_execution_intent_objective CHECK (
    execution_objective IN (
      'POSITION_TARGET', 'POSITION_EXIT',
      'PORTFOLIO_REBALANCE', 'TAKE_PROFIT', 'STOP_LOSS',
      'HOLDING_PERIOD_EXIT', 'SESSION_CLOSE', 'PRICE_LIMIT_EXIT',
      'FUNDING_ACCUMULATION'
    )
  ),
  CONSTRAINT chk_stock_auto_execution_intent_side CHECK (side IN ('BUY', 'SELL')),
  CONSTRAINT chk_stock_auto_execution_intent_quantity CHECK (
    target_quantity > 0
    AND filled_quantity >= 0
    AND open_quantity >= 0
    AND remaining_quantity >= 0
    AND target_quantity = filled_quantity + open_quantity + remaining_quantity
    AND (target_position_quantity IS NULL OR target_position_quantity >= 0)
  ),
  CONSTRAINT chk_stock_auto_execution_intent_attempt CHECK (
    attempt_count >= 0 AND max_attempts > 0 AND attempt_count <= max_attempts
  ),
  CONSTRAINT chk_stock_auto_execution_intent_urgency CHECK (
    execution_urgency >= 0 AND execution_urgency <= 1
  ),
  CONSTRAINT chk_stock_auto_execution_intent_status CHECK (
    status IN (
      'ACTIVE', 'PARTIALLY_FILLED', 'FILLED', 'CANCELLED',
      'SUPERSEDED', 'EXPIRED'
    )
  ),
  CONSTRAINT chk_stock_auto_execution_intent_active_identity CHECK (
    (
      status IN ('ACTIVE', 'PARTIALLY_FILLED')
      AND active_identity IS NOT NULL
      AND completed_at IS NULL
    )
    OR (
      status IN ('FILLED', 'CANCELLED', 'SUPERSEDED', 'EXPIRED')
      AND active_identity IS NULL
      AND completed_at IS NOT NULL
    )
  ),
  CONSTRAINT chk_stock_auto_execution_intent_active_child CHECK (
    (active_child_order_id IS NULL AND open_quantity = 0)
    OR (active_child_order_id IS NOT NULL AND open_quantity > 0)
  )
);

CREATE TABLE IF NOT EXISTS stock_auto_participant_execution_intent_child (
  order_id BIGINT NOT NULL,
  intent_id BIGINT NOT NULL,
  child_sequence INT NOT NULL,
  submitted_quantity BIGINT NOT NULL,
  filled_quantity BIGINT NOT NULL DEFAULT 0,
  open_quantity BIGINT NOT NULL,
  cancelled_quantity BIGINT NOT NULL DEFAULT 0,
  status VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (order_id),
  UNIQUE KEY uk_stock_auto_execution_intent_child_sequence (
    intent_id, child_sequence
  ),
  KEY idx_stock_auto_execution_intent_child_history (
    intent_id, order_id
  ),
  CONSTRAINT chk_stock_auto_execution_intent_child_quantity CHECK (
    submitted_quantity > 0
    AND filled_quantity >= 0
    AND open_quantity >= 0
    AND cancelled_quantity >= 0
    AND submitted_quantity = filled_quantity + open_quantity + cancelled_quantity
  ),
  CONSTRAINT chk_stock_auto_execution_intent_child_status CHECK (
    status IN ('OPEN', 'FILLED', 'CANCELLED', 'REJECTED')
  ),
  CONSTRAINT chk_stock_auto_execution_intent_child_open CHECK (
    (status = 'OPEN' AND open_quantity > 0)
    OR (status <> 'OPEN' AND open_quantity = 0)
  )
);

SET @execution_retry_intent_exists := EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_execution_retry'
       AND column_name = 'intent_id'
);
SET @execution_retry_add_intent_sql := IF(
    @execution_retry_intent_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_execution_retry
       ADD COLUMN intent_id BIGINT NULL
       AFTER source_order_id'
);
PREPARE execution_retry_add_intent_stmt
    FROM @execution_retry_add_intent_sql;
EXECUTE execution_retry_add_intent_stmt;
DEALLOCATE PREPARE execution_retry_add_intent_stmt;

SET @execution_retry_intent_index_exists := EXISTS (
    SELECT 1
      FROM information_schema.statistics
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_execution_retry'
       AND index_name = 'idx_stock_auto_execution_retry_intent'
);
SET @execution_retry_add_intent_index_sql := IF(
    @execution_retry_intent_index_exists,
    'SELECT 1',
    'ALTER TABLE stock_auto_participant_execution_retry
       ADD INDEX idx_stock_auto_execution_retry_intent(intent_id, source_order_id)'
);
PREPARE execution_retry_add_intent_index_stmt
    FROM @execution_retry_add_intent_index_sql;
EXECUTE execution_retry_add_intent_index_stmt;
DEALLOCATE PREPARE execution_retry_add_intent_index_stmt;
