package com.algotrade.orderservice.settings;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

import com.algotrade.orderservice.mode.TradingMode;

/**
 * Setting rows and locks (roles' and at most one user's) at one instant, and the values they
 * resolve to. Pure: built from rows in id order (oldest first), no database access.
 * <p>
 * For one owner, side, setting and scope ("slot"), the value in force is the newest row whose
 * effectiveFrom has passed; a newer row whose effectiveFrom is still ahead is pending. A pending
 * row older than the row in force was overtaken by it and is ignored. A lock's newest row says
 * whether it is on.
 * <p>
 * What binds a trader:
 * <ul>
 *   <li><b>live</b>: the admin's lock on the trader, else the strictest lock on their roles; else
 *       their own live value (where traders may set it); else their roles' default</li>
 *   <li><b>paper</b>: their own paper value; else their roles' default. Paper has no locks: its
 *       rules are the trader's own.</li>
 * </ul>
 * A role's default is a live value and is the default on paper too. There are no built-in values:
 * a setting nobody set is empty ({@link Resolved#NONE}).
 */
public final class SettingsSnapshot {

	/** The value in force (null: none, or cleared) and the change waiting to take effect, if any. */
	public record Slot(String value, Pending pending) {
		static final Slot EMPTY = new Slot(null, null);
	}

	/** A change that takes effect at {@code effectiveFrom}; {@code value} null clears. */
	public record Pending(String value, Instant effectiveFrom) {}

	/**
	 * A value and where it came from: {@code sourceScope} the scope of the row, {@code sourceRole}
	 * the role it was set for (ROLE rows). All null when nothing is set.
	 */
	public record Resolved(String value, Source source, String sourceScope, String sourceRole) {
		public static final Resolved NONE = new Resolved(null, null, null, null);
	}

	/**
	 * A lock in force: on the trader ({@code role} null) or on a role, at {@code scope}.
	 * {@code value} null: pinned to the role's default.
	 */
	public record Lock(OwnerType owner, String role, String scope, String value, long lockedBy, Instant lockedAt,
			String reason) {}

	private record SlotKey(OwnerType owner, String role, TradingMode mode, String key, String scope) {}

	private record LockKey(OwnerType owner, String role, String key, String scope) {}

	private final List<SettingValue> rows;
	private final List<SettingLock> lockRows;
	private final Instant now;
	private final Map<SlotKey, Slot> slots = new HashMap<>();
	private final Map<LockKey, Lock> locks = new HashMap<>();

