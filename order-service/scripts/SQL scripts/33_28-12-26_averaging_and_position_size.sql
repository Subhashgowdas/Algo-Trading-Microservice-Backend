-- 28/12/26 · order-service · how the position limits are described, as they are counted now
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/33_28-12-26_averaging_and_position_size.sql"
-- Needs: SQL 30. Restart order-service after it (it keeps the definitions in its cache).
--
-- Only texts change; every trader keeps their values.
--   Several orders for one instrument and side are one position: adding to it (averaging) needs no free place, and
--   the limits of one position count all of it.
--   The position size is for shares. A futures or options contract is worth many times what it needs or can lose, so
--   it is limited by its risk, its margin or premium, and its sector.
--   The limit price protection is for the side that costs money: above the market to buy, below it to sell.
-- Safe to run again.

BEGIN;

UPDATE public.setting_definitions d
SET description = t.description, updated_at = now()
FROM (VALUES
    ('exposure.maxPosition.percent',
     'Value of one position in shares, as a share of deployable capital. Orders that add to it count together.'
     ' Futures and options are limited by their risk and by the capital they use.'),
    ('exposure.maxCapitalUtilization.percent',
     'Margin required (futures, intraday and MTF) or premium paid (options) for one position, as a share of deployable'
     ' capital. Orders that add to it count together.'),
    ('exposure.maxOpenPositions',
     'Positions open at the same time. Orders that add to a position you hold are one position, and so is a multi-leg'
     ' strategy.'),
    ('risk.perTrade.percent',
     'Maximum loss on one position if its stop-loss is hit, as a share of deployable capital. Orders that add to it count'
     ' together.'),
    ('behaviour.reentry.minutes',
     'After closing a position, no new position in the same instrument for this long. Adding to one you hold is allowed.'),
    ('execution.priceBand.percent',
     'A limit price may be at most this far above the last traded price to buy, or below it to sell. A limit that waits'
     ' for a better price may be any distance away.')
) AS t(setting_key, description)
WHERE d.setting_key = t.setting_key;

COMMIT;
