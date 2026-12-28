package com.algotrade.marketdata.csv;

import java.util.ArrayList;
import java.util.List;

/** One line of a CSV file: commas split, double quotes group, "" inside quotes is one quote. */
public final class CsvLine {

	private CsvLine() {}

	public static List<String> split(String line) {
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
