package com.algotrade.marketdata.fyers;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

import com.algotrade.marketdata.broker.BrokerAccess;
import com.algotrade.marketdata.candles.Candle;
import com.algotrade.marketdata.candles.Interval;
import com.algotrade.marketdata.config.MarketDataProperties.Fyers;
import com.algotrade.marketdata.instruments.Instrument;
import com.algotrade.marketdata.port.CandleSource;
import com.algotrade.marketdata.ticks.Numbers;

/** Fyers's historical candles: {@code GET /data/history}. */
class FyersCandles implements CandleSource {

	private static final int MAX_DAILY_DAYS = 366;
	private static final int MAX_INTRADAY_DAYS = 100;

	private final BrokerAccess access;
	private final FyersHttp http;
	private final ZoneId zone;

	FyersCandles(BrokerAccess access, FyersHttp http, ZoneId zone) {
		this.access = access;
		this.http = http;
		this.zone = zone;
	}

	@Override
	public int maxDays(Interval interval) {
		return interval.isDay() ? MAX_DAILY_DAYS : MAX_INTRADAY_DAYS;
	}

	@Override
	public LocalDate earliest(long userId, Interval interval, LocalDate today) {
		Fyers.Plan plan = http.plan(access.session(userId));
		int days = interval.isDay() ? plan.dailyDays() : plan.intradayDays();
		return days <= 0 ? LocalDate.MIN : today.minusDays(days);
	}

	@Override
	public List<Candle> candles(long userId, Instrument instrument, Interval interval, boolean continuous, LocalDateTime from,
			LocalDateTime to) {
		Map<String, Object> query = new LinkedHashMap<>();
		query.put("symbol", instrument.brokerSymbol());
		query.put("resolution", interval.isDay() ? "1D" : Integer.toString(interval.minutes()));
		query.put("date_format", 0); // the range in epoch seconds
		query.put("range_from", from.atZone(zone).toEpochSecond());
		query.put("range_to", to.atZone(zone).toEpochSecond());
		query.put("cont_flag", continuous ? 1 : 0);
		query.put("oi_flag", instrument.hasOpenInterest() ? 1 : 0);
		return parse(access.with(userId, session -> http.data(session, "history", query)).path("candles"));
	}

	/** Rows of time, open, high, low, close, volume and, when asked, open interest. */
	private static List<Candle> parse(JsonNode rows) {
		List<Candle> out = new ArrayList<>(rows.size());
		for (JsonNode row : rows) {
			Long time = Numbers.whole(row.path(0));
			if (time == null) {
				continue;
			}
			Long volume = Numbers.whole(row.path(5));
			out.add(new Candle(time, Numbers.decimal(row.path(1)), Numbers.decimal(row.path(2)), Numbers.decimal(row.path(3)),
					Numbers.decimal(row.path(4)), volume == null ? 0 : volume, Numbers.whole(row.path(6))));
		}
		return out;
	}
}
