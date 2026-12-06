package com.algotrade.authservice.controller;

import java.time.Duration;
import java.util.Map;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.algotrade.authservice.security.token.SigningKeys;

/**
 * The public keys services verify access tokens with (RFC 7517). Public on purpose: it holds no
 * secret. Services cache it and fetch it again when a token names a key id they do not know.
 */
@RestController
public class JwksController {

	public static final String PATH = "/.well-known/jwks.json";

	private final Map<String, Object> jwks;

	public JwksController(SigningKeys keys) {
		this.jwks = keys.publicKeys().toJSONObject(true); // public parts only
	}

	@GetMapping(PATH)
	public ResponseEntity<Map<String, Object>> jwks() {
		return ResponseEntity.ok()
				.cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
				.body(jwks);
	}
}
