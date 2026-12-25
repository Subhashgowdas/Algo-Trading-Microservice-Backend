package com.algotrade.brokerservice.broker;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.service.BrokerCatalogService;

/** Every {@link BrokerLogin} there is, by broker code. Two logins for one code stop the start. */
@Component
public class BrokerLogins {

	private static final Logger log = LoggerFactory.getLogger(BrokerLogins.class);

	private final Map<String, BrokerLogin> byCode;

	public BrokerLogins(List<BrokerLogin> logins) {
		this.byCode = logins.stream().collect(Collectors.toUnmodifiableMap(BrokerLogin::code, Function.identity(),
				(first, second) -> {
					throw new IllegalStateException("Two broker logins for " + first.code() + ": "
							+ first.getClass().getSimpleName() + " and " + second.getClass().getSimpleName());
				}));
		log.info("Broker logins: {}", byCode.keySet());
	}

	/** @throws BrokerException BROKER_NOT_FOUND when no broker has this code */
	public BrokerLogin get(String brokerCode) {
		String code = BrokerCatalogService.normalizeBrokerCode(brokerCode);
		BrokerLogin login = byCode.get(code);
		if (login == null) {
			throw BrokerException.builder(ErrorCode.BROKER_NOT_FOUND, "No login for broker " + code)
					.brokerCode(code)
					.build();
		}
		return login;
	}
}
