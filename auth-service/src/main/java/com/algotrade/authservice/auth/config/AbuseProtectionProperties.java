package com.algotrade.authservice.auth.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Limits that protect login and verification codes from guessing.
 * <p>
 * Wrong passwords are counted twice. Per account and client (email + IP), a low limit stops
 * guessing from one place without letting a stranger lock the owner out from elsewhere. Per
 * account from anywhere, a higher limit stops guessing spread over many IPs.
 *
 * @param loginPerIp              login attempts allowed per client IP in {@code loginPerIpWindow}
 * @param loginPerIpWindow        window for the per-IP login limit
 * @param loginFailuresPerClient  wrong passwords allowed per account from one client IP
 * @param loginFailuresPerEmail   wrong passwords allowed per account from all IPs together
 * @param loginFailureWindow      how long both failure locks last (counted from the first failure)
 * @param codeVerifyAttempts      verification-code checks allowed per email and purpose in
 *                                {@code codeVerifyWindow}; requesting a new code does not reset it
 * @param codeVerifyWindow        window for the code-check limit
 * @param codeEndpointPerIp       calls per client IP to any code endpoint (send or verify)
 * @param codeEndpointPerIpWindow window for the per-IP code endpoint limit
 */
@ConfigurationProperties(prefix = "app.security.abuse")
public record AbuseProtectionProperties(
		@DefaultValue("20") int loginPerIp,
		@DefaultValue("5m") Duration loginPerIpWindow,
		@DefaultValue("5") int loginFailuresPerClient,
		@DefaultValue("20") int loginFailuresPerEmail,
		@DefaultValue("15m") Duration loginFailureWindow,
		@DefaultValue("5") int codeVerifyAttempts,
		@DefaultValue("30m") Duration codeVerifyWindow,
		@DefaultValue("30") int codeEndpointPerIp,
		@DefaultValue("15m") Duration codeEndpointPerIpWindow) {
}
