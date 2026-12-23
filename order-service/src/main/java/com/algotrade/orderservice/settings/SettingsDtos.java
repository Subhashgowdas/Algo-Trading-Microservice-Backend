package com.algotrade.orderservice.settings;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.settings.SettingsSnapshot.Lock;
import com.algotrade.orderservice.settings.SettingsSnapshot.Pending;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Bodies of the settings API. Values are text in their stored form ("2.5", "true", "PER_BROKER"). */
public final class SettingsDtos {

	private SettingsDtos() {}

	/** What a setting is. {@code guardMin}/{@code guardMax}: limits of an admin's value for a role only. */
	public record DefinitionView(String key, Category category, String label, String description,
			ValueType valueType, String unit, List<String> choices, BigDecimal minValue, BigDecimal maxValue,
			BigDecimal guardMin, BigDecimal guardMax, ScopeType scopeType,
			boolean traderOverridable, Loosening loosening, int displayOrder, long version) {

		static DefinitionView of(SettingDefinition d) {
			return new DefinitionView(d.getKey(), d.getCategory(), d.getLabel(), d.getDescription(),
					d.getValueType(), d.getUnit(), d.choiceList(), d.getMinValue(), d.getMaxValue(), d.getGuardMin(),
					d.getGuardMax(), d.getScopeType(), d.isTraderOverridable(), d.getLoosening(),
					d.getDisplayOrder(), d.getVersion());
		}
	}

	/**
	 * A setting at one scope ({@code *} = all brokers, or a broker code).
	 * {@code value}/{@code source}/{@code sourceScope}/{@code sourceRole}: what applies now and where it
	 * comes from (all null: not set). {@code ownValue}: the value set at exactly this scope by the
	 * viewer's level (the trader on /api/settings, the role on /api/admin), null if none.
	 * {@code inherited}: what applies if ownValue is cleared. {@code pending}: a change at this scope
	 * waiting for the next day (pre-commitment, live only). {@code lock}: the admin's lock that binds
	 * here (live only; null: not locked): while it holds, the trader cannot change the setting.
	 */
	public record ScopeValue(String scope, String value, Source source, String sourceScope, String sourceRole,
			String ownValue, String inherited, Source inheritedSource, String inheritedRole, Pending pending,
			Lock lock) {}

	/** {@code mode}: the side these values are for (an admin's role defaults: LIVE, also paper's default). */
	public record SettingView(DefinitionView definition, TradingMode mode, List<ScopeValue> scopes) {}

	/** {@code scope}: {@code *} (default) or a broker code, for settings that may be set per broker. */
	public record SetValueRequest(
			@Size(max = 30) String scope,
			@NotBlank @Size(max = 100) String value,
			@Size(max = 300) String reason) {}

	public record OverridableRequest(boolean traderOverridable) {}

	/** {@code role}: the role an admin's change was for; null for a trader's own change. */
	public record HistoryEntry(long id, String key, TradingMode mode, String role, String scope, String value,
			Instant effectiveFrom, long changedBy, String reason, Instant createdAt) {

		static HistoryEntry of(SettingValue v) {
			return new HistoryEntry(v.getId(), v.getSettingKey(), v.getMode(), v.getRoleCode(), v.getScopeKey(),
					v.getValue(), v.getEffectiveFrom(), v.getChangedBy(), v.getReason(), v.getCreatedAt());
		}
	}

	/**
	 * An admin's lock (live only). {@code value} null: pinned to the role's default.
	 * {@code scope}: {@code *} (default) or a broker code.
	 */
	public record LockRequest(@Size(max = 30) String scope, @Size(max = 100) String value, @Size(max = 300) String reason) {}

	/**
	 * A lock row: on a trader ({@code userId}) or a role. {@code locked} false: a release. In a list of
	 * locks in force, only rows with {@code locked} true appear.
	 */
	public record LockEntry(long id, String key, String scope, Long userId, String role, boolean locked, String value,
			long changedBy, String reason, Instant createdAt) {

		static LockEntry of(SettingLock l) {
			return new LockEntry(l.getId() == null ? 0 : l.getId(), l.getSettingKey(), l.getScopeKey(), l.getUserId(),
					l.getRoleCode(), l.isLocked(), l.getValue(), l.getChangedBy(), l.getReason(), l.getCreatedAt());
		}
	}
}
