package com.algotrade.broker_service.serviceImpl;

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

import com.algotrade.broker_service.brokerAdapter.BrokerAdapter;
import com.algotrade.broker_service.cache.InstrumentListCache;
import com.algotrade.broker_service.exception.BrokerException;
import com.algotrade.broker_service.exception.ErrorCode;
import com.algotrade.broker_service.factory.BrokerAdapterFactory;
import com.algotrade.broker_service.model.BrokerCredentials;
import com.algotrade.broker_service.service.BrokerExecutionContext;
import com.algotrade.broker_service.service.CredentialService;
import com.algotrade.broker_service.session.TradingCalendar;
import com.algotrade.broker_service.session.TradingProperties;

/** A broker logout must always forget the stored session, whatever the broker or the token says. */
class BrokerServiceImplLogoutTest {

	private static final long USER = 7L;
	private static final String BROKER = "ZERODHA";

	private final CredentialService credentials = mock(CredentialService.class);
	private final BrokerAdapterFactory adapters = mock(BrokerAdapterFactory.class);
	private final BrokerAdapter adapter = mock(BrokerAdapter.class);
	private final BrokerServiceImpl service = new BrokerServiceImpl(credentials, adapters,
			new InstrumentListCache(new TradingCalendar(new TradingProperties(null, null, null, null, null))));

	@BeforeEach
	void setUp() {
		when(adapters.getAdapter(BROKER)).thenReturn(adapter);
		when(adapter.getBrokerName()).thenReturn(BROKER);
	}

	@Test
	void liveSessionIsEndedAtTheBrokerAndForgotten() {
		BrokerCredentials live = session(System.currentTimeMillis() + 3_600_000);
		when(credentials.findCredentials(USER, BROKER)).thenReturn(Optional.of(live));

		BrokerExecutionContext.runAs(USER, () -> service.logout(BROKER));

		verify(adapter).logout(live);
		verify(credentials).clearSession(USER, BROKER);
	}

	@Test
	void expiredSessionIsForgottenWithoutCallingTheBroker() {
		when(credentials.findCredentials(USER, BROKER))
				.thenReturn(Optional.of(session(System.currentTimeMillis() - 1_000)));

		BrokerExecutionContext.runAs(USER, () -> service.logout(BROKER));

		verify(adapter, never()).logout(any());
		verify(credentials).clearSession(USER, BROKER);
	}

	@Test
	void sessionIsForgottenWhenTheBrokerCannotBeReached() {
		BrokerCredentials live = session(System.currentTimeMillis() + 3_600_000);
		when(credentials.findCredentials(USER, BROKER)).thenReturn(Optional.of(live));
		doThrow(new BrokerException(ErrorCode.BROKER_UNAVAILABLE, "down")).when(adapter).logout(live);

		BrokerExecutionContext.runAs(USER, () -> service.logout(BROKER));

		verify(credentials).clearSession(USER, BROKER);
	}

	private static BrokerCredentials session(long expiresAtMillis) {
		return new BrokerCredentials(BROKER, String.valueOf(USER), "key", "secret", null,
				"http://localhost:3000/ZERODHA/callback", "token", expiresAtMillis, Map.of());
	}
}
