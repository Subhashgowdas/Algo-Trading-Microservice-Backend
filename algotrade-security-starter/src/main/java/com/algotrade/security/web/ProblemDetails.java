package com.algotrade.security.web;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The one error format of every AlgoTrade service: RFC 9457 {@code application/problem+json}.
 *
 * <pre>
 * {
 *   "type": "about:blank", "title": "Not Found", "status": 404,
 *   "detail": "No credentials saved for ZERODHA", "instance": "/api/v1/broker/accounts/zerodha",
 *   "code": "NOT_FOUND",            // stable, machine-readable; clients switch on this
 *   "requestId": "4f6c...",         // also in the X-Request-Id header and the logs
 *   "message": "No credentials saved for ZERODHA"   // = detail; kept for clients written before ProblemDetail
 * }
 * </pre>
 * Services add their own fields with {@link ProblemDetail#setProperty}, e.g. {@code fieldErrors}.
 */
public final class ProblemDetails {

	public static final String CODE = "code";
	public static final String REQUEST_ID = "requestId";
	/** Same text as {@code detail}. Deprecated for clients: read {@code detail}. */
	public static final String MESSAGE = "message";
	public static final String FIELD_ERRORS = "fieldErrors";

	private ProblemDetails() {}

	public static ProblemDetail of(HttpStatusCode status, String code, String detail) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		decorate(problem, code, currentRequest());
		return problem;
	}

	public static ResponseEntity<ProblemDetail> response(HttpStatusCode status, String code, String detail) {
		return response(of(status, code, detail));
	}

	public static ResponseEntity<ProblemDetail> response(ProblemDetail problem) {
		return ResponseEntity.status(problem.getStatus()).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem);
	}

	/** Adds code, requestId, message and instance; keeps any of them that is already set. */
	public static void decorate(ProblemDetail problem, String code, HttpServletRequest request) {
		Map<String, Object> properties = problem.getProperties();
		if (properties == null || !properties.containsKey(CODE)) {
			problem.setProperty(CODE, code);
		}
		String requestId = RequestIdFilter.current();
		if (requestId != null) {
			problem.setProperty(REQUEST_ID, requestId);
		}
		problem.setProperty(MESSAGE, problem.getDetail());
		if (problem.getInstance() == null && request != null) {
			problem.setInstance(URI.create(request.getRequestURI()));
		}
	}

	/** The JSON members in RFC order, for writers outside Spring MVC (the security filters). */
	public static Map<String, Object> toMap(ProblemDetail problem) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("type", problem.getType() == null ? "about:blank" : problem.getType().toString());
		body.put("title", problem.getTitle());
		body.put("status", problem.getStatus());
		if (problem.getDetail() != null) {
			body.put("detail", problem.getDetail());
		}
		if (problem.getInstance() != null) {
			body.put("instance", problem.getInstance().toString());
		}
		if (problem.getProperties() != null) {
			body.putAll(problem.getProperties());
		}
		return body;
	}

	private static HttpServletRequest currentRequest() {
		RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
		return attributes instanceof ServletRequestAttributes servlet ? servlet.getRequest() : null;
	}
}
