USE STOCK_SERVICE;

CREATE TABLE IF NOT EXISTS stock_market_fact (
  id BIGINT NOT NULL AUTO_INCREMENT,
  lineage_key VARCHAR(100) NOT NULL,
  revision_no INT NOT NULL,
  fact_type VARCHAR(40) NOT NULL,
  scope_type VARCHAR(20) NOT NULL,
  scope_key VARCHAR(40) NOT NULL,
  source_type VARCHAR(40) NOT NULL,
  certainty VARCHAR(20) NOT NULL,
  direction VARCHAR(20) NOT NULL,
  materiality DOUBLE NOT NULL,
  payload_json TEXT NOT NULL,
  occurred_at DATETIME NOT NULL,
  embargo_until DATETIME NOT NULL,
  status VARCHAR(20) NOT NULL,
  corrects_fact_id BIGINT NULL,
  idempotency_key VARCHAR(160) NOT NULL,
  generator_version VARCHAR(40) NOT NULL,
  generator_seed BIGINT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stock_market_fact_lineage_revision (lineage_key, revision_no),
  UNIQUE KEY uk_stock_market_fact_idempotency (idempotency_key),
  KEY idx_stock_market_fact_scope_time (scope_type, scope_key, occurred_at, id),
  KEY idx_stock_market_fact_embargo (status, embargo_until, id),
  CONSTRAINT fk_stock_market_fact_correction
    FOREIGN KEY (corrects_fact_id) REFERENCES stock_market_fact(id)
);

CREATE TABLE IF NOT EXISTS stock_news_publication (
  id BIGINT NOT NULL AUTO_INCREMENT,
  fact_id BIGINT NOT NULL,
  publication_type VARCHAR(30) NOT NULL,
  headline VARCHAR(200) NOT NULL,
  summary VARCHAR(1500) NOT NULL,
  body TEXT NOT NULL,
  source_label VARCHAR(100) NOT NULL,
  status VARCHAR(20) NOT NULL,
  published_at DATETIME NULL,
  created_by VARCHAR(64) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stock_news_publication_fact (fact_id),
  KEY idx_stock_news_publication_due (status, published_at, id),
  KEY idx_stock_news_publication_created (created_at, id),
  CONSTRAINT fk_stock_news_publication_fact
    FOREIGN KEY (fact_id) REFERENCES stock_market_fact(id)
);

CREATE TABLE IF NOT EXISTS stock_news_symbol_signal (
  id BIGINT NOT NULL AUTO_INCREMENT,
  publication_id BIGINT NOT NULL,
  symbol VARCHAR(20) NOT NULL,
  directional_impact DOUBLE NOT NULL,
  uncertainty DOUBLE NOT NULL,
  half_life_seconds BIGINT NOT NULL,
  expires_at DATETIME NOT NULL,
  calculation_version VARCHAR(40) NOT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stock_news_symbol_signal_publication_symbol (publication_id, symbol),
  KEY idx_stock_news_symbol_signal_symbol_expiry (symbol, expires_at, publication_id),
  CONSTRAINT fk_stock_news_symbol_signal_publication
    FOREIGN KEY (publication_id) REFERENCES stock_news_publication(id),
  CONSTRAINT fk_stock_news_symbol_signal_symbol
    FOREIGN KEY (symbol) REFERENCES stock_order_book_instrument(symbol)
);

CREATE TABLE IF NOT EXISTS stock_auto_participant_news_perception (
  id BIGINT NOT NULL AUTO_INCREMENT,
  publication_id BIGINT NOT NULL,
  account_id BIGINT NOT NULL,
  scheduled_perception_at DATETIME NOT NULL,
  perceived_at DATETIME NULL,
  state VARCHAR(20) NOT NULL,
  perceived_pressure DOUBLE NULL,
  decision_epoch BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_stock_auto_news_perception_publication_account (publication_id, account_id),
  KEY idx_stock_auto_news_perception_due (state, scheduled_perception_at, id),
  KEY idx_stock_auto_news_perception_account (account_id, perceived_at, id),
  CONSTRAINT fk_stock_auto_news_perception_publication
    FOREIGN KEY (publication_id) REFERENCES stock_news_publication(id),
  CONSTRAINT fk_stock_auto_news_perception_account
    FOREIGN KEY (account_id) REFERENCES stock_account(id)
);

ALTER TABLE stock_auto_market_config
  ADD COLUMN primary_news_activity_pressure_bias INT NOT NULL DEFAULT 0 AFTER primary_execution_aggression_pressure_bias,
  ADD COLUMN secondary_news_activity_pressure_bias INT NOT NULL DEFAULT 0 AFTER secondary_execution_aggression_pressure_bias;

ALTER TABLE stock_order_book_daily_regime
  ADD COLUMN news_activity_pressure INT NOT NULL DEFAULT 0 AFTER execution_aggression_pressure;

