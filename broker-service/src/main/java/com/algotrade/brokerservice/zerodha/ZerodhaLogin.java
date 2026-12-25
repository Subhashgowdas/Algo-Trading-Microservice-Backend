package com.algotrade.brokerservice.zerodha;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.function.Supplier;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import com.algotrade.brokerservice.broker.BrokerFailures;
import com.algotrade.brokerservice.broker.BrokerLogin;
import com.algotrade.brokerservice.broker.BrokerLoginConfig;
import com.algotrade.brokerservice.broker.BrokerSession;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.security.util.Hashes;
import com.algotrade.brokerservice.service.BrokerRegistryService;
import com.algotrade.brokerservice.session.BrokerSessionRules;
import com.algotrade.brokerservice.zerodha.ZerodhaConstants.ErrorType;
import com.algotrade.brokerservice.zerodha.ZerodhaConstants.Field;
import com.algotrade.brokerservice.zerodha.ZerodhaConstants.Param;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Zerodha's daily login (Kite Connect v3): the login page, the request-token exchange, and the logout.
 * The API address and the login page come from Zerodha's published metadata.
 */
@Component
public class ZerodhaLogin implements BrokerLogin {

	private static final String EXCHANGE = "Zerodha login";
	private static final String LOGOUT = "Zerodha logout";

	private final RestClient http;
	private final BrokerRegistryService registry;
	private final ObjectMapper json;

	public ZerodhaLogin(RestClient brokerRestClient, BrokerRegistryService registry, ObjectMapper json) {
		this.http = brokerRestClient;
		this.registry = registry;
		this.json = json;
	}

	@Override
	public String code() {
		return ZerodhaConstants.BROKER_CODE;
	}

	/** Kite hands {@code redirect_params} (a URL-encoded query string) back to the redirect page. */
	@Override
	public String loginUrl(BrokerCredentials credentials, String state) {
		UriComponentsBuilder url = UriComponentsBuilder.fromUriString(config().authUrl())
				.queryParam(Param.VERSION, ZerodhaConstants.KITE_VERSION)
				.queryParam(Param.API_KEY, credentials.apiKey())
				.queryParam(Param.REDIRECT_PARAMS,
						UriUtils.encodeQueryParam(Param.STATE + "=" + state, StandardCharsets.UTF_8));
		if (credentials.redirectUrl() != null && !credentials.redirectUrl().isBlank()) {
			url.queryParam(Param.REDIRECT_URI, credentials.redirectUrl());
		}
		return url.build().toUriString();
	}

	/** The checksum is SHA-256 of api_key + request_token + api_secret. Kite does not say when the token ends. */
	@Override
	public BrokerSession exchangeToken(BrokerCredentials credentials, String requestToken) {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add(Param.API_KEY, credentials.apiKey());
		form.add(Param.REQUEST_TOKEN, requestToken);
		form.add(Param.CHECKSUM, Hashes.sha256Hex(credentials.apiKey() + requestToken + credentials.apiSecret()));

		String body = call(EXCHANGE, () -> http.post()
				.uri(config().baseUrl() + ZerodhaConstants.SESSION_TOKEN_PATH)
				.header(ZerodhaConstants.KITE_VERSION_HEADER, ZerodhaConstants.KITE_VERSION)
				.contentType(MediaType.APPLICATION_FORM_URLENCODED)
				.body(form)
				.retrieve()
				.onStatus(status -> status.isError(), (request, response) -> {
					throw refusal(EXCHANGE, response.getStatusCode().value(),
							new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8));
				})
				.body(String.class));

