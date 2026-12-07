package com.algotrade.broker_service.controller;

import java.util.List;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.broker_service.dto.BrokerAccountView;
import com.algotrade.broker_service.dto.BrokerLoginUrlResponse;
import com.algotrade.broker_service.dto.BrokerSessionRequest;
import com.algotrade.broker_service.dto.BrokerSummary;
import com.algotrade.broker_service.dto.SaveCredentialsRequest;
import com.algotrade.broker_service.service.BrokerCatalogService;
import com.algotrade.broker_service.service.BrokerExecutionContext;
import com.algotrade.broker_service.service.BrokerLoginStateService;
import com.algotrade.broker_service.service.CredentialService;

import jakarta.validation.Valid;

/**
 * Broker accounts of the signed-in user (profile page: "Broker API credentials").
 * <p>
 * The user always comes from the access token, never from the request. Secret fields are
 * write-only: responses carry masked hints only.
 */
@RestController
@RequestMapping("/api/v1")
public class BrokerAccountController {

	private final BrokerCatalogService catalog;
	private final CredentialService credentials;
	private final BrokerLoginStateService loginStates;

	public BrokerAccountController(BrokerCatalogService catalog, CredentialService credentials,
			BrokerLoginStateService loginStates) {
		this.catalog = catalog;
		this.credentials = credentials;
		this.loginStates = loginStates;
	}

	/** Supported brokers and the credential form each one needs. */
	@GetMapping("/brokers")
	public List<BrokerSummary> brokers() {
		return catalog.listActiveBrokers();
	}

	@GetMapping("/broker/accounts")
	public List<BrokerAccountView> accounts() {
		return credentials.listAccounts(BrokerExecutionContext.currentUserId());
	}

	/** Saves (or replaces) the credentials for one broker. Ends any existing broker session. */
	@PutMapping("/broker/accounts/{broker}/credentials")
	public BrokerAccountView saveCredentials(@PathVariable String broker,
			@Valid @RequestBody SaveCredentialsRequest request) {
		return credentials.saveCredentials(BrokerExecutionContext.currentUserId(), broker, request.fields());
	}

	@DeleteMapping("/broker/accounts/{broker}")
	public ResponseEntity<Void> deleteAccount(@PathVariable String broker) {
		credentials.deleteAccount(BrokerExecutionContext.currentUserId(), broker);
		return ResponseEntity.noContent().build();
	}

	/**
	 * The broker's login page for the daily session. Each call starts a new login with its own
	 * {@code state}, valid for 10 minutes and usable once.
	 */
	@GetMapping("/broker/accounts/{broker}/login-url")
	public BrokerLoginUrlResponse loginUrl(@PathVariable String broker) {
		long userId = BrokerExecutionContext.currentUserId();
		return credentials.loginUrl(userId, broker, loginStates.issue(userId, broker));
	}

	/**
	 * Completes the broker login with the request token and the state from the redirect. The state
	 * is checked (and used up) before the broker is called.
	 */
	@PostMapping("/broker/accounts/{broker}/session")
	public BrokerAccountView connectSession(@PathVariable String broker,
			@Valid @RequestBody BrokerSessionRequest request) {
		long userId = BrokerExecutionContext.currentUserId();
		loginStates.consume(userId, broker, request.state());
		return credentials.connectSession(userId, broker, request.requestToken());
	}

	/** Forgets the broker session stored here (does not call the broker). */
	@DeleteMapping("/broker/accounts/{broker}/session")
	public ResponseEntity<Void> clearSession(@PathVariable String broker) {
		credentials.clearSession(BrokerExecutionContext.currentUserId(), broker);
		return ResponseEntity.noContent().build();
	}
}
