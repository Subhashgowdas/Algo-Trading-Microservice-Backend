package com.algotrade.email;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.algotrade.email.smtp.EmailProviders;
import com.algotrade.email.smtp.FailoverEmailSender;
import com.algotrade.email.template.EmailTemplates;

class AlgoTradeEmailAutoConfigurationTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(AlgoTradeEmailAutoConfiguration.class));

	@Test
	void mockModeLogsInsteadOfSending() {
		runner.withPropertyValues("algotrade.email.mode=mock").run(context -> {
			assertThat(context).hasSingleBean(EmailSender.class).hasSingleBean(EmailTemplates.class);
			assertThat(context.getBean(EmailSender.class)).isInstanceOf(MockEmailSender.class);
		});
	}

	@Test
	void providersWithoutAHostAreSkippedSoABackupCanBeLeftUnset() {
		runner.withPropertyValues(
				"algotrade.email.from=owner@gmail.com",
				"algotrade.email.providers[0].name=gmail",
				"algotrade.email.providers[0].host=smtp.gmail.com",
				"algotrade.email.providers[1].name=brevo",
				"algotrade.email.providers[1].host=").run(context -> {
					assertThat(context.getBean(EmailSender.class)).isInstanceOf(FailoverEmailSender.class);
					assertThat(context.getBean(EmailProviders.class).states()).extracting(s -> s.name()).containsExactly("gmail");
					assertThat(context).hasBean("emailHealthIndicator");
				});
	}

	@Test
	void aMissingSenderStopsStartupWithTheProperty() {
		runner.withPropertyValues("algotrade.email.providers[0].host=smtp.gmail.com").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("algotrade.email.from");
		});
	}

	@Test
	void noProviderStopsStartupAndSaysWhatToSet() {
		runner.withPropertyValues("algotrade.email.from=owner@gmail.com").run(context -> {
			assertThat(context).hasFailed();
			assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("algotrade.email.providers");
		});
	}
}
