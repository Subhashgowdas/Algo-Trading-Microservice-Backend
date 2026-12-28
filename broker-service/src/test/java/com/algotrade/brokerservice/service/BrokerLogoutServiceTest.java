package com.algotrade.brokerservice.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.algotrade.brokerservice.broker.BrokerLogin;
import com.algotrade.brokerservice.broker.BrokerLogins;
import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;

/** A broker logout must always forget the stored session, whatever the broker or the token says. */
class BrokerLogoutServiceTest {

	private static final long USER = 7L;
	private static final String BROKER = "ZERODHA";

	private final CredentialService credentials = mock(CredentialService.class);
	private final BrokerLogins logins = mock(BrokerLogins.class);
	private final BrokerLogin login = mock(BrokerLogin.class);
	private final BrokerLogoutService service = new BrokerLogoutService(credentials, logins);

	@BeforeEach
	void setUp() {
		when(logins.get(BROKER)).thenReturn(login);
		when(login.code()).thenReturn(BROKER);
	}

	@Test
	void liveSessionIsEndedAtTheBrokerAndForgotten() {
		BrokerCredentials live = session(System.currentTimeMillis() + 3_600_000);
		when(credentials.findCredentials(USER, BROKER)).thenReturn(Optional.of(live));

		service.logout(USER, BROKER);

		verify(login).logout(live);
		verify(credentials).clearSession(USER, BROKER);
	}

	@Test
	void expiredSessionIsForgottenWithoutCallingTheBroker() {
		when(credentials.findCredentials(USER, BROKER))
				.thenReturn(Optional.of(session(System.currentTimeMillis() - 1_000)));

		service.logout(USER, BROKER);

		verify(login, never()).logout(any());
		verify(credentials).clearSession(USER, BROKER);
	}

	@Test
	void sessionIsForgottenWhenTheBrokerCannotBeReached() {
		BrokerCredentials live = session(System.currentTimeMillis() + 3_600_000);
		when(credentials.findCredentials(USER, BROKER)).thenReturn(Optional.of(live));
		doThrow(new BrokerException(ErrorCode.BROKER_UNAVAILABLE, "down")).when(login).logout(live);

		service.logout(USER, BROKER);

		verify(credentials).clearSession(USER, BROKER);
	}

	private static BrokerCredentials session(long expiresAtMillis) {
		return new BrokerCredentials(BROKER, String.valueOf(USER), "key", "secret", null,
				"http://localhost:3000/ZERODHA/callback", "token", expiresAtMillis, Map.of());
	}
}
