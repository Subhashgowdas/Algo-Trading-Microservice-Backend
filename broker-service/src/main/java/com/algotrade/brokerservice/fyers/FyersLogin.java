package com.algotrade.brokerservice.fyers;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.algotrade.brokerservice.broker.BrokerFailures;
import com.algotrade.brokerservice.broker.BrokerLogin;
import com.algotrade.brokerservice.broker.BrokerLoginConfig;
import com.algotrade.brokerservice.broker.BrokerSession;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.fyers.FyersConstants.ErrorNumber;
import com.algotrade.brokerservice.fyers.FyersConstants.Field;
import com.algotrade.brokerservice.fyers.FyersConstants.Param;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.security.util.Hashes;
import com.algotrade.brokerservice.service.BrokerRegistryService;
import com.algotrade.brokerservice.session.BrokerSessionRules;

/**
 * Fyers' daily login (API v3): the login page, the exchange of its code for the day's token, and the logout. The
 * API key is the app ID (ABCD1234-200) and the API secret the app's secret ID. The API address and the login page
 * come from Fyers' published metadata.
 */
@Component
public class FyersLogin implements BrokerLogin {

	private static final String EXCHANGE = "Fyers login";
	private static final String LOGOUT = "Fyers logout";

	private final RestClient http;
	private final BrokerRegistryService registry;
	private final ObjectMapper json;

	public FyersLogin(RestClient brokerRestClient, BrokerRegistryService registry, ObjectMapper json) {
		this.http = brokerRestClient;
		this.registry = registry;
		this.json = json;
	}

	@Override
	public String code() {
		return FyersConstants.BROKER_CODE;
	}

	/** The redirect address must be the one saved in the Fyers app, character for character. */
	@Override
	public String loginUrl(BrokerCredentials credentials, String state) {
		return UriComponentsBuilder.fromUriString(config().authUrl())
				.queryParam(Param.CLIENT_ID, encoded(credentials.apiKey()))
				.queryParam(Param.REDIRECT_URI, encoded(credentials.redirectUrl()))
				.queryParam(Param.RESPONSE_TYPE, FyersConstants.RESPONSE_TYPE)
				.queryParam(Param.STATE, encoded(state))
				.build(true)
				.toUriString();
	}

	/** The app is proven by SHA-256 of {@code app_id:app_secret}. The token ends at the daily reset. */
	@Override
	public BrokerSession exchangeToken(BrokerCredentials credentials, String authCode) {
		JsonNode answer = call(EXCHANGE, () -> http.post()
				.uri(config().baseUrl() + FyersConstants.VALIDATE_PATH)
				.contentType(MediaType.APPLICATION_JSON)
				.body(Map.of(
						Param.GRANT_TYPE, FyersConstants.GRANT_TYPE,
						Param.APP_ID_HASH, Hashes.sha256Hex(credentials.apiKey() + ":" + credentials.apiSecret()),
						Param.CODE, authCode))
				.exchange((request, response) -> answer(EXCHANGE, response.getStatusCode().value(),
						new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8))));
		String accessToken = text(answer.path(Field.ACCESS_TOKEN));
		if (accessToken == null) {
			throw BrokerException.builder(ErrorCode.SESSION_EXPIRED, "Fyers did not return a session")
					.brokerCode(code())
					.build();
		}
		return new BrokerSession(accessToken, null);
	}

	/** Ends this app's token only; the user's other Fyers logins stay. */
	@Override
	public void logout(BrokerCredentials credentials) {
		call(LOGOUT, () -> http.post()
				.uri(config().baseUrl() + FyersConstants.LOGOUT_PATH)
				.header(HttpHeaders.AUTHORIZATION, credentials.apiKey() + ":" + credentials.accessToken())
				.exchange((request, response) -> answer(LOGOUT, response.getStatusCode().value(),
						new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8))));
	}

	@Override
	public Instant sessionEndsAt(Instant issuedAt) {
		return BrokerSessionRules.next(issuedAt, FyersConstants.DAILY_RESET, FyersConstants.IST);
	}

	// ------------------------------------------------------------------ helpers

	private BrokerLoginConfig config() {
		return registry.getBroker(code());
	}

	private <T> T call(String what, Supplier<T> request) {
		try {
			return request.get();
		} catch (RestClientException ex) {
			if (ex.getCause() instanceof BrokerException refused) {
				throw refused;
			}
			throw BrokerFailures.noAnswer(code(), what, ex);
		}
	}

	/** Fyers' answer; a refusal can come with HTTP 200 too, so its own status field decides. */
	private JsonNode answer(String what, int status, String body) {
		JsonNode root = readQuietly(body);
		if (status >= 200 && status < 300 && FyersConstants.STATUS_OK.equals(text(root.path(Field.STATUS)))) {
			return root;
		}
		throw refusal(what, status, root, body);
	}

	/** What Fyers' refusal means: its error code, or its message when the code says little. */
	private BrokerException refusal(String what, int status, JsonNode root, String body) {
		BrokerException common = BrokerFailures.byStatus(code(), what, status, body);
		if (common != null) {
			return common;
		}
		int number = root.path(Field.CODE).asInt(0);
		String message = text(root.path(Field.MESSAGE));
		ErrorCode error = classify(number, message, status);
		String shown = switch (error) {
			case AUTHENTICATION_FAILED -> "Fyers refused the app. Check the app ID and the secret ID.";
			case SESSION_EXPIRED -> "The Fyers login has expired or is not valid. Log in again.";
			case RATE_LIMIT_EXCEEDED -> "Fyers takes 10 logins in 2 minutes. Wait two minutes and log in again.";
			default -> message != null ? message : what + ": Fyers answered HTTP " + status;
		};
		return BrokerException.builder(error, shown)
				.brokerCode(code())
				.brokerErrorCode(number == 0 ? null : Integer.toString(number))
				.brokerRawMessage(body)
				.httpStatusCode(status)
				.build();
	}

	private static ErrorCode classify(int number, String message, int status) {
		String lower = message == null ? "" : message.toLowerCase(Locale.ROOT);
		if (lower.contains("hash") || lower.contains("app id") || lower.contains("appid") || lower.contains("client_id")) {
			return ErrorCode.AUTHENTICATION_FAILED;
		}
		return switch (number) {
			case ErrorNumber.TOKEN_EXPIRED, ErrorNumber.TOKEN_INVALID, ErrorNumber.TOKEN_NOT_AUTHENTICATED,
					ErrorNumber.TOKEN_REFUSED -> ErrorCode.SESSION_EXPIRED;
			case ErrorNumber.APP_ID_INVALID -> ErrorCode.AUTHENTICATION_FAILED;
			case ErrorNumber.INVALID_INPUT -> ErrorCode.VALIDATION_ERROR;
			case ErrorNumber.STANDARD_LIMIT, ErrorNumber.RATE_LIMIT -> ErrorCode.RATE_LIMIT_EXCEEDED;
			default -> status == 401 || lower.contains("auth code") || lower.contains("expired")
					? ErrorCode.SESSION_EXPIRED : ErrorCode.INTERNAL_ERROR;
		};
	}

	private JsonNode readQuietly(String body) {
		try {
			return json.readTree(body == null || body.isBlank() ? "{}" : body);
		} catch (RuntimeException ex) {
			return json.createObjectNode();
		}
	}

	private static String encoded(String value) {
		return UriUtils.encode(value == null ? "" : value, StandardCharsets.UTF_8);
	}

	private static String text(JsonNode node) {
		if (node == null || node.isMissingNode() || node.isNull()) {
			return null;
		}
		String value = node.asString("");
		return value.isBlank() ? null : value;
	}
}
