package com.algotrade.authservice.service.ratelimit;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import com.algotrade.authservice.util.EmailAddresses;
import com.algotrade.authservice.auth.config.AbuseProtectionProperties;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.service.ratelimit.RateLimiter.Decision;
import com.algotrade.authservice.service.ratelimit.RateLimiter.Usage;

/**
 * Login and per-IP limits.
 *
 * <p>If Redis is unreachable these checks fail open (the request proceeds and an error is
 * logged): an outage must not lock the owner out, and bcrypt still slows guessing.
 * Verification codes are different: they live in Redis, so they fail closed in
 * {@code OtpServiceImpl}.
 */
@Service
public class AbuseProtectionService {

	private static final Logger log = LoggerFactory.getLogger(AbuseProtectionService.class);

	private final RateLimiter rateLimiter;
	private final AbuseProtectionProperties limits;

	public AbuseProtectionService(RateLimiter rateLimiter, AbuseProtectionProperties limits) {
		this.rateLimiter = rateLimiter;
		this.limits = limits;
	}

	/** Call before checking the password. Throws if this IP or this account is locked out. */
	public void checkLoginAllowed(String email, String clientIp) {
		try {
			Decision ip = rateLimiter.tryAcquire("login:ip:" + clientIp, limits.loginPerIp(), limits.loginPerIpWindow());
			if (!ip.allowed()) {
				log.warn("Login rate limit hit for ip={}", clientIp);
				throw new TooManyRequestsException("Too many login attempts. Try again later.", ip.retryAfter());
			}
			Usage failures = rateLimiter.peek(loginFailureKey(email));
			if (failures.count() >= limits.loginFailuresPerEmail()) {
				log.warn("Login blocked: account temporarily locked after {} failures", failures.count());
				throw new TooManyRequestsException("Too many failed attempts. Try again later.", failures.remaining());
			}
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; allowing login attempt", ex);
		}
	}

	public void recordLoginFailure(String email) {
		try {
			rateLimiter.tryAcquire(loginFailureKey(email), Integer.MAX_VALUE, limits.loginFailureWindow());
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; login failure not counted", ex);
		}
	}

	public void recordLoginSuccess(String email) {
		try {
			rateLimiter.reset(loginFailureKey(email));
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; login failures not reset", ex);
		}
	}

	/** Per-IP cap on the endpoints that send or check verification codes. */
	public void checkCodeEndpointAllowed(String clientIp) {
		try {
			Decision ip = rateLimiter.tryAcquire("code-endpoint:ip:" + clientIp,
					limits.codeEndpointPerIp(), limits.codeEndpointPerIpWindow());
			if (!ip.allowed()) {
				log.warn("Code endpoint rate limit hit for ip={}", clientIp);
				throw new TooManyRequestsException("Too many requests. Try again later.", ip.retryAfter());
			}
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; allowing code endpoint call", ex);
		}
	}

	private static String loginFailureKey(String email) {
		return "login:fail:" + normalize(email);
	}

	/** Rate-limit keys ignore case and surrounding spaces, so "A@x.com" can't dodge a limit on "a@x.com". */
	static String normalize(String email) {
		return email == null ? "" : EmailAddresses.normalize(email);
	}
}
