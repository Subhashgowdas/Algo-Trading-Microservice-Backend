package com.algotrade.marketdata.stream;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.algotrade.marketdata.broker.Broker;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/** The latest state of named instruments for one user: the stream if live, else the broker's quote API. */
public class QuoteReader {

	public record QuoteList(String broker, List<QuoteView> quotes, List<String> missing) {}

	private final Broker broker;
	private final InstrumentCatalog index;
	private final QuoteSnapshot quotes;

	public QuoteReader(Broker broker, InstrumentCatalog index, QuoteSnapshot quotes) {
		this.broker = broker;
		this.index = index;
		this.quotes = quotes;
	}

	/** {@code names} already normalized; an instrument not on the list, or with no price, is in {@code missing}. */
	public QuoteList read(long userId, List<String> names, Mode mode, Use use) {
		List<Instrument> found = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		var listed = index.ensure(userId).byName();
		for (String n : names) {
			Instrument i = listed.get(n);
			if (i == null) {
				missing.add(n);
			} else {
				found.add(i);
			}
		}
		Map<Long, Tick> ticks = found.isEmpty() ? Map.of() : quotes.read(userId, found, mode, use);
		List<QuoteView> views = new ArrayList<>();
		for (Instrument i : found) {
			Tick t = ticks.get(i.token());
			if (t == null) {
				missing.add(i.instrument());
			} else {
				views.add(QuoteView.of(i, t, quotes.asOf(t)));
			}
		}
		return new QuoteList(broker.code(), views, missing);
	}
}
