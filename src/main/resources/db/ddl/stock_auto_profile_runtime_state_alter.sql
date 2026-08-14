USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_auto_profile_runtime_state (
  profile_type VARCHAR(40) NOT NULL,
  last_evaluated_at DATETIME NULL,
  last_order_at DATETIME NULL,
  next_forced_wakeup_at DATETIME NOT NULL,
  wakeup_cursor_user_key VARCHAR(64) NULL,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (profile_type)
);

INSERT INTO stock_auto_profile_runtime_state(
  profile_type,
  last_evaluated_at,
  last_order_at,
  next_forced_wakeup_at,
  wakeup_cursor_user_key,
  created_at,
  updated_at
)
SELECT cohort.profile_type,
       MAX(schedule.last_run_at),
       NULL,
       DATE_ADD(
         COALESCE(MAX(schedule.last_run_at), MIN(schedule.created_at), MIN(cohort.updated_at)),
         INTERVAL 3 DAY
       ),
       NULL,
       COALESCE(MIN(schedule.created_at), MIN(cohort.updated_at)),
       COALESCE(MAX(schedule.updated_at), MAX(cohort.updated_at))
  FROM stock_auto_profile_cohort cohort
  LEFT JOIN stock_auto_participant_v5_order_schedule schedule
    ON schedule.profile_type = cohort.profile_type
   AND schedule.behavior_model_version = 'V5'
 WHERE cohort.enabled = true
 GROUP BY cohort.profile_type
ON DUPLICATE KEY UPDATE profile_type = VALUES(profile_type);
