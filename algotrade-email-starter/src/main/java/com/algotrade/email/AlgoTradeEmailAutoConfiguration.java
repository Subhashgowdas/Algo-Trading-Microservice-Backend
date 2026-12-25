package com.algotrade.email;

import java.time.Clock;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.algotrade.email.actuate.EmailHealthIndicator;
import com.algotrade.email.actuate.MicrometerEmailMetrics;
import com.algotrade.email.smtp.EmailMetrics;
import com.algotrade.email.smtp.EmailProviders;
import com.algotrade.email.smtp.FailoverEmailSender;
import com.algotrade.email.smtp.ProviderChecker;
import com.algotrade.email.smtp.ProviderState;
import com.algotrade.email.smtp.SmtpEmailProvider;
import com.algotrade.email.template.ClasspathEmailTemplateSource;
import com.algotrade.email.template.EmailTemplateSource;
import com.algotrade.email.template.EmailTemplates;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;

/**
 * Email for an AlgoTrade service, from {@code algotrade.email.*} ({@link EmailProperties}):
 * <ul>
 *   <li>{@link EmailSender}: failover across the configured SMTP providers, or the log in mock mode</li>
 *   <li>{@link EmailTemplates}: templates from the service's {@link EmailTemplateSource}, by default
 *       {@code classpath:email-templates/}</li>
 *   <li>login checks at startup and every {@code recheck-interval}; health component {@code email};
 *       metrics {@code algotrade.email.*} when the service has Micrometer</li>
 * </ul>
 * Configuration mistakes (no sender, no provider) stop the service at startup with a message
 * naming the property, instead of failing on the first email a user waits for.
 */
@AutoConfiguration
@EnableConfigurationProperties(EmailProperties.class)
public class AlgoTradeEmailAutoConfiguration {

	private static final Logger log = LoggerFactory.getLogger(AlgoTradeEmailAutoConfiguration.class);

	@Bean
	@ConditionalOnMissingBean
	EmailTemplateSource emailTemplateSource() {
		return new ClasspathEmailTemplateSource(AlgoTradeEmailAutoConfiguration.class.getClassLoader(), "email-templates/");
	}

	@Bean
	@ConditionalOnMissingBean
	EmailTemplates emailTemplates(EmailTemplateSource source, EmailProperties properties) {
		return new EmailTemplates(source, properties.templateCacheTtl(), Clock.systemUTC());
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(name = "algotrade.email.mode", havingValue = "mock")
	static class Mock {

		@Bean
		@ConditionalOnMissingBean
		EmailSender emailSender() {
			return new MockEmailSender();
		}
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnProperty(name = "algotrade.email.mode", havingValue = "smtp", matchIfMissing = true)
	static class Smtp {

		@Bean
		EmailProviders emailProviders(EmailProperties properties) {
			String from = requireSender(properties.from(), "algotrade.email.from");
			List<EmailProperties.Provider> configured = properties.configuredProviders();
			if (configured.isEmpty()) {
				throw new IllegalStateException("algotrade.email.mode=smtp needs at least one provider with a host in "
						+ "algotrade.email.providers (or set algotrade.email.mode=mock for local runs)");
			}
			List<ProviderState> states = configured.stream().map(p -> {
				if (p.from() != null && !p.from().isBlank()) {
					requireSender(p.from(), "algotrade.email.providers[" + p.displayName() + "].from");
				}
				return new ProviderState(new SmtpEmailProvider(p, from, properties.fromName(), properties.replyToOrFrom()));
			}).toList();
			log.info("Email providers, in failover order: {}", states.stream().map(ProviderState::name).toList());
			return new EmailProviders(states);
		}

		@Bean
		@ConditionalOnMissingBean
		EmailSender emailSender(EmailProviders providers, EmailProperties properties, EmailMetrics metrics) {
			return new FailoverEmailSender(providers.states(), properties.delivery(), metrics);
		}

		@Bean
		ProviderChecker emailProviderChecker(EmailProviders providers, EmailProperties properties) {
			return new ProviderChecker(providers.states(), properties.recheckInterval(), Clock.systemUTC());
		}

		@Configuration(proxyBeanMethods = false)
		@ConditionalOnClass(HealthIndicator.class)
		static class Health {

			@Bean
			@ConditionalOnMissingBean(name = "emailHealthIndicator")
			HealthIndicator emailHealthIndicator(EmailProviders providers) {
				return new EmailHealthIndicator(providers.states(), Clock.systemUTC());
			}
		}

		private static String requireSender(String address, String property) {
			if (address == null || address.isBlank()) {
				throw new IllegalStateException(property + " is required: the sender address of every email");
			}
			try {
				new InternetAddress(address.trim(), true).validate();
			} catch (AddressException ex) {
				throw new IllegalStateException(property + " is not an email address: " + address, ex);
			}
			return address.trim();
		}
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnMissingClass("io.micrometer.core.instrument.MeterRegistry")
	static class NoMetrics {

		@Bean
		@ConditionalOnMissingBean
		EmailMetrics emailMetrics() {
			return EmailMetrics.NONE;
		}
	}

	/** Micrometer counters when the service has Micrometer; the registry is looked up on first use. */
	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(MeterRegistry.class)
	static class Metrics {

		@Bean
		@ConditionalOnMissingBean
		EmailMetrics emailMetrics(ObjectProvider<MeterRegistry> registry) {
			return new EmailMetrics() {
				private EmailMetrics delegate() {
					MeterRegistry r = registry.getIfAvailable();
					return r == null ? EmailMetrics.NONE : new MicrometerEmailMetrics(r);
				}

				@Override
				public void sent(String provider, String category) {
					delegate().sent(provider, category);
				}

				@Override
				public void failed(String category, String reason) {
					delegate().failed(category, reason);
				}
			};
		}
	}
}
