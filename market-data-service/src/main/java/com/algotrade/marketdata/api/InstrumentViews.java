package com.algotrade.marketdata.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.instruments.ListState;
import com.algotrade.marketdata.kite.KiteAccess;
import com.algotrade.marketdata.options.ExpirySettlements;

/** What the instrument API answers (order-service reads the same shapes). */
public final class InstrumentViews {

	private InstrumentViews() {}

	/**
	 * One instrument, ready for a plan: {@code instrument} is what the plan names. A plan saves it as it is
	 * when it is made, so its contract can be settled after the list has dropped it.
	 *
	 * @param settlement     a derivative's settlement at expiry, CASH or PHYSICAL; null for shares and indices, or a
	 *                       contract settled on its own terms (MCX)
	 * @param settlementSpot the NSE or BSE instrument whose close it settles on (NSE:NIFTY 50, NSE:INFY); null when
	 *                       none is given (shares, currency and commodity contracts)
	 */
	public record Item(String instrument, String exchange, String symbol, String name, String instrumentType,
			String segment, LocalDate expiry, BigDecimal strike, BigDecimal tickSize, int lotSize, String settlement,
			String settlementSpot) {

		static Item of(Instrument i, ExpirySettlements settlements) {
			var rule = settlements.rule(i);
			return new Item(i.instrument(), i.exchange(), i.symbol(), i.name(), i.type(), i.segment(), i.expiry(),
					plain(i.strike()), plain(i.tickSize()), i.lotSize(),
					rule.map(r -> r.type().name()).orElse(null),
					rule.map(ExpirySettlements.Rule::spot).orElse(null));
		}
	}

	/** The state of the broker's list. @param loadedAt null when it was never loaded */
	public record ListStatus(String brokerCode, Instant loadedAt, int count, boolean fresh, boolean loading,
			String problem) {

		static ListStatus of(ListState state) {
			return new ListStatus(KiteAccess.BROKER, state.loadedAt(), state.count(), state.fresh(), state.loading(),
					state.problem());
		}
	}

	/** The matches, best first, and the state of the list they come from. */
	public record SearchResult(List<Item> items, ListStatus list) {}

	/** One instrument by name (null when the list does not have it), and the state of the list. */
	public record Found(Item item, ListStatus list) {}

	/** 24000.0000 as 24000 and 0.0500 as 0.05, never 2.4E+4. */
	private static BigDecimal plain(BigDecimal value) {
		return value == null ? null : new BigDecimal(value.stripTrailingZeros().toPlainString());
	}
}
