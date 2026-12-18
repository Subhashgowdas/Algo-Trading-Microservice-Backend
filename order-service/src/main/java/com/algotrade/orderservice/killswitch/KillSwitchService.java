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
 * Kill switches: a user's own, and the platform's (an admin's, for everyone). On, a switch stops
 * new entries (the discipline engine's KILL_SWITCH check) and the order manager cancels entries
 * still waiting; open positions keep their stops and can always be closed.
 * <p>
 * Engaging is immediate. A trader's release, with pre-commitment on, waits until the next day:
 * the switch is for the moment one should not be trading, and that moment is not the time to
 * undo it. An admin's release is immediate.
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

	/** Why new entries are stopped for this user, or null if they are not. */
	@Transactional(readOnly = true)
	public String activeReason(long userId) {
		Instant now = clock.instant();
		Map<Long, KillSwitch> found = both(userId);
		KillSwitch platform = found.get(KillSwitch.PLATFORM);
		if (platform != null && platform.isOn(now)) {
			return "stopped for everyone by an admin" + (platform.getReason() == null ? "." : " (" + platform.getReason() + ").");
		}
		KillSwitch own = found.get(userId);
		if (own != null && own.isOn(now)) {
			return own.getReason() == null ? "you stopped trading." : own.getReason();
		}
		return null;
	}

	@Transactional(readOnly = true)
	public KillSwitchView view(long userId) {
		Instant now = clock.instant();
		Map<Long, KillSwitch> found = both(userId);
		KillSwitch own = found.get(userId);
		KillSwitch platform = found.get(KillSwitch.PLATFORM);
		boolean on = own != null && own.isOn(now);
		boolean platformOn = platform != null && platform.isOn(now);
		return new KillSwitchView(on, on ? own.getReason() : null, on ? own.getEngagedAt() : null,
				on ? own.getReleaseAt() : null, platformOn, platformOn ? platform.getReason() : null);
	}

	/** @param target a user id, or {@link KillSwitch#PLATFORM} */
	public void engage(long target, String reason, long by) {
		Instant now = clock.instant();
		KillSwitch ks = locked(target, by);
		String why = reason == null || reason.isBlank() ? null : reason.trim();
		ks.engage(why, by, now);
		events.save(new KillSwitchEvent(target, "ENGAGED", why, by, now));
	}

	/**
	 * @param immediate true for an admin, or when pre-commitment is off: off at once; else off from
	 *                  the next midnight in the exchange's zone
	 * @return when it is (or will be) off
	 */
	public Instant release(long target, long by, boolean immediate) {
		Instant now = clock.instant();
		KillSwitch ks = locked(target, by);
		if (!ks.isOn(now)) {
			return ks.getReleaseAt() != null && ks.isEngaged() ? ks.getReleaseAt() : now;
		}
		if (immediate) {
			ks.release(by, now);
			events.save(new KillSwitchEvent(target, "RELEASED", null, by, now));
			return now;
		}
		Instant nextDay = LocalDate.ofInstant(now, clock.getZone()).plusDays(1).atStartOfDay(clock.getZone()).toInstant();
		ks.releaseAt(nextDay, by, now);
		events.save(new KillSwitchEvent(target, "RELEASE_REQUESTED", "Off from " + nextDay, by, now));
		return nextDay;
	}

	private KillSwitch locked(long target, long by) {
		switches.createIfAbsent(target, by, clock.instant());
		return switches.lock(target).orElseThrow();
	}

	private Map<Long, KillSwitch> both(long userId) {
		return switches.findByUserIdIn(List.of(userId, KillSwitch.PLATFORM)).stream()
				.collect(Collectors.toMap(KillSwitch::getUserId, Function.identity()));
	}
}
