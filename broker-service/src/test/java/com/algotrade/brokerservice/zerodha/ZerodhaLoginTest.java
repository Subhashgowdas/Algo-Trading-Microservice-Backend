package com.algotrade.brokerservice.zerodha;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.http.HttpTimeoutException;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import com.algotrade.brokerservice.broker.BrokerLoginConfig;
import com.algotrade.brokerservice.broker.BrokerSession;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.security.util.Hashes;
import com.algotrade.brokerservice.service.BrokerRegistryService;

import tools.jackson.databind.json.JsonMapper;

/** Zerodha's login against a stubbed Kite: the calls it makes and what each refusal means. */
class ZerodhaLoginTest {

	private static final String API = "https://api.kite.trade";
	private static final String SESSION = API + "/session/token";
	private static final BrokerCredentials CREDENTIALS = new BrokerCredentials("ZERODHA", "7", "key-1234", "secret",
			null, "http://localhost:3000/ZERODHA/callback", "tok", null, Map.of());

	private MockRestServiceServer kite;
	private ZerodhaLogin login;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder();
		kite = MockRestServiceServer.bindTo(builder).build();
		BrokerRegistryService registry = mock(BrokerRegistryService.class);
		when(registry.getBroker("ZERODHA"))
				.thenReturn(new BrokerLoginConfig("ZERODHA", API + "/", "https://kite.zerodha.com/connect/login", 1));
		login = new ZerodhaLogin(builder.build(), registry, JsonMapper.builder().build());
	}

	@Test
	void theLoginPageCarriesTheKeyTheStateAndTheRedirect() {
		assertThat(login.loginUrl(CREDENTIALS, "s-1"))
				.startsWith("https://kite.zerodha.com/connect/login?v=3&api_key=key-1234")
				.contains("redirect_params=state%3Ds-1")
				.contains("redirect_uri=http://localhost:3000/ZERODHA/callback");
	}

	@Test
	void theRequestTokenIsExchangedWithItsChecksum() {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("api_key", "key-1234");
		form.add("request_token", "req-1");
		form.add("checksum", Hashes.sha256Hex("key-1234" + "req-1" + "secret"));
		kite.expect(requestTo(SESSION))
				.andExpect(method(HttpMethod.POST))
				.andExpect(header("X-Kite-Version", "3"))
				.andExpect(content().formData(form))
				.andRespond(withSuccess("{\"status\":\"success\",\"data\":{\"access_token\":\"daily\"}}",
						MediaType.APPLICATION_JSON));

		BrokerSession session = login.exchangeToken(CREDENTIALS, "req-1");

		assertThat(session.accessToken()).isEqualTo("daily");
		assertThat(session.expiresAt()).isNull(); // Kite does not say; the 06:00 IST rule decides
		kite.verify();
	}

	@Test
	void anAnswerWithoutATokenIsNoSession() {
		kite.expect(requestTo(SESSION)).andRespond(withSuccess("{\"status\":\"success\",\"data\":{}}",
				MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> login.exchangeToken(CREDENTIALS, "req-1"))
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(ErrorCode.SESSION_EXPIRED);
	}

	@Test
	void kitesRefusalsMapToOneErrorEach() {
		refused(HttpStatus.FORBIDDEN, "{\"error_type\":\"TokenException\",\"message\":\"Token is invalid or has expired.\"}",
				ErrorCode.SESSION_EXPIRED);
		refused(HttpStatus.FORBIDDEN, "{\"error_type\":\"TokenException\",\"message\":\"Invalid checksum\"}",
				ErrorCode.AUTHENTICATION_FAILED);
		refused(HttpStatus.FORBIDDEN, "{\"error_type\":\"PermissionException\",\"message\":\"IP not allowed\"}",
				ErrorCode.IP_NOT_WHITELISTED);
		refused(HttpStatus.BAD_REQUEST, "{\"error_type\":\"InputException\",\"message\":\"Missing api_key\"}",
				ErrorCode.VALIDATION_ERROR);
		refused(HttpStatus.TOO_MANY_REQUESTS, "", ErrorCode.RATE_LIMIT_EXCEEDED);
		refused(HttpStatus.SERVICE_UNAVAILABLE, "<html>down</html>", ErrorCode.BROKER_UNAVAILABLE);
	}

	@Test
	void noAnswerInTimeIsATimeoutAndIsNotRetried() {
		kite.expect(requestTo(SESSION)).andRespond(withException(new HttpTimeoutException("request timed out")));

		assertThatThrownBy(() -> login.exchangeToken(CREDENTIALS, "req-1"))
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(ErrorCode.NETWORK_TIMEOUT);
		kite.verify(); // exactly one request
	}

	@Test
	void logoutDeletesTheSessionWithTheToken() {
		kite.expect(requestTo(SESSION + "?api_key=key-1234&access_token=tok"))
				.andExpect(method(HttpMethod.DELETE))
				.andExpect(header("Authorization", "token key-1234:tok"))
				.andRespond(withSuccess("{\"status\":\"success\",\"data\":true}", MediaType.APPLICATION_JSON));

		login.logout(CREDENTIALS);

		kite.verify();
	}

	@Test
	void aSessionEndsAtSixNextMorningIst() {
		assertThat(login.sessionEndsAt(Instant.parse("2026-12-06T04:00:00Z")))
				.isEqualTo(Instant.parse("2026-12-07T00:30:00Z"));
	}

	private void refused(HttpStatus status, String body, ErrorCode expected) {
		kite.reset();
		kite.expect(requestTo(SESSION)).andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
		assertThatThrownBy(() -> login.exchangeToken(CREDENTIALS, "req-1"))
				.as("HTTP %s %s", status.value(), body)
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(expected);
	}
}
