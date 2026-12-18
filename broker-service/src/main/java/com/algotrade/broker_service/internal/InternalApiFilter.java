package com.algotrade.broker_service.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Guards {@code /internal/**}: the caller must send the shared service key in
 * {@value #HEADER}. Compared in constant time; with no key configured the whole internal API
 * answers 404, so it is off unless deliberately turned on.
 */
public class InternalApiFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Internal-Key";

	private static final Logger log = LoggerFactory.getLogger(InternalApiFilter.class);

	private final InternalApiProperties properties;

	public InternalApiFilter(InternalApiProperties properties) {
		this.properties = properties;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return !request.getRequestURI().startsWith(request.getContextPath() + "/internal/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
		if (!properties.enabled()) {
			problem(response, 404, "NOT_FOUND", "No such endpoint");
			return;
		}
		String given = request.getHeader(HEADER);
		if (given == null || !MessageDigest.isEqual(sha256(given), sha256(properties.apiKey().trim()))) {
			log.warn("Internal API call to {} with {} service key from {}", request.getRequestURI(),
					given == null ? "no" : "a wrong", request.getRemoteAddr());
			problem(response, 401, "INTERNAL_KEY_INVALID", "A valid service key is required");
			return;
		}
		chain.doFilter(request, response);
	}

	private static byte[] sha256(String value) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
		} catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	private static void problem(HttpServletResponse response, int status, String code, String detail)
			throws IOException {
		response.setStatus(status);
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.getWriter().write("{\"status\":" + status + ",\"code\":\"" + code + "\",\"detail\":\"" + detail + "\"}");
	}
}
