package com.algotrade.brokerservice.internal;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.brokerservice.exception.BrokerException;
import com.algotrade.brokerservice.exception.ErrorCode;
import com.algotrade.brokerservice.model.BrokerCredentials;
import com.algotrade.brokerservice.service.CredentialService;
import com.algotrade.security.internal.InternalApiFilter;

import io.swagger.v3.oas.annotations.Hidden;

/**
 * A user's live broker session for order-service, which places their orders. Reached only with
 * the service key ({@link InternalApiFilter}); never from a browser, never in the API docs. The
 * token is decrypted here, sent once, and never logged.
 */
@Hidden
@RestController
@RequestMapping("/internal/v1/broker-sessions")
public class InternalSessionController {

	private static final Logger log = LoggerFactory.getLogger(InternalSessionController.class);

	/** What order-service needs to call the broker for the user. */
	public record SessionView(String apiKey, String accessToken, Instant expiresAt) {

		@Override
		public String toString() {
			return "SessionView[apiKey=" + apiKey + ", accessToken=***, expiresAt=" + expiresAt + "]";
		}
	}

	private final CredentialService credentials;

	public InternalSessionController(CredentialService credentials) {
		this.credentials = credentials;
	}

	@GetMapping("/{broker}/users/{userId}")
	public ResponseEntity<?> session(@PathVariable String broker, @PathVariable long userId) {
		BrokerCredentials active;
		try {
			active = credentials.getActiveCredentials(userId, broker);
		} catch (BrokerException e) {
			if (e.getErrorCode() == ErrorCode.AUTHENTICATION_FAILED || e.getErrorCode() == ErrorCode.SESSION_EXPIRED) {
				ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
						"User " + userId + " has no live " + broker.toUpperCase() + " session");
				problem.setProperty("code", "NO_SESSION");
				return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).body(problem);
			}
			throw e;
		}
		log.info("Gave user {}'s {} session to an internal caller", userId, active.brokerName());
		Instant expires = active.accessTokenExpiry() == null ? null : Instant.ofEpochMilli(active.accessTokenExpiry());
		return ResponseEntity.ok().cacheControl(CacheControl.noStore())
				.body(new SessionView(active.apiKey(), active.accessToken(), expires));
	}
}
