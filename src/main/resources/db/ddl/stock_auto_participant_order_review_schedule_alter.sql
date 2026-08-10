USE STOCK_SERVICE;

-- V5 order TTL becomes a profile-specific reconsideration horizon. The hard
-- lifecycle boundary remains the market close, which is enforced by the
-- session fence and close rollover rather than a synchronized intraday expiry.
DROP PROCEDURE IF EXISTS stock_apply_auto_order_review_schedule;
DELIMITER //
CREATE PROCEDURE stock_apply_auto_order_review_schedule()
BEGIN
  DECLARE object_count BIGINT DEFAULT 0;
  DECLARE unsafe_count BIGINT DEFAULT 0;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_simulation_clock
   WHERE running = TRUE;
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 order review migration requires a stopped simulation clock';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_order
   WHERE origin_type = 'AUTO_PARTICIPANT'
     AND auto_behavior_model_version = 'V5'
     AND status IN ('PENDING', 'PARTIALLY_FILLED');
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 order review migration requires zero open V5 orders';
  END IF;

  SELECT COUNT(*) INTO unsafe_count
    FROM stock_auto_participant_order_intent
   WHERE status = 'ACTIVE';
  IF unsafe_count <> 0 THEN
    SIGNAL SQLSTATE '45000'
      SET MESSAGE_TEXT = 'V5 order review migration requires zero active V5 intents';
  END IF;

  SELECT COUNT(*) INTO object_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_order'
     AND column_name = 'auto_review_horizon_seconds';
  IF object_count = 0 THEN
    ALTER TABLE stock_order
      ADD COLUMN auto_review_horizon_seconds INT NULL AFTER expires_at,
      ALGORITHM=INSTANT;
  END IF;

  SELECT COUNT(*) INTO object_count
    FROM information_schema.columns
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_order'
     AND column_name = 'auto_next_review_at';
  IF object_count = 0 THEN
    ALTER TABLE stock_order
      ADD COLUMN auto_next_review_at DATETIME NULL
        AFTER auto_review_horizon_seconds,
      ALGORITHM=INSTANT;
  END IF;

  SELECT COUNT(*) INTO object_count
    FROM information_schema.table_constraints
   WHERE table_schema = DATABASE()
     AND table_name = 'stock_order'
     AND constraint_name = 'chk_stock_order_auto_review_horizon'
     AND constraint_type = 'CHECK';
  IF object_count = 0 THEN
    ALTER TABLE stock_order
      ADD CONSTRAINT chk_stock_order_auto_review_horizon CHECK (
        auto_review_horizon_seconds IS NULL
        OR auto_review_horizon_seconds > 0
      );
  END IF;
END//
DELIMITER ;

CALL stock_apply_auto_order_review_schedule();
DROP PROCEDURE stock_apply_auto_order_review_schedule;

-- Historical terminal V5 rows receive only the immutable horizon audit value.
-- They do not need a future review time because they cannot re-enter the book.
UPDATE stock_order
   SET auto_review_horizon_seconds = GREATEST(
         1,
         COALESCE(TIMESTAMPDIFF(SECOND, created_at, expires_at), 3000)
       )
 WHERE origin_type = 'AUTO_PARTICIPANT'
   AND auto_behavior_model_version = 'V5'
   AND auto_review_horizon_seconds IS NULL;

ALTER TABLE stock_order
  DROP CHECK chk_stock_order_v5_auto_metadata;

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
      AND auto_review_horizon_seconds IS NOT NULL
      AND (
        status NOT IN ('PENDING', 'PARTIALLY_FILLED')
        OR auto_next_review_at IS NOT NULL
      )
    )
  );
