package com.algotrade.authservice.service.token;

import org.springframework.http.HttpHeaders;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The browser behind a login or refresh, shown on the Sessions page.
 * <p>
 * Behind the web app's BFF, the BFF forwards the browser's {@code User-Agent} and sets
 * {@code X-Forwarded-For}; Tomcat trusts that header only from private and loopback addresses
 * ({@code server.forward-headers-strategy: native}), so {@link HttpServletRequest#getRemoteAddr()}
 * is the browser's address.
 *
 * @param userAgent at most {@value #MAX_USER_AGENT} characters, or null
 * @param ipAddress at most {@value #MAX_IP} characters, or null
 */
public record ClientInfo(String userAgent, String ipAddress) {

	static final int MAX_USER_AGENT = 256;
	static final int MAX_IP = 45; // longest textual IPv6 form

	public static final ClientInfo UNKNOWN = new ClientInfo(null, null);

	public ClientInfo {
		userAgent = clean(userAgent, MAX_USER_AGENT);
		ipAddress = clean(ipAddress, MAX_IP);
	}

	public static ClientInfo of(HttpServletRequest request) {
		return new ClientInfo(request.getHeader(HttpHeaders.USER_AGENT), request.getRemoteAddr());
	}

	/** Trimmed, control characters removed (log and display safety), cut to {@code max}; blank becomes null. */
	private static String clean(String value, int max) {
		if (value == null) {
			return null;
		}
		String text = value.codePoints()
				.filter(c -> !Character.isISOControl(c))
				.collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
				.toString()
				.strip();
		if (text.isEmpty()) {
			return null;
		}
		return text.length() <= max ? text : text.substring(0, max);
	}
}
