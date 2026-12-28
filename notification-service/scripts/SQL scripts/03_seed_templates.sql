-- 25/12/26 · notification-service · the email templates as delivered
-- Run: psql -h localhost -U postgres -d algotrade_notification_db -v ON_ERROR_STOP=1 -f "notification-service/scripts/SQL scripts/03_seed_templates.sql"
--
-- Admins change them afterwards (/api/admin/email-templates), so a template that is there already is left as
-- it is. What a template may contain is said in algotrade-email-starter, EmailTemplateRenderer:
-- {{value}}, {{#section}}...{{/section}}, {{^section}}...{{/section}}. The plain-text body is made from the HTML.

SET client_encoding = 'UTF8';                    -- this file is UTF-8, whatever the terminal is
BEGIN;

-- The daily and the weekly audit are the same letter about a different number of days.
WITH audit (html) AS (VALUES ($html$<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>{{period}} trading audit</title></head>
<body style="margin:0;padding:0;background:#f3f5f8;font-family:Segoe UI,Roboto,Helvetica,Arial,sans-serif;color:#1c2733">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="background:#f3f5f8"><tr><td align="center" style="padding:24px 12px">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:640px;background:#ffffff;border:1px solid #dfe5ec;border-radius:10px">

<tr><td style="padding:24px 28px 8px">
  <p style="margin:0;font-size:13px;color:#5b6b7c">AlgoTrade{{#paper}} · <b style="color:#9a6700">PAPER TRADING, no real money</b>{{/paper}}</p>
  <h1 style="margin:4px 0 0;font-size:22px">{{period}} trading audit</h1>
  <p style="margin:4px 0 0;color:#5b6b7c">{{dates}}</p>
</td></tr>

<tr><td style="padding:16px 28px">
  <p style="margin:0;font-size:13px;color:#5b6b7c">Result after charges and taxes</p>
  <p style="margin:2px 0 0;font-size:32px;font-weight:700;color:{{#afterIsGain}}#0a7d4b{{/afterIsGain}}{{^afterIsGain}}#c0392b{{/afterIsGain}}">{{after}}</p>
  <p style="margin:4px 0 0;color:#5b6b7c">{{returnAfter}} on {{invested}} invested</p>
</td></tr>

<tr><td style="padding:8px 28px">
  <h2 style="margin:0 0 6px;font-size:16px">Trades</h2>
  <table width="100%" cellpadding="6" cellspacing="0" style="font-size:14px;border-collapse:collapse">
    <tr style="border-bottom:1px solid #edf0f4"><td>Trades closed</td><td align="right"><b>{{trades}}</b></td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>Won</td><td align="right">{{wins}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>Lost</td><td align="right">{{losses}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>Success rate</td><td align="right"><b>{{success}}</b></td></tr>
    <tr><td>Entries your rules refused</td><td align="right">{{refusedEntries}}</td></tr>
  </table>
</td></tr>

<tr><td style="padding:16px 28px 8px">
  <h2 style="margin:0 0 6px;font-size:16px">Before and after charges and taxes</h2>
  <table width="100%" cellpadding="6" cellspacing="0" style="font-size:14px;border-collapse:collapse">
    <tr style="border-bottom:1px solid #edf0f4"><td>Made on winning trades</td><td align="right">{{won}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>Lost on losing trades</td><td align="right">{{lost}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td><b>Result before</b> ({{returnBefore}} on invested)</td><td align="right"><b>{{before}}</b></td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>Broker and exchange charges</td><td align="right">{{fees}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>Taxes</td><td align="right">{{taxes}}</td></tr>
    <tr><td><b>Result after</b> ({{returnAfter}} on invested)</td><td align="right"><b>{{after}}</b></td></tr>
  </table>
  {{#chargesMissing}}
  <p style="margin:6px 0 0;font-size:13px;color:#9a6700">The charges of {{notRecorded}} fills are not known yet, so they are not in these figures.</p>
  {{/chargesMissing}}
</td></tr>

{{#hasWinnings}}
<tr><td style="padding:16px 28px 8px">
  <h2 style="margin:0 0 6px;font-size:16px">Where your winnings went</h2>
  <table width="100%" cellpadding="6" cellspacing="0" style="font-size:14px;border-collapse:collapse">
    <tr style="border-bottom:1px solid #edf0f4"><td>To losing trades</td><td align="right">{{lossesShare}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>To broker and exchange charges</td><td align="right">{{feesShare}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>To taxes</td><td align="right">{{taxesShare}}</td></tr>
    <tr><td><b>Kept</b></td><td align="right"><b>{{keptShare}}</b></td></tr>
  </table>
</td></tr>
{{/hasWinnings}}

{{#hasEarlier}}
<tr><td style="padding:16px 28px 8px">
  <h2 style="margin:0 0 6px;font-size:16px">Compared with {{earlierDates}}</h2>
  <table width="100%" cellpadding="6" cellspacing="0" style="font-size:14px;border-collapse:collapse">
    <tr style="border-bottom:1px solid #edf0f4"><td>Result after charges and taxes then</td><td align="right">{{earlierAfter}}</td></tr>
    <tr style="border-bottom:1px solid #edf0f4"><td>Success rate then</td><td align="right">{{earlierSuccess}}</td></tr>
    <tr><td><b>Change</b></td><td align="right" style="color:{{#changeIsGain}}#0a7d4b{{/changeIsGain}}{{^changeIsGain}}#c0392b{{/changeIsGain}}"><b>{{changeAmount}} ({{changePercent}})</b></td></tr>
  </table>
</td></tr>
{{/hasEarlier}}

{{#hasInstruments}}
<tr><td style="padding:16px 28px 8px">
  <h2 style="margin:0 0 6px;font-size:16px">What you traded</h2>
  <table width="100%" cellpadding="6" cellspacing="0" style="font-size:13px;border-collapse:collapse">
    <tr style="border-bottom:1px solid #dfe5ec;color:#5b6b7c"><td>Instrument</td><td align="right">Won / lost</td><td align="right">Before</td><td align="right">Charges, taxes</td><td align="right">After</td></tr>
    {{#instruments}}
    <tr style="border-bottom:1px solid #edf0f4"><td>{{instrument}}</td><td align="right">{{won}} / {{lost}}</td><td align="right">{{before}}</td><td align="right">{{charges}}</td><td align="right" style="color:{{#gain}}#0a7d4b{{/gain}}{{^gain}}#c0392b{{/gain}}">{{after}}</td></tr>
    {{/instruments}}
  </table>
</td></tr>
{{/hasInstruments}}

{{#hasLosingTrades}}
<tr><td style="padding:16px 28px 8px">
  <h2 style="margin:0 0 6px;font-size:16px">Losing trades</h2>
  <table width="100%" cellpadding="6" cellspacing="0" style="font-size:13px;border-collapse:collapse">
    <tr style="border-bottom:1px solid #dfe5ec;color:#5b6b7c"><td>Trade</td><td align="right">Entry</td><td align="right">Exit</td><td>Closed by</td><td align="right">Result</td></tr>
    {{#losingTrades}}
    <tr style="border-bottom:1px solid #edf0f4"><td>{{side}} {{quantity}} {{instrument}}</td><td align="right">{{entry}}</td><td align="right">{{exit}}</td><td>{{reason}}</td><td align="right" style="color:#c0392b">{{result}}</td></tr>
    {{/losingTrades}}
  </table>
</td></tr>
{{/hasLosingTrades}}

<tr><td style="padding:16px 28px 8px">
  <h2 style="margin:0 0 6px;font-size:16px">Charges and taxes in detail: {{charges}}</h2>
  <table width="100%" cellpadding="4" cellspacing="0" style="font-size:13px;border-collapse:collapse;color:#3a4a5a">
    <tr><td>Brokerage</td><td align="right">{{brokerage}}</td><td style="padding-left:24px">STT / CTT</td><td align="right">{{stt}}</td></tr>
    <tr><td>Exchange charges</td><td align="right">{{exchangeFee}}</td><td style="padding-left:24px">Stamp duty</td><td align="right">{{stampDuty}}</td></tr>
    <tr><td>SEBI fees</td><td align="right">{{sebiFee}}</td><td style="padding-left:24px">GST</td><td align="right">{{gst}}</td></tr>
    <tr><td>IPFT</td><td align="right">{{ipft}}</td><td style="padding-left:24px"></td><td></td></tr>
    <tr><td>DP charges</td><td align="right">{{dpCharge}}</td><td style="padding-left:24px"></td><td></td></tr>
  </table>
</td></tr>

<tr><td style="padding:16px 28px 24px;font-size:12px;color:#5b6b7c">
  <p style="margin:0">Taxes here are those on the trades themselves (STT or CTT, stamp duty, GST). Income tax is not included. Your broker's contract note is the final record.</p>
  {{#unsubscribe}}
  <p style="margin:8px 0 0"><a href="{{unsubscribeUrl}}" style="color:#5b6b7c">Stop these emails</a></p>
  {{/unsubscribe}}
</td></tr>

</table>
</td></tr></table>
</body>
</html>
$html$))
INSERT INTO email_templates (code, category, description, subject, html)
SELECT kind.code, 'REPORT', kind.description, '{{side}} {{period}} audit, {{dates}}: {{after}}', audit.html
FROM audit, (VALUES ('DAILY_AUDIT', 'The audit of a trading day, sent the next morning'),
                    ('WEEKLY_AUDIT', 'The audit of a trading week, sent when it is over')) AS kind (code, description)
ON CONFLICT (code) DO NOTHING;

INSERT INTO email_templates (code, category, description, subject, html) VALUES
('GTT_ALERT', 'ALERT', 'A GTT fired, was refused, or needs your attention', '{{side}}: {{title}}, {{instrument}}',
$html$<!DOCTYPE html>
<html lang="en">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>{{title}}</title></head>
<body style="margin:0;padding:0;background:#f3f5f8;font-family:Segoe UI,Roboto,Helvetica,Arial,sans-serif;color:#1c2733">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="background:#f3f5f8"><tr><td align="center" style="padding:24px 12px">
<table role="presentation" width="100%" cellpadding="0" cellspacing="0" style="max-width:640px;background:#ffffff;border:1px solid #dfe5ec;border-radius:10px">
<tr><td style="padding:24px 28px">
  <p style="margin:0;font-size:13px;color:#5b6b7c">AlgoTrade{{#paper}} · <b style="color:#9a6700">PAPER TRADING, no real money</b>{{/paper}}</p>
  <h1 style="margin:4px 0 0;font-size:22px">{{title}}</h1>
  <p style="margin:4px 0 16px;color:#5b6b7c">{{direction}} {{quantity}} {{instrument}} at {{broker}} (trade {{planId}})</p>
  {{#events}}
  <p style="margin:0 0 12px;padding:10px 14px;background:#f7f9fb;border-left:3px solid #9db2c8"><b>{{event}}</b> <span style="color:#5b6b7c">{{at}}</span><br>{{detail}}</p>
  {{/events}}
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
