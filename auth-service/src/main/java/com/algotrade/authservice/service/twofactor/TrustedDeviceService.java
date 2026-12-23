package com.algotrade.authservice.service.twofactor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.algotrade.authservice.auth.config.TwoFactorProperties;
import com.algotrade.authservice.entity.TrustedDevice;
import com.algotrade.authservice.repository.TrustedDeviceRepository;
import com.algotrade.authservice.service.token.ClientInfo;
import com.algotrade.authservice.util.OpaqueTokens;

/**
 * "Trust this browser for 30 days". The browser keeps a random token (the web app holds it in an
 * HttpOnly cookie); signing in with it skips the two-factor code for that user only. Forgotten on
 * a password reset, when two-factor is turned off, or from Settings.
 */
@Service
public class TrustedDeviceService {

	public record Issued(String token, Instant expiresAt) {}

	private final TrustedDeviceRepository devices;
	private final Duration lifetime;
	private final Clock clock;

	@Autowired
	public TrustedDeviceService(TrustedDeviceRepository devices, TwoFactorProperties properties) {
		this(devices, properties.trustedDeviceTtl(), Clock.systemUTC());
	}

	TrustedDeviceService(TrustedDeviceRepository devices, Duration lifetime, Clock clock) {
		this.devices = devices;
		this.lifetime = lifetime;
		this.clock = clock;
	}

	@Transactional
	public Issued trust(long userId, ClientInfo client) {
		String token = OpaqueTokens.generate();
		Instant now = clock.instant();
		TrustedDevice device = new TrustedDevice();
		device.setUserId(userId);
		device.setTokenHash(OpaqueTokens.sha256(token));
		device.setUserAgent(client.userAgent());
		device.setIpAddress(client.ipAddress());
		device.setCreatedAt(now);
		device.setLastUsedAt(now);
		device.setExpiresAt(now.plus(lifetime));
		devices.save(device);
		return new Issued(token, device.getExpiresAt());
	}

	/** True when the token is this user's, not forgotten and not expired. Notes the use. */
	@Transactional
	public boolean isTrusted(long userId, String token) {
		if (!OpaqueTokens.isWellFormed(token)) {
			return false;
		}
		Instant now = clock.instant();
		return devices.findByTokenHash(OpaqueTokens.sha256(token))
				.filter(device -> device.getUserId() == userId && !device.isRevoked() && device.getExpiresAt().isAfter(now))
				.map(device -> {
					device.setLastUsedAt(now);
					return true;
				})
				.orElse(false);
	}

	@Transactional(readOnly = true)
	public long count(long userId) {
		return devices.countLive(userId, clock.instant());
	}

	@Transactional
	public void forgetAll(long userId) {
		devices.revokeAllOfUser(userId);
	}
}
