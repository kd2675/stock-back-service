USE STOCK_SERVICE;

/*
 * Durable V4 runtime-failure ledger.
 *
 * A recovered shard failure still changes intraday timing and participant
 * coverage. The completed day therefore remains auditable but is excluded
 * from the next calibration-policy basis.
 */

CREATE TABLE IF NOT EXISTS stock_auto_participant_v4_runtime_failure (
  id BIGINT NOT NULL AUTO_INCREMENT,
  simulation_trade_date DATE NOT NULL,
  failed_at DATETIME NOT NULL,
  failure_stage VARCHAR(40) NOT NULL,
  profile_type VARCHAR(40) NULL,
  failure_class VARCHAR(160) NOT NULL,
  error_message VARCHAR(1000) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  KEY idx_stock_auto_v4_runtime_failure_date (
    simulation_trade_date, id
  ),
  CONSTRAINT chk_stock_auto_v4_runtime_failure_identity CHECK (
    failure_stage <> ''
    AND failure_class <> ''
    AND error_message <> ''
  )
);

SELECT
    table_name,
    table_rows
FROM information_schema.tables
WHERE table_schema = DATABASE()
  AND table_name = 'stock_auto_participant_v4_runtime_failure';
