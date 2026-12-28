package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.reports.TradeResults.Results;
import com.algotrade.orderservice.trading.ExitReason;
import com.algotrade.orderservice.trading.TradePlan;

/**
 * One trader's audit of a day or a longer period, on one side (paper or live): how many trades, how many
 * won, on what, what they made, what charges, taxes and losing trades took of it, and how that compares
 * with the period before.
 *
 * @param refusedEntries entries the trading rules refused
 * @param compared       the period before (null: nothing was traded in it, or before it)
 * @param instruments    each instrument traded, the best result first; one bought but not sold yet has
 *                       charges and no trades
 * @param losingTrades   the losing trades, the worst first, at most {@link #MOST_LOSSES}
 */
public record TradeAudit(long userId, TradingMode mode, LocalDate from, LocalDate to, Totals totals, int refusedEntries,
		Comparison compared, List<InstrumentResult> instruments, List<LosingTrade> losingTrades) {

	static final int MOST_LOSSES = 20;

	/**
	 * @param netChange        the net result now, less the one before
	 * @param netChangePercent of the one before; null when that was exactly 0
	 */
	public record Comparison(LocalDate from, LocalDate to, Totals totals, BigDecimal netChange,
			BigDecimal netChangePercent) {}

	public record InstrumentResult(String instrument, int trades, int wins, int losses, BigDecimal grossPnl,
			BigDecimal charges, BigDecimal netPnl) {}

	public record LosingTrade(long planId, String brokerCode, String instrument, Side side, Product product, int quantity,
			BigDecimal entryPrice, BigDecimal exitPrice, ExitReason exitReason, BigDecimal realizedPnl, Instant closedAt) {

		static LosingTrade of(TradePlan p) {
			return new LosingTrade(p.getId(), p.getBrokerCode(), p.getInstrument(), p.getSide(), p.getProduct(),
					p.getQuantity(), p.getEntryFillPrice(), p.getExitPrice(), p.getExitReason(), p.getRealizedPnl(),
					p.getClosedAt());
		}
	}

	static TradeAudit of(long userId, TradingMode mode, LocalDate from, LocalDate to, Results now, int refusedEntries,
			LocalDate beforeFrom, LocalDate beforeTo, Results before) {
		Totals totals = now.totals();
		Comparison compared = null;
		if (before != null && !(before.closed().isEmpty() && before.charged().isEmpty())) {
			Totals then = before.totals();
			BigDecimal change = totals.netPnl().subtract(then.netPnl());
			compared = new Comparison(beforeFrom, beforeTo, then, change, Totals.percent(change, then.netPnl()));
		}
		return new TradeAudit(userId, mode, from, to, totals, refusedEntries, compared, instruments(now),
				now.closed().stream().filter(p -> p.getRealizedPnl() != null && p.getRealizedPnl().signum() < 0)
						.sorted(Comparator.comparing(TradePlan::getRealizedPnl)).limit(MOST_LOSSES).map(LosingTrade::of)
						.toList());
	}

	private static List<InstrumentResult> instruments(Results results) {
		return results.by(TradePlan::getInstrument, c -> c.getInstrument()).entrySet().stream().map(e -> {
			Totals t = e.getValue().totals();
			return new InstrumentResult(e.getKey(), t.trades(), t.wins(), t.losses(), t.grossPnl(), t.costs().total(),
					t.netPnl());
		}).sorted(Comparator.comparing(InstrumentResult::netPnl).reversed()).toList();
	}
}
