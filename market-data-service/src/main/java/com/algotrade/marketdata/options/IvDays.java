package com.algotrade.marketdata.options;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

import com.algotrade.marketdata.broker.Broker;

/**
 * The at-the-money volatility of each underlying's near-month options on each day ({@code option_iv_days}, the day's
 * last reading). The broker has no history of it, so it is kept from the day it is first seen.
 */
public class IvDays {

	/** A percentile of fewer days than this says little. */
	static final int ENOUGH_DAYS = 30;
	/** A year of trading days is what "high" and "low" are judged against. */
	private static final int LOOK_BACK_DAYS = 365;

	private final Broker broker;
	private final JdbcTemplate jdbc;

	public IvDays(Broker broker, JdbcTemplate jdbc) {
		this.broker = broker;
		this.jdbc = jdbc;
	}

	/** @param volatilities in percent, by underlying */
	public void save(LocalDate day, Map<String, Double> volatilities) {
		List<Map.Entry<String, Double>> rows = List.copyOf(volatilities.entrySet());
		jdbc.batchUpdate("""
				INSERT INTO option_iv_days (broker_code, underlying, day, atm_iv) VALUES (?, ?, ?, ?)
				ON CONFLICT (broker_code, underlying, day) DO UPDATE SET atm_iv = EXCLUDED.atm_iv
				""", rows, 500, (ps, row) -> {
			ps.setString(1, broker.code());
			ps.setString(2, row.getKey());
			ps.setDate(3, Date.valueOf(day));
			ps.setDouble(4, row.getValue());
		});
	}

	/** Of the year before {@code day}, by underlying. */
	public Map<String, Collection<Double>> before(LocalDate day) {
		Map<String, Collection<Double>> out = new HashMap<>();
		jdbc.query("SELECT underlying, atm_iv FROM option_iv_days WHERE broker_code = ? AND day >= ? AND day < ?", rs -> {
			out.computeIfAbsent(rs.getString(1), u -> new ArrayList<>()).add(rs.getDouble(2));
		}, broker.code(), Date.valueOf(day.minusDays(LOOK_BACK_DAYS)), Date.valueOf(day));
		return out;
	}

	/** The share of {@code past} below {@code iv}, in percent; null while there are too few days. */
	static Integer percentile(Double iv, Collection<Double> past) {
		if (iv == null || past.size() < ENOUGH_DAYS) {
			return null;
		}
		long lower = past.stream().filter(p -> p < iv).count();
		return (int) Math.round(lower * 100.0 / past.size());
	}
}
