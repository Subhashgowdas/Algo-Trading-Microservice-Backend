package com.algotrade.authservice.service.registration;

import java.time.Instant;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.entity.UserConsent;
import com.algotrade.authservice.entity.UserConsent.Type;
import com.algotrade.authservice.repository.UserConsentRepository;
import com.algotrade.authservice.service.token.ClientInfo;

/** The record of what a user agreed to at sign-up (DPDP Act): what, which version, when, from where. */
@Service
public class ConsentService {

	/** Version of the Terms, Privacy policy and Risk disclosure (web app /legal). Change with them. */
	public static final String DOCUMENT_VERSION = "2026-12-23";

	private final UserConsentRepository consents;

	public ConsentService(UserConsentRepository consents) {
		this.consents = consents;
	}

	/**
	 * The sign-up checkbox covers the Terms, the Privacy policy and the Risk disclosure; product
	 * emails are a separate, optional choice (recorded whether given or not).
	 */
	@Transactional
	public void recordSignup(long userId, boolean marketing, Instant acceptedAt, ClientInfo client) {
		consents.saveAll(List.of(
				consent(userId, Type.TERMS, true, acceptedAt, client),
				consent(userId, Type.PRIVACY, true, acceptedAt, client),
				consent(userId, Type.RISK_DISCLOSURE, true, acceptedAt, client),
				consent(userId, Type.MARKETING, marketing, acceptedAt, client)));
	}

	private static UserConsent consent(long userId, Type type, boolean granted, Instant at, ClientInfo client) {
		return new UserConsent(userId, type, DOCUMENT_VERSION, granted, at, client.ipAddress(), client.userAgent());
	}
}
