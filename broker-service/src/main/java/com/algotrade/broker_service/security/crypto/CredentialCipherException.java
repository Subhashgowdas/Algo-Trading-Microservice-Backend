package com.algotrade.broker_service.security.crypto;

/** A credential could not be encrypted or decrypted. Never carries secret material. */
public class CredentialCipherException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	public CredentialCipherException(String message) {
		super(message);
	}

	public CredentialCipherException(String message, Throwable cause) {
		super(message, cause);
	}
}
