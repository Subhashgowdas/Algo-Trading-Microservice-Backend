package com.algotrade.marketdata.instruments;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.algotrade.marketdata.ticks.Numbers;

/**
 * Reads Kite's instrument list ({@code GET /instruments}): a CSV with the header
 * {@code instrument_token,exchange_token,tradingsymbol,name,last_price,expiry,strike,tick_size,lot_size,instrument_type,segment,exchange}.
 * Columns are found by name. Indices are kept (the option chain needs their prices); a row that
 * cannot be read is left out and counted, never guessed at.
 */
final class InstrumentCsv {

	/** Far more than Kite lists (about 100,000): a bigger file is not the list. */
	static final int MAX_ROWS = 500_000;

	private static final Pattern EXCHANGE = Pattern.compile("[A-Z]{2,6}");
	/** Index names have spaces (NIFTY 50); nothing else unusual. */
	private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.\\- ]{1,60}");
	private static final List<String> REQUIRED = List.of("instrument_token", "tradingsymbol", "name", "expiry",
			"strike", "tick_size", "lot_size", "instrument_type", "segment", "exchange");

	record Parsed(List<Instrument> rows, int skipped) {}

	private InstrumentCsv() {}

	/** @throws IllegalArgumentException when the file is not Kite's list */
	static Parsed parse(Reader source) throws IOException {
		BufferedReader in = source instanceof BufferedReader b ? b : new BufferedReader(source, 1 << 16);
		String header = in.readLine();
		if (header == null) {
			throw new IllegalArgumentException("the instrument list is empty");
		}
		Map<String, Integer> column = new HashMap<>();
		List<String> names = fields(header.replace("\uFEFF", ""));
		for (int i = 0; i < names.size(); i++) {
			column.put(names.get(i).trim().toLowerCase(Locale.ROOT), i);
		}
		for (String required : REQUIRED) {
			if (!column.containsKey(required)) {
				throw new IllegalArgumentException("the instrument list has no " + required + " column");
			}
		}
		List<Instrument> rows = new ArrayList<>(120_000);
		int skipped = 0;
		String line;
		while ((line = in.readLine()) != null) {
			if (line.isBlank()) {
				continue;
			}
			if (rows.size() + skipped >= MAX_ROWS) {
				throw new IllegalArgumentException("the instrument list has more than " + MAX_ROWS + " rows");
			}
			Instrument row = row(fields(line), column);
			if (row == null) {
				skipped++;
			} else {
				rows.add(row);
			}
		}
		return new Parsed(rows, skipped);
	}

	private static Instrument row(List<String> f, Map<String, Integer> column) {
		try {
			String exchange = get(f, column, "exchange").toUpperCase(Locale.ROOT);
			String symbol = get(f, column, "tradingsymbol").toUpperCase(Locale.ROOT);
			String segment = get(f, column, "segment").toUpperCase(Locale.ROOT);
			if (!EXCHANGE.matcher(exchange).matches() || !SYMBOL.matcher(symbol).matches() || segment.length() > 20) {
				return null;
			}
			String type = get(f, column, "instrument_type").toUpperCase(Locale.ROOT);
			String tickText = get(f, column, "tick_size");
			BigDecimal tick = tickText.isEmpty() ? BigDecimal.ZERO : new BigDecimal(tickText);
			String lotText = get(f, column, "lot_size");
			int lot = lotText.isEmpty() ? 0 : Integer.parseInt(lotText);
			boolean index = Instrument.INDEX_SEGMENT.equals(segment);
			if (type.isEmpty() || type.length() > 10 || (!index && (tick.signum() <= 0 || lot <= 0))) {
				return null;
			}
			String name = get(f, column, "name");
			String expiry = get(f, column, "expiry");
			String strike = get(f, column, "strike");
			BigDecimal strikeValue = strike.isEmpty() ? null : new BigDecimal(strike);
			long token = Long.parseLong(get(f, column, "instrument_token"));
			if (token <= 0) {
				return null;
			}
			return new Instrument(token, exchange, symbol,
					name.isEmpty() ? null : name.toUpperCase(Locale.ROOT), type, segment,
					expiry.isEmpty() ? null : LocalDate.parse(expiry),
					strikeValue == null || strikeValue.signum() == 0 ? null : Numbers.plain(strikeValue),
					Numbers.plain(tick), lot);
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static String get(List<String> fields, Map<String, Integer> column, String name) {
		int i = column.get(name);
		return i < fields.size() ? fields.get(i).trim() : "";
	}

	/** One CSV line: commas split, double quotes group, "" inside quotes is one quote. */
	static List<String> fields(String line) {
		List<String> out = new ArrayList<>(12);
		StringBuilder field = new StringBuilder();
		boolean quoted = false;
		for (int i = 0; i < line.length(); i++) {
			char c = line.charAt(i);
			if (quoted) {
				if (c == '"' && i + 1 < line.length() && line.charAt(i + 1) == '"') {
					field.append('"');
					i++;
				} else if (c == '"') {
					quoted = false;
				} else {
					field.append(c);
				}
			} else if (c == '"') {
				quoted = true;
			} else if (c == ',') {
				out.add(field.toString());
				field.setLength(0);
			} else {
				field.append(c);
			}
		}
		out.add(field.toString());
		return out;
	}
}
