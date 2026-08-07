USE STOCK_SERVICE;

-- V5 is a destructive, independent start. It deliberately does not copy any
-- previous policy, profile override, runtime state, schedule, or calibration.
-- Historical stock_order rows remain immutable and may still contain their
-- original V3/V4 model identifier for ledger audit only.

DROP PROCEDURE IF EXISTS stock_require_v5_fresh_start;
DELIMITER //
CREATE PROCEDURE stock_require_v5_fresh_start()
BEGIN
  DECLARE unsafe_count BIGINT DEFAULT 0;
  DECLARE expected_participant_count BIGINT DEFAULT 0;
  DECLARE actual_participant_count BIGINT DEFAULT 0;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_simulation_clock
   WHERE running = TRUE;
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start requires a stopped simulation clock';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_order
   WHERE status IN ('PENDING', 'PARTIALLY_FILLED');
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start requires zero open orders';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_auto_participant_order_intent
   WHERE status = 'ACTIVE';
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start requires zero active auto-participant intents';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_holding
   WHERE reserved_quantity <> 0;
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start requires zero reserved holding quantity';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_order
   WHERE reserved_cash <> 0;
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start requires zero reserved order cash';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_auto_participant_execution_retry retry_row
    LEFT JOIN stock_order source_order
      ON source_order.id = retry_row.source_order_id
   WHERE source_order.id IS NULL
      OR source_order.origin_type <> 'AUTO_PARTICIPANT'
      OR source_order.auto_behavior_model_version IS NULL
      OR source_order.auto_behavior_model_version NOT IN ('V3', 'V4')
      OR source_order.status NOT IN ('FILLED', 'CANCELLED', 'REJECTED');
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start found unsafe execution retry state';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM information_schema.tables
   WHERE table_schema = DATABASE()
     AND table_name IN (
       'stock_auto_participant_v5_daily_state',
       'stock_auto_participant_v5_order_schedule',
       'stock_auto_participant_v5_runtime_failure',
       'stock_auto_participant_v5_calibration_snapshot',
       'stock_auto_participant_v5_calibration_symbol_snapshot'
     );
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh-start tables already exist';
  END IF;

  SELECT engine_participant_count INTO expected_participant_count
    FROM stock_auto_participant_population_contract
   ORDER BY contract_version DESC
   LIMIT 1;
  SELECT COUNT(*) INTO actual_participant_count
    FROM stock_auto_participant participant
    JOIN stock_account account
      ON account.user_key = participant.user_key
     AND account.status = 'ACTIVE'
   WHERE participant.enabled = TRUE
     AND participant.withdrawn_at IS NULL;
  IF expected_participant_count IS NULL
      OR expected_participant_count <= 0
      OR actual_participant_count <> expected_participant_count THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start requires a 1:1 participant/account population';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_order
   WHERE auto_behavior_model_version = 'V5'
     AND (
       origin_type IS NULL
       OR origin_type <> 'AUTO_PARTICIPANT'
       OR auto_profile_type IS NULL
       OR auto_policy_version IS NULL
       OR auto_behavior_event_sequence IS NULL
       OR auto_decision_trace IS NULL
       OR auto_decision_trace = ''
       OR decision_urgency IS NULL
     );
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 fresh start found incomplete historical V5 order metadata';
  END IF;
END//
DELIMITER ;

CALL stock_require_v5_fresh_start();
DROP PROCEDURE stock_require_v5_fresh_start;

DROP PROCEDURE IF EXISTS stock_drop_checks_containing;
DELIMITER //
CREATE PROCEDURE stock_drop_checks_containing(
  IN target_table VARCHAR(64),
  IN target_column_token VARCHAR(64)
)
BEGIN
  SELECT GROUP_CONCAT(
           CONCAT('DROP CHECK `', constraint_row.constraint_name, '`')
           ORDER BY constraint_row.constraint_name
           SEPARATOR ', '
         )
    INTO @stock_v5_drop_checks
    FROM information_schema.table_constraints constraint_row
    JOIN information_schema.check_constraints check_row
      ON check_row.constraint_schema = constraint_row.constraint_schema
     AND check_row.constraint_name = constraint_row.constraint_name
   WHERE constraint_row.table_schema = DATABASE()
     AND constraint_row.table_name = target_table
     AND constraint_row.constraint_type = 'CHECK'
     AND LOWER(check_row.check_clause) LIKE CONCAT(
       '%', LOWER(target_column_token), '%'
     );
  IF @stock_v5_drop_checks IS NOT NULL THEN
    SET @stock_v5_ddl = CONCAT(
      'ALTER TABLE `', target_table, '` ', @stock_v5_drop_checks
    );
    PREPARE stock_v5_stmt FROM @stock_v5_ddl;
    EXECUTE stock_v5_stmt;
    DEALLOCATE PREPARE stock_v5_stmt;
  END IF;
