package com.algotrade.authservice.auth.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Two-factor sign-in ({@code app.two-factor.*}).
 *
 * @param required         every account must use an authenticator app: a user without one sets it
 *                         up during their next sign-in. False makes it optional (Settings, Security).
 * @param issuer           the name the authenticator app shows next to the account
 * @param challengeTtl     how long the step between password and code may take
 * @param setupTtl         the same while adding the authenticator app, which may first have to be installed
 * @param setupSecretTtl   how long a setup that was left keeps its secret: coming back shows the same QR
 *                         code, so the entry already in the user's app still works
 * @param trustedDeviceTtl how long "Trust this browser" skips the code
 * @param backupCodes      how many single-use backup codes a user gets
 * @param encryptionKey    32 random bytes, base64 ({@code openssl rand -base64 32}): encrypts the
 *                         authenticator secrets. Changing it disables every user's authenticator.
 * @param verifyAttempts   wrong codes allowed per user in {@code verifyWindow}; then the sign-in
 *                         attempt is cancelled
 * @param verifyWindow     window of the wrong-code limit
 */
@ConfigurationProperties(prefix = "app.two-factor")
public record TwoFactorProperties(
		@DefaultValue("true") boolean required,
		@DefaultValue("AlgoTrade") String issuer,
		@DefaultValue("10m") Duration challengeTtl,
		@DefaultValue("30m") Duration setupTtl,
		@DefaultValue("2h") Duration setupSecretTtl,
		@DefaultValue("30d") Duration trustedDeviceTtl,
		@DefaultValue("10") int backupCodes,
		String encryptionKey,
		@DefaultValue("5") int verifyAttempts,
		@DefaultValue("15m") Duration verifyWindow) {
}
