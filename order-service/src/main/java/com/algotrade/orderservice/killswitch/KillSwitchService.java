package com.algotrade.orderservice.killswitch;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Kill switches: a user's own, per account (PAPER, or a live broker such as ZERODHA) and one that
 * stops everything (ALL), and the platform's (an admin's, for everyone). On, a switch stops new
 * entries on what it covers (the discipline engine's KILL_SWITCH check) and the order manager
 * cancels entries still waiting there; open positions keep their stops and can always be closed.
 * <p>
 * Engaging is immediate. A trader's release, with pre-commitment on, waits until the next day:
 * the switch is for the moment one should not be trading, and that moment is not the time to
 * undo it. An admin's release is immediate. (Which release is immediate is the caller's choice.)
 * <p>
 * The switches are shared tables (public), read and changed with no trading mode bound.
 */
@Service
@Transactional
public class KillSwitchService {

	private final KillSwitchRepository switches;
	private final KillSwitchEventRepository events;
	private final Clock clock;

	public KillSwitchService(KillSwitchRepository switches, KillSwitchEventRepository events, Clock clock) {
		this.switches = switches;
		this.events = events;
		this.clock = clock;
	}

	/**
	 * Why new entries at {@code brokerCode} are stopped for this user, or null if they are not: the
	 * platform's switch, the user's "stop everything", or that account's own switch.
	 */
	@Transactional(readOnly = true)
	public String activeReason(long userId, String brokerCode) {
		Instant now = clock.instant();
		Map<KillSwitch.Key, KillSwitch> found = of(userId);
		KillSwitch platform = found.get(new KillSwitch.Key(KillSwitch.PLATFORM, KillSwitch.ALL));
		if (platform != null && platform.isOn(now)) {
			return "stopped for everyone by an admin" + (platform.getReason() == null ? "." : " (" + platform.getReason() + ").");
		}
		KillSwitch all = found.get(new KillSwitch.Key(userId, KillSwitch.ALL));
		if (all != null && all.isOn(now)) {
			return all.getReason() == null ? "you stopped all trading." : all.getReason();
		}
		KillSwitch own = found.get(new KillSwitch.Key(userId, brokerCode));
		if (own != null && own.isOn(now)) {
			return own.getReason() == null ? "you stopped trading on " + brokerCode + "." : own.getReason();
		}
		return null;
	}

	@Transactional(readOnly = true)
	public KillSwitchView view(long userId, String scope) {
		Instant now = clock.instant();
		Map<KillSwitch.Key, KillSwitch> found = of(userId);
		KillSwitch own = found.get(new KillSwitch.Key(userId, scope));
		KillSwitch platform = found.get(new KillSwitch.Key(KillSwitch.PLATFORM, KillSwitch.ALL));
		KillSwitch all = found.get(new KillSwitch.Key(userId, KillSwitch.ALL));
		boolean on = own != null && own.isOn(now);
		boolean platformOn = platform != null && platform.isOn(now);
		List<String> engaged = found.values().stream()
				.filter(k -> k.getUserId() == userId && k.isOn(now))
				.map(KillSwitch::getScope).sorted().toList();
		return new KillSwitchView(scope, on, on ? own.getReason() : null, on ? own.getEngagedAt() : null,
				on ? own.getReleaseAt() : null, platformOn, platformOn ? platform.getReason() : null,
				all != null && all.isOn(now), engaged);
	}

	/** @param target a user id, or {@link KillSwitch#PLATFORM} (scope ALL) */
	public void engage(long target, String scope, String reason, long by) {
		Instant now = clock.instant();
		KillSwitch ks = locked(target, scope, by);
		String why = reason == null || reason.isBlank() ? null : reason.trim();
		ks.engage(why, by, now);
		events.save(new KillSwitchEvent(target, scope, "ENGAGED", why, by, now));
	}

	/**
	 * @param immediate true for an admin, or when pre-commitment does not hold the switch: off at once;
	 *                  else off from the next midnight in the exchange's zone
	 * @return when it is (or will be) off
	 */
	public Instant release(long target, String scope, long by, boolean immediate) {
		Instant now = clock.instant();
		KillSwitch ks = locked(target, scope, by);
		if (!ks.isOn(now)) {
			return ks.getReleaseAt() != null && ks.isEngaged() ? ks.getReleaseAt() : now;
		}
		if (immediate) {
			ks.release(by, now);
			events.save(new KillSwitchEvent(target, scope, "RELEASED", null, by, now));
			return now;
		}
		Instant nextDay = LocalDate.ofInstant(now, clock.getZone()).plusDays(1).atStartOfDay(clock.getZone()).toInstant();
		ks.releaseAt(nextDay, by, now);
		events.save(new KillSwitchEvent(target, scope, "RELEASE_REQUESTED", "Off from " + nextDay, by, now));
		return nextDay;
	}

	private KillSwitch locked(long target, String scope, long by) {
		switches.createIfAbsent(target, scope, by, clock.instant());
		return switches.lock(target, scope).orElseThrow();
	}

	/** The user's switches (every scope) and the platform's. */
	private Map<KillSwitch.Key, KillSwitch> of(long userId) {
		return switches.findByUserIdIn(List.of(userId, KillSwitch.PLATFORM)).stream()
				.collect(Collectors.toMap(k -> new KillSwitch.Key(k.getUserId(), k.getScope()), Function.identity()));
	}
}
