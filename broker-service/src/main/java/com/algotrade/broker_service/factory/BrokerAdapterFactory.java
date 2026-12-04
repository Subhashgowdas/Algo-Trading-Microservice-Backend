package com.algotrade.broker_service.factory;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;

/**
 * O(1) immutable registry and resolver for all active {@link BrokerAdapter} implementations.
 *
 * Design guarantees:
 *  - Normalizes broker codes to uppercase at startup and lookup time.
 *  - Fails fast at startup if two adapter beans declare the same broker code.
 *  - Fails fast at runtime with {@link ErrorCode#BROKER_NOT_FOUND} instead of
 *    allocating fallback objects on every invalid lookup.
 */
@Service
public class BrokerAdapterFactory {

	private static final Logger log = LoggerFactory.getLogger(BrokerAdapterFactory.class);

	private final Map<String, BrokerAdapter> adapterRegistry;

	public BrokerAdapterFactory(List<BrokerAdapter> adapters) {
		this.adapterRegistry = adapters.stream()
				.collect(Collectors.toUnmodifiableMap(
						adapter -> normalizeBrokerCode(adapter.getBrokerName()),
						Function.identity(),
						(existing, duplicate) -> {
							throw new IllegalStateException(
									"Duplicate BrokerAdapter registration for broker code: "
											+ existing.getBrokerName()
											+ " (" + existing.getClass().getSimpleName()
											+ " vs " + duplicate.getClass().getSimpleName() + ")");
						}
						));

		log.info("Registered {} BrokerAdapter implementation(s): {}",
				adapterRegistry.size(), adapterRegistry.keySet());
	}

	/**
	 * Resolve the {@link BrokerAdapter} for the given broker code in O(1) time.
	 *
	 * @throws BrokerException with {@link ErrorCode#BROKER_NOT_FOUND} if unknown or blank
	 */
	public BrokerAdapter getAdapter(String brokerName) {
		String normalizedCode = normalizeBrokerCode(brokerName);
		BrokerAdapter adapter = adapterRegistry.get(normalizedCode);

		if (adapter == null) {
			log.warn("Requested broker adapter is not registered: {}", normalizedCode);
			throw BrokerException.builder(
					ErrorCode.BROKER_NOT_FOUND,
					"Broker is not supported or adapter is not enabled: " + normalizedCode)
			.brokerCode(normalizedCode)
			.build();
		}

		return adapter;
	}

	/**
	 * Returns true if an adapter is registered for the given broker code.
	 */
	public boolean isSupported(String brokerName) {
		if (brokerName == null || brokerName.isBlank()) {
			return false;
		}
		return adapterRegistry.containsKey(brokerName.trim().toUpperCase(Locale.ROOT));
	}

	/**
	 * Returns an immutable set of all registered canonical broker codes.
	 */
	public Set<String> getSupportedBrokers() {
		return adapterRegistry.keySet();
	}

	private static String normalizeBrokerCode(String brokerName) {
		if (brokerName == null || brokerName.isBlank()) {
			throw new BrokerException(ErrorCode.BROKER_NOT_FOUND, "Broker name must not be null or blank");
		}
		return brokerName.trim().toUpperCase(Locale.ROOT);
	}
}