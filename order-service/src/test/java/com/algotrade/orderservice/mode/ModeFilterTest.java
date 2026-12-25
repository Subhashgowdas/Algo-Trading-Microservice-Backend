package com.algotrade.orderservice.mode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.CannotCreateTransactionException;

import com.algotrade.security.AuthenticatedUser;

import jakarta.servlet.FilterChain;
import tools.jackson.databind.json.JsonMapper;

class ModeFilterTest {

	final TraderModeService modes = mock(TraderModeService.class);
	final List<Optional<TradingMode>> seen = new ArrayList<>();
	final FilterChain chain = (request, response) -> seen.add(ModeContext.current());
	final List<Exception> failures = new ArrayList<>();
	MockHttpServletResponse response;

	@BeforeEach
	void signIn() {
		AuthenticatedUser user = new AuthenticatedUser(7, "t@example.com", Set.of("ROLE_TRADER"), Set.of("broker:trade"));
		SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(user, null));
		when(modes.current(anyLong())).thenReturn(TradingMode.LIVE);
	}

	@AfterEach
	void signOut() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void aTradingRequestRunsOnTheUsersSwitch() throws Exception {
		send(false, "GET", "/api/trading/plans", null);

		assertThat(seen).containsExactly(Optional.of(TradingMode.LIVE));
		assertThat(response.getHeader(ModeFilter.HEADER)).isEqualTo("LIVE");
	}

	@Test
	void aScreenOnTheOtherSideIsRefusedAndNothingRuns() throws Exception {
		send(false, "POST", "/api/trading/plans", "PAPER");

		assertThat(seen).isEmpty();
		assertThat(response.getStatus()).isEqualTo(409);
		assertThat(response.getContentAsString()).contains("MODE_CHANGED");
	}

	@Test
	void aScreenOnTheSameSidePasses() throws Exception {
		send(false, "POST", "/api/trading/baskets/3/place", "live");

		assertThat(seen).containsExactly(Optional.of(TradingMode.LIVE));
	}

	@Test
	void aModeThatIsNoModeIsRefused() throws Exception {
		send(false, "GET", "/api/trading/plans", "REAL");

		assertThat(seen).isEmpty();
		assertThat(response.getStatus()).isEqualTo(400);
		assertThat(response.getContentAsString()).contains("INVALID_MODE");
	}

	@Test
	void paperControlsAreAlwaysPaper() throws Exception {
		send(false, "PUT", "/api/paper/prices", null);
		assertThat(seen).containsExactly(Optional.of(TradingMode.PAPER));

		send(false, "PUT", "/api/paper/account", "LIVE");
		assertThat(response.getStatus()).isEqualTo(409);
		assertThat(seen).hasSize(1);
	}

	@Test
	void theSwitchAndTheKillSwitchRunOnNeitherSide() throws Exception {
		send(false, "PUT", "/api/trading/mode", "PAPER");
		send(false, "POST", "/api/trading/kill-switch", "PAPER");
		send(false, "GET", "/api/watchlists", null);
		send(false, "PUT", "/api/admin/settings/risk.perTrade.percent", null);

		assertThat(seen).containsExactly(Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
	}

	@Test
	void ownRulesFollowTheSwitchWithTheSameCheck() {
		try {
			send(false, "PUT", "/api/settings/me/risk.perTrade.percent", null);
			assertThat(seen).containsExactly(Optional.of(TradingMode.LIVE));

			send(false, "PUT", "/api/settings/me/risk.perTrade.percent", "PAPER");
			assertThat(response.getStatus()).isEqualTo(409);
			assertThat(response.getContentAsString()).contains("MODE_CHANGED");
			assertThat(seen).hasSize(1);
		} catch (Exception e) {
			throw new AssertionError(e);
		}
	}

	@Test
	void pricesAndInstrumentListsFollowTheSwitch() throws Exception {
		send(false, "GET", "/api/market/quotes", null);
		send(false, "GET", "/api/instruments/search", null);
		assertThat(seen).containsExactly(Optional.of(TradingMode.LIVE), Optional.of(TradingMode.LIVE));

		send(false, "GET", "/api/market/indices", "PAPER");
		assertThat(response.getStatus()).isEqualTo(409);
		assertThat(response.getContentAsString()).contains("MODE_CHANGED");
		assertThat(seen).hasSize(2);
	}

	@Test
	void onceRequiredARequestMustSayItsSide() throws Exception {
		send(true, "GET", "/api/trading/plans", null);

		assertThat(seen).isEmpty();
		assertThat(response.getStatus()).isEqualTo(400);
		assertThat(response.getContentAsString()).contains("MODE_REQUIRED");
	}

	@Test
	void withTheDatabaseAwayNothingRunsAndTheSharedHandlerAnswers() throws Exception {
		CannotCreateTransactionException away = new CannotCreateTransactionException("no connection");
		when(modes.current(anyLong())).thenThrow(away);

		send(false, "POST", "/api/trading/plans", "PAPER");

		assertThat(seen).isEmpty();
		assertThat(failures).containsExactly(away);
	}

	private void send(boolean headerRequired, String method, String path, String header) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		if (header != null) {
			request.addHeader(ModeFilter.HEADER, header);
		}
		response = new MockHttpServletResponse();
		new ModeFilter(modes, JsonMapper.builder().build(), headerRequired, (req, res, handler, failure) -> {
			failures.add(failure);
			return null;
		}).doFilter(request, response, chain);
	}
}
