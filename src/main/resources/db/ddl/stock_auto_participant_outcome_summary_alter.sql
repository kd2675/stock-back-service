-- V3 decisions, HOLD outcomes, and DROP reasons are aggregated by account/day.
-- This is intentionally separate from stock_order and stock_execution so admin
-- diagnostics do not add read-oriented indexes to either hot table.

USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_auto_participant_daily_outcome_summary (
  simulation_trade_date DATE NOT NULL,
  account_id BIGINT NOT NULL,
  profile_type VARCHAR(40) NOT NULL,
  outcome_type VARCHAR(20) NOT NULL,
  outcome_code VARCHAR(50) NOT NULL,
  decision_action VARCHAR(10) NOT NULL,
  execution_objective VARCHAR(30) NOT NULL,
  event_count BIGINT NOT NULL DEFAULT 0,
  sample_symbol VARCHAR(20) NOT NULL,
  sample_event_sequence BIGINT NOT NULL,
  sample_at DATETIME NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (
    simulation_trade_date, account_id, outcome_type, outcome_code,
    decision_action, execution_objective
  ),
  KEY idx_stock_auto_outcome_date_profile (
    simulation_trade_date, profile_type, outcome_type, outcome_code
  ),
  CONSTRAINT chk_stock_auto_outcome_type CHECK (
    outcome_type IN ('DECISION', 'HOLD', 'DROP')
  ),
  CONSTRAINT chk_stock_auto_outcome_action CHECK (
    decision_action IN ('NONE', 'BUY', 'SELL', 'HOLD')
  ),
  CONSTRAINT chk_stock_auto_outcome_objective CHECK (
    execution_objective IN (
      'NONE', 'VOLUNTARY', 'POSITION_TARGET', 'POSITION_EXIT',
      'PORTFOLIO_REBALANCE', 'TAKE_PROFIT', 'STOP_LOSS',
      'HOLDING_PERIOD_EXIT', 'SESSION_CLOSE', 'PRICE_LIMIT_EXIT',
      'FUNDING_ACCUMULATION'
    )
  ),
  CONSTRAINT chk_stock_auto_outcome_count CHECK (
    event_count > 0 AND sample_event_sequence >= 0
  )
);
