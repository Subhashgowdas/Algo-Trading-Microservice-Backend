package com.algotrade.orderservice.settings;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.Set;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.algotrade.orderservice.cache.Snapshot;
import com.algotrade.orderservice.cache.TtlCache;
import com.algotrade.orderservice.mode.TradingMode;
import com.algotrade.orderservice.settings.SettingsDtos.DefinitionView;
import com.algotrade.orderservice.settings.SettingsDtos.HistoryEntry;
import com.algotrade.orderservice.settings.SettingsDtos.LockEntry;
import com.algotrade.orderservice.settings.SettingsDtos.ScopeValue;
import com.algotrade.orderservice.settings.SettingsDtos.SettingView;
import com.algotrade.orderservice.settings.SettingsSnapshot.Lock;
import com.algotrade.orderservice.settings.SettingsSnapshot.Resolved;
import com.algotrade.orderservice.settings.SettingsSnapshot.Slot;

/**
 * Trading settings: values an admin sets for each role, each trader's own values on top, kept per
 * side (paper and live), and the admin's locks on live. Rules, all checked here:
 * <ul>
 *   <li>there are no built-in values: until an admin sets a setting for a role, it is empty for
 *       everyone holding that role (and the discipline engine refuses to trade without it)</li>
 *   <li>a role's value is a live value, and is the role's default on paper too; a trader's own
 *       value is for one side only, so a paper change never touches live, nor the reverse</li>
 *   <li>a user holding several roles is held to the strictest of their roles' values</li>
 *   <li>every value stays within the setting's min..max; an admin's value (and a locked value) also
 *       within its guard rail (e.g. risk per trade at least 1%)</li>
 *   <li>live: a trader may set only settings marked trader-overridable, and none the admin locked
 *       for them or their role; paper: any setting but pre-commitment (paper rules are the
 *       trader's own; no locks there)</li>
 *   <li>pre-commitment ({@code discipline.precommit.enabled}, set by the admin per role, off when not
 *       set): on live, a trader's change that takes more risk applies from the next day (midnight,
 *       exchange time); a stricter change applies at once. On paper every change applies at once.</li>
 *   <li>precedence on live: the trader's lock, their role's lock, their own value, the role's value</li>
 *   <li>nothing is updated or deleted: every change, lock and release is a new row, so history is
 *       complete</li>
 * </ul>
 * What a plan check reads ({@link #resolvedForTrader}, {@link #precommitted}) is held in memory for
 * {@link #KEPT}: every definition, and each user's rows with their roles'. Every change here clears it.
 */
@Service
@Transactional
public class SettingsService {

	static final String PRECOMMIT = "discipline.precommit.enabled";
	private static final Pattern ROLE = Pattern.compile("ROLE_[A-Z][A-Z0-9_]{1,44}");
	private static final int MAX_BROKERS = 20;
	private static final Limit HISTORY = Limit.of(200);
	/** How long a user's rows are kept for plan checks; also how soon a change made by hand in the database is seen. */
	static final Duration KEPT = Duration.ofMinutes(1);
	private static final int KEPT_USERS = 1_000;

	private record Holder(long userId, Set<String> roles) {}

	private record Rows(List<SettingValue> values, List<SettingLock> locks) {}

	private final SettingDefinitionRepository definitions;
	private final SettingValueRepository values;
	private final SettingLockRepository locks;
	private final Clock clock;
	private final Snapshot<List<SettingDefinition>> allDefinitions;
	private final TtlCache<Holder, Rows> kept;

	public SettingsService(SettingDefinitionRepository definitions, SettingValueRepository values,
			SettingLockRepository locks, Clock clock) {
		this.definitions = definitions;
		this.values = values;
		this.locks = locks;
		this.clock = clock;
		this.allDefinitions = new Snapshot<>(() -> List.copyOf(definitions.findAll()), KEPT, clock);
		this.kept = new TtlCache<>(KEPT, KEPT_USERS, clock);
	}

