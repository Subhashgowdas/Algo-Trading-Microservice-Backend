package com.algotrade.broker_service.security.crypto;

import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Key ring for broker credential encryption ({@code app.credentials.encryption}).
 *
 * <pre>
 * app.credentials.encryption:
 *   active-key-id: 1          # new values are encrypted with this key
 *   keys:
 *     "1": base64 32-byte key # CREDENTIALS_ENCRYPTION_KEY
 * </pre>
 *
 * To rotate: add key "2", make it active, restart. Values written with key 1 still decrypt and
 * are re-encrypted with key 2 the next time they are saved; remove key 1 once none remain
 * ({@code SELECT count(*) FROM broker_accounts WHERE encrypted_credentials LIKE 'k1.%'}).
 */
@ConfigurationProperties(prefix = "app.credentials.encryption")
public record CredentialEncryptionProperties(int activeKeyId, Map<String, String> keys) {
}
