package com.algotrade.news;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import org.springframework.test.context.DynamicPropertyRegistry;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

/** One PostgreSQL for all tests, set up by the SQL scripts exactly as a real one is. */
final class Database {

	private static final Path SCRIPTS = Path.of("scripts", "SQL scripts");
	private static final EmbeddedPostgres POSTGRES = start();

	private Database() {}

	static void properties(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl("postgres", "postgres"));
		registry.add("spring.datasource.username", () -> "postgres");
		registry.add("spring.datasource.password", () -> "postgres");
	}

	/** Empty tables, whatever a test left. */
	static void empty() {
		execute(POSTGRES, "TRUNCATE stories, market_events, source_reads");
	}

	private static EmbeddedPostgres start() {
		try {
			EmbeddedPostgres postgres = EmbeddedPostgres.builder().start();
			run(postgres, "02_create_tables.sql");
			return postgres;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void run(EmbeddedPostgres postgres, String script) {
		try {
			execute(postgres, Files.readString(SCRIPTS.resolve(script)));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void execute(EmbeddedPostgres postgres, String sql) {
		try (Connection connection = postgres.getPostgresDatabase().getConnection(); Statement statement = connection.createStatement()) {
			statement.execute(sql);
		} catch (SQLException e) {
			throw new IllegalStateException(sql, e);
		}
	}
}
