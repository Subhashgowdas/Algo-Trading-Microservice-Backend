package com.algotrade.broker_service.dto;

/**
 * One input of a broker's credential form, from {@code broker_metadata.credential_fields}.
 * {@code secret} values are write-only: they are never returned, only reported as set.
 */
public record CredentialField(String name, String label, boolean secret, boolean required, int maxLength) {
}
