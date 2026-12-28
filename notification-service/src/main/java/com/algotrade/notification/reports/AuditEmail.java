package com.algotrade.notification.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.email.template.EmailTemplateType;
import com.algotrade.notification.clients.Audit;
import com.algotrade.notification.clients.Audit.Comparison;
import com.algotrade.notification.clients.Audit.Costs;
import com.algotrade.notification.clients.Audit.InstrumentResult;
import com.algotrade.notification.clients.Audit.LosingTrade;
import com.algotrade.notification.clients.Audit.Shares;
import com.algotrade.notification.clients.Audit.Totals;
import com.algotrade.notification.clients.TradingMode;
import com.algotrade.notification.format.Text;
import com.algotrade.notification.preferences.UnsubscribeLinks;

/** An audit as the values its template shows, all written out: a template can place them, never miscalculate them. */
@Configuration
public class AuditEmail {

	@Bean
	EmailTemplateType dailyAudit() {
		return type(Period.DAILY);
	}

	@Bean
	EmailTemplateType weeklyAudit() {
		return type(Period.WEEKLY);
	}

	static Map<String, Object> model(Period period, Audit audit) {
		Totals t = audit.totals();
		Map<String, Object> model = new HashMap<>();
		model.put("period", period.label());
		model.put("side", audit.mode().label());
		model.put("paper", audit.mode() == TradingMode.PAPER);
		model.put("dates", Text.days(audit.from(), audit.to()));

		model.put("trades", t.trades());
		model.put("wins", t.wins());
		model.put("losses", t.losses());
		model.put("success", Text.percent(t.successPercent()));
		model.put("fills", t.fills());
		model.put("refusedEntries", audit.refusedEntries());

		model.put("won", Text.money(t.won()));
		model.put("lost", Text.money(t.lost()));
		model.put("before", Text.change(t.grossPnl()));
		model.put("after", Text.change(t.netPnl()));
		model.put("afterIsGain", t.netPnl().signum() >= 0);
		model.put("invested", Text.money(t.invested()));
		model.put("returnBefore", Text.percentChange(t.returnBeforePercent()));
		model.put("returnAfter", Text.percentChange(t.returnAfterPercent()));

		costs(model, t.costs());
		shares(model, t.ofWinnings());
		compared(model, audit.compared());
		model.put("hasInstruments", !audit.instruments().isEmpty());
		model.put("instruments", audit.instruments().stream().map(AuditEmail::instrument).toList());
		model.put("hasLosingTrades", !audit.losingTrades().isEmpty());
		model.put("losingTrades", audit.losingTrades().stream().map(AuditEmail::losingTrade).toList());
		return model;
	}

	private static void costs(Map<String, Object> model, Costs c) {
		model.put("brokerage", Text.money(c.brokerage()));
		model.put("exchangeFee", Text.money(c.exchangeFee()));
		model.put("sebiFee", Text.money(c.sebiFee()));
		model.put("ipft", Text.money(c.ipft()));
		model.put("dpCharge", Text.money(c.dpCharge()));
		model.put("pledge", Text.money(c.pledge()));
		model.put("interest", Text.money(c.interest()));
		model.put("fees", Text.money(c.fees()));
		model.put("stt", Text.money(c.stt()));
		model.put("stampDuty", Text.money(c.stampDuty()));
		model.put("gst", Text.money(c.gst()));
		model.put("taxes", Text.money(c.taxes()));
		model.put("charges", Text.money(c.total()));
		model.put("chargesMissing", c.notRecorded() > 0);
		model.put("notRecorded", c.notRecorded());
	}

	private static void shares(Map<String, Object> model, Shares s) {
		model.put("hasWinnings", s != null);
		model.put("lossesShare", share(s, Shares::lossesPercent));
		model.put("feesShare", share(s, Shares::feesPercent));
		model.put("taxesShare", share(s, Shares::taxesPercent));
		model.put("keptShare", share(s, Shares::keptPercent));
	}

	private static String share(Shares shares, Function<Shares, BigDecimal> which) {
		return Text.percent(shares == null ? null : which.apply(shares));
	}

	private static void compared(Map<String, Object> model, Comparison c) {
		model.put("hasEarlier", c != null);
		model.put("earlierDates", c == null ? Text.NONE : Text.days(c.from(), c.to()));
		model.put("earlierAfter", c == null ? Text.NONE : Text.change(c.totals().netPnl()));
		model.put("earlierSuccess", Text.percent(c == null ? null : c.totals().successPercent()));
		model.put("changeAmount", Text.change(c == null ? null : c.netChange()));
		model.put("changePercent", Text.percentChange(c == null ? null : c.netChangePercent()));
		model.put("changeIsGain", c != null && c.netChange().signum() >= 0);
	}

	private static Map<String, Object> instrument(InstrumentResult i) {
		return Map.of("instrument", i.instrument(), "count", i.trades(), "won", i.wins(), "lost", i.losses(),
				"before", Text.change(i.grossPnl()), "charges", Text.money(i.charges()), "after", Text.change(i.netPnl()),
				"gain", i.netPnl().signum() >= 0);
	}

	private static Map<String, Object> losingTrade(LosingTrade l) {
		return Map.of("instrument", l.instrument(), "side", Text.words(l.side()), "quantity", l.quantity(),
				"entry", Text.money(l.entryPrice()), "exit", Text.money(l.exitPrice()), "reason", Text.words(l.exitReason()),
				"result", Text.change(l.realizedPnl()));
	}

	/** The example an edited template is tried on: the real model of a made-up audit, so it always fits. */
	private static EmailTemplateType type(Period period) {
		LocalDate to = LocalDate.of(2026, 12, 24);
		Costs costs = new Costs(money("80"), money("12.40"), money("0.40"), money("0.10"), money("15.34"), money("30"),
				money("12.40"), money("150.64"), money("96"), money("14.20"), money("22.11"), money("132.31"), money("282.95"), 0);
		Totals now = new Totals(5, 3, 2, money("60"), 10, money("4150"), money("1320"), money("2830"), costs, money("2547.05"),
				money("185000"), money("1.53"), money("1.38"), new Shares(money("31.81"), money("3.63"), money("3.19"), money("61.37")));
		Totals earlier = new Totals(4, 2, 2, money("50"), 8, money("3000"), money("1200"), money("1800"), costs, money("1517.05"),
				money("150000"), money("1.20"), money("1.01"), null);
		Audit audit = new Audit(1, TradingMode.LIVE, period.from(to), to, now, 1,
				new Comparison(period.from(period.before(to)), period.before(to), earlier, money("1030"), money("67.89")),
				List.of(new InstrumentResult("NSE:INFY", 3, 2, 1, money("2950"), money("130.15"), money("2819.85")),
						new InstrumentResult("NSE:TCS", 2, 1, 1, money("-120"), money("105"), money("-225"))),
				List.of(new LosingTrade("NSE:TCS", "LONG", "MIS", 10, money("4120"), money("4035"), "STOP", money("-850"))));
		Map<String, Object> sample = model(period, audit);
		sample.putAll(UnsubscribeLinks.EXAMPLE);
		return new EmailTemplateType(period.template(), sample);
	}

	private static BigDecimal money(String amount) {
		return new BigDecimal(amount).setScale(2);
	}
}
