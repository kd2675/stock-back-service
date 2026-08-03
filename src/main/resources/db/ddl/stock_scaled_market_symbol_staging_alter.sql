USE STOCK_SERVICE;

/*
 * Pins the exact pre-rebase structure of a symbol that was not present in the
 * immutable close-run baseline. This prevents an arbitrarily sized or priced
 * preparation listing from entering the scaled-market share rebase.
 */
SET @stock_add_scaled_pre_rebase_issued = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_symbol_target'
       AND column_name = 'pre_rebase_issued_shares'
  ) = 0,
  'ALTER TABLE stock_scaled_market_symbol_target
     ADD COLUMN pre_rebase_issued_shares BIGINT NULL
     AFTER target_daily_volume',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_pre_rebase_issued;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_pre_rebase_tradable = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_symbol_target'
       AND column_name = 'pre_rebase_tradable_shares'
  ) = 0,
  'ALTER TABLE stock_scaled_market_symbol_target
     ADD COLUMN pre_rebase_tradable_shares BIGINT NULL
     AFTER pre_rebase_issued_shares',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_pre_rebase_tradable;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_add_scaled_pre_rebase_price = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_symbol_target'
       AND column_name = 'pre_rebase_reference_price'
  ) = 0,
  'ALTER TABLE stock_scaled_market_symbol_target
     ADD COLUMN pre_rebase_reference_price DECIMAL(19,2) NULL
     AFTER pre_rebase_tradable_shares',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_add_scaled_pre_rebase_price;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SET @stock_drop_scaled_pre_rebase_check = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.table_constraints
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_symbol_target'
       AND constraint_name =
           'chk_stock_scaled_market_symbol_target_pre_rebase'
       AND constraint_type = 'CHECK'
  ) = 1,
  'ALTER TABLE stock_scaled_market_symbol_target
     DROP CHECK chk_stock_scaled_market_symbol_target_pre_rebase',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_drop_scaled_pre_rebase_check;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

ALTER TABLE stock_scaled_market_symbol_target
  ADD CONSTRAINT chk_stock_scaled_market_symbol_target_pre_rebase CHECK (
    (
      pre_rebase_issued_shares IS NULL
      AND pre_rebase_tradable_shares IS NULL
      AND pre_rebase_reference_price IS NULL
    )
    OR (
      pre_rebase_issued_shares > 0
      AND pre_rebase_issued_shares <= target_issued_shares
      AND pre_rebase_tradable_shares > 0
      AND pre_rebase_tradable_shares <= pre_rebase_issued_shares
      AND pre_rebase_tradable_shares <= target_tradable_shares
      AND pre_rebase_reference_price > 0
    )
  );

SET @stock_rename_scaled_structure_source = IF(
  (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_symbol_plan'
       AND column_name = 'current_structure_matches_baseline'
  ) = 1
  AND (
    SELECT COUNT(*)
      FROM information_schema.columns
     WHERE table_schema = DATABASE()
       AND table_name = 'stock_scaled_market_rebase_symbol_plan'
       AND column_name = 'current_structure_matches_source'
  ) = 0,
  'ALTER TABLE stock_scaled_market_rebase_symbol_plan
     RENAME COLUMN current_structure_matches_baseline
     TO current_structure_matches_source',
  'SELECT 1'
);
PREPARE stock_stmt FROM @stock_rename_scaled_structure_source;
EXECUTE stock_stmt;
DEALLOCATE PREPARE stock_stmt;

SELECT COUNT(*) AS invalid_scaled_market_pre_rebase_source_count
  FROM stock_scaled_market_symbol_target
 WHERE (
         pre_rebase_issued_shares IS NULL
         AND (
           pre_rebase_tradable_shares IS NOT NULL
           OR pre_rebase_reference_price IS NOT NULL
         )
       )
    OR (
         pre_rebase_issued_shares IS NOT NULL
         AND (
           pre_rebase_issued_shares <= 0
           OR pre_rebase_issued_shares > target_issued_shares
           OR pre_rebase_tradable_shares IS NULL
           OR pre_rebase_tradable_shares <= 0
           OR pre_rebase_tradable_shares > pre_rebase_issued_shares
           OR pre_rebase_tradable_shares > target_tradable_shares
           OR pre_rebase_reference_price IS NULL
           OR pre_rebase_reference_price <= 0
         )
       );