ALTER TABLE stock_order_book_regime_modifier
  ADD COLUMN news_activity_pressure INT NOT NULL DEFAULT 0 AFTER execution_aggression_pressure;

CREATE TABLE IF NOT EXISTS stock_market_news_storyline_state (
  symbol VARCHAR(20) NOT NULL,
  storyline_sequence BIGINT NOT NULL DEFAULT 0,
  storyline_key VARCHAR(100) NULL,
  lineage_key VARCHAR(100) NULL,
  status VARCHAR(20) NOT NULL,
  pattern_type VARCHAR(30) NULL,
  direction VARCHAR(20) NULL,
  stage_no INT NOT NULL DEFAULT 0,
  revision_no INT NOT NULL DEFAULT 0,
  initial_materiality DOUBLE NOT NULL DEFAULT 0,
  remaining_materiality DOUBLE NOT NULL DEFAULT 0,
  follow_up_probability DOUBLE NOT NULL DEFAULT 0,
  reversal_probability DOUBLE NOT NULL DEFAULT 0,
  started_at DATETIME NULL,
  planned_end_at DATETIME NULL,
  next_event_at DATETIME NULL,
  cooldown_until DATETIME NULL,
  last_evaluated_at DATETIME NULL,
  last_fact_id BIGINT NULL,
  generator_version VARCHAR(40) NOT NULL,
  generator_seed BIGINT NOT NULL,
  optimistic_version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  PRIMARY KEY (symbol),
  UNIQUE KEY uk_stock_market_news_storyline_key (storyline_key),
  KEY idx_stock_market_news_storyline_due (status, next_event_at, symbol),
  CONSTRAINT fk_stock_market_news_storyline_symbol
    FOREIGN KEY (symbol) REFERENCES stock_order_book_instrument(symbol),
  CONSTRAINT fk_stock_market_news_storyline_last_fact
    FOREIGN KEY (last_fact_id) REFERENCES stock_market_fact(id)
);

INSERT INTO stock_market_fact(
    lineage_key, revision_no, fact_type, scope_type, scope_key,
    source_type, certainty, direction, materiality, payload_json,
    occurred_at, embargo_until, status, corrects_fact_id,
    idempotency_key, generator_version, generator_seed, created_at
)
SELECT
    CONCAT('instrument-report:', LOWER(report.symbol)),
    1,
    'ANALYST_OPINION',
    'SYMBOL',
    UPPER(report.symbol),
    'ANALYST_REPORT',
    'ESTIMATED',
    CASE
      WHEN report.score >= 7 THEN 'POSITIVE'
      WHEN report.score <= 4 THEN 'NEGATIVE'
      ELSE 'NEUTRAL'
    END,
    LEAST(1.0, ABS(report.score - 5.5) / 4.5),
    JSON_OBJECT(
        'instrumentReportEventId', report.id,
        'score', report.score,
        'riseReason', report.rise_reason,
        'fallReason', report.fall_reason
    ),
    report.created_at,
    report.created_at,
    'ACTIVE',
    NULL,
    CONCAT('instrument-report-event:', report.id),
    'MARKET_NEWS_V1',
    NULL,
    report.created_at
  FROM stock_instrument_report_event report
  JOIN (
      SELECT symbol, MAX(id) AS latest_id
        FROM stock_instrument_report_event
       GROUP BY symbol
  ) latest
    ON latest.latest_id = report.id
 WHERE report.event_type IN ('PUBLISH', 'UPDATE')
   AND NOT EXISTS (
       SELECT 1
         FROM stock_market_fact fact
        WHERE fact.idempotency_key = CONCAT('instrument-report-event:', report.id)
   );

INSERT INTO stock_news_publication(
    fact_id, publication_type, headline, summary, body,
    source_label, status, published_at, created_by, created_at
)
SELECT
    fact.id,
    'FULL_ARTICLE',
    report.title,
    report.summary,
    CONCAT(
        report.summary,
        CASE WHEN report.rise_reason IS NULL OR report.rise_reason = ''
             THEN '' ELSE CONCAT('\n\n상승 요인: ', report.rise_reason) END,
        CASE WHEN report.fall_reason IS NULL OR report.fall_reason = ''
             THEN '' ELSE CONCAT('\n\n하락 요인: ', report.fall_reason) END
    ),
    '종목 평가 보고서',
    'PUBLISHED',
    report.created_at,
    COALESCE(NULLIF(report.created_by, ''), 'migration'),
    report.created_at
  FROM stock_instrument_report_event report
  JOIN stock_market_fact fact
    ON fact.idempotency_key = CONCAT('instrument-report-event:', report.id)
 WHERE NOT EXISTS (
       SELECT 1
         FROM stock_news_publication publication
        WHERE publication.fact_id = fact.id
   );
