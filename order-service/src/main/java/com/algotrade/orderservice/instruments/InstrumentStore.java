package com.algotrade.orderservice.instruments;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.broker.ListedInstrument;
import com.algotrade.orderservice.instruments.InstrumentDtos.InstrumentView;

/**
 * The {@code instruments} and {@code instrument_lists} tables, in plain SQL: a list is about
 * 100,000 rows, replaced whole once a day, which JPA would do one row at a time.
 */
@Repository
public class InstrumentStore {

	/** Rows per INSERT: 12 values each stays far below PostgreSQL's 32,767 parameters. */
	private static final int CHUNK = 1000;
	private static final String COLUMNS = "broker_code, exchange, tradingsymbol, name, instrument_type, segment, "
			+ "expiry, strike, tick_size, lot_size, broker_token, search_text";

	/** The SQL type of each inserted column, so a null needs no lookup in the database. */
	private static final int[] TYPES = { Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR,
			Types.VARCHAR, Types.DATE, Types.NUMERIC, Types.NUMERIC, Types.INTEGER, Types.BIGINT, Types.VARCHAR };

	/** When and how big a broker's list was loaded. */
	public record Loaded(Instant at, int count) {}

	/** What a search asks for: every word must appear in the symbol or the name. */
	public record Query(String brokerCode, String exchange, List<String> words, LocalDate today, int limit) {}

	private final JdbcTemplate jdbc;

	public InstrumentStore(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Replaces the broker's whole list in one transaction: a search sees the old list or the new one. */
	@Transactional
	public void replace(String brokerCode, List<ListedInstrument> rows, long loadedBy, Instant at) {
		jdbc.update("DELETE FROM instruments WHERE broker_code = ?", brokerCode);
		String one = "(" + "?,".repeat(11) + "?)";
		for (int from = 0; from < rows.size(); from += CHUNK) {
			List<ListedInstrument> chunk = rows.subList(from, Math.min(rows.size(), from + CHUNK));
			String sql = "INSERT INTO instruments (" + COLUMNS + ") VALUES "
					+ String.join(",", java.util.Collections.nCopies(chunk.size(), one))
					+ " ON CONFLICT DO NOTHING"; // a symbol listed twice: the first one stays
			List<Object> args = new ArrayList<>(chunk.size() * 12);
			int[] types = new int[chunk.size() * TYPES.length];
			for (int i = 0; i < chunk.size(); i++) {
				System.arraycopy(TYPES, 0, types, i * TYPES.length, TYPES.length);
			}
			for (ListedInstrument r : chunk) {
				args.add(brokerCode);
				args.add(r.exchange());
				args.add(r.symbol());
				args.add(r.name());
				args.add(r.instrumentType());
				args.add(r.segment());
				args.add(r.expiry() == null ? null : Date.valueOf(r.expiry()));
				args.add(r.strike());
				args.add(r.tickSize());
				args.add(r.lotSize());
				args.add(r.brokerToken());
				args.add(searchText(r));
			}
			jdbc.update(sql, args.toArray(), types);
		}
		Integer count = jdbc.queryForObject("SELECT count(*) FROM instruments WHERE broker_code = ?", Integer.class,
				brokerCode);
		jdbc.update("""
				INSERT INTO instrument_lists (broker_code, loaded_at, row_count, loaded_by) VALUES (?, ?, ?, ?)
				ON CONFLICT (broker_code) DO UPDATE
				SET loaded_at = EXCLUDED.loaded_at, row_count = EXCLUDED.row_count, loaded_by = EXCLUDED.loaded_by
				""", brokerCode, Timestamp.from(at), count, loadedBy);
	}

	@Transactional(readOnly = true)
	public Optional<Loaded> loaded(String brokerCode) {
		return jdbc.query("SELECT loaded_at, row_count FROM instrument_lists WHERE broker_code = ?",
				(rs, i) -> new Loaded(rs.getTimestamp(1).toInstant(), rs.getInt(2)), brokerCode).stream().findFirst();
	}

	/**
	 * Best first: the exact symbol, then stocks (EQ), then symbols that start with the first word,
	 * NSE before other exchanges, the nearest expiry, the shortest symbol. Expired contracts never show.
	 */
	@Transactional(readOnly = true)
	public List<InstrumentView> search(Query q) {
		StringBuilder sql = new StringBuilder("SELECT exchange, tradingsymbol, name, instrument_type, segment, expiry, "
				+ "strike, tick_size, lot_size FROM instruments WHERE broker_code = ? AND (expiry IS NULL OR expiry >= ?)");
		List<Object> args = new ArrayList<>();
		args.add(q.brokerCode());
		args.add(Date.valueOf(q.today()));
		if (q.exchange() != null) {
			sql.append(" AND exchange = ?");
			args.add(q.exchange());
		}
		for (String word : q.words()) {
			sql.append(" AND search_text LIKE ? ESCAPE '\\'"); // uses the trigram index
			args.add("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
		}
		String first = q.words().getFirst();
		sql.append(" ORDER BY (tradingsymbol = ?) DESC, (instrument_type = 'EQ') DESC, starts_with(tradingsymbol, ?) DESC,"
				+ " (exchange = 'NSE') DESC, expiry NULLS FIRST, length(tradingsymbol), tradingsymbol LIMIT ?");
		args.add(first);
		args.add(first);
		args.add(q.limit());
		return jdbc.query(sql.toString(), (rs, i) -> view(rs), args.toArray());
	}

	/** One instrument by its exact exchange and symbol, expired or not. */
	@Transactional(readOnly = true)
	public Optional<InstrumentView> find(String brokerCode, String exchange, String symbol) {
		return jdbc.query("SELECT exchange, tradingsymbol, name, instrument_type, segment, expiry, strike, tick_size,"
				+ " lot_size FROM instruments WHERE broker_code = ? AND exchange = ? AND tradingsymbol = ?",
				(rs, i) -> view(rs), brokerCode, exchange, symbol).stream().findFirst();
	}

	private static InstrumentView view(ResultSet rs) throws SQLException {
		Date expiry = rs.getDate("expiry");
		String exchange = rs.getString("exchange");
		String symbol = rs.getString("tradingsymbol");
		return new InstrumentView(exchange + ":" + symbol, exchange, symbol, rs.getString("name"),
				rs.getString("instrument_type"), rs.getString("segment"), expiry == null ? null : expiry.toLocalDate(),
				plain(rs.getBigDecimal("strike")), plain(rs.getBigDecimal("tick_size")), rs.getInt("lot_size"));
	}

	/** 24000.0000 as 24000 and 0.0500 as 0.05, never 2.4E+4. */
	private static java.math.BigDecimal plain(java.math.BigDecimal value) {
		return value == null ? null : new java.math.BigDecimal(value.stripTrailingZeros().toPlainString());
	}

	static String searchText(ListedInstrument r) {
		String text = r.name() == null ? r.symbol() : r.symbol() + " " + r.name().toUpperCase(Locale.ROOT);
		return text.length() <= 250 ? text : text.substring(0, 250);
	}
}
