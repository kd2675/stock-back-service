USE STOCK_SERVICE;

/*
 * KOSPI common-stock 1/100 V4 draft contract.
 *
 * Baseline:
 *   - latest completed full-market close run at seed execution time
 *   - canonical/isolated fallback: 2027-02-09 / close_run_id 259
 *   - observed symbols: DEMO001..DEMO007
 *   - observed issued shares: 26,650,000
 *   - observed market capitalization: 333,820,000,000 KRW
 *   - enabled auto-participant AUM: 119,819,823,490 KRW
 *
 * Allocation:
 *   - DEMO001..007 are all resized and repriced; the shortage is not assigned
 *     to DEMO008 or a system account.
 *   - DEMO008 receives a balanced one-eighth preparation target while the
 *     existing seven preserve their calibrated relative shape inside the
 *     remaining seven eighths.
 *   - Reference prices are valid KOSPI ticks.
 *   - A 42-share DEMO003 -> DEMO004 adjustment and an 8,918-share
 *     DEMO001 -> DEMO002 adjustment make both aggregate issued shares and
 *     tick-aligned market capitalization exact.
 *   - Daily volume is allocated by target issued shares, so every symbol
 *     begins with the same 0.6409% market turnover-rate basis.
 *
 * This script stores a DRAFT only. It does not mutate instruments, holdings,
 * cash, prices, orders, executions, or the active market contract.
 */

SET @stock_v4_baseline_close_run_id = COALESCE(
  (
    SELECT close_run.id
      FROM stock_market_close_run close_run
     WHERE close_run.symbol IS NULL
       AND close_run.status = 'COMPLETED'
     ORDER BY close_run.business_date DESC, close_run.id DESC
     LIMIT 1
  ),
  259
);

SET @stock_v4_baseline_business_date = COALESCE(
  (
    SELECT close_run.business_date
      FROM stock_market_close_run close_run
     WHERE close_run.id = @stock_v4_baseline_close_run_id
       AND close_run.symbol IS NULL
       AND close_run.status = 'COMPLETED'
     LIMIT 1
  ),
  DATE '2027-02-09'
);

SET @stock_v4_contract_version = (
  SELECT contract_version
    FROM stock_scaled_market_contract
   WHERE reference_market = 'KOSPI_COMMON'
     AND reference_date = DATE '2026-07-30'
     AND market_scale_rate = 0.01000000
     AND created_by = 'SYSTEM_V4_RECONSTRUCTION'
     AND status = 'DRAFT'
   ORDER BY contract_version DESC
   LIMIT 1
);

INSERT INTO stock_scaled_market_contract(
    reference_market,
    reference_date,
    baseline_close_run_id,
    baseline_business_date,
    market_scale_rate,
    target_mature_symbol_count,
    target_issued_shares,
    target_market_capitalization,
    target_daily_volume,
    target_daily_turnover_lower,
    target_daily_turnover_upper,
    effective_business_date,
    status,
    change_reason,
    created_by,
    created_at,
    activated_at,
    retired_at
)
SELECT
    'KOSPI_COMMON',
    DATE '2026-07-30',
    @stock_v4_baseline_close_run_id,
    @stock_v4_baseline_business_date,
    0.01000000,
    8,
    577289815,
    44594000000000.00,
    3699844,
    256330000000.00,
    383210000000.00,
    NULL,
    'DRAFT',
    CONCAT(
        DATE_FORMAT(@stock_v4_baseline_business_date, '%Y-%m-%d'),
        ' latest-completed baseline; KOSPI common-stock one-hundredth V4'
    ),
    'SYSTEM_V4_RECONSTRUCTION',
    CURRENT_TIMESTAMP,
    NULL,
    NULL
WHERE @stock_v4_contract_version IS NULL;

SET @stock_v4_contract_version = COALESCE(
  @stock_v4_contract_version,
  LAST_INSERT_ID()
);

UPDATE stock_scaled_market_contract
   SET baseline_close_run_id = @stock_v4_baseline_close_run_id,
       baseline_business_date = @stock_v4_baseline_business_date,
       change_reason = CONCAT(
           DATE_FORMAT(@stock_v4_baseline_business_date, '%Y-%m-%d'),
           ' latest-completed baseline; KOSPI common-stock one-hundredth V4'
       )
 WHERE contract_version = @stock_v4_contract_version
   AND status = 'DRAFT';

