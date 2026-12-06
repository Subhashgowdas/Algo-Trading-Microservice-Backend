package com.algotrade.authservice.security;

import java.time.Duration;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.util.WebUtils;

import com.algotrade.authservice.auth.config.JwtProperties;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The one place that reads, sets and clears the refresh-token cookie, so every endpoint
 * uses the same attributes.
 *
 * <p>{@code Secure} comes from {@code app.auth.refresh-cookie.secure} (default {@code true});
 * set {@code AUTH_COOKIE_SECURE=false} only for local development over plain http.
 */
@Component
public class RefreshTokenCookies {

	public static final String NAME = "refresh_token";
	private static final String PATH = "/api/auth";

	private final boolean secure;
	private final Duration lifetime;

	public RefreshTokenCookies(@Value("${app.auth.refresh-cookie.secure:true}") boolean secure,
			JwtProperties jwtProperties) {
		this.secure = secure;
		this.lifetime = Duration.ofSeconds(jwtProperties.getRefreshTokenLifetimeSeconds());
	}

	public Optional<String> read(HttpServletRequest request) {
		Cookie cookie = WebUtils.getCookie(request, NAME);
		return cookie == null || !StringUtils.hasText(cookie.getValue())
				? Optional.empty()
				: Optional.of(cookie.getValue());
	}

	public void set(HttpServletResponse response, String rawToken) {
		response.addHeader(HttpHeaders.SET_COOKIE, build(rawToken, lifetime).toString());
	}

	public void clear(HttpServletResponse response) {
		response.addHeader(HttpHeaders.SET_COOKIE, build("", Duration.ZERO).toString());
	}

	private ResponseCookie build(String value, Duration maxAge) {
		return ResponseCookie.from(NAME, value)
				.httpOnly(true)
				.secure(secure)
				.sameSite("Strict")
				.path(PATH)
				.maxAge(maxAge)
				.build();
	}
}
