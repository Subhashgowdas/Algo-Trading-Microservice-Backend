package com.algotrade.broker_service.zerodhaBrokerAdapterImpl;

import java.nio.charset.StandardCharsets;
import java.time.ZonedDateTime;
import java.util.Locale;
import java.util.Map;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import com.algotrade.broker_service.brokerAdapter.core.AbstractBrokerAdapter;
import com.algotrade.broker_service.brokerAdapter.core.BrokerResilienceRegistry;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.EndpointAction;
import com.algotrade.broker_service.brokerAdapter.core.GenericBrokerMetadata.EndpointGroup;
import com.algotrade.broker_service.dto.BrokerTokenResponse;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.security.util.Hashes;
import com.algotrade.broker_service.service.BrokerRegistryService;
import com.algotrade.broker_service.zerodhaBrokerAdapterImpl.ZerodhaConstants.ErrorType;
import com.algotrade.broker_service.zerodhaBrokerAdapterImpl.ZerodhaConstants.Field;
import com.algotrade.broker_service.zerodhaBrokerAdapterImpl.ZerodhaConstants.Param;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Production Zerodha Kite Connect v3 adapter built on {@link AbstractBrokerAdapter}.
 *
 * Uses {@code GenericBrokerMetadata} for all shared metadata keys and
 * {@code ZerodhaConstants} for all Kite Connect v3–specific wire constants.
 */
@Component
public class ZerodhaAdapter extends AbstractBrokerAdapter {

	public ZerodhaAdapter(
			@Qualifier("brokerRestClient") RestClient brokerRestClient,
			@Qualifier("bulkDataRestClient") RestClient bulkDataRestClient,
			ObjectMapper objectMapper,
			BrokerRegistryService brokerRegistryService,
			BrokerResilienceRegistry resilienceRegistry) {
		super(brokerRestClient, bulkDataRestClient, objectMapper, brokerRegistryService, resilienceRegistry);
	}

	@Override
	public String getBrokerName() {
		return ZerodhaConstants.BROKER_CODE;
	}

	// ───────────────────────────────────────────────────────────────
	// Auth Headers & OAuth Session Lifecycle
	// ───────────────────────────────────────────────────────────────

	@Override
	protected void applyAuthHeaders(HttpHeaders headers, BrokerCredentials credentials) {
		headers.set(ZerodhaConstants.KITE_VERSION_HEADER, ZerodhaConstants.KITE_VERSION);
		headers.set(HttpHeaders.AUTHORIZATION,
				ZerodhaConstants.AUTH_TOKEN_PREFIX + credentials.apiKey() + ":" + credentials.accessToken());
	}

	@Override
	public String getAuthorizationUrl(String apiKey, String redirectUri, String state) {
		UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(config().authUrl())
				.queryParam(Param.VERSION, ZerodhaConstants.KITE_VERSION)
				.queryParam(Param.API_KEY, apiKey)
				// Kite appends redirect_params (a URL-encoded query string) to the redirect URL.
				.queryParam(Param.REDIRECT_PARAMS,
						UriUtils.encodeQueryParam(Param.STATE + "=" + state, StandardCharsets.UTF_8));
		if (redirectUri != null && !redirectUri.isBlank()) {
			builder.queryParam(Param.REDIRECT_URI, redirectUri);
		}
		return builder.build().toUriString();
	}

	@Override
	public BrokerTokenResponse exchangeRequestToken(
			String requestToken,
			String apiKey,
			String apiSecret,
			String redirectUri) {

		String checksum = Hashes.sha256Hex(apiKey + requestToken + apiSecret);

		MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
		body.add(Param.API_KEY, apiKey);
		body.add(Param.REQUEST_TOKEN, requestToken);
		body.add(Param.CHECKSUM, checksum);

		JsonNode response = executeUnauthenticatedEndpoint(
				EndpointGroup.AUTH,
				EndpointAction.TOKEN_EXCHANGE,
				body,
				MediaType.APPLICATION_FORM_URLENCODED,
				Map.of(ZerodhaConstants.KITE_VERSION_HEADER, ZerodhaConstants.KITE_VERSION)
				);

		String accessToken = textOrNull(response.path(Field.DATA).path(Param.ACCESS_TOKEN));
		if (accessToken == null || accessToken.isBlank()) {
			throw BrokerException.builder(ErrorCode.SESSION_EXPIRED, "Invalid token payload returned from Zerodha")
			.brokerCode(ZerodhaConstants.BROKER_CODE)
			.build();
		}

		return new BrokerTokenResponse(accessToken, nextSixAmIstEpochMillis());
	}