		String accessToken = text(read(body).path(Field.DATA).path(Param.ACCESS_TOKEN));
		if (accessToken == null) {
			throw BrokerException.builder(ErrorCode.SESSION_EXPIRED, "Zerodha did not return a session")
					.brokerCode(code())
					.build();
		}
		return new BrokerSession(accessToken, null);
	}

	@Override
	public void logout(BrokerCredentials credentials) {
		String url = UriComponentsBuilder.fromUriString(config().baseUrl() + ZerodhaConstants.SESSION_TOKEN_PATH)
				.queryParam(Param.API_KEY, credentials.apiKey())
				.queryParam(Param.ACCESS_TOKEN, credentials.accessToken())
				.encode()
				.build()
				.toUriString();
		call(LOGOUT, () -> http.delete()
				.uri(url)
				.header(ZerodhaConstants.KITE_VERSION_HEADER, ZerodhaConstants.KITE_VERSION)
				.header(HttpHeaders.AUTHORIZATION,
						ZerodhaConstants.AUTH_TOKEN_PREFIX + credentials.apiKey() + ":" + credentials.accessToken())
				.retrieve()
				.onStatus(status -> status.isError(), (request, response) -> {
					throw refusal(LOGOUT, response.getStatusCode().value(),
							new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8));
				})
				.toBodilessEntity());
	}

	@Override
	public Instant sessionEndsAt(Instant issuedAt) {
		return BrokerSessionRules.next(issuedAt, ZerodhaConstants.DAILY_RESET, ZerodhaConstants.IST);
	}

	// ------------------------------------------------------------------ helpers

	private BrokerLoginConfig config() {
		return registry.getBroker(code());
	}

	private <T> T call(String what, Supplier<T> request) {
		try {
			return request.get();
		} catch (BrokerException ex) {
			throw ex;
		} catch (RestClientException ex) {
			if (ex.getCause() instanceof BrokerException refused) {
				throw refused;
			}
			throw BrokerFailures.noAnswer(code(), what, ex);
		}
	}

	/** What Kite's refusal means: its {@code error_type}, or the status when the body says nothing. */
	BrokerException refusal(String what, int status, String body) {
		BrokerException common = BrokerFailures.byStatus(code(), what, status, body);
		if (common != null) {
			return common;
		}
		JsonNode root = readQuietly(body);
		String errorType = text(root.path(Field.ERROR_TYPE));
		String message = text(root.path(Field.MESSAGE));
		ErrorCode error = classify(errorType, message);
		String shown = switch (error) {
			case AUTHENTICATION_FAILED -> "Invalid broker credentials. Please verify your API key and API secret.";
			case SESSION_EXPIRED -> "Broker session expired or invalid. Please log in again.";
			case IP_NOT_WHITELISTED -> "Zerodha refused this server's IP address. Add it to the Kite app's allowed IPs.";
			default -> message != null ? message : what + ": Zerodha answered HTTP " + status;
		};
		return BrokerException.builder(error, shown)
				.brokerCode(code())
				.brokerErrorCode(errorType)
				.brokerRawMessage(body)
				.httpStatusCode(status)
				.build();
	}

	private static ErrorCode classify(String errorType, String message) {
		String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
		if (lower.contains("checksum")) {
			return ErrorCode.AUTHENTICATION_FAILED;
		}
		if (errorType == null) {
			return ErrorCode.INTERNAL_ERROR;
		}
		return switch (errorType) {
			case ErrorType.TOKEN -> ErrorCode.SESSION_EXPIRED;
			case ErrorType.NETWORK -> ErrorCode.BROKER_UNAVAILABLE;
			case ErrorType.PERMISSION -> lower.contains("ip") ? ErrorCode.IP_NOT_WHITELISTED : ErrorCode.AUTHENTICATION_FAILED;
			case ErrorType.INPUT -> ErrorCode.VALIDATION_ERROR;
			default -> ErrorCode.INTERNAL_ERROR;
		};
	}

	private JsonNode read(String body) {
		try {
			return json.readTree(body == null ? "" : body);
		} catch (RuntimeException ex) {
			throw BrokerException.builder(ErrorCode.INTERNAL_ERROR, "Zerodha's answer could not be read")
					.brokerCode(code())
					.cause(ex)
					.build();
		}
	}

	private JsonNode readQuietly(String body) {
		try {
			return json.readTree(body == null || body.isBlank() ? "{}" : body);
		} catch (RuntimeException ex) {
			return json.createObjectNode();
		}
	}

	private static String text(JsonNode node) {
		if (node == null || node.isMissingNode() || node.isNull()) {
			return null;
		}
		String value = node.asString("");
		return value.isBlank() ? null : value;
	}
}