END//
DELIMITER ;

-- Remove every executable previous-version runtime artifact. No state is
-- copied into the V5 tables below.
DROP TABLE IF EXISTS stock_auto_participant_v4_calibration_symbol_snapshot;
DROP TABLE IF EXISTS stock_auto_participant_v4_calibration_snapshot;
DROP TABLE IF EXISTS stock_auto_participant_v4_runtime_failure;
DROP TABLE IF EXISTS stock_auto_participant_order_schedule;
DROP TABLE IF EXISTS stock_auto_participant_daily_behavior_state;

-- Terminal V3/V4 retry rows are disposable runtime state. Their source orders
-- remain untouched as immutable historical ledger rows.
DELETE FROM stock_auto_participant_execution_retry;

DELETE FROM stock_auto_participant_profile_config;
DELETE FROM stock_auto_participant_policy_revision;

CALL stock_drop_checks_containing(
  'stock_auto_participant_profile_config',
  'behavior_model_version'
);
ALTER TABLE stock_auto_participant_profile_config
  ALTER COLUMN behavior_model_version SET DEFAULT 'V5',
  ADD CONSTRAINT chk_stock_auto_profile_behavior_model CHECK (
    behavior_model_version = 'V5'
  );

CALL stock_drop_checks_containing(
  'stock_auto_participant_policy_revision',
  'behavior_model_version'
);
ALTER TABLE stock_auto_participant_policy_revision
  ALTER COLUMN behavior_model_version SET DEFAULT 'V5',
  ADD CONSTRAINT chk_stock_auto_policy_model CHECK (
    behavior_model_version = 'V5'
  );

-- 150 accounts are real accounts. There is no represented population or
-- quantity multiplier. Sixteen submitted orders per account is the neutral
-- daily audit target; the V5 policy cap of 32 gives the full 50%-200% band.
ALTER TABLE stock_auto_participant_population_contract
  ADD COLUMN target_auto_submitted_order_count BIGINT NULL
    AFTER engine_participant_count;

UPDATE stock_auto_participant_population_contract
   SET target_auto_submitted_order_count = engine_participant_count * 16;

CALL stock_drop_checks_containing(
  'stock_auto_participant_population_contract',
  'represented_participant_count'
);
ALTER TABLE stock_auto_participant_population_contract
  MODIFY COLUMN target_auto_submitted_order_count BIGINT NOT NULL,
  DROP COLUMN represented_participant_count,
  DROP COLUMN population_weight,
  ADD CONSTRAINT chk_stock_auto_population_counts CHECK (
    engine_participant_count > 0
    AND target_auto_submitted_order_count > 0
  );

-- Old order rows are immutable history. The order table accepts their stored
-- model identifier, but only V5 is readable by the live execution paths.
CALL stock_drop_checks_containing(
  'stock_order',
  'auto_behavior_model_version'
);
CALL stock_drop_checks_containing(
  'stock_order',
  'cancel_reason'
);
ALTER TABLE stock_order
  ADD CONSTRAINT chk_stock_order_auto_behavior_model CHECK (
    auto_behavior_model_version IS NULL
    OR auto_behavior_model_version IN ('V3', 'V4', 'V5')
  ),
  ADD CONSTRAINT chk_stock_order_v5_auto_metadata CHECK (
    auto_behavior_model_version IS NULL
    OR auto_behavior_model_version <> 'V5'
    OR (
      origin_type = 'AUTO_PARTICIPANT'
      AND auto_profile_type IS NOT NULL
      AND auto_policy_version IS NOT NULL
      AND auto_behavior_event_sequence IS NOT NULL
      AND auto_decision_trace IS NOT NULL
      AND auto_decision_trace <> ''
      AND decision_urgency IS NOT NULL
    )
  ),
  ADD CONSTRAINT chk_stock_order_cancel_reason CHECK (
    cancel_reason IS NULL OR cancel_reason IN (
      'TTL_EXPIRED', 'REPRICE', 'ADMIN_CANCELLED',
      'PARTICIPANT_WITHDRAWAL', 'SESSION_CLOSE', 'POLICY_CHANGE',
      'RISK_REDUCTION', 'ROLE_SUSPENDED', 'POST_ONLY_WOULD_TAKE',
      'PROFILE_TTL_EXPIRED', 'PROFILE_OBJECTIVE_REPRICE',
      'PROFILE_PARTIAL_FILL', 'PROFILE_PRICE_DRIFT',
      'PROFILE_RECONSIDERATION'
    )
  );

