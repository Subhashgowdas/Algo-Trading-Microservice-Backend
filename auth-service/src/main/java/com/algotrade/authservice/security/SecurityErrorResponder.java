package com.algotrade.authservice.security;

import java.io.IOException;
import java.time.Instant;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import jakarta.servlet.http.HttpServletResponse;

/**
 * Writes JSON 401/403 bodies from the security layer, in the same shape as
 * {@code GlobalExceptionHandler}, so clients get one error format whether a request
 * was rejected by a filter or by a controller.
 */
final class SecurityErrorResponder {

	private SecurityErrorResponder() {}

	static void write(HttpServletResponse response, HttpStatus status, String message) throws IOException {
		if (response.isCommitted()) {
			return;
		}
		response.setStatus(status.value());
		response.setContentType(MediaType.APPLICATION_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write("{\"timestamp\":\"" + Instant.now()
				+ "\",\"status\":" + status.value()
				+ ",\"error\":\"" + status.getReasonPhrase()
				+ "\",\"message\":\"" + escape(message) + "\"}");
	}

	static AuthenticationEntryPoint unauthorized() {
		return (request, response, ex) -> write(response, HttpStatus.UNAUTHORIZED, "Authentication required");
	}

	static AccessDeniedHandler forbidden() {
		return (request, response, ex) -> write(response, HttpStatus.FORBIDDEN, "Access denied");
	}

	private static String escape(String value) {
		return value.replace("\\", "\\\\").replace("\"", "\\\"");
	}
}
