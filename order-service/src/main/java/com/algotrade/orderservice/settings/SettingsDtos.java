package com.algotrade.orderservice.settings;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.algotrade.orderservice.settings.SettingsSnapshot.Pending;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Bodies of the settings API. Values are text in their stored form ("2.5", "true", "PER_BROKER"). */
public final class SettingsDtos {

	private SettingsDtos() {}

	/** What a setting is. {@code guardMin}/{@code guardMax}: limits of the platform default only. */
	public record DefinitionView(String key, Category category, String label, String description,
			ValueType valueType, String unit, List<String> choices, BigDecimal minValue, BigDecimal maxValue,
			BigDecimal guardMin, BigDecimal guardMax, String defaultValue, ScopeType scopeType,
			boolean traderOverridable, Loosening loosening, int displayOrder, long version) {

		static DefinitionView of(SettingDefinition d) {
			return new DefinitionView(d.getKey(), d.getCategory(), d.getLabel(), d.getDescription(),
					d.getValueType(), d.getUnit(), d.choiceList(), d.getMinValue(), d.getMaxValue(), d.getGuardMin(),
					d.getGuardMax(), d.getDefaultValue(), d.getScopeType(), d.isTraderOverridable(), d.getLoosening(),
					d.getDisplayOrder(), d.getVersion());
		}
	}

	/**
	 * A setting at one scope ({@code *} = all brokers, or a broker code).
	 * {@code value}/{@code source}/{@code sourceScope}: what applies now and where it comes from.
	 * {@code ownValue}: the value set at exactly this scope by the viewer's level (the trader on
	 * /api/settings, the platform on /api/admin), null if none. {@code inherited}: what applies if
	 * ownValue is cleared. {@code pending}: a change at this scope waiting for the next day.
	 */
	public record ScopeValue(String scope, String value, Source source, String sourceScope, String ownValue,
			String inherited, Source inheritedSource, Pending pending) {}

	public record SettingView(DefinitionView definition, List<ScopeValue> scopes) {}

	/** {@code scope}: {@code *} (default) or a broker code, for settings that may be set per broker. */
	public record SetValueRequest(
			@Size(max = 30) String scope,
			@NotBlank @Size(max = 100) String value,
			@Size(max = 300) String reason) {}

	public record OverridableRequest(boolean traderOverridable) {}

	public record HistoryEntry(long id, String key, String scope, String value, Instant effectiveFrom,
			long changedBy, String reason, Instant createdAt) {

		static HistoryEntry of(SettingValue v) {
			return new HistoryEntry(v.getId(), v.getSettingKey(), v.getScopeKey(), v.getValue(), v.getEffectiveFrom(),
					v.getChangedBy(), v.getReason(), v.getCreatedAt());
		}
	}
}