DROP PROCEDURE stock_drop_checks_containing;

CREATE TABLE stock_auto_participant_v5_daily_state (
  simulation_trade_date DATE NOT NULL,
  account_id BIGINT NOT NULL,
  user_key VARCHAR(64) NOT NULL,
  profile_type VARCHAR(40) NOT NULL,
  policy_version BIGINT NOT NULL,
  participant_config_version BIGINT NOT NULL,
  activity_state VARCHAR(20) NOT NULL,
  activity_session VARCHAR(20) NOT NULL,
  daily_seed BIGINT NOT NULL,
  event_sequence BIGINT NOT NULL DEFAULT 0,
  fatigue_score DECIMAL(12,6) NOT NULL DEFAULT 0.000000,
  fatigue_updated_at DATETIME NOT NULL,
  submitted_order_count BIGINT NOT NULL DEFAULT 0,
  submitted_notional DECIMAL(24,2) NOT NULL DEFAULT 0.00,
  observed_submission_count BIGINT NOT NULL DEFAULT 0,
  observed_submission_notional DECIMAL(24,2) NOT NULL DEFAULT 0.00,
  observed_execution_count BIGINT NOT NULL DEFAULT 0,
  observed_execution_notional DECIMAL(24,2) NOT NULL DEFAULT 0.00,
  observed_cancel_count BIGINT NOT NULL DEFAULT 0,
  observed_cancel_load DECIMAL(24,6) NOT NULL DEFAULT 0.000000,
  last_attention_at DATETIME NULL,
  last_decision_at DATETIME NULL,
  last_order_at DATETIME NULL,
  last_result_reason VARCHAR(50) NULL,
  last_hold_reason VARCHAR(50) NULL,
  optimistic_version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (simulation_trade_date, account_id),
  KEY idx_stock_auto_behavior_account_date (account_id, simulation_trade_date),
  KEY idx_stock_auto_behavior_policy_date (policy_version, simulation_trade_date, account_id),
  KEY idx_stock_auto_behavior_state_date (activity_state, simulation_trade_date, account_id),
  CONSTRAINT chk_stock_auto_behavior_policy_version CHECK (policy_version > 0),
  CONSTRAINT chk_stock_auto_behavior_config_version CHECK (participant_config_version > 0),
  CONSTRAINT chk_stock_auto_behavior_activity_state CHECK (
    activity_state IN ('OFFLINE', 'LOW', 'NORMAL', 'HIGH')
  ),
  CONSTRAINT chk_stock_auto_behavior_session CHECK (
    activity_session IN ('OPENING', 'MIDDAY', 'CLOSING', 'RANDOM')
  ),
  CONSTRAINT chk_stock_auto_behavior_event_sequence CHECK (event_sequence >= 0),
  CONSTRAINT chk_stock_auto_behavior_fatigue CHECK (fatigue_score >= 0),
  CONSTRAINT chk_stock_auto_behavior_submission CHECK (
    submitted_order_count >= 0 AND submitted_notional >= 0
  ),
  CONSTRAINT chk_stock_auto_behavior_observed CHECK (
    observed_submission_count >= 0
    AND observed_submission_notional >= 0
    AND observed_execution_count >= 0
    AND observed_execution_notional >= 0
    AND observed_cancel_count >= 0
    AND observed_cancel_load >= 0
  ),
  CONSTRAINT chk_stock_auto_behavior_feedback_cursor CHECK (
    observed_submission_count <= submitted_order_count
    AND observed_submission_notional <= submitted_notional
  ),
  CONSTRAINT chk_stock_auto_behavior_optimistic_version CHECK (
    optimistic_version >= 0
  )
);

