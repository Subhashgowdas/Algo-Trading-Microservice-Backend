package com.algotrade.broker_service.dto;

/** Where to send the user to log in to the broker, and where the broker sends them back. */
public record BrokerLoginUrlResponse(String loginUrl, String redirectUrl) {
}
