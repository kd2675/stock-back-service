USE STOCK_SERVICE;

/*
 * V4-only auto-participant runtime cutover.
 *
 * Historical stock_order and policy rows keep their V3 model label for audit.
 * Active profile configuration is moved to V4. V3 schedule rows are deleted
 * because the schedule is a rebuildable projection; the schedule reconciler
 * creates V4 clocks after a V4 policy is activated. Non-retired V3 policies
 * are retired and cannot be reactivated by the database contract.
 *
 * The policy inserted here is DRAFT and neutral. This migration never activates
 * a policy and never starts the runtime.
 */

SET @v4_add_order_trace_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_order'
       AND column_name = 'auto_decision_trace'
  ),
  'SELECT 1',
  'ALTER TABLE stock_order
     ADD COLUMN auto_decision_trace VARCHAR(1000) NULL
     AFTER auto_behavior_event_sequence'
);
PREPARE v4_add_order_trace_stmt FROM @v4_add_order_trace_sql;
EXECUTE v4_add_order_trace_stmt;
DEALLOCATE PREPARE v4_add_order_trace_stmt;

/*
 * MySQL 8.0 rebuilds the full stock_order table when an enforced CHECK is
 * replaced. Upgrade the V4 model and market-reconstruction origin checks in
 * one ALTER, and make a repeat execution a metadata-only no-op.
 */
SET @v4_order_auto_model_check_exists := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_order'
     AND constraint_name = 'chk_stock_order_auto_behavior_model'
     AND constraint_type = 'CHECK'
);

SET @v4_order_origin_check_exists := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints
   WHERE constraint_schema = DATABASE()
     AND table_name = 'stock_order'
     AND constraint_name = 'chk_stock_order_origin_type'
     AND constraint_type = 'CHECK'
);

SET @v4_order_auto_model_check_current := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints table_constraint
    JOIN information_schema.check_constraints check_constraint
      ON check_constraint.constraint_schema =
         table_constraint.constraint_schema
     AND check_constraint.constraint_name =
         table_constraint.constraint_name
   WHERE table_constraint.constraint_schema = DATABASE()
     AND table_constraint.table_name = 'stock_order'
     AND table_constraint.constraint_name =
         'chk_stock_order_auto_behavior_model'
     AND check_constraint.check_clause LIKE '%V3%'
     AND check_constraint.check_clause LIKE '%V4%'
);

SET @v4_order_origin_check_current := (
  SELECT COUNT(*)
    FROM information_schema.table_constraints table_constraint
    JOIN information_schema.check_constraints check_constraint
      ON check_constraint.constraint_schema =
         table_constraint.constraint_schema
     AND check_constraint.constraint_name =
         table_constraint.constraint_name
   WHERE table_constraint.constraint_schema = DATABASE()
     AND table_constraint.table_name = 'stock_order'
     AND table_constraint.constraint_name = 'chk_stock_order_origin_type'
     AND check_constraint.check_clause LIKE '%MARKET_RECONSTRUCTION%'
);

SET @v4_rebuild_order_checks_sql := IF(
  @v4_order_auto_model_check_current = 1
  AND @v4_order_origin_check_current = 1,
  'SELECT 1',
  CONCAT(
    'ALTER TABLE stock_order ALGORITHM=COPY, LOCK=EXCLUSIVE, ',
    IF(
      @v4_order_auto_model_check_exists = 1,
      'DROP CHECK chk_stock_order_auto_behavior_model, ',
      ''
    ),
    IF(
      @v4_order_origin_check_exists = 1,
      'DROP CHECK chk_stock_order_origin_type, ',
      ''
    ),
    'ADD CONSTRAINT chk_stock_order_auto_behavior_model CHECK (',
    'auto_behavior_model_version IS NULL OR ',
    'auto_behavior_model_version IN (''V3'', ''V4'')), ',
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
);
PREPARE v4_rebuild_order_checks_stmt FROM @v4_rebuild_order_checks_sql;
EXECUTE v4_rebuild_order_checks_stmt;
DEALLOCATE PREPARE v4_rebuild_order_checks_stmt;

SET @v4_drop_profile_model_check_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE constraint_schema = DATABASE()
       AND table_name = 'stock_auto_participant_profile_config'
       AND constraint_name = 'chk_stock_auto_profile_behavior_model'
  ),
  'ALTER TABLE stock_auto_participant_profile_config
     DROP CHECK chk_stock_auto_profile_behavior_model',
  'SELECT 1'
);
PREPARE v4_drop_profile_model_check_stmt FROM @v4_drop_profile_model_check_sql;
EXECUTE v4_drop_profile_model_check_stmt;
DEALLOCATE PREPARE v4_drop_profile_model_check_stmt;

