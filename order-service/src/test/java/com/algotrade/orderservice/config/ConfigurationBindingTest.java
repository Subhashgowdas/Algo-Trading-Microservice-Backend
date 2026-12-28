package com.algotrade.orderservice.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.net.URI;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

import com.algotrade.orderservice.marketdata.MarketDataServiceProperties;
import com.algotrade.orderservice.paper.PaperProperties;

/** The settings bind as written in application.yaml; each settings type has one way to be built. */
class ConfigurationBindingTest {

	static Binder binder;

	@BeforeAll
	static void load() throws IOException {
		MutablePropertySources sources = new MutablePropertySources();
		for (PropertySource<?> source : new YamlPropertySourceLoader().load("application",
				new ClassPathResource("application.yaml"))) {
			sources.addLast(source);
		}
		binder = new Binder(ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources));
	}

	@Test
	void everySettingsTypeHasOneConstructorOrNamesTheOneToBind() {
		List<String> ambiguous = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
				.importPackages("com.algotrade.orderservice").stream()
				.filter(c -> c.isAnnotatedWith(ConfigurationProperties.class)).map(JavaClass::reflect)
				.filter(type -> {
					Constructor<?>[] constructors = type.getDeclaredConstructors();
					return constructors.length > 1 && Arrays.stream(constructors)
							.noneMatch(k -> k.isAnnotationPresent(ConstructorBinding.class));
				})
				.map(Class::getName).toList();

		assertThat(ambiguous).as("Spring cannot tell which constructor binds these").isEmpty();
	}

	@Test
	void paperBindsWithItsSquareOffTimes() {
		PaperProperties paper = binder.bindOrCreate("app.paper", PaperProperties.class);

		assertThat(paper.startingCapital()).isPositive();
		assertThat(paper.squareOff()).containsEntry("NSE", LocalTime.of(15, 25)).containsEntry("MCX", LocalTime.of(23, 30));
	}

	@Test
	void intradayHoursBindWithNoOverrideByDefault() {
		IntradayProperties intraday = binder.bindOrCreate("app.trading.intraday", IntradayProperties.class);

		assertThat(intraday.squareOff()).isEmpty();
		assertThat(intraday.exitBefore()).isPositive();
		assertThat(intraday.entriesStop()).isPositive();
	}

	@Test
	void marketDataBindsToTheLocalServiceByDefault() {
		MarketDataServiceProperties marketData = binder.bindOrCreate("app.market-data", MarketDataServiceProperties.class);

		assertThat(marketData.url()).isEqualTo(URI.create("http://localhost:8084"));
		assertThat(marketData.enabled()).isTrue();
		assertThat(marketData.timeout()).isPositive();
	}
}
