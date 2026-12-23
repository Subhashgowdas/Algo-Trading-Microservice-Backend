package com.algotrade.orderservice.broker;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

/** The adapters this service has, by broker code. */
@Component
public class Brokers {

	private final Map<String, BrokerAdapter> byCode;

	public Brokers(List<BrokerAdapter> adapters) {
		this.byCode = adapters.stream().collect(Collectors.toUnmodifiableMap(BrokerAdapter::code, Function.identity()));
	}

	public Optional<BrokerAdapter> find(String code) {
		return Optional.ofNullable(byCode.get(code));
	}

	/** A broker code as messages name it: ZERODHA is "Zerodha", PAPER "Paper". */
	public static String name(String code) {
		if (code == null || code.isEmpty()) {
			return code;
		}
		return code.charAt(0) + code.substring(1).toLowerCase(Locale.ROOT);
	}
}