CREATE TABLE stock_auto_participant_v5_runtime_failure (
  id BIGINT NOT NULL AUTO_INCREMENT,
  simulation_trade_date DATE NOT NULL,
  failed_at DATETIME NOT NULL,
  failure_stage VARCHAR(40) NOT NULL,
  profile_type VARCHAR(40) NULL,
  failure_class VARCHAR(160) NOT NULL,
  error_message VARCHAR(1000) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  KEY idx_stock_auto_v5_runtime_failure_date (simulation_trade_date, id),
  CONSTRAINT chk_stock_auto_v5_runtime_failure_identity CHECK (
    failure_stage <> '' AND failure_class <> '' AND error_message <> ''
  )
);

CREATE TABLE stock_auto_participant_v5_calibration_snapshot (
  close_run_id BIGINT NOT NULL,
  simulation_trade_date DATE NOT NULL,
  contract_version BIGINT NOT NULL,
  policy_version BIGINT NOT NULL,
  target_symbol_count INT NOT NULL,
  observed_symbol_count INT NOT NULL,
  engine_participant_count INT NOT NULL,
  observed_participant_state_count INT NOT NULL,
  active_participant_count INT NOT NULL,
  participant_identity_mismatch_count INT NOT NULL,
  target_daily_volume BIGINT NOT NULL,
  observed_daily_volume BIGINT NOT NULL,
  daily_volume_gap BIGINT NOT NULL,
  volume_attainment_rate DECIMAL(18,8) NOT NULL,
  target_daily_turnover_lower DECIMAL(24,2) NOT NULL,
  target_daily_turnover_upper DECIMAL(24,2) NOT NULL,
  observed_daily_turnover DECIMAL(24,2) NOT NULL,
  turnover_band_status VARCHAR(20) NOT NULL,
  market_execution_count BIGINT NOT NULL,
  market_submitted_order_count BIGINT NOT NULL,
  market_cancelled_order_count BIGINT NOT NULL,
  session_close_cancelled_order_count BIGINT NOT NULL,
  auto_submitted_order_count BIGINT NOT NULL,
  auto_cancelled_order_count BIGINT NOT NULL,
  auto_quantity_target_lower BIGINT NOT NULL,
  auto_quantity_target_upper BIGINT NOT NULL,
  auto_submitted_quantity BIGINT NOT NULL,
  auto_submission_band_status VARCHAR(20) NOT NULL,
  auto_executed_buy_quantity BIGINT NOT NULL,
  auto_executed_sell_quantity BIGINT NOT NULL,
  auto_executed_gross_quantity BIGINT NOT NULL,
  auto_execution_band_status VARCHAR(20) NOT NULL,
  target_auto_submitted_order_count BIGINT NOT NULL,
  auto_submitted_order_count_lower BIGINT NOT NULL,
  auto_submitted_order_count_upper BIGINT NOT NULL,
  auto_order_count_band_status VARCHAR(20) NOT NULL,
  auto_submitting_participant_count INT NOT NULL,
  auto_cancelled_remaining_quantity BIGINT NOT NULL,
  basis_order_contract_violation_count BIGINT NOT NULL,
  target_institution_gross_participation_rate DECIMAL(18,8) NOT NULL DEFAULT 0.20000000,
  minimum_institution_buy_participation_rate DECIMAL(18,8) NOT NULL DEFAULT 0.05000000,
  minimum_institution_sell_participation_rate DECIMAL(18,8) NOT NULL DEFAULT 0.05000000,
  institution_buy_quantity BIGINT NOT NULL DEFAULT 0,
  institution_sell_quantity BIGINT NOT NULL DEFAULT 0,
  institution_buy_participation_rate DECIMAL(18,8) NOT NULL DEFAULT 0.00000000,
  institution_sell_participation_rate DECIMAL(18,8) NOT NULL DEFAULT 0.00000000,
  institution_gross_participation_rate DECIMAL(18,8) NOT NULL DEFAULT 0.00000000,
  institution_account_side_share_rate DECIMAL(18,8) NOT NULL DEFAULT 0.00000000,
  institution_gross_attainment_rate DECIMAL(18,8) NOT NULL DEFAULT 0.00000000,
  institution_gross_target_attained BIT NOT NULL DEFAULT b'0',
  institution_buy_minimum_attained BIT NOT NULL DEFAULT b'0',
  institution_sell_minimum_attained BIT NOT NULL DEFAULT b'0',
  institution_participation_observed BIT NOT NULL DEFAULT b'0',
  reference_capacity_mismatch_count INT NOT NULL,
  share_structure_mismatch_count INT NOT NULL,
  next_revision_allowed BIT NOT NULL,
  blocker_codes VARCHAR(2000) NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (close_run_id),
  UNIQUE KEY uk_stock_auto_v5_calibration_date (
    simulation_trade_date, contract_version, policy_version
  ),
  KEY idx_stock_auto_v5_calibration_basis (
    contract_version, policy_version, simulation_trade_date, close_run_id
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_identity CHECK (
    close_run_id > 0 AND contract_version > 0 AND policy_version > 0
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_counts CHECK (
    target_symbol_count > 0
    AND observed_symbol_count >= 0
    AND engine_participant_count > 0
    AND observed_participant_state_count >= 0
    AND active_participant_count >= 0
    AND auto_submitting_participant_count BETWEEN 0 AND active_participant_count
    AND participant_identity_mismatch_count >= 0
    AND target_daily_volume > 0
    AND observed_daily_volume >= 0
    AND volume_attainment_rate >= 0
    AND market_execution_count >= 0
    AND market_submitted_order_count >= 0
    AND market_cancelled_order_count >= 0
    AND session_close_cancelled_order_count >= 0
    AND auto_submitted_order_count >= 0
    AND auto_cancelled_order_count BETWEEN 0 AND auto_submitted_order_count
    AND auto_cancelled_remaining_quantity BETWEEN 0 AND auto_submitted_quantity
    AND basis_order_contract_violation_count >= 0
    AND reference_capacity_mismatch_count >= 0
    AND share_structure_mismatch_count >= 0
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_auto_quantity CHECK (
    auto_quantity_target_lower > 0
    AND auto_quantity_target_upper >= auto_quantity_target_lower
    AND auto_submitted_quantity >= 0
    AND auto_executed_buy_quantity >= 0
    AND auto_executed_sell_quantity >= 0
    AND auto_executed_gross_quantity =
        auto_executed_buy_quantity + auto_executed_sell_quantity
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_auto_order_count CHECK (
    target_auto_submitted_order_count > 0
    AND auto_submitted_order_count_lower > 0
    AND auto_submitted_order_count_upper >= auto_submitted_order_count_lower
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_turnover CHECK (
    target_daily_turnover_lower > 0
    AND target_daily_turnover_upper >= target_daily_turnover_lower
    AND observed_daily_turnover >= 0
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_bands CHECK (
    turnover_band_status IN ('BELOW', 'WITHIN', 'ABOVE')
    AND auto_submission_band_status IN ('BELOW', 'WITHIN', 'ABOVE')
    AND auto_execution_band_status IN ('BELOW', 'WITHIN', 'ABOVE')
    AND auto_order_count_band_status IN ('BELOW', 'WITHIN', 'ABOVE')
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_institution CHECK (
    target_institution_gross_participation_rate > 0
    AND target_institution_gross_participation_rate <= 0.200000
    AND minimum_institution_buy_participation_rate >= 0
    AND minimum_institution_sell_participation_rate >= 0
    AND minimum_institution_buy_participation_rate
        + minimum_institution_sell_participation_rate
        <= target_institution_gross_participation_rate
    AND institution_buy_quantity >= 0
    AND institution_sell_quantity >= 0
    AND institution_buy_participation_rate >= 0
    AND institution_sell_participation_rate >= 0
    AND institution_gross_participation_rate >= 0
    AND institution_account_side_share_rate >= 0
    AND institution_gross_attainment_rate >= 0
  )
);

CREATE TABLE stock_auto_participant_v5_calibration_symbol_snapshot (
  close_run_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  calibration_priority INT NOT NULL,
  target_issued_shares BIGINT NOT NULL,
  observed_issued_shares BIGINT NOT NULL,
  target_tradable_shares BIGINT NOT NULL,
  observed_tradable_shares BIGINT NOT NULL,
  target_daily_volume BIGINT NOT NULL,
  observed_daily_volume BIGINT NOT NULL,
  daily_volume_gap BIGINT NOT NULL,
  target_daily_volume_rate DECIMAL(18,8) NOT NULL,
  observed_daily_volume_rate DECIMAL(18,8) NOT NULL,
  volume_attainment_rate DECIMAL(18,8) NOT NULL,
  target_reference_price DECIMAL(19,2) NOT NULL,
  observed_close_price DECIMAL(19,2) NOT NULL,
  target_daily_turnover DECIMAL(24,2) NOT NULL,
  observed_daily_turnover DECIMAL(24,2) NOT NULL,
  execution_count BIGINT NOT NULL,
  reference_capacity_matched BIT NOT NULL,
  share_structure_matched BIT NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (close_run_id, symbol),
  KEY idx_stock_auto_v5_calibration_symbol (symbol, close_run_id),
  CONSTRAINT chk_stock_auto_v5_calibration_symbol_identity CHECK (
    close_run_id > 0 AND symbol <> '' AND calibration_priority > 0
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_symbol_counts CHECK (
    target_issued_shares > 0
    AND observed_issued_shares >= 0
    AND target_tradable_shares BETWEEN 1 AND target_issued_shares
    AND observed_tradable_shares BETWEEN 0 AND observed_issued_shares
    AND target_daily_volume > 0
    AND observed_daily_volume >= 0
    AND target_daily_volume_rate > 0
    AND observed_daily_volume_rate >= 0
    AND volume_attainment_rate >= 0
    AND execution_count >= 0
  ),
  CONSTRAINT chk_stock_auto_v5_calibration_symbol_amounts CHECK (
    target_reference_price > 0
    AND observed_close_price >= 0
    AND target_daily_turnover > 0
    AND observed_daily_turnover >= 0
  )
);

CREATE TABLE stock_auto_participant_v5_order_schedule (
  account_id BIGINT NOT NULL,
  user_key VARCHAR(64) NOT NULL,
  profile_type VARCHAR(40) NOT NULL,
  behavior_model_version VARCHAR(20) NOT NULL DEFAULT 'V5',
  simulation_trade_date DATE NOT NULL,
  next_attention_at DATETIME NULL,
  next_profile_evaluation_at DATETIME NULL,
  next_execution_retry_at DATETIME NULL,
  next_run_at DATETIME NULL,
  last_run_at DATETIME NULL,
  lease_until DATETIME NULL,
  lease_owner VARCHAR(80) NULL,
  priority INT NOT NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (account_id),
  UNIQUE KEY uk_stock_auto_order_schedule_user (user_key),
  KEY idx_stock_auto_order_schedule_due (next_run_at, lease_until, priority, account_id),
  KEY idx_stock_auto_order_schedule_profile_due (profile_type, next_run_at, account_id),
  KEY idx_stock_auto_order_schedule_trade_date (simulation_trade_date, next_run_at, account_id),
  CONSTRAINT chk_stock_auto_order_schedule_model CHECK (
    behavior_model_version = 'V5'
  ),
  CONSTRAINT chk_stock_auto_order_schedule_next_run CHECK (
    (
      next_run_at IS NULL
      AND next_attention_at IS NULL
      AND next_profile_evaluation_at IS NULL
      AND next_execution_retry_at IS NULL
    )
    OR (
      next_run_at IS NOT NULL
      AND (
        next_run_at <=> next_attention_at
        OR next_run_at <=> next_profile_evaluation_at
        OR next_run_at <=> next_execution_retry_at
      )
      AND (next_attention_at IS NULL OR next_run_at <= next_attention_at)
      AND (next_profile_evaluation_at IS NULL OR next_run_at <= next_profile_evaluation_at)
      AND (next_execution_retry_at IS NULL OR next_run_at <= next_execution_retry_at)
    )
  ),
  CONSTRAINT chk_stock_auto_order_schedule_priority CHECK (
    priority BETWEEN 1 AND 100
  )
);

SELECT
  (SELECT COUNT(*) FROM stock_auto_participant_policy_revision) AS live_policy_count,
  (SELECT COUNT(*) FROM stock_auto_participant_profile_config) AS profile_override_count,
  (SELECT COUNT(*) FROM stock_auto_participant_v5_daily_state) AS v5_state_count,
  (SELECT COUNT(*) FROM stock_auto_participant_v5_order_schedule) AS v5_schedule_count,
  (SELECT target_auto_submitted_order_count
     FROM stock_auto_participant_population_contract
    ORDER BY contract_version DESC LIMIT 1) AS target_auto_submitted_order_count;
