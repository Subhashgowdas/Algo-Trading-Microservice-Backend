package com.algotrade.email;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * {@code algotrade.email.*}: everything about sending is configuration, so changing provider (Gmail
 * today, Amazon SES with a domain later) is an environment change and a restart, never code.
 *
 * <pre>
 * algotrade:
 *   email:
 *     mode: smtp                     # smtp | mock (mock writes emails to the log; tests, local runs)
 *     from: no-reply@example.com     # sender; Gmail accepts only the signed-in account
 *     from-name: AlgoTrade
 *     providers:                     # tried in this order; one with no host is skipped
 *       - name: gmail
 *         host: smtp.gmail.com
 *         username: ${MAIL_USERNAME}
 *         password: ${MAIL_PASSWORD}
 *       - name: brevo
 *         host: smtp-relay.brevo.com
 *         username: ${BREVO_SMTP_LOGIN}
 *         password: ${BREVO_SMTP_KEY}
 * </pre>
 *
 * @param mode             smtp (send) or mock (log only)
 * @param from             sender address, required with smtp; a provider may override it
 * @param fromName         sender name shown in the inbox
 * @param replyTo          where replies go; default: {@code from}
 * @param providers        SMTP providers in failover order
 * @param delivery         how long and how often to try
 * @param recheckInterval  how often each provider's login is checked (also at startup)
 * @param templateCacheTtl how long a parsed template is kept before it is read again
 * @param templateStore    where the templates are: classpath or database
 */
@Validated
@ConfigurationProperties(prefix = "algotrade.email")
public record EmailProperties(
		@DefaultValue("smtp") @NotNull Mode mode,
		String from,
		@DefaultValue("AlgoTrade") String fromName,
		String replyTo,
		@DefaultValue List<@Valid Provider> providers,
		@DefaultValue @Valid Delivery delivery,
		@DefaultValue("5m") @NotNull Duration recheckInterval,
		@DefaultValue("5m") @NotNull Duration templateCacheTtl,
		@DefaultValue("classpath") @NotNull TemplateStore templateStore) {

	public enum TemplateStore {
		/** {@code classpath:email-templates/}. */
		CLASSPATH,
		/** The service's {@code email_templates} table, edited by admins ({@code template.store}). */
		DATABASE
	}

	public enum Mode {
		SMTP,
		MOCK
	}

	/** Providers with a host, in order: a slot left empty in the environment is simply not used. */
	public List<Provider> configuredProviders() {
		return providers.stream().filter(Provider::configured).toList();
	}

	public String replyToOrFrom() {
		return replyTo == null || replyTo.isBlank() ? from : replyTo;
	}

	/**
	 * One SMTP server.
	 *
	 * @param name           shown in logs, metrics and the health page
	 * @param host           empty: this provider is not used
	 * @param port           587 with STARTTLS (Gmail, Brevo, Amazon SES); 1025 for a local Mailpit
	 * @param username       empty: no login (local Mailpit)
	 * @param password       Gmail: an app password; Brevo: an SMTP key
	 * @param from           sender for this provider only; default: {@code algotrade.email.from}
	 * @param startTls       encrypt before logging in; required when there is a login
	 * @param connectTimeout how long to wait for the server to answer
	 * @param readTimeout    how long to wait for each reply, and for each write
	 */
	public record Provider(
			String name,
			String host,
			@DefaultValue("587") @Min(1) @Max(65535) int port,
			String username,
			String password,
			String from,
			@DefaultValue("true") boolean startTls,
			@DefaultValue("5s") @NotNull Duration connectTimeout,
			@DefaultValue("10s") @NotNull Duration readTimeout) {

		public boolean configured() {
			return host != null && !host.isBlank();
		}

		public boolean hasLogin() {
			return username != null && !username.isBlank();
		}

		public String displayName() {
			return name == null || name.isBlank() ? host : name;
		}
	}

	/**
	 * @param senderThreads   emails sent at the same time (limits connections to the providers)
	 * @param queueCapacity   emails waiting for a free sender; when full, sending fails at once
	 * @param sendTimeout     longest a caller waits, retries and failover included; keep it below
	 *                        the web app's upstream timeout (15 s)
	 * @param retryDelay      wait before retrying a temporary error on the same provider (once)
	 * @param failuresToPause consecutive failures after which a provider is skipped for a while
	 * @param pauseFor        how long a failing provider is skipped
	 */
	public record Delivery(
			@DefaultValue("4") @Min(1) @Max(32) int senderThreads,
			@DefaultValue("20") @Min(1) int queueCapacity,
			@DefaultValue("10s") @NotNull Duration sendTimeout,
			@DefaultValue("500ms") @NotNull Duration retryDelay,
			@DefaultValue("3") @Min(1) int failuresToPause,
			@DefaultValue("60s") @NotNull Duration pauseFor) {
	}
}
