package com.algotrade.orderservice.killswitch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.test.util.ReflectionTestUtils;

import com.algotrade.orderservice.support.MutableClock;

/** One switch per account and one for everything, over an in-memory table. */
class KillSwitchServiceTest {

	static final long USER = 7;

	final MutableClock clock = new MutableClock(Instant.parse("2026-12-18T05:00:00Z"), ZoneId.of("Asia/Kolkata"));
	final Map<KillSwitch.Key, KillSwitch> table = new LinkedHashMap<>();
	final List<KillSwitchEvent> events = new ArrayList<>();
	KillSwitchService service;

	@BeforeEach
	void setUp() {
		KillSwitchRepository repo = mock(KillSwitchRepository.class);
		when(repo.createIfAbsent(anyLong(), anyString(), anyLong(), any())).thenAnswer(call -> {
			KillSwitch.Key key = new KillSwitch.Key(call.getArgument(0), call.getArgument(1));
			if (table.containsKey(key)) {
				return 0;
			}
			KillSwitch ks = BeanUtils.instantiateClass(KillSwitch.class);
			ReflectionTestUtils.setField(ks, "userId", key.userId());
			ReflectionTestUtils.setField(ks, "scope", key.scope());
			table.put(key, ks);
			return 1;
		});
		when(repo.lock(anyLong(), anyString()))
				.thenAnswer(call -> Optional.ofNullable(table.get(new KillSwitch.Key(call.getArgument(0), call.getArgument(1)))));
		when(repo.findByUserIdIn(any())).thenAnswer(call -> {
			Collection<Long> users = call.getArgument(0);
			return table.values().stream().filter(k -> users.contains(k.getUserId())).toList();
		});
		KillSwitchEventRepository eventRepo = mock(KillSwitchEventRepository.class);
		when(eventRepo.save(any(KillSwitchEvent.class))).thenAnswer(call -> {
			events.add(call.getArgument(0));
			return call.getArgument(0);
		});
		service = new KillSwitchService(repo, eventRepo, clock);
	}

	@Test
	void anAccountsSwitchStopsThatAccountOnly() {
		service.engage(USER, "ZERODHA", "two losses", USER);

		assertThat(service.activeReason(USER, "ZERODHA")).isEqualTo("two losses");
		assertThat(service.activeReason(USER, "PAPER")).isNull();
		assertThat(service.view(USER, "ZERODHA").on()).isTrue();
		assertThat(service.view(USER, "PAPER").on()).isFalse();
		assertThat(service.view(USER, "PAPER").engaged()).containsExactly("ZERODHA");
		assertThat(events).extracting(KillSwitchEvent::getScope).containsExactly("ZERODHA");
	}

	@Test
	void stopEverythingStopsEveryAccount() {
		service.engage(USER, KillSwitch.ALL, null, USER);

		assertThat(service.activeReason(USER, "PAPER")).isEqualTo("you stopped all trading.");
		assertThat(service.activeReason(USER, "ZERODHA")).isEqualTo("you stopped all trading.");
		assertThat(service.view(USER, "ZERODHA").allOn()).isTrue();
		assertThat(service.view(USER, "ZERODHA").on()).isFalse();
	}

	@Test
	void thePlatformSwitchStopsEveryone() {
		service.engage(KillSwitch.PLATFORM, KillSwitch.ALL, "exchange outage", 1);

		assertThat(service.activeReason(USER, "PAPER")).contains("stopped for everyone").contains("exchange outage");
		assertThat(service.view(USER, "ZERODHA").platformOn()).isTrue();
		assertThat(service.view(USER, "ZERODHA").engaged()).isEmpty();
	}

	@Test
	void releasingOneAccountLeavesTheOthersOn() {
		service.engage(USER, "PAPER", null, USER);
		service.engage(USER, "ZERODHA", null, USER);

		service.release(USER, "PAPER", USER, true);

		assertThat(service.activeReason(USER, "PAPER")).isNull();
		assertThat(service.activeReason(USER, "ZERODHA")).isNotNull();
	}

	@Test
	void aHeldReleaseWaitsForTheNextDay() {
		service.engage(USER, "ZERODHA", null, USER);

		Instant off = service.release(USER, "ZERODHA", USER, false);

		assertThat(off).isEqualTo(Instant.parse("2026-12-18T18:30:00Z")); // midnight IST
		assertThat(service.activeReason(USER, "ZERODHA")).isNotNull();
		clock.advance(java.time.Duration.between(clock.instant(), off));
		assertThat(service.activeReason(USER, "ZERODHA")).isNull();
	}
}
