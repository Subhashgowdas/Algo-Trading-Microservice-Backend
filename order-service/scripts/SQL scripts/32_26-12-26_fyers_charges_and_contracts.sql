-- 26/12/26 · order-service · Fyers: its charges, and the units of a commodity or currency contract
-- Run: psql -h localhost -U postgres -d algotrade_order_db -v ON_ERROR_STOP=1 -f "order-service/scripts/SQL scripts/32_26-12-26_fyers_charges_and_contracts.sql"
-- Needs: 17, 19 and 27 (charge_rates with Zerodha's rows, contract_multipliers). Safe to run again: what is there stays.

BEGIN;

-- What the exchanges, SEBI and the government take is the same at every broker: copied from Zerodha's rows.
INSERT INTO charge_rates (broker_code, segment, exchange, component, side, percent, flat, cap, taxable,
                          effective_from, changed_by, note, created_at)
SELECT 'FYERS', z.segment, z.exchange, z.component, z.side, z.percent, z.flat, z.cap, z.taxable,
       z.effective_from, z.changed_by, 'The same at every broker', now()
FROM charge_rates z
WHERE z.broker_code = 'ZERODHA'
  AND z.component IN ('STT', 'EXCHANGE', 'SEBI', 'STAMP', 'IPFT', 'GST')
  AND NOT EXISTS (SELECT 1 FROM charge_rates f WHERE f.broker_code = 'FYERS' AND f.segment = z.segment
                  AND f.exchange = z.exchange AND f.component = z.component AND f.side = z.side
                  AND f.effective_from = z.effective_from);

-- What Fyers takes (Standard plan), and BSE's rates from 1 January 2027, both from fyers.in/charges-list and
-- fyers.in/pricing, 26 December 2026. On its Prime plan an order costs less: change the rates on the admin page.
INSERT INTO charge_rates (broker_code, segment, exchange, component, side, percent, flat, cap, taxable,
                          effective_from, changed_by, note, created_at)
SELECT 'FYERS', v.segment, v.exchange, v.component, v.side, v.percent, v.flat, v.cap, v.taxable,
       v.effective_from::timestamptz, 0, v.note, now()
FROM (VALUES
    ('EQ_DELIVERY', '*',   'BROKERAGE', 'BOTH', 0.3,        0.00,  20.00, true,  '2026-12-23 00:00+05:30', '0.3% or Rs 20 an order, whichever is lower'),
    ('EQ_DELIVERY', '*',   'DP',        'SELL', 0,          14.75, NULL,  false, '2026-12-23 00:00+05:30', 'Rs 12.50 + 18% GST, per scrip a day'),
    ('EQ_INTRADAY', '*',   'BROKERAGE', 'BOTH', 0.03,       0.00,  20.00, true,  '2026-12-23 00:00+05:30', '0.03% or Rs 20 an order, whichever is lower'),
    ('EQ_MTF',      '*',   'BROKERAGE', 'BOTH', 0.3,        0.00,  20.00, true,  '2026-12-23 00:00+05:30', '0.3% or Rs 20 an order, whichever is lower'),
    ('EQ_MTF',      '*',   'DP',        'SELL', 0,          14.75, NULL,  false, '2026-12-23 00:00+05:30', 'As delivery'),
    ('EQ_MTF',      '*',   'INTEREST',  'BOTH', 0.04517808, 0.00,  NULL,  false, '2026-12-23 00:00+05:30', '16.49% a year up to Rs 1 lakh borrowed; Fyers charges less above that'),
    ('EQ_MTF',      '*',   'PLEDGE',    'BOTH', 0,          12.00, NULL,  true,  '2026-12-23 00:00+05:30', 'Per stock, when pledged and when unpledged'),
    ('FUT',         '*',   'BROKERAGE', 'BOTH', 0.03,       0.00,  20.00, true,  '2026-12-23 00:00+05:30', '0.03% or Rs 20 an order, whichever is lower'),
    ('OPT',         '*',   'BROKERAGE', 'BOTH', 0,          20.00, NULL,  true,  '2026-12-23 00:00+05:30', 'Rs 20 an order'),
    ('COM_FUT',     '*',   'BROKERAGE', 'BOTH', 0.03,       0.00,  20.00, true,  '2026-12-23 00:00+05:30', 'Taken as index and stock futures: check it on a contract note'),
    ('COM_OPT',     '*',   'BROKERAGE', 'BOTH', 0,          20.00, NULL,  true,  '2026-12-23 00:00+05:30', 'Taken as index and stock options: check it on a contract note'),
    ('CUR_FUT',     '*',   'BROKERAGE', 'BOTH', 0.03,       0.00,  20.00, true,  '2026-12-23 00:00+05:30', 'Taken as index and stock futures: check it on a contract note'),
    ('CUR_OPT',     '*',   'BROKERAGE', 'BOTH', 0,          20.00, NULL,  true,  '2026-12-23 00:00+05:30', 'Taken as index and stock options: check it on a contract note'),
    ('EQ_DELIVERY', 'BSE', 'EXCHANGE',  'BOTH', 0.003,      0.00,  NULL,  true,  '2027-01-01 00:00+05:30', 'BSE from 1 January 2027'),
    ('EQ_INTRADAY', 'BSE', 'EXCHANGE',  'BOTH', 0.003,      0.00,  NULL,  true,  '2027-01-01 00:00+05:30', 'BSE from 1 January 2027'),
    ('EQ_MTF',      'BSE', 'EXCHANGE',  'BOTH', 0.003,      0.00,  NULL,  true,  '2027-01-01 00:00+05:30', 'BSE from 1 January 2027'),
    ('OPT',         'BFO', 'EXCHANGE',  'BOTH', 0.0355,     0.00,  NULL,  true,  '2027-01-01 00:00+05:30', 'BSE from 1 January 2027')
) AS v (segment, exchange, component, side, percent, flat, cap, taxable, effective_from, note)
WHERE NOT EXISTS (SELECT 1 FROM charge_rates f WHERE f.broker_code = 'FYERS' AND f.segment = v.segment
                  AND f.exchange = v.exchange AND f.component = v.component AND f.side = v.side
                  AND f.effective_from = v.effective_from::timestamptz);

-- Units one lot stands for, from Fyers's own instrument list (qtyMultiplier) of 26 December 2026. MCXBULLDEX is
-- left out: its contracts have different ones.
INSERT INTO contract_multipliers (broker_code, exchange, underlying, multiplier, effective_from, changed_by, note, created_at)
SELECT 'FYERS', v.exchange, v.underlying, v.multiplier, '2026-12-23 00:00+05:30'::timestamptz, 0,
       'Fyers instrument list, 26 Dec 2026', now()
FROM (VALUES
    ('MCX', 'ALUMINI', 1000), ('MCX', 'ALUMINIUM', 5000), ('MCX', 'CARDAMOM', 100), ('MCX', 'COPPER', 2500),
    ('MCX', 'COTTON', 25), ('MCX', 'COTTONOIL', 500), ('MCX', 'CRUDEOIL', 100), ('MCX', 'CRUDEOILM', 10),
    ('MCX', 'ELECDMBL', 50), ('MCX', 'GOLD', 100), ('MCX', 'GOLDGUINEA', 1), ('MCX', 'GOLDM', 10),
    ('MCX', 'GOLDPETAL', 1), ('MCX', 'GOLDTEN', 1), ('MCX', 'KAPAS', 200), ('MCX', 'LEAD', 5000),
    ('MCX', 'LEADMINI', 1000), ('MCX', 'MCXMETLDEX', 40), ('MCX', 'MENTHAOIL', 360), ('MCX', 'NATGASLITE', 500),
    ('MCX', 'NATGASMINI', 250), ('MCX', 'NATURALGAS', 1250), ('MCX', 'NICKEL', 250), ('MCX', 'SILVER', 30),
    ('MCX', 'SILVER100', 10), ('MCX', 'SILVERM', 5), ('MCX', 'SILVERMIC', 1), ('MCX', 'STEELREBAR', 5),
    ('MCX', 'SUNOIL', 500), ('MCX', 'ZINC', 5000), ('MCX', 'ZINCMINI', 1000),
    ('CDS', 'USDINR', 1000), ('CDS', 'EURINR', 1000), ('CDS', 'GBPINR', 1000), ('CDS', 'JPYINR', 1000)
) AS v (exchange, underlying, multiplier)
WHERE NOT EXISTS (SELECT 1 FROM contract_multipliers f WHERE f.broker_code = 'FYERS' AND f.exchange = v.exchange
                  AND f.underlying = v.underlying);

COMMIT;
