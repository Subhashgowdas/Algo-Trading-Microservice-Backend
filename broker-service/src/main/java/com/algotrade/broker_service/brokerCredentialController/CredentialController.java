package com.algotrade.broker_service.brokerCredentialController;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.broker_service.dto.BrokerCredentialRequest;
import com.algotrade.broker_service.dto.BrokerCredentialResponse;
import com.algotrade.broker_service.dto.OAuthExchangeRequest;
import com.algotrade.broker_service.service.BrokerExecutionContext;
import com.algotrade.broker_service.service.CredentialService;

import jakarta.validation.Valid;

/**
 * Original credential endpoints, kept so the current frontend keeps working.
 *
 * @deprecated use {@link com.algotrade.broker_service.controller.BrokerAccountController}
 *             ({@code /api/v1/broker/accounts/...}); remove once the frontend has moved.
 */
@Deprecated(forRemoval = true)
@RestController
@RequestMapping("/api/broker/credentials")
public class CredentialController {

	private static final long CLOCK_SKEW_MS = 30_000L;

	private final CredentialService credentialService;

	public CredentialController(CredentialService credentialService) {
		this.credentialService = credentialService;
	}

	/** 200 with session status and login URL, or 404 when no credentials are saved. */
	@GetMapping("/{brokerName}")
	public ResponseEntity<BrokerCredentialResponse> getCredentials(@PathVariable String brokerName) {
		long userId = BrokerExecutionContext.currentUserId();
		return credentialService.findCredentials(userId, brokerName)
				.map(credentials -> ResponseEntity.ok(new BrokerCredentialResponse(
						credentials.hasValidAccessToken(CLOCK_SKEW_MS),
						credentialService.loginUrl(userId, brokerName).loginUrl())))
				.orElseGet(() -> ResponseEntity.notFound().build());
	}

	@PostMapping("/saveCredentials")
	public ResponseEntity<Map<String, String>> saveCredentials(@Valid @RequestBody BrokerCredentialRequest request) {
		credentialService.saveCredentials(BrokerExecutionContext.currentUserId(), request.brokerName(),
				Map.of("apiKey", request.apiKey(), "apiSecret", request.apiSecret()));
		return ResponseEntity.status(HttpStatus.CREATED)
				.body(Map.of("message", "Broker credentials saved successfully"));
	}

	@GetMapping("/redirectUrl/{brokerName}")
	public ResponseEntity<Map<String, String>> getBrokerOuthRedirectUrl(@PathVariable String brokerName) {
		return ResponseEntity.ok(Map.of("redirectUrl", credentialService.redirectUrl(brokerName)));
	}

	@PostMapping("/oauth/exchange/callback")
	public ResponseEntity<Map<String, String>> generatExchangeAccessToken(
			@Valid @RequestBody OAuthExchangeRequest request) {
		credentialService.connectSession(BrokerExecutionContext.currentUserId(), request.brokerName(),
				request.requestToken());
		return ResponseEntity.ok(Map.of("message", "Access token generated and stored successfully"));
	}

}