INSERT INTO stock_scaled_market_symbol_target(
    contract_version,
    symbol,
    target_issued_share_weight,
    target_market_cap_weight,
    target_issued_shares,
    target_tradable_shares,
    target_reference_price,
    target_market_capitalization,
    target_daily_volume,
    pre_rebase_issued_shares,
    pre_rebase_tradable_shares,
    pre_rebase_reference_price,
    distributed_tradable_share_rate,
    lifecycle_status,
    activation_business_date,
    created_at,
    updated_at
)
SELECT
    @stock_v4_contract_version,
    target.symbol,
    target.target_issued_share_weight,
    target.target_market_cap_weight,
    target.target_issued_shares,
    target.target_tradable_shares,
    target.target_reference_price,
    target.target_market_capitalization,
    target.target_daily_volume,
    target.pre_rebase_issued_shares,
    target.pre_rebase_tradable_shares,
    target.pre_rebase_reference_price,
    target.distributed_tradable_share_rate,
    target.lifecycle_status,
    target.activation_business_date,
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP
FROM (
    SELECT
        'DEMO001' AS symbol,
        0.03281757 AS target_issued_share_weight,
        0.08437294 AS target_market_cap_weight,
        18945251 AS target_issued_shares,
        18945251 AS target_tradable_shares,
        198600.00 AS target_reference_price,
        3762526848600.00 AS target_market_capitalization,
        121420 AS target_daily_volume,
        NULL AS pre_rebase_issued_shares,
        NULL AS pre_rebase_tradable_shares,
        NULL AS pre_rebase_reference_price,
        1.00000000 AS distributed_tradable_share_rate,
        'MATURE' AS lifecycle_status,
        DATE '2027-02-09' AS activation_business_date
    UNION ALL
    SELECT
        'DEMO002', 0.32834565, 0.09925117,
        189550602, 189550602, 23350.00, 4426006556700.00, 1214828,
        NULL, NULL, NULL,
        1.00000000, 'MATURE', DATE '2027-02-09'
    UNION ALL
    SELECT
        'DEMO003', 0.03283295, 0.22016947,
        18954126, 18954126, 518000.00, 9818237268000.00, 121477,
        NULL, NULL, NULL,
        1.00000000, 'MATURE', DATE '2027-02-09'
    UNION ALL
    SELECT
        'DEMO004', 0.32833028, 0.08522025,
        189541726, 94770863, 20050.00, 3800311606300.00, 1214771,
        NULL, NULL, NULL,
        0.00500040, 'STRESS', DATE '2027-02-09'
    UNION ALL
    SELECT
        'DEMO005', 0.09849906, 0.12062594,
        56862505, 28431253, 94600.00, 5379192973000.00, 364431,
        NULL, NULL, NULL,
        0.00500000, 'STRESS', DATE '2027-02-09'
    UNION ALL
    SELECT
        'DEMO006', 0.04104128, 0.13707493,
        23692711, 11846356, 258000.00, 6112719438000.00, 151846,
        NULL, NULL, NULL,
        0.00500000, 'STRESS', DATE '2027-02-09'
    UNION ALL
    SELECT
        'DEMO007', 0.01313321, 0.12836163,
        7581667, 3790834, 755000.00, 5724158585000.00, 48591,
        NULL, NULL, NULL,
        0.00500500, 'STRESS', DATE '2027-02-09'
    UNION ALL
    SELECT
        'DEMO008', 0.12500000, 0.12492367,
        72161227, 36080613, 77200.00, 5570846724400.00, 462480,
        3807143, 1903571, 12530.00,
        0.00000000, 'PREPARING', NULL
) target
JOIN stock_scaled_market_contract contract
  ON contract.contract_version = @stock_v4_contract_version
 AND contract.status = 'DRAFT'
ON DUPLICATE KEY UPDATE
    target_issued_share_weight = VALUES(target_issued_share_weight),
    target_market_cap_weight = VALUES(target_market_cap_weight),
    target_issued_shares = VALUES(target_issued_shares),
    target_tradable_shares = VALUES(target_tradable_shares),
    target_reference_price = VALUES(target_reference_price),
    target_market_capitalization = VALUES(target_market_capitalization),
    target_daily_volume = VALUES(target_daily_volume),
    pre_rebase_issued_shares = VALUES(pre_rebase_issued_shares),
    pre_rebase_tradable_shares = VALUES(pre_rebase_tradable_shares),
    pre_rebase_reference_price = VALUES(pre_rebase_reference_price),
    distributed_tradable_share_rate =
        VALUES(distributed_tradable_share_rate),
    lifecycle_status = VALUES(lifecycle_status),
    activation_business_date = VALUES(activation_business_date),
    updated_at = VALUES(updated_at);

INSERT INTO stock_auto_participant_population_contract(
    contract_version,
    engine_participant_count,
    represented_participant_count,
    population_weight,
    target_auto_participant_aum,
    target_auto_participant_aum_rate,
    capital_basis,
    created_at,
    updated_at
)
SELECT
    @stock_v4_contract_version,
    150,
    15000,
    100.0000,
    16006366331295.49,
    0.35893542,
    'PRESERVE_BASELINE_AUM_RATE',
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP
FROM stock_scaled_market_contract contract
WHERE contract.contract_version = @stock_v4_contract_version
  AND contract.status = 'DRAFT'
ON DUPLICATE KEY UPDATE
    engine_participant_count = VALUES(engine_participant_count),
    represented_participant_count = VALUES(represented_participant_count),
    population_weight = VALUES(population_weight),
    target_auto_participant_aum = VALUES(target_auto_participant_aum),
    target_auto_participant_aum_rate =
        VALUES(target_auto_participant_aum_rate),
    capital_basis = VALUES(capital_basis),
    updated_at = VALUES(updated_at);

SELECT
    contract.contract_version,
    contract.status,
    COUNT(target.symbol) AS target_row_count,
    SUM(target.lifecycle_status = 'MATURE') AS mature_symbol_count,
    SUM(target.target_issued_share_weight) AS issued_share_weight_sum,
    SUM(target.target_market_cap_weight) AS market_cap_weight_sum,
    SUM(target.target_issued_shares) AS target_issued_shares,
    SUM(target.target_tradable_shares) AS target_tradable_shares,
    SUM(target.target_market_capitalization) AS target_market_capitalization,
    SUM(target.target_daily_volume) AS target_daily_volume,
    SUM(
        target.target_reference_price * target.target_daily_volume
    ) AS target_reference_turnover
FROM stock_scaled_market_contract contract
JOIN stock_scaled_market_symbol_target target
  ON target.contract_version = contract.contract_version
WHERE contract.contract_version = @stock_v4_contract_version
GROUP BY contract.contract_version, contract.status;

SELECT
    population.contract_version,
    population.engine_participant_count,
    population.represented_participant_count,
    population.population_weight,
    population.target_auto_participant_aum,
    population.target_auto_participant_aum_rate,
    population.capital_basis
FROM stock_auto_participant_population_contract population
WHERE population.contract_version = @stock_v4_contract_version;
