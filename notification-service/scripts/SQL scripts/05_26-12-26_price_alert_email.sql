-- 26/12/26 · notification-service · the email of a price alert
-- Run: psql -h localhost -U postgres -d algotrade_notification_db -v ON_ERROR_STOP=1 -f "notification-service/scripts/SQL scripts/05_26-12-26_price_alert_email.sql"
--
-- Sent when an instrument crosses the price of an alert. Admins change it afterwards like every template; one that is
-- there already is left as it is. Needs order-service SQL 31 and notification-service of the same day or later.

SET client_encoding = 'UTF8';                    -- this file is UTF-8, whatever the terminal is
BEGIN;

INSERT INTO email_templates (code, category, description, subject, html) VALUES
('PRICE_ALERT', 'ALERT', 'An instrument crossed the price of an alert', '{{side}}: {{instrument}} crossed {{price}}',
$html$<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>{{instrument}} crossed {{price}}</title></head>
<body style="margin:0;padding:0;background:#f3f5f8;font-family:Segoe UI,Roboto,Helvetica,Arial,sans-serif;color:#1c2733">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="background:#f3f5f8"><tr><td align="center" style="padding:24px 12px">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:640px;background:#ffffff;border:1px solid #dfe5ec;border-radius:10px">
<tr><td style="padding:24px 28px">
  <p style="margin:0;font-size:13px;color:#5b6b7c">AlgoTrade{{#paper}} · <b style="color:#9a6700">PAPER TRADING, no real money</b>{{/paper}}</p>
  <h1 style="margin:4px 0 0;font-size:22px">{{instrument}} crossed {{price}}</h1>
  <p style="margin:4px 0 16px;color:#5b6b7c">Price alert at {{broker}}</p>
  <p style="margin:0 0 12px;padding:10px 14px;background:#f7f9fb;border-left:3px solid #9db2c8"><b>Now {{direction}} your price: {{lastPrice}}</b> <span style="color:#5b6b7c">{{at}}</span><br>The alert is off now. Turn it on again to be told the next time.</p>
  {{#unsubscribe}}
  <p style="margin:16px 0 0;font-size:12px"><a href="{{unsubscribeUrl}}" style="color:#5b6b7c">Stop these emails</a></p>
  {{/unsubscribe}}
</td></tr>
</table>
</td></tr></table>
</body>
</html>
$html$)
ON CONFLICT (code) DO NOTHING;

COMMIT;
