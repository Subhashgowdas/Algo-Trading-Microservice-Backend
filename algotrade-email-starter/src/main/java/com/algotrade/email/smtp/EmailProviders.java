package com.algotrade.email.smtp;

import java.util.List;

/** The configured providers in failover order, with their state; shared by sender, checks and health. */
public record EmailProviders(List<ProviderState> states) {

	public EmailProviders {
		states = List.copyOf(states);
	}
}