	@Transactional(readOnly = true)
	public List<DefinitionView> definitions() {
		return definitions.findAllByOrderByDisplayOrder().stream().map(DefinitionView::of).toList();
	}

	/** The labels of these settings, in display order (for messages such as "not set yet: ..."). */
	@Transactional(readOnly = true)
	public List<String> labels(Collection<String> keys) {
		return definitions.findAllByOrderByDisplayOrder().stream()
				.filter(d -> keys.contains(d.getKey()))
				.map(SettingDefinition::getLabel)
				.toList();
	}

	// ---------------------------------------------------------------- a trader's own settings

	/**
	 * Every setting's value as it binds the user on {@code mode} at {@code brokerCode} now, by key:
	 * what the discipline engine enforces. A value is null when nobody set it.
	 */
	@Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
	public Map<String, String> resolvedForTrader(long userId, Set<String> roles, TradingMode mode, String brokerCode) {
		SettingsSnapshot snapshot = keptSnapshot(userId, roles, clock.instant());
		Map<String, String> resolved = new HashMap<>();
		for (SettingDefinition d : allDefinitions.get()) {
			String scope = d.getScopeType() == ScopeType.BROKER ? brokerCode : SettingDefinition.ALL;
			resolved.put(d.getKey(), snapshot.forTrader(d, scope, roles, mode).value());
		}
		return resolved;
	}

	/**
	 * Pre-commitment holds the user (live): an admin switched it on for one of their roles, or locked
	 * it on for them.
	 */
	@Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
	public boolean precommitted(long userId, Set<String> roles) {
		return precommitted(keptSnapshot(userId, roles, clock.instant()), roles);
	}

	/** Every setting as it applies to the user on {@code mode}, at all brokers and at each of {@code brokers}. */
	@Transactional(readOnly = true)
	public List<SettingView> forTrader(long userId, Set<String> roles, TradingMode mode, Collection<String> brokers) {
		List<String> scopes = scopes(brokers);
		SettingsSnapshot snapshot = snapshotFor(userId, roles, clock.instant());
		return definitions.findAllByOrderByDisplayOrder().stream()
				.map(d -> traderView(d, snapshot, scopes, roles, mode))
				.toList();
	}

	public SettingView setOwn(long userId, Set<String> roles, TradingMode mode, String key, String scope, String value,
			String reason) {
		SettingDefinition definition = settable(key, mode);
		return changeOwn(userId, roles, mode, definition, SettingRules.scope(definition, scope),
				SettingRules.normalize(definition, value), reason);
	}

	/** Removes the user's value on {@code mode} at {@code scope} (and any pending change there): their roles' value applies. */
	public SettingView clearOwn(long userId, Set<String> roles, TradingMode mode, String key, String scope,
			String reason) {
		SettingDefinition definition = settable(key, mode);
		return changeOwn(userId, roles, mode, definition, SettingRules.scope(definition, scope), null, reason);
	}

	/** The user's own changes on {@code mode}, newest first. */
	@Transactional(readOnly = true)
	public List<HistoryEntry> ownHistory(long userId, TradingMode mode, String key) {
		List<SettingValue> rows = key == null || key.isBlank()
				? values.findByUserIdOrderByIdDesc(userId, HISTORY)
				: values.findByUserIdAndSettingKeyOrderByIdDesc(userId, key, HISTORY);
		return rows.stream().filter(r -> r.getMode() == mode).map(HistoryEntry::of).toList();
	}

