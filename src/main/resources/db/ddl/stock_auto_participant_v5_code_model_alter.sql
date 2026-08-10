USE STOCK_SERVICE;

-- V5 is the deployed behavior-model version. It has no independently
-- activated database policy, effective date, or runtime switch. This migration
-- converts the former policy-revision labels into immutable model-version
-- audit labels without changing order, execution, holding, or cash amounts.

DROP PROCEDURE IF EXISTS stock_apply_v5_code_model;
DELIMITER //
CREATE PROCEDURE stock_apply_v5_code_model()
BEGIN
  DECLARE unsafe_count BIGINT DEFAULT 0;
  DECLARE old_column_count BIGINT DEFAULT 0;
  DECLARE new_column_count BIGINT DEFAULT 0;
  DECLARE object_count BIGINT DEFAULT 0;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_simulation_clock
   WHERE running = TRUE;
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 code-model migration requires a stopped simulation clock';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_order
   WHERE status IN ('PENDING', 'PARTIALLY_FILLED');
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 code-model migration requires zero open orders';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_auto_participant_order_intent
   WHERE status = 'ACTIVE';
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 code-model migration requires zero active auto-participant intents';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_holding
   WHERE reserved_quantity <> 0;
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 code-model migration requires zero reserved holding quantity';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_order
   WHERE reserved_cash <> 0;
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 code-model migration requires zero reserved order cash';
  END IF;

  SELECT COUNT(*) INTO old_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_daily_state'
     AND column_name = 'policy_version';
  SELECT COUNT(*) INTO new_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_daily_state'
     AND column_name = 'model_version';
  IF old_column_count + new_column_count <> 1 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 daily state requires exactly one version column';
  END IF;
  IF old_column_count = 1 THEN
    SELECT COUNT(*) INTO object_count
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v5_daily_state'
       AND constraint_name = 'chk_stock_auto_behavior_policy_version';
    IF object_count = 1 THEN
      ALTER TABLE stock_auto_participant_v5_daily_state
        DROP CHECK chk_stock_auto_behavior_policy_version;
    END IF;
    SELECT COUNT(*) INTO object_count
      FROM information_schema.statistics
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_v5_daily_state'
       AND index_name = 'idx_stock_auto_behavior_policy_date';
    IF object_count > 0 THEN
      ALTER TABLE stock_auto_participant_v5_daily_state
        DROP INDEX idx_stock_auto_behavior_policy_date;
    END IF;
    ALTER TABLE stock_auto_participant_v5_daily_state
      RENAME COLUMN policy_version TO model_version;
  END IF;
  UPDATE stock_auto_participant_v5_daily_state
     SET model_version = 5
   WHERE model_version <> 5;
  SELECT COUNT(*) INTO object_count
    FROM information_schema.table_constraints
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_daily_state'
     AND constraint_name = 'chk_stock_auto_behavior_model_version';
  IF object_count = 0 THEN
    ALTER TABLE stock_auto_participant_v5_daily_state
      ADD CONSTRAINT chk_stock_auto_behavior_model_version
      CHECK (model_version = 5);
  END IF;
  SELECT COUNT(*) INTO object_count
    FROM information_schema.statistics
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_daily_state'
     AND index_name = 'idx_stock_auto_behavior_model_date';
  IF object_count = 0 THEN
    ALTER TABLE stock_auto_participant_v5_daily_state
      ADD INDEX idx_stock_auto_behavior_model_date(
        model_version, simulation_trade_date, account_id
      );
  END IF;

  SELECT COUNT(*) INTO old_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_calibration_snapshot'
     AND column_name = 'policy_version';
  SELECT COUNT(*) INTO new_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_calibration_snapshot'
     AND column_name = 'model_version';
  IF old_column_count + new_column_count <> 1 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 calibration requires exactly one version column';
  END IF;
  SELECT COUNT(*) INTO object_count
    FROM information_schema.table_constraints
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_calibration_snapshot'
     AND constraint_name = 'chk_stock_auto_v5_calibration_identity';
  IF object_count = 1 THEN
    ALTER TABLE stock_auto_participant_v5_calibration_snapshot
      DROP CHECK chk_stock_auto_v5_calibration_identity;
  END IF;
  IF old_column_count = 1 THEN
    ALTER TABLE stock_auto_participant_v5_calibration_snapshot
      RENAME COLUMN policy_version TO model_version;
  END IF;
  UPDATE stock_auto_participant_v5_calibration_snapshot
     SET model_version = 5
   WHERE model_version <> 5;
  ALTER TABLE stock_auto_participant_v5_calibration_snapshot
    ADD CONSTRAINT chk_stock_auto_v5_calibration_identity
    CHECK (close_run_id > 0 AND contract_version > 0 AND model_version = 5);

  SELECT COUNT(*) INTO old_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_calibration_snapshot'
     AND column_name = 'next_revision_allowed';
  SELECT COUNT(*) INTO new_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_v5_calibration_snapshot'
     AND column_name = 'calibration_passed';
  IF old_column_count + new_column_count <> 1 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 calibration requires exactly one pass-result column';
  END IF;
  IF old_column_count = 1 THEN
    ALTER TABLE stock_auto_participant_v5_calibration_snapshot
      RENAME COLUMN next_revision_allowed TO calibration_passed;
  END IF;

  SELECT COUNT(*) INTO old_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_order_intent'
     AND column_name = 'policy_version';
  SELECT COUNT(*) INTO new_column_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_order_intent'
     AND column_name = 'model_version';
  IF old_column_count + new_column_count <> 1 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'Auto-participant intent requires exactly one version column';
  END IF;
  SELECT COUNT(*) INTO object_count
    FROM information_schema.table_constraints
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_auto_participant_order_intent'
     AND constraint_name IN (
       'chk_stock_auto_intent_version',
       'chk_stock_auto_intent_model_version'
     );
  IF object_count > 0 THEN
    SELECT GROUP_CONCAT(
             CONCAT('DROP CHECK `', constraint_name, '`')
             ORDER BY constraint_name SEPARATOR ', '
           )
      INTO @stock_v5_intent_drop_checks
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_order_intent'
       AND constraint_name IN (
         'chk_stock_auto_intent_version',
         'chk_stock_auto_intent_model_version'
       );
    SET @stock_v5_intent_ddl = CONCAT(
      'ALTER TABLE stock_auto_participant_order_intent ',
      @stock_v5_intent_drop_checks
    );
    PREPARE stock_v5_intent_stmt FROM @stock_v5_intent_ddl;
    EXECUTE stock_v5_intent_stmt;
    DEALLOCATE PREPARE stock_v5_intent_stmt;
  END IF;
  IF old_column_count = 1 THEN
    ALTER TABLE stock_auto_participant_order_intent
      RENAME COLUMN policy_version TO model_version;
  END IF;
  UPDATE stock_auto_participant_order_intent
     SET model_version = 5
   WHERE model_version <> 5;
  ALTER TABLE stock_auto_participant_order_intent
    ADD CONSTRAINT chk_stock_auto_intent_model_version CHECK (
      model_version = 5
      AND behavior_event_sequence >= 0
      AND optimistic_version >= 0
    );

  UPDATE stock_order
     SET auto_policy_version = 5
   WHERE auto_behavior_model_version = 'V5'
     AND (auto_policy_version IS NULL OR auto_policy_version <> 5);

  SELECT COUNT(*) INTO object_count
    FROM information_schema.check_constraints check_constraint
    JOIN information_schema.table_constraints table_constraint
      ON table_constraint.constraint_schema = check_constraint.constraint_schema
     AND table_constraint.constraint_name = check_constraint.constraint_name
     AND table_constraint.constraint_type = 'CHECK'
     AND table_constraint.enforced = 'YES'
   WHERE check_constraint.constraint_schema = DATABASE()
     AND check_constraint.constraint_name = 'chk_stock_order_v5_auto_metadata'
     AND REPLACE(
           REPLACE(LOWER(check_constraint.check_clause), '`', ''),
           ' ',
           ''
         ) LIKE '%origin_typeisnotnull%'
     AND REPLACE(
           REPLACE(LOWER(check_constraint.check_clause), '`', ''),
           ' ',
           ''
         ) LIKE '%auto_policy_version=5%';
  IF object_count = 0 THEN
    SELECT COUNT(*) INTO object_count
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_order'
       AND constraint_name = 'chk_stock_order_v5_auto_metadata';
  ELSE
    SET object_count = -1;
  END IF;
  IF object_count = 1 THEN
    ALTER TABLE stock_order DROP CHECK chk_stock_order_v5_auto_metadata;
  END IF;
  IF object_count <> -1 THEN
    SELECT COUNT(*) INTO unsafe_count
      FROM stock_order
     WHERE auto_behavior_model_version = 'V5'
       AND (
         origin_type IS NULL
         OR origin_type <> 'AUTO_PARTICIPANT'
         OR auto_profile_type IS NULL
         OR auto_policy_version IS NULL
         OR auto_policy_version <> 5
         OR auto_behavior_event_sequence IS NULL
         OR auto_decision_trace IS NULL
         OR auto_decision_trace = ''
         OR decision_urgency IS NULL
       );
    IF unsafe_count <> 0 THEN
      SIGNAL SQLSTATE '45000'
        SET MESSAGE_TEXT = 'V5 code-model migration found invalid V5 order metadata';
    END IF;
    ALTER TABLE stock_order
      ADD CONSTRAINT chk_stock_order_v5_auto_metadata CHECK (
        auto_behavior_model_version IS NULL
        OR auto_behavior_model_version <> 'V5'
        OR (
          origin_type IS NOT NULL
          AND origin_type = 'AUTO_PARTICIPANT'
          AND auto_profile_type IS NOT NULL
          AND auto_policy_version IS NOT NULL
          AND auto_policy_version = 5
          AND auto_behavior_event_sequence IS NOT NULL
          AND auto_decision_trace IS NOT NULL
          AND auto_decision_trace <> ''
          AND decision_urgency IS NOT NULL
        )
      );
  END IF;

  DROP TABLE IF EXISTS stock_auto_participant_policy_revision;
END//
DELIMITER ;

CALL stock_apply_v5_code_model();
DROP PROCEDURE stock_apply_v5_code_model;

SELECT
  'V5' AS behavior_model_version,
  (SELECT COUNT(*)
     FROM information_schema.tables
    WHERE table_schema = DATABASE()
      AND table_name = 'stock_auto_participant_policy_revision')
    AS policy_revision_table_count,
  (SELECT COUNT(*)
     FROM stock_auto_participant_v5_daily_state
    WHERE model_version <> 5) AS daily_state_model_mismatch_count,
  (SELECT COUNT(*)
     FROM stock_auto_participant_order_intent
    WHERE model_version <> 5) AS intent_model_mismatch_count,
  (SELECT COUNT(*)
     FROM stock_auto_participant_v5_calibration_snapshot
    WHERE model_version <> 5) AS calibration_model_mismatch_count;
