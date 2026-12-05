package com.algotrade.authservice.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import com.algotrade.authservice.service.jwt.JwtService;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.security.SignatureException;

/**
 * Unit-level check that the filter itself stops the request on every rejection,
 * independent of the authorization rules behind it (auth review C3).
 */
class InternalServiceTokenFilterTest {

	private final JwtService jwtService = mock(JwtService.class);
	private final InternalServiceTokenFilter filter = new InternalServiceTokenFilter(jwtService, Set.of("broker-service"));

	@AfterEach
	void clearContext() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void invalidTokenStopsTheChain() throws Exception {
		when(jwtService.validateToken(anyString())).thenThrow(new SignatureException("bad signature"));
		MockFilterChain chain = new MockFilterChain();
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request("Bearer forged"), response, chain);

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(chain.getRequest()).as("chain must not continue").isNull();
		assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
	}

	@Test
	void missingTokenStopsTheChain() throws Exception {
		MockFilterChain chain = new MockFilterChain();
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request(null), response, chain);

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(chain.getRequest()).isNull();
	}

	@Test
	void nonServiceTokenStopsTheChain() throws Exception {
		stubClaims("owner@example.com", null);
		MockFilterChain chain = new MockFilterChain();
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request("Bearer user-token"), response, chain);

		assertThat(response.getStatus()).isEqualTo(403);
		assertThat(chain.getRequest()).isNull();
	}

	@Test
	void allowedServiceTokenContinuesWithInternalRole() throws Exception {
		stubClaims("broker-service", Boolean.TRUE);
		MockFilterChain chain = new MockFilterChain();

		filter.doFilter(request("Bearer service-token"), new MockHttpServletResponse(), chain);

		assertThat(chain.getRequest()).isNotNull();
		assertThat(SecurityContextHolder.getContext().getAuthentication().getAuthorities())
				.extracting(Object::toString).containsExactly("ROLE_INTERNAL");
	}

	@SuppressWarnings("unchecked")
	private void stubClaims(String subject, Boolean service) {
		Claims claims = mock(Claims.class);
		when(claims.getSubject()).thenReturn(subject);
		when(claims.get(JwtService.SERVICE_CLAIM, Boolean.class)).thenReturn(service);
		Jws<Claims> jws = mock(Jws.class);
		when(jws.getPayload()).thenReturn(claims);
		when(jwtService.validateToken(anyString())).thenReturn(jws);
	}

	private static MockHttpServletRequest request(String authorization) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/internal/broker-credentials/ZERODHA");
		if (authorization != null) {
			request.addHeader(HttpHeaders.AUTHORIZATION, authorization);
		}
		return request;
	}
}
