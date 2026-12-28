package com.algotrade.marketdata.market;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.algotrade.marketdata.broker.MarketDataException;
import com.algotrade.marketdata.candles.DailyFigures;
import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.InstrumentCatalog;
import com.algotrade.marketdata.port.QuoteSnapshot;
import com.algotrade.marketdata.port.QuoteSnapshot.Use;
import com.algotrade.marketdata.reference.ReferenceIndex;
import com.algotrade.marketdata.reference.ReferenceLists.Group;
import com.algotrade.marketdata.ticks.Mode;
import com.algotrade.marketdata.ticks.Tick;

/**
 * The shares of an index side by side: price, day's change, volume against its average, and the year's high and
 * low. Gainers, losers, volume shockers and the sector heatmap are all orderings of it. One quote request of the
 * broker; the answer is kept for {@code scan-for} and is the same for every user.
 */
public class MarketScan {

	private static final String EXCHANGE = "NSE:";

	/**
	 * @param value         traded today, in rupees; null while the average price is not known
	 * @param averageVolume a day, over the last days; null until it is read, as are the year's high and low
	 * @param yearHigh      the highest price of the year, today included
	 */
	public record Row(String instrument, String symbol, String name, String sector, BigDecimal price, BigDecimal change,
			BigDecimal changePercent, Long volume, BigDecimal value, Long averageVolume, BigDecimal yearHigh, BigDecimal yearLow) {}

	public record GroupView(String code, String name, int size) {}

	/** @param group the one shown. @param groups the ones there are. @param complete every share's daily figures are known */
	public record View(Instant at, String group, List<GroupView> groups, boolean complete, List<Row> rows) {}

	private final InstrumentCatalog index;
	private final ReferenceIndex reference;
	private final QuoteSnapshot quotes;
	private final DailyFigures<YearFigures> figures;
	private final MarketDataProperties.Market settings;
	private final Clock clock;
	private final Map<String, View> kept = new HashMap<>();

	public MarketScan(InstrumentCatalog index, ReferenceIndex reference, QuoteSnapshot quotes, DailyFigures<YearFigures> figures,
			MarketDataProperties.Market settings, Clock clock) {
		this.index = index;
		this.reference = reference;
		this.quotes = quotes;
		this.figures = figures;
		this.settings = settings;
		this.clock = clock;
	}

	/**
	 * The scan of a ready-made list, read with the user's login unless a recent one is there; others asking
	 * meanwhile wait for the same.
	 *
	 * @param code null: the list of the settings
	 */
	public synchronized View view(long userId, String code) {
		List<Group> groups = reference.current().groups();
		if (groups.isEmpty()) {
			throw new MarketDataException(MarketDataException.Reason.UNAVAILABLE, "NSE's index lists are being loaded. Try again in a moment.");
		}
		String wanted = code == null || code.isBlank() ? settings.group() : code;
		Group group = groups.stream().filter(g -> g.code().equals(wanted)).findFirst()
				.orElseThrow(() -> MarketDataException.notFound("There is no list " + wanted + "."));
		Instant now = clock.instant();
		View last = kept.get(wanted);
		if (last == null || now.isAfter(last.at().plus(settings.scanFor()))) {
			last = read(userId, group, groups, now);
			kept.put(wanted, last);
		}
		return last;
	}

	private View read(long userId, Group group, List<Group> groups, Instant now) {
		Map<String, Instrument> listed = index.ensure(userId).byName();
		List<Instrument> shares = group.symbols().stream().map(s -> listed.get(EXCHANGE + s)).filter(Objects::nonNull).toList();
		Map<Long, Tick> prices = quotes.read(userId, shares, Mode.QUOTE, Use.ONCE);
		Map<String, YearFigures> year = figures.of(userId, shares.stream().map(Instrument::instrument).toList());
		Map<String, String> sectors = reference.current().sectors();
		List<Row> rows = shares.stream().filter(s -> prices.containsKey(s.token()) && prices.get(s.token()).lastPrice() != null)
				.map(s -> row(s, sectors.get(s.symbol()), prices.get(s.token()), year.get(s.instrument()))).toList();
		return new View(now, group.code(), groups.stream().map(g -> new GroupView(g.code(), g.name(), g.symbols().size())).toList(),
				year.size() == shares.size(), rows);
	}

	private static Row row(Instrument share, String sector, Tick tick, YearFigures year) {
		BigDecimal price = tick.lastPrice();
		BigDecimal change = tick.close() == null || tick.close().signum() <= 0 ? null : price.subtract(tick.close());
		BigDecimal percent = change == null ? null
				: change.multiply(BigDecimal.valueOf(100)).divide(tick.close(), 2, RoundingMode.HALF_UP);
		BigDecimal value = tick.volume() == null || tick.averagePrice() == null ? null
				: tick.averagePrice().multiply(BigDecimal.valueOf(tick.volume())).setScale(0, RoundingMode.HALF_UP);
		return new Row(share.instrument(), share.symbol(), share.name(), sector, price, change, percent, tick.volume(), value,
				year == null ? null : year.averageVolume(), year == null ? null : year.high().max(or(tick.high(), price)),
				year == null ? null : year.low().min(or(tick.low(), price)));
	}

	/** Brokers give 0 for the day's high and low before the first trade. */
	private static BigDecimal or(BigDecimal value, BigDecimal otherwise) {
		return value == null || value.signum() <= 0 ? otherwise : value;
	}
}
