package com.algotrade.notification.clients;

import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.algotrade.notification.config.NotificationProperties;
import com.algotrade.security.internal.InternalClients;

/** Where to reach a user, from auth-service at the moment of sending: a changed address is used at once. */
@Component
public class Contacts {

	private record Contact(String email) {}

	private final RestClient rest;

	Contacts(NotificationProperties properties) {
		NotificationProperties.Services services = properties.services();
		this.rest = InternalClients.create(services.authServiceUrl(), services.internalApiKey(), services.connectTimeout(),
				services.readTimeout(), "Reading email addresses from auth-service");
	}

	/** Empty: there is no such active user. auth-service away, or not answering as expected, is not that: it throws. */
	public Optional<String> emailOf(long userId) {
		Contact contact = rest.get().uri("/internal/v1/users/{id}/contact", userId).retrieve().body(Contact.class);
		return Optional.ofNullable(contact).map(Contact::email);
	}
}
