package com.algotrade.brokerservice.dto;

import java.util.List;

/** A broker the platform supports, with the credential form a user fills in to connect it. */
public record BrokerSummary(String brokerCode, String displayName, List<CredentialField> credentialFields) {
}