	private SettingView changeOwn(long userId, Set<String> roles, TradingMode mode, SettingDefinition definition,
			String scope, String value, String reason) {
		Instant now = clock.instant();
		SettingsSnapshot before = snapshotFor(userId, roles, now);
		if (mode == TradingMode.LIVE) {
			Lock lock = before.bindingLock(definition, scope, roles);
			if (lock != null) {
				throw new SettingsException(SettingsError.LOCKED_BY_ADMIN, definition.getLabel() + " is locked by the admin"
						+ (lock.owner() == OwnerType.ROLE ? " for your role" : " for you") + " on live trading.");
			}
		}
		Slot slot = before.user(mode, definition.getKey(), scope);
		if (value == null && slot.value() == null && slot.pending() == null) {
			return traderView(definition, before, List.of(scope), roles, mode); // nothing to clear
		}

		SettingValue change = SettingValue.user(userId, mode, definition.getKey(), scope, value, now,
				blankToNull(reason), now);
		String current = before.forTrader(definition, scope, roles, mode).value();
		String next = before.with(change).forTrader(definition, scope, roles, mode).value();
		if (mode == TradingMode.LIVE && current != null && next != null
				&& SettingRules.loosens(definition, current, next) && precommitted(before, roles)) {
			change = SettingValue.user(userId, mode, definition.getKey(), scope, value, nextDay(now), blankToNull(reason),
					now);
		}
		values.save(change);
		changed();
		return traderView(definition, before.with(change), List.of(scope), roles, mode);
	}

	/** Pre-commitment (live) is on only where an admin switched it on for one of the user's roles, or locked it on. */
	private boolean precommitted(SettingsSnapshot snapshot, Set<String> roles) {
		return allDefinitions.get().stream().filter(d -> d.getKey().equals(PRECOMMIT)).findFirst()
				.map(d -> Boolean.parseBoolean(snapshot.forTrader(d, SettingDefinition.ALL, roles, TradingMode.LIVE).value()))
				.orElse(false);
	}

	private Instant nextDay(Instant now) {
		LocalDate today = LocalDate.ofInstant(now, clock.getZone());
		return today.plusDays(1).atStartOfDay(clock.getZone()).toInstant();
	}

	/** The user's settings from the rows kept in memory (read once per {@link #KEPT}). */
	private SettingsSnapshot keptSnapshot(long userId, Set<String> roles, Instant now) {
		Rows rows = kept.get(new Holder(userId, Set.copyOf(roles)), holder -> holder.roles().isEmpty()
				? new Rows(List.copyOf(values.findByUserIdOrderById(userId)), List.copyOf(locks.findByUserIdOrderById(userId)))
				: new Rows(List.copyOf(values.findForUser(userId, roles)), List.copyOf(locks.findForUser(userId, roles))));
		return SettingsSnapshot.of(rows.values(), rows.locks(), now);
	}

