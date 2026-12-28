package com.algotrade.orderservice.workspace;

import java.util.Arrays;
import java.util.Optional;

/** What a screen may keep for a user, each under the word its address uses (/api/workspace/{path}). */
public enum DocumentKind {

	/** Choices that follow the user: columns, default quantities, colours. */
	PREFERENCES("preferences"),
	/** Named arrangements of the terminal's panels and charts. */
	LAYOUT("layouts"),
	/** A chart's indicators and look, saved to use again. */
	CHART_TEMPLATE("chart-templates"),
	/** What was drawn on an instrument's chart, by instrument. */
	DRAWINGS("drawings"),
	/** An option strategy's legs, kept to use again. */
	STRATEGY("strategies");

	private final String path;

	DocumentKind(String path) {
		this.path = path;
	}

	static Optional<DocumentKind> ofPath(String path) {
		return Arrays.stream(values()).filter(kind -> kind.path.equals(path)).findFirst();
	}
}
