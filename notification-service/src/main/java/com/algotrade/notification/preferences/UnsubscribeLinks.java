package com.algotrade.notification.preferences;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import com.algotrade.notification.config.NotificationProperties;

/**
 * The link in an email that turns emails of its kind off without signing in. It names the user and the
 * kind and is signed, so nobody can make one for somebody else; it can do nothing but that, so it does
 * not expire. Without a public address of this service ({@code app.unsubscribe.public-url}) emails have none.
 */
@Component
public class UnsubscribeLinks {

	static final String PATH = "/api/notifications/unsubscribe";
	/** For the examples templates are tried on. */
	public static final Map<String, Object> EXAMPLE = model(Optional.of("https://example.com" + PATH));
	private static final String ALGORITHM = "HmacSHA256";

	private final URI publicUrl;
	private final SecretKeySpec key;

	UnsubscribeLinks(NotificationProperties properties) {
		NotificationProperties.Unsubscribe settings = properties.unsubscribe();
		this.publicUrl = settings.publicUrl() == null || settings.publicUrl().toString().isBlank() ? null : settings.publicUrl();
		if (publicUrl != null && settings.secret().isBlank()) {
			throw new IllegalStateException("app.unsubscribe.public-url needs app.unsubscribe.secret (UNSUBSCRIBE_SECRET)");
		}
		this.key = publicUrl == null ? null : new SecretKeySpec(settings.secret().trim().getBytes(StandardCharsets.UTF_8), ALGORITHM);
	}

	public Optional<String> to(long userId, String templateCode) {
		return publicUrl == null ? Optional.empty() : Optional.of(UriComponentsBuilder.fromUri(publicUrl).path(PATH)
				.queryParam("user", userId).queryParam("kind", templateCode).queryParam("signature", sign(userId, templateCode))
				.build().toUriString());
	}

	boolean valid(long userId, String templateCode, String signature) {
		return publicUrl != null && MessageDigest.isEqual(sign(userId, templateCode).getBytes(StandardCharsets.US_ASCII),
				signature.getBytes(StandardCharsets.US_ASCII));
	}

	/** What every template may use: {@code {{#unsubscribe}} ... {{unsubscribeUrl}} ... {{/unsubscribe}}}. */
	public static Map<String, Object> model(Optional<String> link) {
		return Map.of("unsubscribe", link.isPresent(), "unsubscribeUrl", link.orElse(""));
	}

	/** The mail program's own unsubscribe button (RFC 8058: one click, no page). */
	public static Map<String, String> headers(Optional<String> link) {
		return link.map(url -> Map.of("List-Unsubscribe", "<" + url + ">", "List-Unsubscribe-Post", "List-Unsubscribe=One-Click"))
				.orElse(Map.of());
	}

	private String sign(long userId, String templateCode) {
		try {
			Mac mac = Mac.getInstance(ALGORITHM);
			mac.init(key);
			return Base64.getUrlEncoder().withoutPadding()
					.encodeToString(mac.doFinal(("unsubscribe|" + userId + "|" + templateCode).getBytes(StandardCharsets.UTF_8)));
		} catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}
}
