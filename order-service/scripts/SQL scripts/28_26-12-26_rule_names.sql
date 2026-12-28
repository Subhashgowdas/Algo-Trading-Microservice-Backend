-- 26/12/26 · order-service · the names and descriptions of the trading rules
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/28_26-12-26_rule_names.sql"
-- Needs: SQL 03. Texts only: no value, limit or key changes. Restart order-service after it (it keeps the
--         definitions in its cache).
--
-- public.setting_definitions: label and description as the Risk page shows them, in the terms brokers use.
-- One transaction: if any statement fails, nothing changes.

BEGIN;

UPDATE public.setting_definitions d
SET label = t.label, description = t.description, updated_at = now()
FROM (VALUES
    ('capital.deployable.percent', 'Capital allocation limit',
     'Share of the account capital that orders may use. The rest is held in reserve and never committed.'),
    ('risk.perTrade.percent', 'Risk per trade',
     'Maximum loss on a single trade if its stop-loss is hit, as a share of deployable capital.'),
    ('risk.dailyLoss.scope', 'Daily loss limit applies to',
     'One limit for the day across every broker, or a separate limit at each broker.'),
    ('risk.dailyLoss.percent', 'Daily loss limit',
     'New entries stop for the session once realised loss plus open risk reaches this share of deployable capital.'),
    ('risk.weeklyLoss.percent', 'Weekly loss limit',
     'New entries stop for the week once realised loss plus open risk reaches this share of deployable capital.'),
    ('exposure.maxPosition.percent', 'Maximum position size',
     'Margin or premium that one position may use, as a share of deployable capital.'),
    ('exposure.maxOpenPositions', 'Maximum open positions',
     'Positions open at the same time. A multi-leg strategy counts once.'),
    ('exposure.maxSector.percent', 'Sector exposure limit',
     'Margin committed to one sector, or to the options of one index, as a share of deployable capital.'),
    ('options.maxPremiumPerDay.percent', 'Option premium per day',
     'Premium paid for bought options in one session, as a share of deployable capital.'),
    ('behaviour.maxEntriesPerDay', 'Entries per session',
     'New positions opened in one session.'),
    ('behaviour.cooldownAfterLoss.minutes', 'Cooling period after a loss',
     'No new entry for this long after a position closes at a loss.'),
    ('behaviour.consecutiveLosses.stop', 'Consecutive loss limit',
     'New entries stop for the session after this many losing trades in a row.'),
    ('behaviour.reentry.minutes', 'Re-entry interval',
     'After closing a position, no new position in the same instrument for this long.'),
    ('plan.minRewardToRisk', 'Minimum reward-to-risk ratio',
     'The target must be at least this many times the stop-loss distance.'),
    ('discipline.precommit.enabled', 'Defer limit increases',
     'A change that adds risk applies from the next day. A stricter change always applies immediately.'),
    ('strategy.undefinedRisk.allowed', 'Undefined-risk strategies',
     'Allow strategies whose loss is not capped by a bought leg, such as a short straddle.'),
    ('plan.stopPlacement.seconds', 'Stop-loss placement time',
     'After an entry fills, its stop-loss must reach the broker within this time, or the position is squared off.'),
    ('execution.stalePrice.seconds', 'Maximum quote age',
     'An order is refused when the latest quote is older than this.'),
    ('execution.priceBand.percent', 'Limit price protection',
     'A limit price may be at most this far from the last traded price.')
) AS t (setting_key, label, description)
WHERE d.setting_key = t.setting_key;

COMMIT;
