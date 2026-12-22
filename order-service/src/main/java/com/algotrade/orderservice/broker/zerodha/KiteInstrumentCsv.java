package com.algotrade.orderservice.broker.zerodha;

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

import com.algotrade.orderservice.broker.ListedInstrument;

/**
 * Reads Kite's instrument list ({@code GET /instruments}): a CSV with the header
 * {@code instrument_token,exchange_token,tradingsymbol,name,last_price,expiry,strike,tick_size,lot_size,instrument_type,segment,exchange}.
 * Columns are found by name, so a reordered or extended file still reads.
 * <p>
 * Left out: indices (segment INDICES: not tradable) and any symbol our instrument names cannot
 * hold (see {@code Instruments}); they are counted in {@link Parsed#skipped()}.
 */
final class KiteInstrumentCsv {

	/** Far more than Kite lists (about 100,000): a bigger file is not the list. */
	static final int MAX_ROWS = 500_000;

	private static final Pattern EXCHANGE = Pattern.compile("[A-Z]{2,6}");
	private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9&_.\\-]{1,40}");
	private static final List<String> REQUIRED = List.of("instrument_token", "tradingsymbol", "name", "expiry",
			"strike", "tick_size", "lot_size", "instrument_type", "segment", "exchange");

	record Parsed(List<ListedInstrument> rows, int skipped) {}

	private KiteInstrumentCsv() {}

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

		List<ListedInstrument> rows = new ArrayList<>(120_000);
		int skipped = 0;
		String line;
		while ((line = in.readLine()) != null) {
			if (line.isBlank()) {
				continue;
			}
			if (rows.size() + skipped >= MAX_ROWS) {
				throw new IllegalArgumentException("the instrument list has more than " + MAX_ROWS + " rows");
			}
			ListedInstrument row = row(fields(line), column);
			if (row == null) {
				skipped++;
			} else {
				rows.add(row);
			}
		}
		return new Parsed(rows, skipped);
	}

	private static ListedInstrument row(List<String> f, Map<String, Integer> column) {
		try {
			String exchange = get(f, column, "exchange").toUpperCase(Locale.ROOT);
			String symbol = get(f, column, "tradingsymbol").toUpperCase(Locale.ROOT);
			String segment = get(f, column, "segment").toUpperCase(Locale.ROOT);
			if ("INDICES".equals(segment) || !EXCHANGE.matcher(exchange).matches()
					|| !SYMBOL.matcher(symbol).matches()) {
				return null;
			}
			String type = get(f, column, "instrument_type").toUpperCase(Locale.ROOT);
			BigDecimal tick = new BigDecimal(get(f, column, "tick_size"));
			int lot = Integer.parseInt(get(f, column, "lot_size"));
			if (type.isEmpty() || type.length() > 10 || segment.length() > 20 || tick.signum() <= 0 || lot <= 0) {
				return null;
			}
			String name = get(f, column, "name");
			String expiry = get(f, column, "expiry");
			String strike = get(f, column, "strike");
			BigDecimal strikeValue = strike.isEmpty() ? null : new BigDecimal(strike);
			return new ListedInstrument(exchange, symbol, name.isEmpty() ? null : shorten(name, 200), type, segment,
					expiry.isEmpty() ? null : LocalDate.parse(expiry),
					strikeValue == null || strikeValue.signum() == 0 ? null : strikeValue, tick, lot,
					Long.parseLong(get(f, column, "instrument_token")));
		} catch (RuntimeException e) {
			return null; // a row we cannot read is left out, not guessed at
		}
	}

	private static String get(List<String> fields, Map<String, Integer> column, String name) {
		int i = column.get(name);
		return i < fields.size() ? fields.get(i).trim() : "";
	}

	private static String shorten(String text, int max) {
		return text.length() <= max ? text : text.substring(0, max);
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