	@Override
	public void logout(BrokerCredentials credentials) {
		Map<String, String> query = Map.of(
				Param.API_KEY, credentials.apiKey(),
				Param.ACCESS_TOKEN, credentials.accessToken()
				);
		executeEndpoint(EndpointGroup.AUTH, EndpointAction.LOGOUT, Map.of(), query, null, null, credentials, null);
	}

	// ───────────────────────────────────────────────────────────────
	// Error Translation
	// ───────────────────────────────────────────────────────────────

	@Override
	protected BrokerException mapBrokerError(int httpStatusCode, String rawErrorBody, String correlationId) {
		try {
			JsonNode root = objectMapper.readTree(rawErrorBody);
			String errorType = textOrDefault(root.path(Field.ERROR_TYPE), "UnknownError");
			String rawMessage = textOrDefault(root.path(Field.MESSAGE), "Zerodha API returned HTTP " + httpStatusCode);
			ErrorCode canonical = classifyKiteError(errorType, rawMessage, httpStatusCode);
			String userMessage = switch (canonical) {
			case AUTHENTICATION_FAILED -> "Invalid broker credentials. Please verify your API Key and API Secret.";
			case SESSION_EXPIRED -> "Broker session expired or invalid. Please authorize again.";
			default -> rawMessage;
			};

			return BrokerException.builder(canonical, userMessage)
					.brokerCode(ZerodhaConstants.BROKER_CODE)
					.brokerErrorCode(errorType)
					.brokerRawMessage(rawErrorBody)
					.correlationId(correlationId)
					.httpStatusCode(httpStatusCode)
					.build();
		} catch (Exception ex) {
			return BrokerException.builder(ErrorCode.INTERNAL_ERROR, "Failed to parse Zerodha error response")
					.brokerCode(ZerodhaConstants.BROKER_CODE)
					.brokerRawMessage(rawErrorBody)
					.correlationId(correlationId)
					.httpStatusCode(httpStatusCode)
					.cause(ex)
					.build();
		}
	}

	/** Login and logout errors only: orders are placed by order-service, not here. */
	private ErrorCode classifyKiteError(String errorType, String message, int httpStatusCode) {
		if (httpStatusCode == 429) {
			return ErrorCode.RATE_LIMIT_EXCEEDED;
		}
		String msgLower = (message == null) ? "" : message.toLowerCase(Locale.ROOT);
		if (msgLower.contains("checksum")) {
			return ErrorCode.AUTHENTICATION_FAILED;
		}
		if (errorType == null) {
			return ErrorCode.INTERNAL_ERROR;
		}
		return switch (errorType) {
		case ErrorType.TOKEN -> ErrorCode.SESSION_EXPIRED;
		case ErrorType.NETWORK -> ErrorCode.BROKER_UNAVAILABLE;
		case ErrorType.PERMISSION -> msgLower.contains("ip") ? ErrorCode.IP_NOT_WHITELISTED : ErrorCode.AUTHENTICATION_FAILED;
		case ErrorType.INPUT -> ErrorCode.VALIDATION_ERROR;
		default -> ErrorCode.INTERNAL_ERROR;
		};
	}

	// ───────────────────────────────────────────────────────────────
	// Helpers
	// ───────────────────────────────────────────────────────────────

	private static long nextSixAmIstEpochMillis() {
		ZonedDateTime now = ZonedDateTime.now(ZerodhaConstants.IST_ZONE);
		ZonedDateTime sixAm = now.withHour(ZerodhaConstants.DAILY_TOKEN_EXPIRY_HOUR_IST)
				.withMinute(0).withSecond(0).withNano(0);
		if (!now.isBefore(sixAm)) {
			sixAm = sixAm.plusDays(1);
		}
		return sixAm.toInstant().toEpochMilli();
	}

	private static String textOrNull(JsonNode node) {
		if (node == null || node.isMissingNode() || node.isNull()) {
			return null;
		}
		String value = node.asString("");
		return value.isBlank() ? null : value;
	}

	private static String textOrDefault(JsonNode node, String fallback) {
		String val = textOrNull(node);
		return val != null ? val : fallback;
	}
}
