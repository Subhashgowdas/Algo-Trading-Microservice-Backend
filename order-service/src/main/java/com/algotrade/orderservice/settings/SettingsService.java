package com.algotrade.orderservice.settings;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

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
 * Trading settings: platform defaults set by admins, and each trader's own values on top.
 * Rules, all checked here:
 * <ul>
 *   <li>every value stays within the setting's min..max; a platform default also within its guard rail
 *       (e.g. risk per trade at least 1%)</li>
 *   <li>a trader may set only settings marked trader-overridable</li>
 *   <li>pre-commitment ({@code discipline.precommit.enabled}): a trader's change that takes more risk
 *       applies from the next day (midnight, exchange time); a stricter change applies at once</li>
 *   <li>nothing is updated or deleted: every change is a new row, so history is complete</li>
 * </ul>
 */
@Service
@Transactional
public class SettingsService {

	static final String PRECOMMIT = "discipline.precommit.enabled";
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

	// ---------------------------------------------------------------- a trader's own settings

	/**
	 * Every setting's value as it binds the user at {@code brokerCode} now, by key: what the
	 * discipline engine enforces.
	 */
	@Transactional(readOnly = true)
	public Map<String, String> resolvedForTrader(long userId, String brokerCode) {
		SettingsSnapshot snapshot = SettingsSnapshot.of(values.findPlatformAndUser(userId), clock.instant());
		Map<String, String> resolved = new HashMap<>();
		for (SettingDefinition d : definitions.findAll()) {
			String scope = d.getScopeType() == ScopeType.BROKER ? brokerCode : SettingDefinition.ALL;
			resolved.put(d.getKey(), snapshot.forTrader(d, scope).value());
		}
		return resolved;
	}


	/** Every setting as it applies to the user, at all brokers and at each of {@code brokers}. */
	@Transactional(readOnly = true)
	public List<SettingView> forTrader(long userId, Collection<String> brokers) {
		List<String> scopes = scopes(brokers);
		SettingsSnapshot snapshot = SettingsSnapshot.of(values.findPlatformAndUser(userId), clock.instant());
		return definitions.findAllByOrderByDisplayOrder().stream()
				.map(d -> traderView(d, snapshot, scopes))
				.toList();
	}

	public SettingView setOwn(long userId, String key, String scope, String value, String reason) {
		SettingDefinition definition = overridable(key);
		return changeOwn(userId, definition, SettingRules.scope(definition, scope),
				SettingRules.normalize(definition, value), reason);
	}

	/** Removes the user's value at {@code scope} (and any pending change there): the platform's applies. */
	public SettingView clearOwn(long userId, String key, String scope, String reason) {
		SettingDefinition definition = overridable(key);
		return changeOwn(userId, definition, SettingRules.scope(definition, scope), null, reason);
	}

	@Transactional(readOnly = true)
	public List<HistoryEntry> ownHistory(long userId, String key) {
		List<SettingValue> rows = key == null || key.isBlank()
				? values.findByUserIdOrderByIdDesc(userId, HISTORY)
				: values.findByUserIdAndSettingKeyOrderByIdDesc(userId, key, HISTORY);
		return rows.stream().map(HistoryEntry::of).toList();
	}

	private SettingView changeOwn(long userId, SettingDefinition definition, String scope, String value,
			String reason) {
		Instant now = clock.instant();
		SettingsSnapshot before = SettingsSnapshot.of(values.findPlatformAndUser(userId), now);
		Slot slot = before.user(definition.getKey(), scope);
		if (value == null && slot.value() == null && slot.pending() == null) {
			return traderView(definition, before, List.of(scope)); // nothing to clear
		}

		SettingValue change = SettingValue.user(userId, definition.getKey(), scope, value, now, blankToNull(reason), now);
		String current = before.forTrader(definition, scope).value();
		String next = before.with(change).forTrader(definition, scope).value();
		if (SettingRules.loosens(definition, current, next) && precommitted(before)) {
			change = SettingValue.user(userId, definition.getKey(), scope, value, nextDay(now), blankToNull(reason), now);
		}
		values.save(change);
		return traderView(definition, before.with(change), List.of(scope));
	}

	private boolean precommitted(SettingsSnapshot snapshot) {
		return definitions.findById(PRECOMMIT)
				.map(d -> Boolean.parseBoolean(snapshot.forTrader(d, SettingDefinition.ALL).value()))
				.orElse(false);
	}

	private Instant nextDay(Instant now) {
		LocalDate today = LocalDate.ofInstant(now, clock.getZone());
		return today.plusDays(1).atStartOfDay(clock.getZone()).toInstant();
	}

