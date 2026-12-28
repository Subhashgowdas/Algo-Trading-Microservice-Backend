package com.algotrade.marketdata.csv;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** A small CSV file read whole, its columns found by the name in the header (any case). */
public final class CsvTable {

	private final Map<String, Integer> columns = new HashMap<>();
	private final List<List<String>> rows = new ArrayList<>();

	/** @throws IllegalArgumentException when the text has no header with every column of {@code required} */
	public CsvTable(String text, String... required) {
		String[] lines = text.replace("\uFEFF", "").split("\\R");
		List<String> header = CsvLine.split(lines[0]);
		for (int i = 0; i < header.size(); i++) {
			columns.put(key(header.get(i)), i);
		}
		for (String column : required) {
			if (!columns.containsKey(key(column))) {
				throw new IllegalArgumentException("the file has no " + column + " column");
			}
		}
		for (int i = 1; i < lines.length; i++) {
			if (!lines[i].isBlank()) {
				rows.add(CsvLine.split(lines[i]));
			}
		}
	}

	public int size() {
		return rows.size();
	}

	/** A cell, trimmed; empty when the row is short. */
	public String get(int row, String column) {
		List<String> cells = rows.get(row);
		int i = columns.get(key(column));
		return i < cells.size() ? cells.get(i).trim() : "";
	}

	private static String key(String column) {
		return column.trim().toLowerCase(Locale.ROOT);
	}
}