ALTER TABLE stock_auto_participant_profile_config
  MODIFY COLUMN behavior_model_version VARCHAR(20) NOT NULL DEFAULT 'V4';

UPDATE stock_auto_participant_profile_config
   SET behavior_model_version = 'V4'
 WHERE behavior_model_version <> 'V4';

ALTER TABLE stock_auto_participant_profile_config
  ADD CONSTRAINT chk_stock_auto_profile_behavior_model CHECK (
    behavior_model_version = 'V4'
  );

SET @v4_drop_schedule_model_check_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE constraint_schema = DATABASE()
       AND table_name = 'stock_auto_participant_order_schedule'
       AND constraint_name = 'chk_stock_auto_order_schedule_model'
  ),
  'ALTER TABLE stock_auto_participant_order_schedule
     DROP CHECK chk_stock_auto_order_schedule_model',
  'SELECT 1'
);
PREPARE v4_drop_schedule_model_check_stmt
  FROM @v4_drop_schedule_model_check_sql;
EXECUTE v4_drop_schedule_model_check_stmt;
DEALLOCATE PREPARE v4_drop_schedule_model_check_stmt;

ALTER TABLE stock_auto_participant_order_schedule
  MODIFY COLUMN behavior_model_version VARCHAR(20) NOT NULL DEFAULT 'V4';

DELETE FROM stock_auto_participant_order_schedule
 WHERE behavior_model_version <> 'V4';

ALTER TABLE stock_auto_participant_order_schedule
  ADD CONSTRAINT chk_stock_auto_order_schedule_model CHECK (
    behavior_model_version = 'V4'
  );

SET @v4_add_policy_model_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_policy_revision'
       AND column_name = 'behavior_model_version'
  ),
  'SELECT 1',
  'ALTER TABLE stock_auto_participant_policy_revision
     ADD COLUMN behavior_model_version VARCHAR(20) NOT NULL DEFAULT ''V3''
     AFTER policy_version'
);
PREPARE v4_add_policy_model_stmt FROM @v4_add_policy_model_sql;
EXECUTE v4_add_policy_model_stmt;
DEALLOCATE PREPARE v4_add_policy_model_stmt;

UPDATE stock_auto_participant_policy_revision
   SET behavior_model_version = CASE
       WHEN JSON_UNQUOTE(JSON_EXTRACT(policy_json, '$.model')) = 'V4'
       THEN 'V4'
       ELSE 'V3'
   END;

UPDATE stock_auto_participant_policy_revision
   SET status = 'RETIRED',
       effective_trade_date = COALESCE(
           effective_trade_date,
           DATE(created_at),
           CURRENT_DATE
       ),
       runtime_enabled = b'0',
       runtime_change_reason = 'V4 cutover retired historical V3 policy',
       runtime_changed_by = 'SYSTEM_V4_RECONSTRUCTION',
       runtime_changed_at = CURRENT_TIMESTAMP,
       activated_at = COALESCE(activated_at, created_at, CURRENT_TIMESTAMP),
       retired_at = COALESCE(retired_at, CURRENT_TIMESTAMP)
 WHERE behavior_model_version = 'V3'
   AND status <> 'RETIRED';

