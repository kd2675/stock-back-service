USE STOCK_SERVICE;

/*
 * Replace rebuildable legacy issue-underwriter activation schedules before the
 * absolute distributed-tradable-share checkpoint contract is deployed.
 *
 * ACTIVE and RETIRED policies remain immutable audit history. A SCHEDULED row
 * has not affected the market yet and can be recreated through the admin API.
 * Running this migration repeatedly is therefore safe.
 */
DELETE FROM stock_market_policy_version
 WHERE policy_scope = 'UNDERWRITING_CONTRACT'
   AND status = 'SCHEDULED'
   AND JSON_UNQUOTE(
         JSON_EXTRACT(config_json, '$.activationAction')
       ) = 'ACTIVATE_SUPPLY'
   AND (
     JSON_EXTRACT(config_json, '$.preset') IS NULL
     OR JSON_UNQUOTE(JSON_EXTRACT(config_json, '$.preset'))
         <> 'DISTRIBUTED_TRADABLE_SHARE_CHECKPOINT_V1'
     OR JSON_EXTRACT(
          config_json,
          '$.targetDistributedTradableShareRate'
        ) IS NULL
   );

SELECT COUNT(*) AS legacy_scheduled_underwriting_policy_count
  FROM stock_market_policy_version
 WHERE policy_scope = 'UNDERWRITING_CONTRACT'
   AND status = 'SCHEDULED'
   AND JSON_UNQUOTE(
         JSON_EXTRACT(config_json, '$.activationAction')
       ) = 'ACTIVATE_SUPPLY'
   AND (
     JSON_EXTRACT(config_json, '$.preset') IS NULL
     OR JSON_UNQUOTE(JSON_EXTRACT(config_json, '$.preset'))
         <> 'DISTRIBUTED_TRADABLE_SHARE_CHECKPOINT_V1'
     OR JSON_EXTRACT(
          config_json,
          '$.targetDistributedTradableShareRate'
        ) IS NULL
   );

/*
 * The legacy processor used COMPLETED for every bounded stabilization
 * campaign. Under the absolute checkpoint model, a contract is terminal only
 * after its dedicated underwriter account has distributed all remaining
 * tradable inventory. Re-open only quiescent partial contracts; completed
 * contracts with zero inventory and contracts with active work remain
 * untouched. Historical policies, orders, executions, and daily states stay
 * immutable.
 */
UPDATE stock_underwriting_contract contract
JOIN stock_holding holding
  ON holding.account_id = contract.account_id
 AND holding.symbol = contract.symbol
   SET contract.status = 'ALLOCATED',
       contract.stabilization_start_date = NULL,
       contract.stabilization_end_date = NULL,
       contract.stabilization_quantity_limit = 0,
       contract.stabilization_amount_limit = 0.00,
       contract.updated_at = CURRENT_TIMESTAMP
 WHERE contract.status = 'COMPLETED'
   AND holding.quantity > 0
   AND holding.reserved_quantity = 0
   AND NOT EXISTS (
       SELECT 1
         FROM stock_order open_order
        WHERE open_order.account_id = contract.account_id
          AND open_order.symbol = contract.symbol
          AND open_order.status IN ('PENDING', 'PARTIALLY_FILLED')
          AND open_order.quantity > open_order.filled_quantity
   )
   AND NOT EXISTS (
       SELECT 1
         FROM stock_market_policy_version policy
        WHERE policy.policy_scope = 'UNDERWRITING_CONTRACT'
          AND policy.scope_key = contract.contract_code
          AND policy.status IN ('ACTIVE', 'SCHEDULED')
   );

SELECT COUNT(*) AS partial_completed_underwriting_contract_count
  FROM stock_underwriting_contract contract
  JOIN stock_holding holding
    ON holding.account_id = contract.account_id
   AND holding.symbol = contract.symbol
 WHERE contract.status = 'COMPLETED'
   AND holding.quantity > 0;
