package com.algotrade.marketdata.config;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/** The settings as application.yaml has them, with what a test changes. */
public final class TestSettings {

	private TestSettings() {}

	/** @param changed by full name, e.g. {@code app.fyers.plan} */
	public static MarketDataProperties with(Map<String, Object> changed) {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().addFirst(new MapPropertySource("test", changed));
		try {
			new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yaml"))
					.forEach(environment.getPropertySources()::addLast);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return Binder.get(environment).bind("app", MarketDataProperties.class).get();
	}
}
