USE STOCK_SERVICE;

SET SESSION lock_wait_timeout = 15;

SET @stock_auto_check_contract_violation_count := (
  (SELECT COUNT(*)
     FROM stock_order
    WHERE (auto_policy_version IS NOT NULL AND auto_policy_version <= 0)
       OR (auto_behavior_event_sequence IS NOT NULL AND auto_behavior_event_sequence < 0))
  +
  (SELECT COUNT(*)
     FROM stock_auto_participant_daily_behavior_state
    WHERE policy_version <= 0
       OR participant_config_version <= 0
       OR event_sequence < 0
       OR fatigue_score < 0
       OR submitted_order_count < 0
       OR submitted_notional < 0
       OR observed_execution_count < 0
       OR observed_execution_notional < 0
       OR observed_cancel_count < 0
       OR optimistic_version < 0)
);

-- PREPARE cannot execute SIGNAL; select a descriptive non-existent table to abort an unsafe migration.
SET @stock_auto_check_contract_guard_sql := IF(
  @stock_auto_check_contract_violation_count > 0,
  'SELECT 1 FROM stock_migration_required_auto_participant_check_contract_alignment',
  'SELECT 1'
);

PREPARE stock_auto_check_contract_guard_stmt FROM @stock_auto_check_contract_guard_sql;
EXECUTE stock_auto_check_contract_guard_stmt;
DEALLOCATE PREPARE stock_auto_check_contract_guard_stmt;

SET @stock_order_auto_check_contract_ready := (
  SELECT COUNT(*) = 2
     AND SUM(
           constraint_name = 'chk_stock_order_auto_policy_version'
           AND normalized_clause = 'auto_policy_versionisnullorauto_policy_version>0'
         ) = 1
     AND SUM(
           constraint_name = 'chk_stock_order_auto_event_sequence'
           AND normalized_clause =
                 'auto_behavior_event_sequenceisnullorauto_behavior_event_sequence>=0'
         ) = 1
    FROM (
      SELECT
          LOWER(tc.constraint_name) AS constraint_name,
          REGEXP_REPLACE(
              REPLACE(LOWER(cc.check_clause), '`', ''),
              '[[:space:]()]',
              ''
          ) AS normalized_clause
        FROM information_schema.table_constraints tc
        JOIN information_schema.check_constraints cc
          ON cc.constraint_schema = tc.constraint_schema
         AND cc.constraint_name = tc.constraint_name
       WHERE tc.table_schema = DATABASE()
         AND tc.table_name = 'stock_order'
         AND tc.constraint_type = 'CHECK'
         AND LOWER(tc.constraint_name) IN (
               'chk_stock_order_auto_policy_version',
               'chk_stock_order_auto_event_sequence'
         )
    ) stock_order_auto_checks
);

SET @stock_order_auto_check_drop_clauses := (
  SELECT GROUP_CONCAT(
             CONCAT('DROP CHECK `', tc.constraint_name, '`')
             ORDER BY tc.constraint_name
             SEPARATOR ', '
         )
    FROM information_schema.table_constraints tc
   WHERE tc.table_schema = DATABASE()
     AND tc.table_name = 'stock_order'
     AND tc.constraint_type = 'CHECK'
     AND LOWER(tc.constraint_name) IN (
           'chk_stock_order_auto_policy_version',
           'chk_stock_order_auto_event_sequence'
     )
);

SET @stock_order_auto_check_alter_sql := IF(
  @stock_order_auto_check_contract_ready,
  'SELECT 1',
  CONCAT(
      'ALTER TABLE stock_order ',
      IF(
          @stock_order_auto_check_drop_clauses IS NULL,
          '',
          CONCAT(@stock_order_auto_check_drop_clauses, ', ')
      ),
      'ADD CONSTRAINT chk_stock_order_auto_policy_version ',
      'CHECK (auto_policy_version IS NULL OR auto_policy_version > 0), ',
      'ADD CONSTRAINT chk_stock_order_auto_event_sequence ',
      'CHECK (auto_behavior_event_sequence IS NULL OR auto_behavior_event_sequence >= 0)'
  )
);