	/** A value, lock or definition changed: plan checks read the rows again (now, and after the commit). */
	private void changed() {
		kept.invalidateAll();
		allDefinitions.changed();
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					kept.invalidateAll();
				}
			});
		}
	}

	private SettingsSnapshot snapshotFor(long userId, Set<String> roles, Instant now) {
		if (roles.isEmpty()) {
			return SettingsSnapshot.of(values.findByUserIdOrderById(userId), locks.findByUserIdOrderById(userId), now);
		}
		return SettingsSnapshot.of(values.findForUser(userId, roles), locks.findForUser(userId, roles), now);
	}

	// ---------------------------------------------------------------- role defaults (admin)

	/** Every setting as the admin set it for {@code role}: empty where nothing is set yet. */
	@Transactional(readOnly = true)
	public List<SettingView> forRole(String role, Collection<String> brokers) {
		String roleCode = roleCode(role);
		List<String> scopes = scopes(brokers);
		SettingsSnapshot snapshot = SettingsSnapshot.of(values.findByRoleCodeOrderById(roleCode),
				locks.findByRoleCodeOrderById(roleCode), clock.instant());
		return definitions.findAllByOrderByDisplayOrder().stream()
				.map(d -> roleView(d, snapshot, scopes, roleCode))
				.toList();
	}

	/**
	 * An admin's value applies at once (no pre-commitment): it sets the starting point for the role,
	 * on live and as the default on paper.
	 */
	public SettingView setForRole(long adminId, String role, String key, String scope, String value, String reason) {
		SettingDefinition definition = find(key);
		String normalized = SettingRules.normalize(definition, value);
		SettingRules.requireWithinGuard(definition, normalized);
		return changeRole(adminId, roleCode(role), definition, SettingRules.scope(definition, scope), normalized,
				reason);
	}

	/** Empties the role's value (for one broker: back to the role's all-brokers value). */
	public SettingView clearForRole(long adminId, String role, String key, String scope, String reason) {
		SettingDefinition definition = find(key);
		return changeRole(adminId, roleCode(role), definition, SettingRules.scope(definition, scope), null, reason);
	}

	public DefinitionView setOverridable(long adminId, String key, boolean traderOverridable) {
		SettingDefinition definition = find(key);
		if (definition.getKey().equals(PRECOMMIT) && traderOverridable) {
			throw new SettingsException(SettingsError.PRECOMMIT_ADMIN_ONLY,
					"Pre-commitment is a platform rule: traders cannot turn it off for themselves.");
		}
		definition.setTraderOverridable(traderOverridable, adminId, clock.instant());
		definitions.flush();
		changed();
		return DefinitionView.of(definition);
	}

	@Transactional(readOnly = true)
	public List<HistoryEntry> roleHistory(String role, String key) {
		String roleCode = roleCode(role);
		List<SettingValue> rows = key == null || key.isBlank()
				? values.findByRoleCodeOrderByIdDesc(roleCode, HISTORY)
				: values.findByRoleCodeAndSettingKeyOrderByIdDesc(roleCode, key, HISTORY);
		return rows.stream().map(HistoryEntry::of).toList();
	}

	private SettingView changeRole(long adminId, String roleCode, SettingDefinition definition, String scope,
			String value, String reason) {
		Instant now = clock.instant();
		SettingsSnapshot before = SettingsSnapshot.of(values.findByRoleCodeOrderById(roleCode),
				locks.findByRoleCodeOrderById(roleCode), now);
		if (value == null && before.role(roleCode, definition.getKey(), scope).value() == null) {
			return roleView(definition, before, List.of(scope), roleCode); // nothing to clear
		}
		SettingValue change = SettingValue.role(roleCode, definition.getKey(), scope, value, now, adminId,
				blankToNull(reason), now);
		values.save(change);
		changed();
		return roleView(definition, before.with(change), List.of(scope), roleCode);
	}

	// ---------------------------------------------------------------- locks (admin, live only)

	/**
	 * Locks a setting on live for one trader ({@code userId}) or everyone holding {@code role}: exactly
	 * one of them. {@code value} null pins the role's default; a value pins that value (within the
	 * setting's range and guard rail). Applies at once; the trader's own live value is set aside
	 * (kept, and back in force when the lock is released). Paper is never locked.
	 *
	 * @return the target's locks in force
	 */
	public List<LockEntry> lock(long adminId, Long userId, String role, String key, String scope, String value,
			String reason) {
		SettingDefinition definition = find(key);
		String pinned = value == null || value.isBlank() ? null : SettingRules.normalize(definition, value);
		if (pinned != null) {
			SettingRules.requireWithinGuard(definition, pinned);
		}
		boolean forUser = forUser(userId, role);
		String at = SettingRules.scope(definition, scope);
		Instant now = clock.instant();
		locks.save(forUser
				? SettingLock.forUser(userId, definition.getKey(), at, true, pinned, adminId, blankToNull(reason), now)
				: SettingLock.forRole(roleCode(role), definition.getKey(), at, true, pinned, adminId, blankToNull(reason),
						now));
		changed();
		return locksOf(userId, role);
	}

	/** Releases a lock: the trader's (or the role's) own values and defaults apply again. */
	public List<LockEntry> unlock(long adminId, Long userId, String role, String key, String scope, String reason) {
		SettingDefinition definition = find(key);
		boolean forUser = forUser(userId, role);
		String at = SettingRules.scope(definition, scope);
		Instant now = clock.instant();
		SettingsSnapshot current = SettingsSnapshot.of(List.of(), forUser ? locks.findByUserIdOrderById(userId)
				: locks.findByRoleCodeOrderById(roleCode(role)), now);
		boolean on = forUser ? current.lock(OwnerType.USER, null, definition.getKey(), at) != null
				: current.lock(OwnerType.ROLE, roleCode(role), definition.getKey(), at) != null;
		if (on) {
			locks.save(forUser
					? SettingLock.forUser(userId, definition.getKey(), at, false, null, adminId, blankToNull(reason), now)
					: SettingLock.forRole(roleCode(role), definition.getKey(), at, false, null, adminId,
							blankToNull(reason), now));
			changed();
		}
		return locksOf(userId, role);
	}

	/** The locks in force on one trader or one role, by setting and scope. */
	@Transactional(readOnly = true)
	public List<LockEntry> locksOf(Long userId, String role) {
		List<SettingLock> rows = forUser(userId, role) ? locks.findByUserIdOrderById(userId)
				: locks.findByRoleCodeOrderById(roleCode(role));
		Map<String, SettingLock> latest = new LinkedHashMap<>();
		for (SettingLock row : rows) {
			latest.remove(row.getSettingKey() + "|" + row.getScopeKey());
			latest.put(row.getSettingKey() + "|" + row.getScopeKey(), row);
		}
		return latest.values().stream().filter(SettingLock::isLocked).map(LockEntry::of).toList();
	}

	/** Every lock and release on one trader or one role, newest first. */
	@Transactional(readOnly = true)
	public List<LockEntry> lockHistory(Long userId, String role, String key) {
		List<SettingLock> rows = forUser(userId, role) ? locks.findByUserIdOrderByIdDesc(userId, HISTORY)
				: locks.findByRoleCodeOrderByIdDesc(roleCode(role), HISTORY);
		return rows.stream().filter(r -> key == null || key.isBlank() || r.getSettingKey().equals(key))
				.map(LockEntry::of).toList();
	}

	/** A lock is on a trader or on a role, never both and never neither: true for a trader. */
	private static boolean forUser(Long userId, String role) {
		boolean hasRole = role != null && !role.isBlank();
		if (userId != null && hasRole) {
			throw new SettingsException(SettingsError.ONE_TARGET, "Lock for a trader (userId) or for a role, not both.");
		}
		if (userId == null && !hasRole) {
			throw new SettingsException(SettingsError.ONE_TARGET, "Lock for a trader (userId) or for a role.");
		}
		if (userId != null && userId <= 0) {
			throw new SettingsException(SettingsError.ONE_TARGET, "No trader " + userId + ".");
		}
		if (hasRole) {
			roleCode(role);
		}
		return userId != null;
	}

	// ---------------------------------------------------------------- views

	private static SettingView traderView(SettingDefinition d, SettingsSnapshot snapshot, List<String> scopes,
			Set<String> roles, TradingMode mode) {
		List<ScopeValue> result = new ArrayList<>();
		for (String scope : scopesOf(d, scopes)) {
			Resolved now = snapshot.forTrader(d, scope, roles, mode);
			Slot own = snapshot.user(mode, d.getKey(), scope);
			Resolved inherited = inheritedForTrader(d, snapshot, scope, roles, mode);
			Lock lock = mode == TradingMode.LIVE ? snapshot.bindingLock(d, scope, roles) : null;
			result.add(new ScopeValue(scope, now.value(), now.source(), now.sourceScope(), now.sourceRole(),
					own.value(), inherited.value(), inherited.source(), inherited.sourceRole(), own.pending(), lock));
		}
		return new SettingView(DefinitionView.of(d), mode, result);
	}

	/** What applies at {@code scope} without the trader's own value there (a lock still applies). */
	private static Resolved inheritedForTrader(SettingDefinition d, SettingsSnapshot snapshot, String scope,
			Set<String> roles, TradingMode mode) {
		if (mode == TradingMode.LIVE && snapshot.bindingLock(d, scope, roles) != null) {
			return snapshot.forTrader(d, scope, roles, mode);
		}
		if (SettingsSnapshot.ownValueCounts(d, mode) && !scope.equals(SettingDefinition.ALL)) {
			String all = snapshot.user(mode, d.getKey(), SettingDefinition.ALL).value();
			if (all != null) {
				return new Resolved(all, Source.USER, SettingDefinition.ALL, null);
			}
		}
		return snapshot.forRoles(d, scope, roles);
	}

	private static SettingView roleView(SettingDefinition d, SettingsSnapshot snapshot, List<String> scopes,
			String roleCode) {
		List<ScopeValue> result = new ArrayList<>();
		for (String scope : scopesOf(d, scopes)) {
			Resolved now = snapshot.forRole(d, scope, roleCode);
			Slot own = snapshot.role(roleCode, d.getKey(), scope);
			Resolved inherited = scope.equals(SettingDefinition.ALL) ? Resolved.NONE
					: snapshot.forRole(d, SettingDefinition.ALL, roleCode);
			Lock lock = snapshot.lock(OwnerType.ROLE, roleCode, d.getKey(), scope);
			result.add(new ScopeValue(scope, now.value(), now.source(), now.sourceScope(), now.sourceRole(),
					own.value(), inherited.value(), inherited.source(), inherited.sourceRole(), own.pending(), lock));
		}
		return new SettingView(DefinitionView.of(d), TradingMode.LIVE, result);
	}

	/** A GLOBAL setting has only {@code *}; a BROKER setting has {@code *} and the brokers asked for. */
	private static List<String> scopesOf(SettingDefinition d, List<String> scopes) {
		return d.getScopeType() == ScopeType.BROKER ? scopes
				: scopes.contains(SettingDefinition.ALL) ? List.of(SettingDefinition.ALL) : List.of();
	}

	/** {@code *} first, then each broker once. */
	private static List<String> scopes(Collection<String> brokers) {
		LinkedHashSet<String> scopes = new LinkedHashSet<>();
		scopes.add(SettingDefinition.ALL);
		if (brokers != null) {
			brokers.stream().filter(b -> b != null && !b.isBlank()).map(SettingRules::brokerCode).forEach(scopes::add);
		}
		if (scopes.size() > MAX_BROKERS + 1) {
			throw new SettingsException(SettingsError.TOO_MANY_BROKERS, "Ask for at most " + MAX_BROKERS + " brokers.");
		}
		return List.copyOf(scopes);
	}

	// ---------------------------------------------------------------- lookups

	private static String roleCode(String role) {
		if (role == null || !ROLE.matcher(role.trim()).matches()) {
			throw new SettingsException(SettingsError.ROLE_INVALID, "Choose a role, e.g. ROLE_TRADER.");
		}
		return role.trim();
	}

	private SettingDefinition find(String key) {
		return definitions.findById(key)
				.orElseThrow(() -> new SettingsException(SettingsError.SETTING_NOT_FOUND, "No setting " + key));
	}

	/** A setting the trader may set on {@code mode} (locks are checked with the snapshot). */
	private SettingDefinition settable(String key, TradingMode mode) {
		SettingDefinition definition = find(key);
		if (!SettingsSnapshot.ownValueCounts(definition, mode)) {
			throw new SettingsException(SettingsError.SETTING_LOCKED, mode == TradingMode.PAPER
					? definition.getLabel() + " is about live trading: paper changes always apply at once."
					: definition.getLabel() + " is set by the admin; traders cannot change it.");
		}
		return definition;
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.trim();
	}
}
