package com.algotrade.security.web;

import java.io.IOException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * 401 and 403 from the security filters, in the same problem+json format as controller errors,
 * with the RFC 6750 {@code WWW-Authenticate} challenge:
 * <ul>
 *   <li>401 {@code AUTHENTICATION_REQUIRED}, {@code Bearer}: no token.</li>
 *   <li>401 {@code INVALID_TOKEN}, {@code Bearer error="invalid_token"}: expired, forged, wrong issuer
 *       or audience. Either way the client refreshes its token or logs in again.</li>
 *   <li>403 {@code ACCESS_DENIED}, {@code Bearer error="insufficient_scope"}: valid token, but its
 *       scopes or roles do not allow this request.</li>
 * </ul>
 * The reason a token was refused is logged by Spring Security, never sent to the caller.
 */
public final class ProblemDetailSecurityHandlers {

	private final JsonMapper jsonMapper;

	public ProblemDetailSecurityHandlers(JsonMapper jsonMapper) {
		this.jsonMapper = jsonMapper;
	}

	public AuthenticationEntryPoint authenticationEntryPoint() {
		return (request, response, ex) -> {
			if (isTokenProblem(ex)) {
				write(request, response, HttpStatus.UNAUTHORIZED, "Bearer error=\"invalid_token\"", "INVALID_TOKEN",
						"The access token is invalid or has expired");
			} else {
				write(request, response, HttpStatus.UNAUTHORIZED, "Bearer", "AUTHENTICATION_REQUIRED",
						"Authentication required");
			}
		};
	}

	public AccessDeniedHandler accessDeniedHandler() {
		return (request, response, ex) -> write(request, response, HttpStatus.FORBIDDEN,
				"Bearer error=\"insufficient_scope\"", "ACCESS_DENIED", "Access denied");
	}

	private static boolean isTokenProblem(AuthenticationException ex) {
		return ex instanceof OAuth2AuthenticationException;
	}

	private void write(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String challenge,
			String code, String detail) throws IOException {
		if (response.isCommitted()) {
			return;
		}
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		ProblemDetails.decorate(problem, code, request);
		response.setStatus(status.value());
		response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		jsonMapper.writeValue(response.getOutputStream(), ProblemDetails.toMap(problem));
	}
}
