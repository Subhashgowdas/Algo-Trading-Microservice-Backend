package com.algotrade.email.actuate;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

import com.algotrade.email.smtp.ProviderState;

/**
 * {@code /actuator/health} component {@code email}: UP while at least one provider can send, with
 * each provider's state. Reads what the sender and the login checks already know; it never
 * connects itself, so health probes cost nothing. Keep it out of the readiness group: a service
 * whose email is down still serves everything else.
 */
public final class EmailHealthIndicator implements HealthIndicator {

	private final List<ProviderState> providers;
	private final Clock clock;

	public EmailHealthIndicator(List<ProviderState> providers, Clock clock) {
		this.providers = providers;
		this.clock = clock;
	}

	@Override
	public Health health() {
		Instant now = clock.instant();
		Map<String, Object> details = new LinkedHashMap<>();
		boolean anyAvailable = false;
		for (ProviderState provider : providers) {
			anyAvailable |= provider.isAvailable(now);
			Map<String, Object> state = new LinkedHashMap<>();
			ProviderState.Status status = provider.status(now);
			state.put("status", status);
			if (status == ProviderState.Status.PAUSED) {
				state.put("pausedUntil", provider.pausedUntil());
			}
			if (provider.lastError() != null && status != ProviderState.Status.UP) {
				state.put("lastError", provider.lastError());
			}
			if (provider.lastSent() != null) {
				state.put("lastSent", provider.lastSent());
			}
			if (provider.lastChecked() != null) {
				state.put("lastChecked", provider.lastChecked());
			}
			details.put(provider.name(), state);
		}
		return (anyAvailable ? Health.up() : Health.down()).withDetails(details).build();
	}
}