	private SettingsSnapshot(List<SettingValue> rows, List<SettingLock> lockRows, Instant now) {
		this.rows = List.copyOf(rows);
		this.lockRows = List.copyOf(lockRows);
		this.now = now;
		Map<SlotKey, String> current = new HashMap<>();
		Map<SlotKey, Pending> pending = new HashMap<>();
		for (SettingValue row : this.rows) {
			SlotKey slot = new SlotKey(row.getOwnerType(), row.getRoleCode(), row.getMode(), row.getSettingKey(),
					row.getScopeKey());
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
		for (SettingLock row : this.lockRows) {
			LockKey key = new LockKey(row.getOwnerType(), row.getRoleCode(), row.getSettingKey(), row.getScopeKey());
			if (row.isLocked()) {
				locks.put(key, new Lock(row.getOwnerType(), row.getRoleCode(), row.getScopeKey(), row.getValue(),
						row.getChangedBy(), row.getCreatedAt(), row.getReason()));
			} else {
				locks.remove(key);
			}
		}
	}

	/** @param rows roles' rows and at most one user's, oldest first */
	public static SettingsSnapshot of(List<SettingValue> rows, Instant now) {
		return new SettingsSnapshot(rows, List.of(), now);
	}

	/** @param locks locks on roles and on at most one user, oldest first */
	public static SettingsSnapshot of(List<SettingValue> rows, List<SettingLock> locks, Instant now) {
		return new SettingsSnapshot(rows, locks, now);
	}

	/** This snapshot as if {@code row} had been saved after every other row. */
	public SettingsSnapshot with(SettingValue row) {
		List<SettingValue> more = new ArrayList<>(rows);
		more.add(row);
		return new SettingsSnapshot(more, lockRows, now);
	}

	/** This snapshot as if {@code lock} had been saved after every other lock row. */
	public SettingsSnapshot with(SettingLock lock) {
		List<SettingLock> more = new ArrayList<>(lockRows);
		more.add(lock);
		return new SettingsSnapshot(rows, more, now);
	}

	public Slot role(String role, String key, String scope) {
		return slots.getOrDefault(new SlotKey(OwnerType.ROLE, role, TradingMode.LIVE, key, scope), Slot.EMPTY);
	}

	public Slot user(TradingMode mode, String key, String scope) {
		return slots.getOrDefault(new SlotKey(OwnerType.USER, null, mode, key, scope), Slot.EMPTY);
	}

	/** The lock set at exactly this scope on the trader ({@code role} null) or on a role; null if none. */
	public Lock lock(OwnerType owner, String role, String key, String scope) {
		return locks.get(new LockKey(owner, role, key, scope));
	}

	/**
	 * Whether traders may set their own value of this setting on {@code mode}: on paper always
	 * (except pre-commitment, which is about live trading); on live where the admin allows it.
	 */
	public static boolean ownValueCounts(SettingDefinition definition, TradingMode mode) {
		if (mode == TradingMode.PAPER) {
			return !SettingsService.PRECOMMIT.equals(definition.getKey());
		}
		return definition.isTraderOverridable();
	}

	/** What a trader is bound by on {@code mode} (see the class comment). */
	public Resolved forTrader(SettingDefinition definition, String scope, Collection<String> roles, TradingMode mode) {
		if (mode == TradingMode.LIVE) {
			Resolved locked = locked(definition, scope, roles);
			if (locked != null) {
				return locked;
			}
		}
		if (ownValueCounts(definition, mode)) {
			Resolved own = first(OwnerType.USER, null, mode, definition.getKey(), scope);
			if (own != null) {
				return own;
			}
		}
		return forRoles(definition, scope, roles);
	}

	/**
	 * The lock that binds the trader at {@code scope} on live: their own (at the scope, else at all
	 * brokers), else the strictest of their roles'. Null when nothing is locked.
	 */
	public Lock bindingLock(SettingDefinition definition, String scope, Collection<String> roles) {
		Lock own = firstLock(OwnerType.USER, null, definition.getKey(), scope);
		if (own != null) {
			return own;
		}
		Lock best = null;
		String bestValue = null;
		for (String role : new TreeSet<>(roles)) {
			Lock candidate = firstLock(OwnerType.ROLE, role, definition.getKey(), scope);
			if (candidate == null) {
				continue;
			}
			String value = pinned(candidate, definition, scope, roles).value();
			if (best == null || (value != null && (bestValue == null || SettingRules.loosens(definition, value, bestValue)))) {
				best = candidate;
				bestValue = value;
			}
		}
		return best;
	}

	/** The value a lock pins: its own, or the role's default (null when that is not set). */
	private Resolved locked(SettingDefinition definition, String scope, Collection<String> roles) {
		Lock lock = bindingLock(definition, scope, roles);
		return lock == null ? null : pinned(lock, definition, scope, roles);
	}

	private Resolved pinned(Lock lock, SettingDefinition definition, String scope, Collection<String> roles) {
		Source source = lock.owner() == OwnerType.USER ? Source.USER_LOCK : Source.ROLE_LOCK;
		if (lock.value() != null) {
			return new Resolved(lock.value(), source, lock.scope(), lock.role());
		}
		Resolved fallback = lock.owner() == OwnerType.USER ? forRoles(definition, scope, roles)
				: forRole(definition, scope, lock.role());
		return new Resolved(fallback.value(), source, fallback.sourceScope(), fallback.sourceRole());
	}

	/**
	 * The admin's values for the user's roles. A user holding several roles is held to the strictest
	 * of them (the value that takes the least risk); with no risk direction, the first role by code.
	 */
	public Resolved forRoles(SettingDefinition definition, String scope, Collection<String> roles) {
		Resolved best = Resolved.NONE;
		for (String role : new TreeSet<>(roles)) {
			Resolved candidate = first(OwnerType.ROLE, role, TradingMode.LIVE, definition.getKey(), scope);
			if (candidate != null
					&& (best.value() == null || SettingRules.loosens(definition, candidate.value(), best.value()))) {
				best = candidate;
			}
		}
		return best;
	}

	/** The admin's value for one role (empty when not set). */
	public Resolved forRole(SettingDefinition definition, String scope, String role) {
		Resolved resolved = first(OwnerType.ROLE, role, TradingMode.LIVE, definition.getKey(), scope);
		return resolved != null ? resolved : Resolved.NONE;
	}

	/** The value at {@code scope}, else at all brokers. */
	private Resolved first(OwnerType owner, String role, TradingMode mode, String key, String scope) {
		Source source = owner == OwnerType.USER ? Source.USER : Source.ROLE;
		String value = slots.getOrDefault(new SlotKey(owner, role, mode, key, scope), Slot.EMPTY).value();
		if (value != null) {
			return new Resolved(value, source, scope, role);
		}
		if (!Objects.equals(scope, SettingDefinition.ALL)) {
			String all = slots.getOrDefault(new SlotKey(owner, role, mode, key, SettingDefinition.ALL), Slot.EMPTY).value();
			if (all != null) {
				return new Resolved(all, source, SettingDefinition.ALL, role);
			}
		}
		return null;
	}

	/** The lock at {@code scope}, else at all brokers. */
	private Lock firstLock(OwnerType owner, String role, String key, String scope) {
		Lock lock = locks.get(new LockKey(owner, role, key, scope));
		if (lock == null && !Objects.equals(scope, SettingDefinition.ALL)) {
			lock = locks.get(new LockKey(owner, role, key, SettingDefinition.ALL));
		}
		return lock;
	}
}
