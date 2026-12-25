package com.algotrade.orderservice.settings;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Checks and compares setting values (stored as text). Pure: no database, no clock.
 */
public final class SettingRules {

	private static final Pattern BROKER_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,29}$");
	private static final int MAX_DECIMALS = 4;

	private SettingRules() {}

	/**
	 * The value in its stored form ({@code "2.5"}, {@code "6"}, {@code "true"}, {@code "PER_BROKER"}).
	 * @throws SettingsException INVALID_VALUE when it is not a valid value for the setting
	 */
	public static String normalize(SettingDefinition definition, String raw) {
		String text = raw == null ? "" : raw.trim();
		return switch (definition.getValueType()) {
			case DECIMAL -> {
				BigDecimal number = number(definition, text);
				if (Math.max(number.stripTrailingZeros().scale(), 0) > MAX_DECIMALS) {
					throw invalid(definition, "at most " + MAX_DECIMALS + " decimal places");
				}
				requireWithin(definition, number, definition.getMinValue(), definition.getMaxValue(), SettingsError.INVALID_VALUE);
				yield plain(number);
			}
			case INTEGER -> {
				BigDecimal number = number(definition, text);
				if (number.stripTrailingZeros().scale() > 0) {
					throw invalid(definition, "a whole number");
				}
				requireWithin(definition, number, definition.getMinValue(), definition.getMaxValue(), SettingsError.INVALID_VALUE);
				yield plain(number);
			}
			case BOOLEAN -> {
				String lower = text.toLowerCase(Locale.ROOT);
				if (!lower.equals("true") && !lower.equals("false")) {
					throw invalid(definition, "true or false");
				}
				yield lower;
			}
			case CHOICE -> {
				String upper = text.toUpperCase(Locale.ROOT);
				if (!definition.choiceList().contains(upper)) {
					throw invalid(definition, "one of " + String.join(", ", definition.choiceList()));
				}
				yield upper;
			}
		};
	}

	/**
	 * The guard rail for platform defaults: e.g. risk per trade may not be set below 1% for everyone.
	 * @throws SettingsException OUTSIDE_GUARD_RAIL
	 */
	public static void requireWithinGuard(SettingDefinition definition, String normalized) {
		if (definition.getValueType() == ValueType.DECIMAL || definition.getValueType() == ValueType.INTEGER) {
			requireWithin(definition, new BigDecimal(normalized), definition.getGuardMin(), definition.getGuardMax(),
					SettingsError.OUTSIDE_GUARD_RAIL);
		}
	}

	/** True when going from {@code before} to {@code after} takes more risk. */
	public static boolean loosens(SettingDefinition definition, String before, String after) {
		int direction = switch (definition.getLoosening()) {
			case UP -> 1;
			case DOWN -> -1;
			case NONE -> 0;
		};
		return direction != 0 && Integer.signum(compare(definition, after, before)) == direction;
	}

	/** Numbers by value, booleans false < true; choices are not ordered (0). */
	static int compare(SettingDefinition definition, String a, String b) {
		return switch (definition.getValueType()) {
			case DECIMAL, INTEGER -> new BigDecimal(a).compareTo(new BigDecimal(b));
			case BOOLEAN -> Boolean.compare(Boolean.parseBoolean(a), Boolean.parseBoolean(b));
			case CHOICE -> 0;
		};
	}

	/**
	 * The scope in its stored form: {@code *} for all brokers, else an upper-case broker code; a
	 * GLOBAL setting has only {@code *}.
	 */
	public static String scope(SettingDefinition definition, String raw) {
		String scope = raw == null || raw.isBlank() ? SettingDefinition.ALL : raw.trim().toUpperCase(Locale.ROOT);
		if (scope.equals(SettingDefinition.ALL)) {
			return scope;
		}
		if (definition.getScopeType() != ScopeType.BROKER) {
			throw new SettingsException(SettingsError.SCOPE_NOT_ALLOWED,
					definition.getKey() + " has one value for all brokers; it cannot be set per broker.");
		}
		return brokerCode(scope);
	}

	/** @throws SettingsException INVALID_BROKER for anything but a broker code such as ZERODHA */
	public static String brokerCode(String raw) {
		String code = raw.trim().toUpperCase(Locale.ROOT);
		if (!BROKER_CODE.matcher(code).matches()) {
			throw new SettingsException(SettingsError.INVALID_BROKER, "Not a broker code: " + raw);
		}
		return code;
	}

	private static BigDecimal number(SettingDefinition definition, String text) {
		try {
			return new BigDecimal(text);
		} catch (NumberFormatException ex) {
			throw invalid(definition, "a number");
		}
	}

	private static void requireWithin(SettingDefinition definition, BigDecimal number, BigDecimal min, BigDecimal max,
			SettingsError code) {
		boolean below = min != null && number.compareTo(min) < 0;
		boolean above = max != null && number.compareTo(max) > 0;
		if (below || above) {
			String range = min != null && max != null ? "between " + plain(min) + " and " + plain(max)
					: min != null ? "at least " + plain(min) : "at most " + plain(max);
			String who = code == SettingsError.OUTSIDE_GUARD_RAIL ? "The platform default for " : "";
			throw new SettingsException(code, who + definition.getLabel() + " must be " + range + ".");
		}
	}

	private static SettingsException invalid(SettingDefinition definition, String expected) {
		return new SettingsException(SettingsError.INVALID_VALUE, definition.getLabel() + " must be " + expected + ".");
	}

	private static String plain(BigDecimal number) {
		BigDecimal stripped = number.stripTrailingZeros();
		return (stripped.scale() < 0 ? stripped.setScale(0) : stripped).toPlainString();
	}
}