UPDATE stock_auto_participant_policy_revision
   SET runtime_enabled = b'0'
 WHERE behavior_model_version = 'V3'
   AND runtime_enabled <> b'0';

ALTER TABLE stock_auto_participant_policy_revision
  MODIFY COLUMN behavior_model_version VARCHAR(20) NOT NULL DEFAULT 'V4';

SET @v4_drop_policy_model_check_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.table_constraints
     WHERE constraint_schema = DATABASE()
       AND table_name = 'stock_auto_participant_policy_revision'
       AND constraint_name = 'chk_stock_auto_policy_model'
  ),
  'ALTER TABLE stock_auto_participant_policy_revision
     DROP CHECK chk_stock_auto_policy_model',
  'SELECT 1'
);
PREPARE v4_drop_policy_model_check_stmt FROM @v4_drop_policy_model_check_sql;
EXECUTE v4_drop_policy_model_check_stmt;
DEALLOCATE PREPARE v4_drop_policy_model_check_stmt;

ALTER TABLE stock_auto_participant_policy_revision
  ADD CONSTRAINT chk_stock_auto_policy_model CHECK (
    behavior_model_version = 'V4'
    OR (
      behavior_model_version = 'V3'
      AND status = 'RETIRED'
      AND runtime_enabled = b'0'
    )
  );

SET @v4_drop_policy_status_index_sql := IF(
  EXISTS (
    SELECT 1
      FROM information_schema.statistics
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_auto_participant_policy_revision'
       AND index_name = 'idx_stock_auto_policy_status_effective'
  ),
  'DROP INDEX idx_stock_auto_policy_status_effective
     ON stock_auto_participant_policy_revision',
  'SELECT 1'
);
PREPARE v4_drop_policy_status_index_stmt
  FROM @v4_drop_policy_status_index_sql;
EXECUTE v4_drop_policy_status_index_stmt;
DEALLOCATE PREPARE v4_drop_policy_status_index_stmt;

CREATE INDEX idx_stock_auto_policy_status_effective
  ON stock_auto_participant_policy_revision(
    behavior_model_version,
    status,
    effective_trade_date,
    policy_version
  );

INSERT INTO stock_auto_participant_policy_revision(
    behavior_model_version,
    status,
    effective_trade_date,
    runtime_enabled,
    policy_json,
    created_by,
    created_at,
    activated_at,
    retired_at
)
SELECT
    'V4',
    'DRAFT',
    NULL,
    b'0',
    '{"model":"V4","executionIntercept":-0.35,"signalSensitivity":1.70,"fatigueSensitivity":1.15,"fatigueHalfLifeSeconds":2700,"reentryTauSeconds":180,"ordinaryQuantityGamma":3.0,"rareOrderProbability":0.025,"attentionScale":1.0,"executionInterceptOffset":0.0,"followThroughScale":1.0,"ordinaryChildNotionalRate":0.0,"rareChildNotionalRate":0.0,"directionalUrgencyScale":0.0,"maxAttentionEventsPerSession":0.0,"changeReason":"V4 neutral cutover draft"}',
    'SYSTEM_V4_RECONSTRUCTION',
    CURRENT_TIMESTAMP,
    NULL,
    NULL
WHERE NOT EXISTS (
    SELECT 1
      FROM stock_auto_participant_policy_revision
     WHERE behavior_model_version = 'V4'
       AND status IN ('DRAFT', 'SCHEDULED', 'ACTIVE')
);

SELECT
    behavior_model_version,
    status,
    COUNT(*) AS policy_count
FROM stock_auto_participant_policy_revision
GROUP BY behavior_model_version, status
ORDER BY behavior_model_version, status;

SELECT
    behavior_model_version,
    COUNT(*) AS profile_count
FROM stock_auto_participant_profile_config
GROUP BY behavior_model_version;

SELECT
    behavior_model_version,
    COUNT(*) AS schedule_count
FROM stock_auto_participant_order_schedule
GROUP BY behavior_model_version;
