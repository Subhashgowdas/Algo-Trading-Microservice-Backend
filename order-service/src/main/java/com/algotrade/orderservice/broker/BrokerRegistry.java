package com.algotrade.orderservice.broker;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

/** The brokers switched on in this service, by code: PAPER always, live ones as configured. */
@Component
public class BrokerRegistry {

	private final Map<String, Broker> byCode;
	private final List<String> live;

	public BrokerRegistry(List<Broker> brokers) {
		this.byCode = brokers.stream().collect(Collectors.toUnmodifiableMap(Broker::code, Function.identity()));
		this.live = brokers.stream().filter(b -> !b.profile().simulated()).map(Broker::code)
				.sorted(Comparator.naturalOrder()).toList();
	}

	public Optional<Broker> find(String code) {
		return Optional.ofNullable(code == null ? null : byCode.get(code));
	}

	public Optional<BrokerProfile> profile(String code) {
		return find(code).map(Broker::profile);
	}

	/** The live brokers' codes, sorted. */
	public List<String> live() {
		return live;
	}

	/** The broker whose prices, charges and contracts apply to {@code code}'s account (paper: its feed). */
	public String marketCode(String code) {
		Optional<BrokerProfile> profile = profile(code);
		return profile.isPresent() ? profile.get().marketCode() : code; // null: simulated with no feed
	}

	/** Whether {@code code} is a simulated broker here. */
	public boolean simulated(String code) {
		return profile(code).map(BrokerProfile::simulated).orElse(false);
	}
}
