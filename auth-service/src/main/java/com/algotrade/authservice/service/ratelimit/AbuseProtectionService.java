package com.algotrade.authservice.service.ratelimit;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import com.algotrade.authservice.auth.config.AbuseProtectionProperties;
import com.algotrade.authservice.exception.TooManyRequestsException;
import com.algotrade.authservice.service.ratelimit.RateLimiter.Decision;
import com.algotrade.authservice.service.ratelimit.RateLimiter.Usage;
import com.algotrade.authservice.util.EmailAddresses;

/**
 * Login and per-IP limits. Client addresses go through {@link ClientIps} and email addresses
 * through {@link EmailAddresses#fingerprint}, so keys hold neither raw IPv6 addresses nor emails:
 * <pre>
 * auth:rl:login:ip:{client}                      login attempts per client
 * auth:rl:login:fail:client:{email}:{client}     wrong passwords per account and client
 * auth:rl:login:fail:email:{email}               wrong passwords per account, all clients
 * auth:rl:code-endpoint:ip:{client}              code endpoint calls per client
 * </pre>
 * If Redis is unreachable these checks fail open (the request proceeds and an error is
 * logged): an outage must not lock the owner out, and bcrypt still slows guessing.
 * Verification codes are different: they live in Redis, so they fail closed in
 * {@code OtpServiceImpl}.
 */
@Service
public class AbuseProtectionService {

	private static final Logger log = LoggerFactory.getLogger(AbuseProtectionService.class);
	private static final String LOCKED = "Too many failed attempts. Try again later.";

	private final RateLimiter rateLimiter;
	private final AbuseProtectionProperties limits;

	public AbuseProtectionService(RateLimiter rateLimiter, AbuseProtectionProperties limits) {
		this.rateLimiter = rateLimiter;
		this.limits = limits;
	}

	/** Call before checking the password. Throws if this client, or this account, is locked out. */
	public void checkLoginAllowed(String email, String remoteAddr) {
		String client = ClientIps.key(remoteAddr);
		try {
			Decision ip = rateLimiter.tryAcquire("login:ip:" + client, limits.loginPerIp(), limits.loginPerIpWindow());
			if (!ip.allowed()) {
				log.warn("Login rate limit hit for client={}", client);
				throw new TooManyRequestsException("Too many login attempts. Try again later.", ip.retryAfter());
			}
			Usage fromClient = rateLimiter.peek(clientFailureKey(email, client));
			if (fromClient.count() >= limits.loginFailuresPerClient()) {
				log.warn("Login blocked for this client: {} failures", fromClient.count());
				throw new TooManyRequestsException(LOCKED, fromClient.remaining());
			}
			Usage overall = rateLimiter.peek(emailFailureKey(email));
			if (overall.count() >= limits.loginFailuresPerEmail()) {
				log.warn("Login blocked for the account from every client: {} failures", overall.count());
				throw new TooManyRequestsException(LOCKED, overall.remaining());
			}
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; allowing login attempt", ex);
		}
	}

	public void recordLoginFailure(String email, String remoteAddr) {
		String client = ClientIps.key(remoteAddr);
		try {
			rateLimiter.tryAcquire(clientFailureKey(email, client), Integer.MAX_VALUE, limits.loginFailureWindow());
			rateLimiter.tryAcquire(emailFailureKey(email), Integer.MAX_VALUE, limits.loginFailureWindow());
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; login failure not counted", ex);
		}
	}

	/** After a correct password, or a password reset: clears this client's and the account's failures. */
	public void recordLoginSuccess(String email, String remoteAddr) {
		String client = ClientIps.key(remoteAddr);
		try {
			rateLimiter.reset(clientFailureKey(email, client));
			rateLimiter.reset(emailFailureKey(email));
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; login failures not reset", ex);
		}
	}

	/** Per-IP cap on the endpoints that send or check verification codes. */
	public void checkCodeEndpointAllowed(String remoteAddr) {
		String client = ClientIps.key(remoteAddr);
		try {
			Decision ip = rateLimiter.tryAcquire("code-endpoint:ip:" + client,
					limits.codeEndpointPerIp(), limits.codeEndpointPerIpWindow());
			if (!ip.allowed()) {
				log.warn("Code endpoint rate limit hit for client={}", client);
				throw new TooManyRequestsException("Too many requests. Try again later.", ip.retryAfter());
			}
		} catch (DataAccessException ex) {
			log.error("Rate limiter unavailable; allowing code endpoint call", ex);
		}
	}

	static String clientFailureKey(String email, String client) {
		return "login:fail:client:" + EmailAddresses.fingerprint(email) + ":" + client;
	}

	static String emailFailureKey(String email) {
		return "login:fail:email:" + EmailAddresses.fingerprint(email);
	}
}
