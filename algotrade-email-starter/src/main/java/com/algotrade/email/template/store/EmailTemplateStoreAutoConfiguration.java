package com.algotrade.email.template.store;

import java.time.Clock;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.algotrade.email.AlgoTradeEmailAutoConfiguration;
import com.algotrade.email.EmailSender;
import com.algotrade.email.template.EmailTemplateType;
import com.algotrade.email.template.EmailTemplates;

/**
 * Templates in the service's own database, changed by admins ({@link EmailTemplateAdminController}):
 * {@code algotrade.email.template-store=database}. The service brings the {@code email_templates} table
 * (its SQL scripts), an {@link EmailTemplateType} bean for every email it sends, and a security rule for
 * the admin API.
 */
@AutoConfiguration(before = AlgoTradeEmailAutoConfiguration.class)
@ConditionalOnClass(JdbcClient.class)
@ConditionalOnProperty(name = "algotrade.email.template-store", havingValue = "database")
public class EmailTemplateStoreAutoConfiguration {

	@Bean
	JdbcEmailTemplateStore emailTemplateStore(JdbcClient jdbc) {
		return new JdbcEmailTemplateStore(jdbc);
	}

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
	static class Admin {

		@Bean
		EmailTemplateAdmin emailTemplateAdmin(JdbcEmailTemplateStore store, EmailTemplates templates, EmailSender sender,
				ObjectProvider<EmailTemplateType> types) {
			return new EmailTemplateAdmin(store, templates, sender, types.orderedStream().toList(), Clock.systemUTC());
		}

		@Bean
		EmailTemplateAdminController emailTemplateAdminController(EmailTemplateAdmin admin) {
			return new EmailTemplateAdminController(admin);
		}
	}
}