PREPARE stock_order_auto_check_alter_stmt FROM @stock_order_auto_check_alter_sql;
EXECUTE stock_order_auto_check_alter_stmt;
DEALLOCATE PREPARE stock_order_auto_check_alter_stmt;

SET @stock_auto_behavior_check_contract_ready := (
  SELECT COUNT(*) = 7
     AND SUM(
           constraint_name = 'chk_stock_auto_behavior_policy_version'
           AND normalized_clause = 'policy_version>0'
         ) = 1
     AND SUM(
           constraint_name = 'chk_stock_auto_behavior_config_version'
           AND normalized_clause = 'participant_config_version>0'
         ) = 1
     AND SUM(
           constraint_name = 'chk_stock_auto_behavior_event_sequence'
           AND normalized_clause = 'event_sequence>=0'
         ) = 1
     AND SUM(
           constraint_name = 'chk_stock_auto_behavior_fatigue'
           AND normalized_clause = 'fatigue_score>=0'
         ) = 1
     AND SUM(
           constraint_name = 'chk_stock_auto_behavior_submission'
           AND normalized_clause =
                 'submitted_order_count>=0andsubmitted_notional>=0'
         ) = 1
     AND SUM(
           constraint_name = 'chk_stock_auto_behavior_observed'
           AND normalized_clause =
                 'observed_execution_count>=0andobserved_execution_notional>=0andobserved_cancel_count>=0'
         ) = 1
     AND SUM(
           constraint_name = 'chk_stock_auto_behavior_optimistic_version'
           AND normalized_clause = 'optimistic_version>=0'
         ) = 1
     AND NOT EXISTS (
           SELECT 1
             FROM information_schema.table_constraints legacy_tc
            WHERE legacy_tc.table_schema = DATABASE()
              AND legacy_tc.table_name = 'stock_auto_participant_daily_behavior_state'
              AND legacy_tc.constraint_type = 'CHECK'
              AND LOWER(legacy_tc.constraint_name) = 'chk_stock_auto_behavior_values'
         )
    FROM (
      SELECT
          LOWER(tc.constraint_name) AS constraint_name,
          REGEXP_REPLACE(
              REPLACE(LOWER(cc.check_clause), '`', ''),
              '[[:space:]()]',
              ''
          ) AS normalized_clause
        FROM information_schema.table_constraints tc
        JOIN information_schema.check_constraints cc
          ON cc.constraint_schema = tc.constraint_schema
         AND cc.constraint_name = tc.constraint_name
       WHERE tc.table_schema = DATABASE()
         AND tc.table_name = 'stock_auto_participant_daily_behavior_state'
         AND tc.constraint_type = 'CHECK'
         AND LOWER(tc.constraint_name) IN (
               'chk_stock_auto_behavior_policy_version',
               'chk_stock_auto_behavior_config_version',
               'chk_stock_auto_behavior_event_sequence',
               'chk_stock_auto_behavior_fatigue',
               'chk_stock_auto_behavior_submission',
               'chk_stock_auto_behavior_observed',
               'chk_stock_auto_behavior_optimistic_version'
         )
    ) stock_auto_behavior_checks
);

SET @stock_auto_behavior_check_drop_clauses := (
  SELECT GROUP_CONCAT(
             CONCAT('DROP CHECK `', tc.constraint_name, '`')
             ORDER BY tc.constraint_name
             SEPARATOR ', '
         )
    FROM information_schema.table_constraints tc
   WHERE tc.table_schema = DATABASE()
     AND tc.table_name = 'stock_auto_participant_daily_behavior_state'
     AND tc.constraint_type = 'CHECK'
     AND LOWER(tc.constraint_name) IN (
           'chk_stock_auto_behavior_values',
           'chk_stock_auto_behavior_policy_version',
           'chk_stock_auto_behavior_config_version',
           'chk_stock_auto_behavior_event_sequence',
           'chk_stock_auto_behavior_fatigue',
           'chk_stock_auto_behavior_submission',
           'chk_stock_auto_behavior_observed',
           'chk_stock_auto_behavior_optimistic_version'
     )
);

