-- 26/12/26 · order-service · position size and capital utilization as two separate limits
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/30_26-12-26_position_size_and_utilization.sql"
-- Needs: SQL 16 and 28. Run it before the new order-service starts: without the new setting nobody can trade.
--         Restart order-service after it (it keeps the definitions in its cache).
--
-- Until now "maximum position size" counted what a position sets aside (margin or premium). It becomes the full
-- contract value, multiplier included (an option: its strike), and what a position sets aside gets a limit of its own.
--   exposure.maxPosition.percent            keeps its values. A futures or options contract is worth many times its
--                                           margin, so the limit may now go to 20000 % (one NIFTY lot is about
--                                           17 lakh rupees). Raise it before trading them; until then they are refused.
--   exposure.maxCapitalUtilization.percent  new. Starts with every value and lock the position size has now, since
--                                           those were set for margin and premium.
-- One transaction: if any statement fails, nothing changes. Safe to run again.

BEGIN;

UPDATE public.setting_definitions
SET description = 'Full contract value of one position, contract multiplier included, as a share of deployable capital.'
                  ' For an option it is its strike value, whatever the premium.',
    max_value = 20000, guard_max = NULL, updated_at = now()
WHERE setting_key = 'exposure.maxPosition.percent';

INSERT INTO public.setting_definitions (setting_key, category, label, description, value_type, unit, min_value, max_value,
                                        guard_max, scope_type, trader_overridable, loosening, display_order)
VALUES ('exposure.maxCapitalUtilization.percent', 'EXPOSURE', 'Maximum capital utilization',
        'Margin required (futures, intraday and MTF) or premium paid (options) for one position, as a share of deployable capital.',
        'DECIMAL', 'PERCENT', 1, 100, 50, 'GLOBAL', true, 'UP', 115)
ON CONFLICT (setting_key) DO NOTHING;

-- Every row in its order, so what applied at any time, and what is waiting for tomorrow, is the same for both.
INSERT INTO public.setting_values (owner_type, user_id, role_code, setting_key, scope_key, value, effective_from,
                                   changed_by, reason, created_at, mode)
SELECT owner_type, user_id, role_code, 'exposure.maxCapitalUtilization.percent', scope_key, value, effective_from,
       changed_by, reason, created_at, mode
FROM public.setting_values
WHERE setting_key = 'exposure.maxPosition.percent'
  AND NOT EXISTS (SELECT 1 FROM public.setting_values WHERE setting_key = 'exposure.maxCapitalUtilization.percent')
ORDER BY id;

INSERT INTO public.setting_locks (owner_type, user_id, role_code, setting_key, scope_key, locked, value, changed_by,
                                  reason, created_at)
SELECT owner_type, user_id, role_code, 'exposure.maxCapitalUtilization.percent', scope_key, locked, value, changed_by,
       reason, created_at
FROM public.setting_locks
WHERE setting_key = 'exposure.maxPosition.percent'
  AND NOT EXISTS (SELECT 1 FROM public.setting_locks WHERE setting_key = 'exposure.maxCapitalUtilization.percent')
ORDER BY id;

COMMIT;
