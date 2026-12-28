package com.algotrade.executiongateway;

import java.io.IOException;
import java.time.Clock;
import java.util.Map;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.executiongateway.BrokerLink.Answer;
import com.algotrade.executiongateway.NotSentException.Why;
import com.algotrade.security.brokersession.BrokerServiceProperties;
import com.algotrade.security.internal.InternalHeaders;
import com.algotrade.security.internal.InternalHeaders.BrokerCall;
import com.algotrade.security.web.ProblemDetails;

/**
 * {@code /internal/v1/brokers/{broker}/...}: the rest of the path, the query and the body are the
 * broker's own call, made for the user in {@value InternalHeaders#USER_ID}. Every answer says in
 * {@value InternalHeaders#BROKER_CALL} what became of it.
 */
@RestController
class BrokerCallController {

	private static final String PREFIX = "/internal/v1/brokers/";

	private final Map<String, BrokerLink> links;

	BrokerCallController(GatewayProperties properties, BrokerServiceProperties brokerService, Clock clock) {
		this.links = properties.brokers().entrySet().stream().collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,
				e -> new BrokerLink(e.getKey(), e.getValue(), brokerService, clock)));
	}

	@RequestMapping(path = PREFIX + "{broker}/**",
			method = { RequestMethod.GET, RequestMethod.POST, RequestMethod.PUT, RequestMethod.PATCH,
					RequestMethod.DELETE })
	ResponseEntity<byte[]> call(@PathVariable String broker, @RequestHeader(InternalHeaders.USER_ID) long userId,
			HttpServletRequest request) throws IOException {
		BrokerLink link = links.get(broker);
		if (link == null) {
			throw new NotSentException(Why.NOT_ALLOWED, "This gateway does not know the broker " + broker);
		}
		String path = request.getRequestURI().substring(request.getContextPath().length() + PREFIX.length() + broker.length());
		Answer answer = link.call(userId, HttpMethod.valueOf(request.getMethod()), path, request.getQueryString(),
				request.getContentType(), request.getInputStream().readAllBytes());
		ResponseEntity.BodyBuilder response = ResponseEntity.status(answer.status())
				.header(InternalHeaders.BROKER_CALL, BrokerCall.ANSWERED.name());
		if (answer.type() != null) {
			response.header(HttpHeaders.CONTENT_TYPE, answer.type().toString());
		}
		return response.body(answer.body());
	}

	@ExceptionHandler
	ResponseEntity<ProblemDetail> notSent(NotSentException e) {
		return problem(BrokerCall.NOT_SENT, e.why().status(), e.why().code(), e.getMessage());
	}

	@ExceptionHandler
	ResponseEntity<ProblemDetail> noAnswer(NoAnswerException e) {
		return problem(BrokerCall.NO_ANSWER, HttpStatus.GATEWAY_TIMEOUT, "BROKER_NO_ANSWER", e.getMessage());
	}

	private static ResponseEntity<ProblemDetail> problem(BrokerCall outcome, HttpStatus status, String code, String detail) {
		return ResponseEntity.status(status).header(InternalHeaders.BROKER_CALL, outcome.name())
				.body(ProblemDetails.of(status, code, detail));
	}
}