SET @stock_auto_behavior_check_alter_sql := IF(
  @stock_auto_behavior_check_contract_ready,
  'SELECT 1',
  CONCAT(
      'ALTER TABLE stock_auto_participant_daily_behavior_state ',
      IF(
          @stock_auto_behavior_check_drop_clauses IS NULL,
          '',
          CONCAT(@stock_auto_behavior_check_drop_clauses, ', ')
      ),
      'ADD CONSTRAINT chk_stock_auto_behavior_policy_version ',
      'CHECK (policy_version > 0), ',
      'ADD CONSTRAINT chk_stock_auto_behavior_config_version ',
      'CHECK (participant_config_version > 0), ',
      'ADD CONSTRAINT chk_stock_auto_behavior_event_sequence ',
      'CHECK (event_sequence >= 0), ',
      'ADD CONSTRAINT chk_stock_auto_behavior_fatigue ',
      'CHECK (fatigue_score >= 0), ',
      'ADD CONSTRAINT chk_stock_auto_behavior_submission ',
      'CHECK (submitted_order_count >= 0 AND submitted_notional >= 0), ',
      'ADD CONSTRAINT chk_stock_auto_behavior_observed ',
      'CHECK (observed_execution_count >= 0 ',
      'AND observed_execution_notional >= 0 ',
      'AND observed_cancel_count >= 0), ',
      'ADD CONSTRAINT chk_stock_auto_behavior_optimistic_version ',
      'CHECK (optimistic_version >= 0)'
  )
);

PREPARE stock_auto_behavior_check_alter_stmt FROM @stock_auto_behavior_check_alter_sql;
EXECUTE stock_auto_behavior_check_alter_stmt;
DEALLOCATE PREPARE stock_auto_behavior_check_alter_stmt;

SET @stock_auto_check_contract_postcondition_count := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints tc
   WHERE tc.table_schema = DATABASE()
     AND tc.constraint_type = 'CHECK'
     AND (
           (
             tc.table_name = 'stock_order'
             AND LOWER(tc.constraint_name) IN (
                   'chk_stock_order_auto_policy_version',
                   'chk_stock_order_auto_event_sequence'
             )
           )
           OR
           (
             tc.table_name = 'stock_auto_participant_daily_behavior_state'
             AND LOWER(tc.constraint_name) IN (
                   'chk_stock_auto_behavior_policy_version',
                   'chk_stock_auto_behavior_config_version',
                   'chk_stock_auto_behavior_event_sequence',
                   'chk_stock_auto_behavior_fatigue',
                   'chk_stock_auto_behavior_submission',
                   'chk_stock_auto_behavior_observed',
                   'chk_stock_auto_behavior_optimistic_version'
             )
           )
     )
);

SET @stock_auto_legacy_behavior_check_count := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints tc
   WHERE tc.table_schema = DATABASE()
     AND tc.table_name = 'stock_auto_participant_daily_behavior_state'
     AND tc.constraint_type = 'CHECK'
     AND LOWER(tc.constraint_name) = 'chk_stock_auto_behavior_values'
);

SET @stock_auto_check_contract_postcondition_sql := IF(
  @stock_auto_check_contract_postcondition_count = 9
  AND @stock_auto_legacy_behavior_check_count = 0,
  'SELECT 1',
  'SELECT 1 FROM stock_migration_required_auto_participant_check_contract_alignment_postcondition'
);

PREPARE stock_auto_check_contract_postcondition_stmt
  FROM @stock_auto_check_contract_postcondition_sql;
EXECUTE stock_auto_check_contract_postcondition_stmt;
DEALLOCATE PREPARE stock_auto_check_contract_postcondition_stmt;
