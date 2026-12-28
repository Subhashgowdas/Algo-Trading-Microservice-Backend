package com.algotrade.marketdata.candles;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.marketdata.config.MarketDataProperties;
import com.algotrade.marketdata.ticks.Numbers;

/**
 * The {@code candles} and {@code candle_days} tables, in plain SQL: closed days' candles, each fetched from
 * the broker once. A weekday the broker had nothing for is asked again now and then in the days after (a holiday
 * stays empty; a day the broker was late with is filled).
 */
public class CandleStore {

	/** The zone a candle's day is counted in. */
	private final ZoneId zone;
	private final JdbcTemplate jdbc;
	private final MarketDataProperties.History settings;
	private final Clock clock;

	public CandleStore(JdbcTemplate jdbc, MarketDataProperties.History settings, Clock clock) {
		this.jdbc = jdbc;
		this.zone = clock.getZone();
		this.settings = settings;
		this.clock = clock;
	}

	/** The days in [from, to] already fetched. */
	@Transactional(readOnly = true)
	public Set<LocalDate> cachedDays(String broker, String instrument, Interval interval, boolean continuous,
			LocalDate from, LocalDate to) {
		return new HashSet<>(jdbc.query("""
				SELECT day FROM candle_days
				WHERE broker_code = ? AND instrument = ? AND candle_interval = ? AND continuous = ? AND day BETWEEN ? AND ?
				  AND NOT (candle_count = 0 AND EXTRACT(ISODOW FROM day) < 6
				           AND fetched_at < day + ? * INTERVAL '1 day' AND fetched_at < ?)
				""", (rs, i) -> rs.getDate(1).toLocalDate(), broker, instrument, interval.wire(), continuous,
				Date.valueOf(from), Date.valueOf(to), settings.askAgainFor().toDays(),
				Timestamp.from(clock.instant().minus(settings.askAgainEvery()))));
	}

	/** Stores a fetch: its candles, and every day it covered (so none is asked again). */
	@Transactional
	public void save(String broker, String instrument, long token, Interval interval, boolean continuous,
			List<Candle> candles, LocalDate firstDay, LocalDate lastDay, Instant at) {
		jdbc.batchUpdate("""
				INSERT INTO candles (broker_code, instrument, candle_interval, continuous, at, open, high, low, close, volume, oi)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				ON CONFLICT (broker_code, instrument, candle_interval, continuous, at) DO UPDATE
				SET open = EXCLUDED.open, high = EXCLUDED.high, low = EXCLUDED.low, close = EXCLUDED.close,
				    volume = EXCLUDED.volume, oi = EXCLUDED.oi
				""", candles, 500, (ps, c) -> {
			ps.setString(1, broker);
			ps.setString(2, instrument);
			ps.setString(3, interval.wire());
			ps.setBoolean(4, continuous);
			ps.setTimestamp(5, Timestamp.from(Instant.ofEpochSecond(c.time())));
			ps.setBigDecimal(6, c.open());
			ps.setBigDecimal(7, c.high());
			ps.setBigDecimal(8, c.low());
			ps.setBigDecimal(9, c.close());
			ps.setLong(10, c.volume());
			if (c.oi() == null) {
				ps.setNull(11, java.sql.Types.BIGINT);
			} else {
				ps.setLong(11, c.oi());
			}
		});
		Map<LocalDate, Integer> perDay = new HashMap<>();
		for (Candle c : candles) {
			perDay.merge(LocalDate.ofInstant(Instant.ofEpochSecond(c.time()), zone), 1, Integer::sum);
		}
		List<LocalDate> days = firstDay.datesUntil(lastDay.plusDays(1)).toList();
		jdbc.batchUpdate("""
				INSERT INTO candle_days (broker_code, instrument, candle_interval, continuous, day, instrument_token, candle_count, fetched_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?)
				ON CONFLICT (broker_code, instrument, candle_interval, continuous, day) DO UPDATE
				SET instrument_token = EXCLUDED.instrument_token, candle_count = EXCLUDED.candle_count, fetched_at = EXCLUDED.fetched_at
				""", days, 500, (ps, d) -> {
			ps.setString(1, broker);
			ps.setString(2, instrument);
			ps.setString(3, interval.wire());
			ps.setBoolean(4, continuous);
			ps.setDate(5, Date.valueOf(d));
			ps.setLong(6, token);
			ps.setInt(7, perDay.getOrDefault(d, 0));
			ps.setTimestamp(8, Timestamp.from(at));
		});
	}

	/** Stored candles starting in [from, to), oldest first. */
	@Transactional(readOnly = true)
	public List<Candle> read(String broker, String instrument, Interval interval, boolean continuous, Instant from,
			Instant to) {
		return jdbc.query("""
				SELECT at, open, high, low, close, volume, oi FROM candles
				WHERE broker_code = ? AND instrument = ? AND candle_interval = ? AND continuous = ? AND at >= ? AND at < ?
				ORDER BY at
				""", (rs, i) -> {
			long oi = rs.getLong(7);
			Long oiValue = rs.wasNull() ? null : oi;
			return new Candle(rs.getTimestamp(1).toInstant().getEpochSecond(), Numbers.plain(rs.getBigDecimal(2)),
					Numbers.plain(rs.getBigDecimal(3)), Numbers.plain(rs.getBigDecimal(4)), Numbers.plain(rs.getBigDecimal(5)),
					rs.getLong(6), oiValue);
		}, broker, instrument, interval.wire(), continuous, Timestamp.from(from), Timestamp.from(to));
	}
}
