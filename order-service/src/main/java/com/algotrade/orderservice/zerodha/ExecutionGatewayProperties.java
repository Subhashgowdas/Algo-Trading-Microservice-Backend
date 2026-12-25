package com.algotrade.orderservice.zerodha;

import java.net.URI;
import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The execution gateways that talk to the broker from a whitelisted IP, {@code app.execution-gateway.*}.
 *
 * @param urls           in order: the active one, then its standby; empty: order-service calls the
 *                       broker itself
 * @param internalApiKey the service key they expect (INTERNAL_API_KEY, the same value there)
 * @param connectTimeout short: a gateway that cannot be connected to has sent nothing
 * @param readTimeout    longer than the gateway's own wait for the broker, so the gateway's answer is
 *                       the one that counts; well below 30 s (see {@link ZerodhaProperties#readTimeout})
 */
@ConfigurationProperties("app.execution-gateway")
public record ExecutionGatewayProperties(
		@DefaultValue List<URI> urls,
		String internalApiKey,
		@DefaultValue("1s") Duration connectTimeout,
		@DefaultValue("12s") Duration readTimeout) {

	public ExecutionGatewayProperties {
		if (readTimeout.compareTo(Duration.ofSeconds(20)) > 0) {
			throw new IllegalArgumentException("app.execution-gateway.read-timeout must be at most 20s");
		}
	}

	public boolean enabled() {
		return !urls.isEmpty();
	}
}
