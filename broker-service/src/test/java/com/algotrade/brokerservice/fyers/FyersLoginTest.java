package com.algotrade.brokerservice.fyers;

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
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import com.algotrade.brokerservice.broker.BrokerLoginConfig;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.security.util.Hashes;
import com.algotrade.brokerservice.service.BrokerRegistryService;

/** Fyers' login against a stubbed Fyers: the calls it makes and what each refusal means. */
class FyersLoginTest {

	private static final String API = "https://api-t1.fyers.in/api/v3";
	private static final String VALIDATE = API + "/validate-authcode";
	private static final BrokerCredentials CREDENTIALS = new BrokerCredentials("FYERS", "7", "ABCD1234-200", "secret",
			null, "http://localhost:3000/fyers/callback", "tok", null, Map.of());

	private MockRestServiceServer fyers;
	private FyersLogin login;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder();
		fyers = MockRestServiceServer.bindTo(builder).build();
		BrokerRegistryService registry = mock(BrokerRegistryService.class);
		when(registry.getBroker("FYERS")).thenReturn(new BrokerLoginConfig("FYERS", API, API + "/generate-authcode", 1));
		login = new FyersLogin(builder.build(), registry, JsonMapper.builder().build());
	}

	@Test
	void theLoginPageCarriesTheAppTheRedirectAndTheState() {
		assertThat(login.loginUrl(CREDENTIALS, "s-1")).isEqualTo(API + "/generate-authcode?client_id=ABCD1234-200"
				+ "&redirect_uri=http%3A%2F%2Flocalhost%3A3000%2Ffyers%2Fcallback&response_type=code&state=s-1");
	}

	@Test
	void theCodeIsExchangedWithTheHashOfTheApp() {
		fyers.expect(requestTo(VALIDATE))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().json("{\"grant_type\":\"authorization_code\",\"appIdHash\":\""
						+ Hashes.sha256Hex("ABCD1234-200:secret") + "\",\"code\":\"auth-1\"}"))
				.andRespond(withSuccess("{\"s\":\"ok\",\"code\":200,\"message\":\"\",\"access_token\":\"daily\"}",
						MediaType.APPLICATION_JSON));

		assertThat(login.exchangeToken(CREDENTIALS, "auth-1").accessToken()).isEqualTo("daily");
		fyers.verify();
	}

	@Test
	void aRefusalMeansTheSameWithAnyHttpStatus() {
		refused(HttpStatus.OK, "{\"s\":\"error\",\"code\":-352,\"message\":\"Invalid app\"}", ErrorCode.AUTHENTICATION_FAILED);
		refused(HttpStatus.UNAUTHORIZED, "{\"s\":\"error\",\"code\":-5,\"message\":\"invalid app id hash\"}",
				ErrorCode.AUTHENTICATION_FAILED);
		refused(HttpStatus.UNAUTHORIZED, "{\"s\":\"error\",\"code\":-8,\"message\":\"token expired\"}", ErrorCode.SESSION_EXPIRED);
		refused(HttpStatus.OK, "{\"s\":\"error\",\"code\":-413,\"message\":\"invalid auth code\"}", ErrorCode.SESSION_EXPIRED);
		refused(HttpStatus.BAD_REQUEST, "{\"s\":\"error\",\"code\":-50,\"message\":\"Please provide a code\"}",
				ErrorCode.VALIDATION_ERROR);
		refused(HttpStatus.OK, "{\"s\":\"error\",\"code\":-429,\"message\":\"limit\"}", ErrorCode.RATE_LIMIT_EXCEEDED);
		refused(HttpStatus.TOO_MANY_REQUESTS, "", ErrorCode.RATE_LIMIT_EXCEEDED);
		refused(HttpStatus.BAD_GATEWAY, "<html>down</html>", ErrorCode.BROKER_UNAVAILABLE);
	}

	@Test
	void anAnswerWithoutATokenIsNoSession() {
		refused(HttpStatus.OK, "{\"s\":\"ok\",\"code\":200}", ErrorCode.SESSION_EXPIRED);
	}

	@Test
	void noAnswerInTimeIsATimeoutAndIsNotRetried() {
		fyers.expect(requestTo(VALIDATE)).andRespond(withException(new HttpTimeoutException("request timed out")));

		assertThatThrownBy(() -> login.exchangeToken(CREDENTIALS, "auth-1"))
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(ErrorCode.NETWORK_TIMEOUT);
		fyers.verify();
	}

	@Test
	void logoutEndsTheTokenOfThisApp() {
		fyers.expect(requestTo(API + "/logout"))
				.andExpect(method(HttpMethod.POST))
				.andExpect(header("Authorization", "ABCD1234-200:tok"))
				.andRespond(withSuccess("{\"s\":\"ok\",\"code\":200,\"message\":\"you are successfully logged out\"}",
						MediaType.APPLICATION_JSON));

		login.logout(CREDENTIALS);

		fyers.verify();
	}

	@Test
	void aSessionEndsAtHalfPastSixNextMorningIst() {
		assertThat(login.sessionEndsAt(Instant.parse("2026-12-06T04:00:00Z")))
				.isEqualTo(Instant.parse("2026-12-07T01:00:00Z"));
	}

	private void refused(HttpStatus status, String body, ErrorCode expected) {
		fyers.reset();
		fyers.expect(requestTo(VALIDATE))
				.andRespond(withStatus(status).contentType(MediaType.APPLICATION_JSON).body(body));
		assertThatThrownBy(() -> login.exchangeToken(CREDENTIALS, "auth-1"))
				.as("HTTP %s %s", status.value(), body)
				.extracting(ex -> ((BrokerException) ex).getErrorCode()).isEqualTo(expected);
	}
}
