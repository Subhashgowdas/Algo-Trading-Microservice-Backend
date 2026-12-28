package com.algotrade.marketdata.kite;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.broker.RequestBudget;
import com.algotrade.marketdata.broker.RequestBudget.Limits;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.CandleSource;
import com.algotrade.marketdata.ticks.Numbers;

/** Kite's historical candles (kite.trade/docs/connect/v3/historical). */
public class KiteCandles implements CandleSource {

	private static final DateTimeFormatter KITE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ");
	private static final DateTimeFormatter REQUEST_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private final BrokerAccess access;
	private final KiteHttp http;
	private final RequestBudget budget;
	private final Limits limits;

	public KiteCandles(BrokerAccess access, KiteHttp http, RequestBudget budget, Limits limits) {
		this.access = access;
		this.http = http;
		this.budget = budget;
		this.limits = limits;
	}

	@Override
	public int maxDays(Interval interval) {
		return switch (interval) {
			case MINUTE -> 60;
			case THREE_MINUTE, FIVE_MINUTE, TEN_MINUTE -> 100;
			case FIFTEEN_MINUTE, THIRTY_MINUTE -> 200;
			case SIXTY_MINUTE -> 400;
			case DAY -> 2000;
		};
	}

	@Override
	public List<Candle> candles(long userId, Instrument instrument, Interval interval, boolean continuous,
			LocalDateTime from, LocalDateTime to) {
		JsonNode data = access.with(userId, session -> {
			budget.acquire(session.apiKey(), limits);
			return http.historical(session, instrument.token(), interval.wire(), REQUEST_TIME.format(from),
					REQUEST_TIME.format(to), continuous, instrument.hasOpenInterest());
		});
		return parse(data.path("candles"));
	}

	static List<Candle> parse(JsonNode rows) {
		List<Candle> out = new ArrayList<>();
		if (rows == null || !rows.isArray()) {
			return out;
		}
		for (JsonNode row : rows) {
			if (!row.isArray() || row.size() < 6) {
				continue;
			}
			try {
				long time = OffsetDateTime.parse(row.get(0).asString(), KITE_TIME).toEpochSecond();
				Long oi = row.size() > 6 ? Numbers.whole(row.get(6)) : null;
				Long volume = Numbers.whole(row.get(5));
				out.add(new Candle(time, Numbers.decimal(row.get(1)), Numbers.decimal(row.get(2)), Numbers.decimal(row.get(3)),
						Numbers.decimal(row.get(4)), volume == null ? 0 : volume, oi));
			} catch (RuntimeException e) {
				// a row that cannot be read is left out
			}
		}
		return out;
	}
}
