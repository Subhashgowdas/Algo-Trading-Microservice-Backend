package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import com.algotrade.orderservice.broker.model.Product;
import com.algotrade.orderservice.discipline.Side;
import com.algotrade.orderservice.trading.ExitReason;
import com.algotrade.orderservice.trading.TradePlan;

/**
 * The trades of an account closed between two days, both included, and what they come to under each head of
 * income tax.
 *
 * @param trades in the order they closed
 * @param tax    only the heads that had a trade
 */
public record TradeReport(LocalDate from, LocalDate to, String brokerCode, List<ClosedTrade> trades, List<TaxLine> tax) {

	/** @param charges null when a fill's are not recorded; {@code netPnl} then too */
	public record ClosedTrade(long planId, String instrument, Side side, Product product, int quantity,
			BigDecimal entryPrice, Instant openedAt, BigDecimal exitPrice, Instant closedAt, ExitReason exitReason,
			BigDecimal grossPnl, BigDecimal charges, BigDecimal netPnl, TaxClass taxClass) {

		static ClosedTrade of(TradePlan p, ZoneId zone) {
			return new ClosedTrade(p.getId(), p.getInstrument(), p.getSide(), p.getProduct(), p.getQuantity(),
					p.getEntryFillPrice(), p.getEntryFilledAt(), p.getExitPrice(), p.getClosedAt(), p.getExitReason(),
					p.getRealizedPnl(), p.getCharges(), p.getNetPnl(), TaxClass.of(p, zone));
		}
	}

	/**
	 * @param profits     of the winning trades, before charges
	 * @param losses      of the losing ones, as a positive figure
	 * @param turnover    profits and losses added up: how turnover is counted for a tax audit of intraday and F&O
	 * @param charges     those recorded
	 * @param notRecorded trades whose charges are not known
	 */
	public record TaxLine(TaxClass taxClass, int trades, BigDecimal profits, BigDecimal losses, BigDecimal grossPnl,
			BigDecimal turnover, BigDecimal charges, int notRecorded) {

		static TaxLine of(TaxClass taxClass, List<ClosedTrade> trades) {
			BigDecimal profits = sum(trades, t -> t.grossPnl() == null ? null : t.grossPnl().max(BigDecimal.ZERO));
			BigDecimal losses = sum(trades, t -> t.grossPnl() == null ? null : t.grossPnl().min(BigDecimal.ZERO).negate());
			return new TaxLine(taxClass, trades.size(), profits, losses, profits.subtract(losses), profits.add(losses),
					sum(trades, ClosedTrade::charges), (int) trades.stream().filter(t -> t.charges() == null).count());
		}

		private static BigDecimal sum(List<ClosedTrade> trades, Function<ClosedTrade, BigDecimal> amount) {
			return trades.stream().map(amount).filter(Objects::nonNull).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
		}
	}

	static TradeReport of(DayRange days, String brokerCode, List<ClosedTrade> trades) {
		return new TradeReport(days.from(), days.to(), brokerCode, trades, Arrays.stream(TaxClass.values())
				.map(head -> TaxLine.of(head, trades.stream().filter(t -> t.taxClass() == head).toList()))
				.filter(line -> line.trades() > 0).toList());
	}
}
