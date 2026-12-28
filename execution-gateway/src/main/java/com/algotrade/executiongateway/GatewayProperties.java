package com.algotrade.executiongateway;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.http.HttpMethod;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/**
 * The brokers this gateway calls, {@code app.gateway.brokers.{CODE}}. Another broker is another entry
 * here, not code: what differs between brokers is their address, headers, limits and which calls may
 * pass; what an answer means is order-service's.
 */
@Validated
@ConfigurationProperties("app.gateway")
public record GatewayProperties(@NotEmpty Map<String, @Valid Broker> brokers) {

	/**
	 * @param baseUrl        the broker's API
	 * @param authorization  its Authorization header, with {@code {apiKey}} and {@code {accessToken}}
	 * @param headers        sent with every call
	 * @param connectTimeout past it nothing was sent
	 * @param readTimeout    past it the outcome is unknown; the call is never repeated
	 * @param ordersPerSecond calls marked {@code order} per login; order-service paces them already, this
	 *                       is the last cap
	 * @param maxWait        an order waits this long for its turn, then it is refused, not sent
	 * @param allow          the only calls that pass
	 */
	public record Broker(
			@NotNull URI baseUrl,
			@NotBlank String authorization,
			@DefaultValue Map<String, String> headers,
			@DefaultValue("2s") Duration connectTimeout,
			@DefaultValue("7s") Duration readTimeout,
			@Min(1) @DefaultValue("10") int ordersPerSecond,
			@DefaultValue("1s") Duration maxWait,
			@NotEmpty List<@Valid Allowed> allow) {

		/** The rule a call passes by, or null: it does not pass. */
		Allowed rule(HttpMethod method, String path) {
			for (Allowed rule : allow) {
				if (rule.methods().contains(method) && rule.path().matcher(path).matches()) {
					return rule;
				}
			}
			return null;
		}
	}

	/**
	 * @param path  the whole path, as a regular expression
	 * @param order counts against {@code orders-per-second}
	 */
	public record Allowed(@NotEmpty Set<HttpMethod> methods, @NotNull Pattern path, @DefaultValue("false") boolean order) {}
}
