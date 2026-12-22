package com.algotrade.orderservice.settings;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.orderservice.settings.SettingsDtos.DefinitionView;
import com.algotrade.orderservice.settings.SettingsDtos.HistoryEntry;
import com.algotrade.orderservice.settings.SettingsDtos.ScopeValue;
import com.algotrade.orderservice.settings.SettingsDtos.SettingView;
import com.algotrade.orderservice.settings.SettingsSnapshot.Resolved;
import com.algotrade.orderservice.settings.SettingsSnapshot.Slot;

/**
 * Trading settings: values an admin sets for each role, and each trader's own values on top.
 * Rules, all checked here:
 * <ul>
 *   <li>there are no built-in values: until an admin sets a setting for a role, it is empty for
 *       everyone holding that role (and the discipline engine refuses to trade without it)</li>
 *   <li>a user holding several roles is held to the strictest of their roles' values</li>
 *   <li>every value stays within the setting's min..max; an admin's value also within its guard rail
 *       (e.g. risk per trade at least 1%)</li>
 *   <li>a trader may set only settings marked trader-overridable</li>
 *   <li>pre-commitment ({@code discipline.precommit.enabled}, set by the admin per role, off when not
 *       set): a trader's change that takes more risk applies from the next day (midnight, exchange
 *       time); a stricter change applies at once</li>
 *   <li>nothing is updated or deleted: every change is a new row, so history is complete</li>
 * </ul>
 */
@Service
@Transactional
public class SettingsService {

	static final String PRECOMMIT = "discipline.precommit.enabled";
	private static final Pattern ROLE = Pattern.compile("ROLE_[A-Z][A-Z0-9_]{1,44}");
	private static final int MAX_BROKERS = 20;
	private static final Limit HISTORY = Limit.of(200);

	private final SettingDefinitionRepository definitions;
	private final SettingValueRepository values;
	private final Clock clock;

