package com.algotrade.orderservice.settings;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The platform's and one user's setting rows at one instant, and the values they resolve to.
 * Pure: built from rows in id order (oldest first), no database access.
 * <p>
 * For one owner, setting and scope ("slot"), the value in force is the newest row whose
 * effectiveFrom has passed; a newer row whose effectiveFrom is still ahead is pending. A pending
 * row older than the row in force was overtaken by it and is ignored.
 */
public final class SettingsSnapshot {

	/** The value in force (null: none, or cleared) and the change waiting to take effect, if any. */
	public record Slot(String value, Pending pending) {
		static final Slot EMPTY = new Slot(null, null);
	}

	/** A change that takes effect at {@code effectiveFrom}; {@code value} null clears. */
	public record Pending(String value, Instant effectiveFrom) {}

	/** A value and where it came from ({@code sourceScope}: the scope of the row, or null for DEFAULT). */
	public record Resolved(String value, Source source, String sourceScope) {}

	private record SlotKey(OwnerType owner, String key, String scope) {}

	private final List<SettingValue> rows;
	private final Instant now;
	private final Map<SlotKey, Slot> slots = new HashMap<>();

	private SettingsSnapshot(List<SettingValue> rows, Instant now) {
		this.rows = List.copyOf(rows);
		this.now = now;
		Map<SlotKey, String> current = new HashMap<>();
		Map<SlotKey, Pending> pending = new HashMap<>();
		for (SettingValue row : this.rows) {
			SlotKey slot = new SlotKey(row.getOwnerType(), row.getSettingKey(), row.getScopeKey());
			if (row.getEffectiveFrom().isAfter(now)) {
				pending.put(slot, new Pending(row.getValue(), row.getEffectiveFrom()));
			} else {
				current.put(slot, row.getValue());
				pending.remove(slot); // overtaken by this newer row
			}
		}
		current.forEach((slot, value) -> slots.put(slot, new Slot(value, null)));
		pending.forEach((slot, change) -> slots.merge(slot, new Slot(null, change),
				(inForce, waiting) -> new Slot(inForce.value(), change)));
	}

	/** @param rows the platform's rows and at most one user's, oldest first */
	public static SettingsSnapshot of(List<SettingValue> rows, Instant now) {
		return new SettingsSnapshot(rows, now);
	}

	/** This snapshot as if {@code row} had been saved after every other row. */
	public SettingsSnapshot with(SettingValue row) {
		List<SettingValue> more = new ArrayList<>(rows);
		more.add(row);
		return new SettingsSnapshot(more, now);
	}

	public Slot platform(String key, String scope) {
		return slots.getOrDefault(new SlotKey(OwnerType.PLATFORM, key, scope), Slot.EMPTY);
	}

	public Slot user(String key, String scope) {
		return slots.getOrDefault(new SlotKey(OwnerType.USER, key, scope), Slot.EMPTY);
	}

	/** What a trader is bound by: their own value (if they may override), else the platform's. */
	public Resolved forTrader(SettingDefinition definition, String scope) {
		if (definition.isTraderOverridable()) {
			Resolved own = first(OwnerType.USER, definition.getKey(), scope);
			if (own != null) {
				return own;
			}
		}
		return forPlatform(definition, scope);
	}

	/** The platform default: an admin's value, else the product's default. */
	public Resolved forPlatform(SettingDefinition definition, String scope) {
		Resolved platform = first(OwnerType.PLATFORM, definition.getKey(), scope);
		return platform != null ? platform : new Resolved(definition.getDefaultValue(), Source.DEFAULT, null);
	}

	/** The value at {@code scope}, else at all brokers. */
	private Resolved first(OwnerType owner, String key, String scope) {
		Source source = owner == OwnerType.USER ? Source.USER : Source.PLATFORM;
		String value = slots.getOrDefault(new SlotKey(owner, key, scope), Slot.EMPTY).value();
		if (value != null) {
			return new Resolved(value, source, scope);
		}
		if (!Objects.equals(scope, SettingDefinition.ALL)) {
			String all = slots.getOrDefault(new SlotKey(owner, key, SettingDefinition.ALL), Slot.EMPTY).value();
			if (all != null) {
				return new Resolved(all, source, SettingDefinition.ALL);
			}
		}
		return null;
	}
}
