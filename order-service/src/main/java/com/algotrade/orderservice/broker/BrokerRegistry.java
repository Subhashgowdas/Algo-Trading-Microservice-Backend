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

	/**
	 * Whose instrument list {@code code}'s account uses: a live broker its own; a simulated one goes by its own
	 * code, which market-data-service answers with the list of the feed broker its trader is logged in to
	 * (instruments have the same names on every list). Null: simulated with no feed.
	 */
	public String listCode(String code) {
		return marketCode(code) == null ? null : code;
	}

	/** The broker whose instrument list and square-off times {@code code}'s accounts go by; null: simulated with no feed. */
	private String marketCode(String code) {
		Optional<BrokerProfile> profile = profile(code);
		return profile.isPresent() ? profile.get().marketCode() : code;
	}

	/** The broker whose charges and contract sizes apply to {@code userId}'s account at {@code code}; null: simulated with no feed. */
	public String marketCode(String code, long userId) {
		return marketCodes(code, userId).stream().findFirst().orElse(null);
	}

	/** As {@link #marketCode(String, long)}, then the others the account may go by (a live broker: only itself). */
	public List<String> marketCodes(String code, long userId) {
		return find(code).map(broker -> broker.marketCodes(userId))
				.orElseGet(() -> code == null || code.isBlank() ? List.of() : List.of(code));
	}

	/** Whether {@code code} is a simulated broker here. */
	public boolean simulated(String code) {
		return profile(code).map(BrokerProfile::simulated).orElse(false);
	}
}
