package com.algotrade.orderservice.reports;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import com.algotrade.orderservice.charges.Charged;
import com.algotrade.orderservice.charges.ChargesCalculator.Breakdown;
import com.algotrade.orderservice.charges.FillCharge;
import com.algotrade.orderservice.trading.TradePlan;

/**
 * Results added up: trades closed, what they made before and after charges and taxes, and the shares of
 * each. Percentages have two decimals; one that would divide by nothing is null.
 *
 * @param successPercent      winning trades of all trades closed
 * @param won                 what the winning trades made
 * @param lost                what the losing trades lost, as a positive figure
 * @param grossPnl            won less lost: the result before charges and taxes
 * @param netPnl              the result after them; when some are not recorded, only the known ones are taken off
 * @param invested            what the closed positions were worth at their entry
 * @param returnBeforePercent grossPnl of invested
 * @param returnAfterPercent  netPnl of invested
 * @param ofWinnings          where the winnings went; null without a winning trade
 */
public record Totals(int trades, int wins, int losses, BigDecimal successPercent, int fills, BigDecimal won,
		BigDecimal lost, BigDecimal grossPnl, Costs costs, BigDecimal netPnl, BigDecimal invested,
		BigDecimal returnBeforePercent, BigDecimal returnAfterPercent, Shares ofWinnings) {

	/**
	 * @param pledge      pledging and unpledging shares bought with MTF
	 * @param interest    MTF interest
	 * @param fees        what the broker, exchange and depository keep: brokerage, exchange and SEBI fees, IPFT, DP,
	 *                    pledge charges and MTF interest
	 * @param taxes       what goes to the government: STT or CTT, stamp duty, GST
	 * @param notRecorded fills and settlements whose charges are not known (not in the figures)
	 */
	public record Costs(BigDecimal brokerage, BigDecimal exchangeFee, BigDecimal sebiFee, BigDecimal ipft,
			BigDecimal dpCharge, BigDecimal pledge, BigDecimal interest, BigDecimal fees, BigDecimal stt,
			BigDecimal stampDuty, BigDecimal gst, BigDecimal taxes, BigDecimal total, int notRecorded) {

		static Costs of(List<? extends Charged> charged) {
			List<? extends Charged> known = charged.stream().filter(c -> c.getTotal() != null).toList();
			List<Breakdown> items = known.stream().map(Charged::breakdown).toList();
			Function<Function<Breakdown, BigDecimal>, BigDecimal> sum = item -> Totals.sum(items.stream().map(item).toList());
			BigDecimal brokerage = sum.apply(Breakdown::brokerage);
			BigDecimal exchange = sum.apply(Breakdown::exchange);
			BigDecimal sebi = sum.apply(Breakdown::sebi);
			BigDecimal ipft = sum.apply(Breakdown::ipft);
			BigDecimal dp = sum.apply(Breakdown::dp);
			BigDecimal pledge = Totals.sum(known.stream().map(Charged::getPledge).toList());
			BigDecimal interest = Totals.sum(known.stream().map(Charged::getInterest).toList());
			BigDecimal stt = sum.apply(Breakdown::stt);
			BigDecimal stamp = sum.apply(Breakdown::stamp);
			BigDecimal gst = sum.apply(Breakdown::gst);
			BigDecimal fees = Totals.sum(List.of(brokerage, exchange, sebi, ipft, dp, pledge, interest));
			return new Costs(brokerage, exchange, sebi, ipft, dp, pledge, interest, fees, stt, stamp, gst,
					stt.add(stamp).add(gst), sum.apply(Breakdown::total), charged.size() - known.size());
		}

		/** The total, or null when part of it is not known. */
		BigDecimal complete() {
			return notRecorded == 0 ? total : null;
		}
	}

	/** Of every 100 the winning trades made: lost on losing trades, paid in fees, paid in taxes, and kept. */
	public record Shares(BigDecimal lossesPercent, BigDecimal feesPercent, BigDecimal taxesPercent,
			BigDecimal keptPercent) {}

	static Totals of(List<TradePlan> closed, List<? extends Charged> charged) {
		List<BigDecimal> results = closed.stream().map(TradePlan::getRealizedPnl).filter(Objects::nonNull).toList();
		List<BigDecimal> wins = results.stream().filter(r -> r.signum() > 0).toList();
		List<BigDecimal> losses = results.stream().filter(r -> r.signum() < 0).toList();
		BigDecimal won = sum(wins);
		BigDecimal lost = sum(losses).negate();
		BigDecimal gross = won.subtract(lost);
		Costs costs = Costs.of(charged);
		BigDecimal net = gross.subtract(costs.total());
		BigDecimal invested = sum(closed.stream().map(Totals::entryValue).toList());
		return new Totals(closed.size(), wins.size(), losses.size(),
				percent(BigDecimal.valueOf(wins.size()), BigDecimal.valueOf(closed.size())),
				(int) charged.stream().filter(FillCharge.class::isInstance).count(), won, lost, gross, costs, net, invested,
				percent(gross, invested), percent(net, invested),
				won.signum() == 0 ? null : new Shares(percent(lost, won), percent(costs.fees(), won),
						percent(costs.taxes(), won), percent(net, won)));
	}

	static BigDecimal entryValue(TradePlan plan) {
		return plan.getEntryFillPrice() == null ? BigDecimal.ZERO : plan.getEntryFillPrice()
				.multiply(BigDecimal.valueOf(plan.getQuantity())).multiply(plan.units()).setScale(2, RoundingMode.HALF_UP);
	}

	/** {@code part} as a percentage of {@code whole}'s size; null when there is no whole. */
	static BigDecimal percent(BigDecimal part, BigDecimal whole) {
		return whole.signum() == 0 ? null
				: part.multiply(BigDecimal.valueOf(100)).divide(whole.abs(), 2, RoundingMode.HALF_UP);
	}

	private static BigDecimal sum(List<BigDecimal> amounts) {
		return amounts.stream().reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
	}
}