	// ---------------------------------------------------------------- platform defaults (admin)

	@Transactional(readOnly = true)
	public List<SettingView> forPlatform(Collection<String> brokers) {
		List<String> scopes = scopes(brokers);
		SettingsSnapshot snapshot = SettingsSnapshot.of(values.findPlatform(), clock.instant());
		return definitions.findAllByOrderByDisplayOrder().stream()
				.map(d -> platformView(d, snapshot, scopes))
				.toList();
	}

	/** Admin changes apply at once (no pre-commitment): they set the starting point for everyone. */
	public SettingView setPlatform(long adminId, String key, String scope, String value, String reason) {
		SettingDefinition definition = find(key);
		String normalized = SettingRules.normalize(definition, value);
		SettingRules.requireWithinGuard(definition, normalized);
		return changePlatform(adminId, definition, SettingRules.scope(definition, scope), normalized, reason);
	}

	/** Back to the product's default (or, for one broker, to the platform's all-brokers value). */
	public SettingView clearPlatform(long adminId, String key, String scope, String reason) {
		SettingDefinition definition = find(key);
		return changePlatform(adminId, definition, SettingRules.scope(definition, scope), null, reason);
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
	public List<HistoryEntry> platformHistory(String key) {
		List<SettingValue> rows = key == null || key.isBlank()
				? values.findByUserIdIsNullOrderByIdDesc(HISTORY)
				: values.findByUserIdIsNullAndSettingKeyOrderByIdDesc(key, HISTORY);
		return rows.stream().map(HistoryEntry::of).toList();
	}

	private SettingView changePlatform(long adminId, SettingDefinition definition, String scope, String value,
			String reason) {
		Instant now = clock.instant();
		SettingsSnapshot before = SettingsSnapshot.of(values.findPlatform(), now);
		if (value == null && before.platform(definition.getKey(), scope).value() == null) {
			return platformView(definition, before, List.of(scope)); // nothing to clear
		}
		SettingValue change = SettingValue.platform(definition.getKey(), scope, value, now, adminId,
				blankToNull(reason), now);
		values.save(change);
		return platformView(definition, before.with(change), List.of(scope));
	}

	// ---------------------------------------------------------------- views

	private static SettingView traderView(SettingDefinition d, SettingsSnapshot snapshot, List<String> scopes) {
		List<ScopeValue> result = new ArrayList<>();
		for (String scope : scopesOf(d, scopes)) {
			Resolved now = snapshot.forTrader(d, scope);
			Slot own = snapshot.user(d.getKey(), scope);
			Resolved inherited = inheritedForTrader(d, snapshot, scope);
			result.add(new ScopeValue(scope, now.value(), now.source(), now.sourceScope(), own.value(),
					inherited.value(), inherited.source(), own.pending()));
		}
		return new SettingView(DefinitionView.of(d), result);
	}

	/** What applies at {@code scope} without the trader's own value there. */
	private static Resolved inheritedForTrader(SettingDefinition d, SettingsSnapshot snapshot, String scope) {
		if (d.isTraderOverridable() && !scope.equals(SettingDefinition.ALL)) {
			String all = snapshot.user(d.getKey(), SettingDefinition.ALL).value();
			if (all != null) {
				return new Resolved(all, Source.USER, SettingDefinition.ALL);
			}
		}
		return snapshot.forPlatform(d, scope);
	}

	private static SettingView platformView(SettingDefinition d, SettingsSnapshot snapshot, List<String> scopes) {
		List<ScopeValue> result = new ArrayList<>();
		for (String scope : scopesOf(d, scopes)) {
			Resolved now = snapshot.forPlatform(d, scope);
			Slot own = snapshot.platform(d.getKey(), scope);
			Resolved inherited = scope.equals(SettingDefinition.ALL)
					? new Resolved(d.getDefaultValue(), Source.DEFAULT, null)
					: snapshot.forPlatform(d, SettingDefinition.ALL);
			result.add(new ScopeValue(scope, now.value(), now.source(), now.sourceScope(), own.value(),
					inherited.value(), inherited.source(), own.pending()));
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

	private SettingDefinition find(String key) {
		return definitions.findById(key)
				.orElseThrow(() -> SettingsException.notFound("SETTING_NOT_FOUND", "No setting " + key));
	}

	private SettingDefinition overridable(String key) {
		SettingDefinition definition = find(key);
		if (!definition.isTraderOverridable()) {
			throw SettingsException.forbidden("SETTING_LOCKED",
					definition.getLabel() + " is set by the platform; traders cannot change it.");
		}
		return definition;
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.trim();
	}
}