	public SettingsService(SettingDefinitionRepository definitions, SettingValueRepository values, Clock clock) {
		this.definitions = definitions;
		this.values = values;
		this.clock = clock;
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
	 * Every setting's value as it binds the user at {@code brokerCode} now, by key: what the
	 * discipline engine enforces. A value is null when nobody set it.
	 */
	@Transactional(readOnly = true)
	public Map<String, String> resolvedForTrader(long userId, Set<String> roles, String brokerCode) {
		SettingsSnapshot snapshot = snapshotFor(userId, roles, clock.instant());
		Map<String, String> resolved = new HashMap<>();
		for (SettingDefinition d : definitions.findAll()) {
			String scope = d.getScopeType() == ScopeType.BROKER ? brokerCode : SettingDefinition.ALL;
			resolved.put(d.getKey(), snapshot.forTrader(d, scope, roles).value());
		}
		return resolved;
	}

	/** Every setting as it applies to the user, at all brokers and at each of {@code brokers}. */
	@Transactional(readOnly = true)
	public List<SettingView> forTrader(long userId, Set<String> roles, Collection<String> brokers) {
		List<String> scopes = scopes(brokers);
		SettingsSnapshot snapshot = snapshotFor(userId, roles, clock.instant());
		return definitions.findAllByOrderByDisplayOrder().stream()
				.map(d -> traderView(d, snapshot, scopes, roles))
				.toList();
	}

	public SettingView setOwn(long userId, Set<String> roles, String key, String scope, String value, String reason) {
		SettingDefinition definition = overridable(key);
		return changeOwn(userId, roles, definition, SettingRules.scope(definition, scope),
				SettingRules.normalize(definition, value), reason);
	}

	/** Removes the user's value at {@code scope} (and any pending change there): their roles' value applies. */
	public SettingView clearOwn(long userId, Set<String> roles, String key, String scope, String reason) {
		SettingDefinition definition = overridable(key);
		return changeOwn(userId, roles, definition, SettingRules.scope(definition, scope), null, reason);
	}

	@Transactional(readOnly = true)
	public List<HistoryEntry> ownHistory(long userId, String key) {
		List<SettingValue> rows = key == null || key.isBlank()
				? values.findByUserIdOrderByIdDesc(userId, HISTORY)
				: values.findByUserIdAndSettingKeyOrderByIdDesc(userId, key, HISTORY);
		return rows.stream().map(HistoryEntry::of).toList();
	}

	private SettingView changeOwn(long userId, Set<String> roles, SettingDefinition definition, String scope,
			String value, String reason) {
		Instant now = clock.instant();
		SettingsSnapshot before = snapshotFor(userId, roles, now);
		Slot slot = before.user(definition.getKey(), scope);
		if (value == null && slot.value() == null && slot.pending() == null) {
			return traderView(definition, before, List.of(scope), roles); // nothing to clear
		}

		SettingValue change = SettingValue.user(userId, definition.getKey(), scope, value, now, blankToNull(reason), now);
		String current = before.forTrader(definition, scope, roles).value();
		String next = before.with(change).forTrader(definition, scope, roles).value();
		if (current != null && next != null && SettingRules.loosens(definition, current, next)
				&& precommitted(before, roles)) {
			change = SettingValue.user(userId, definition.getKey(), scope, value, nextDay(now), blankToNull(reason), now);
		}
		values.save(change);
		return traderView(definition, before.with(change), List.of(scope), roles);
	}

	/** Pre-commitment is on only where an admin switched it on for one of the user's roles. */
	private boolean precommitted(SettingsSnapshot snapshot, Set<String> roles) {
		return definitions.findById(PRECOMMIT)
				.map(d -> Boolean.parseBoolean(snapshot.forTrader(d, SettingDefinition.ALL, roles).value()))
				.orElse(false);
	}

	private Instant nextDay(Instant now) {
		LocalDate today = LocalDate.ofInstant(now, clock.getZone());
		return today.plusDays(1).atStartOfDay(clock.getZone()).toInstant();
	}

	private SettingsSnapshot snapshotFor(long userId, Set<String> roles, Instant now) {
		List<SettingValue> rows = roles.isEmpty() ? values.findByUserIdOrderById(userId)
				: values.findForUser(userId, roles);
		return SettingsSnapshot.of(rows, now);
	}

	// ---------------------------------------------------------------- role defaults (admin)

	/** Every setting as the admin set it for {@code role}: empty where nothing is set yet. */
	@Transactional(readOnly = true)
	public List<SettingView> forRole(String role, Collection<String> brokers) {
		String roleCode = roleCode(role);
		List<String> scopes = scopes(brokers);
		SettingsSnapshot snapshot = SettingsSnapshot.of(values.findByRoleCodeOrderById(roleCode), clock.instant());
		return definitions.findAllByOrderByDisplayOrder().stream()
				.map(d -> roleView(d, snapshot, scopes, roleCode))
				.toList();
	}

	/** An admin's value applies at once (no pre-commitment): it sets the starting point for the role. */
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
			throw SettingsException.invalid("PRECOMMIT_ADMIN_ONLY",
					"Pre-commitment is a platform rule: traders cannot turn it off for themselves.");
		}
		definition.setTraderOverridable(traderOverridable, adminId, clock.instant());
		definitions.flush();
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
		SettingsSnapshot before = SettingsSnapshot.of(values.findByRoleCodeOrderById(roleCode), now);
		if (value == null && before.role(roleCode, definition.getKey(), scope).value() == null) {
			return roleView(definition, before, List.of(scope), roleCode); // nothing to clear
		}
		SettingValue change = SettingValue.role(roleCode, definition.getKey(), scope, value, now, adminId,
				blankToNull(reason), now);
		values.save(change);
		return roleView(definition, before.with(change), List.of(scope), roleCode);
	}

	// ---------------------------------------------------------------- views

	private static SettingView traderView(SettingDefinition d, SettingsSnapshot snapshot, List<String> scopes,
			Set<String> roles) {
		List<ScopeValue> result = new ArrayList<>();
		for (String scope : scopesOf(d, scopes)) {
			Resolved now = snapshot.forTrader(d, scope, roles);
			Slot own = snapshot.user(d.getKey(), scope);
			Resolved inherited = inheritedForTrader(d, snapshot, scope, roles);
			result.add(new ScopeValue(scope, now.value(), now.source(), now.sourceScope(), now.sourceRole(),
					own.value(), inherited.value(), inherited.source(), inherited.sourceRole(), own.pending()));
		}
		return new SettingView(DefinitionView.of(d), result);
	}

	/** What applies at {@code scope} without the trader's own value there. */
	private static Resolved inheritedForTrader(SettingDefinition d, SettingsSnapshot snapshot, String scope,
			Set<String> roles) {
		if (d.isTraderOverridable() && !scope.equals(SettingDefinition.ALL)) {
			String all = snapshot.user(d.getKey(), SettingDefinition.ALL).value();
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
			result.add(new ScopeValue(scope, now.value(), now.source(), now.sourceScope(), now.sourceRole(),
					own.value(), inherited.value(), inherited.source(), inherited.sourceRole(), own.pending()));
		}
		return new SettingView(DefinitionView.of(d), result);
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
			throw SettingsException.invalid("TOO_MANY_BROKERS", "Ask for at most " + MAX_BROKERS + " brokers.");
		}
		return List.copyOf(scopes);
	}

	// ---------------------------------------------------------------- lookups

	private static String roleCode(String role) {
		if (role == null || !ROLE.matcher(role.trim()).matches()) {
			throw SettingsException.invalid("ROLE_INVALID", "Choose a role, e.g. ROLE_TRADER.");
		}
		return role.trim();
	}

	private SettingDefinition find(String key) {
		return definitions.findById(key)
				.orElseThrow(() -> SettingsException.notFound("SETTING_NOT_FOUND", "No setting " + key));
	}

	private SettingDefinition overridable(String key) {
		SettingDefinition definition = find(key);
		if (!definition.isTraderOverridable()) {
			throw SettingsException.forbidden("SETTING_LOCKED",
					definition.getLabel() + " is set by the admin; traders cannot change it.");
		}
		return definition;
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.trim();
	}
}
