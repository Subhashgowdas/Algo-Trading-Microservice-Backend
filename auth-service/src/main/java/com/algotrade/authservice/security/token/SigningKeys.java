package com.algotrade.authservice.security.token;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanInitializationException;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import com.algotrade.authservice.auth.config.JwtProperties;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;

/**
 * The key that signs access tokens and the public keys services verify them with.
 * <p>
 * Each key's id ({@code kid}) is its RFC 7638 thumbprint, so it never needs configuring and two
 * different keys can never share an id. A rotation is: generate a new private key, list the old
 * public key in {@code app.jwt.previous-public-key-paths}, restart. Services pick up the new key
 * from the published set on the first token that carries its id.
 */
@Component
public class SigningKeys {

	private static final Logger log = LoggerFactory.getLogger(SigningKeys.class);
	private static final int MIN_KEY_BITS = 2048;

	private final RSAKey signingKey;
	private final JWKSet publicKeys;

	public SigningKeys(JwtProperties properties) {
		try {
			this.signingKey = signingKey(properties.getPrivateKeyPath());
			List<JWK> published = new ArrayList<>();
			published.add(signingKey.toPublicJWK());
			for (Resource previous : properties.getPreviousPublicKeyPaths()) {
				RSAKey key = publicKey(previous);
				if (!key.getKeyID().equals(signingKey.getKeyID())) {
					published.add(key);
				}
			}
			this.publicKeys = new JWKSet(published);
		} catch (IOException | GeneralSecurityException | JOSEException | IllegalArgumentException ex) {
			throw new BeanInitializationException(
					"Cannot load the JWT signing key (app.jwt.private-key-path, JWT_PRIVATE_KEY_PATH): " + ex.getMessage(), ex);
		}
		log.info("Access tokens signed with key {}; publishing {} key(s)", signingKey.getKeyID(), publicKeys.size());
	}

	/** Private and public parts of the active key; only the token issuer may see this. */
	public RSAKey signingKey() {
		return signingKey;
	}

	/** Public keys only, for /.well-known/jwks.json and auth-service's own token checks. */
	public JWKSet publicKeys() {
		return publicKeys;
	}

	private static RSAKey signingKey(Resource resource) throws IOException, GeneralSecurityException, JOSEException {
		byte[] der = pem(resource, "PRIVATE KEY");
		KeyFactory rsa = KeyFactory.getInstance("RSA");
		if (!(rsa.generatePrivate(new PKCS8EncodedKeySpec(der)) instanceof RSAPrivateCrtKey privateKey)) {
			throw new IllegalArgumentException("not an RSA private key with CRT parameters");
		}
		RSAPublicKey publicKey = (RSAPublicKey) rsa.generatePublic(
				new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent()));
		requireStrength(publicKey.getModulus());
		return identify(new RSAKey.Builder(publicKey).privateKey(privateKey));
	}

	private static RSAKey publicKey(Resource resource) throws IOException, GeneralSecurityException, JOSEException {
		RSAPublicKey key = (RSAPublicKey) KeyFactory.getInstance("RSA")
				.generatePublic(new X509EncodedKeySpec(pem(resource, "PUBLIC KEY")));
		requireStrength(key.getModulus());
		return identify(new RSAKey.Builder(key));
	}

	private static RSAKey identify(RSAKey.Builder builder) throws JOSEException {
		return builder.keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).keyIDFromThumbprint().build();
	}

	private static void requireStrength(BigInteger modulus) {
		if (modulus.bitLength() < MIN_KEY_BITS) {
			throw new IllegalArgumentException("RSA key is " + modulus.bitLength() + " bits; at least " + MIN_KEY_BITS
					+ " required");
		}
	}

	private static byte[] pem(Resource resource, String type) throws IOException {
		try (InputStream in = resource.getInputStream()) {
			String text = new String(in.readAllBytes(), StandardCharsets.US_ASCII);
			String begin = "-----BEGIN " + type + "-----";
			String end = "-----END " + type + "-----";
			int from = text.indexOf(begin);
			int to = text.indexOf(end);
			if (from < 0 || to < from) {
				throw new IllegalArgumentException(resource.getDescription() + " is not a PEM " + type);
			}
			return Base64.getMimeDecoder().decode(text.substring(from + begin.length(), to));
		}
	}
}
