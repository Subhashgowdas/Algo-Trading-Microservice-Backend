package com.algotrade.orderservice.mode;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.hibernate.context.spi.CurrentTenantIdentifierResolver;
import org.hibernate.engine.jdbc.connections.spi.MultiTenantConnectionProvider;

/**
 * Hibernate's "schema per tenant", with the trading mode as the tenant. A session opened for PAPER
 * gets a connection whose search_path is {@code paper, public}; for LIVE, {@code live, public}; with
 * no mode bound, {@code public} alone (the shared tables). The entities name no schema, so the same
 * classes serve both sides, and the database, not the code, keeps them apart.
 * <p>
 * The path is set when a connection is handed out and put back to {@code public} when it returns
 * to the pool, so a pooled connection never carries one side's path into the next borrower.
 */
public class ModeConnectionProvider implements MultiTenantConnectionProvider<String>,
		CurrentTenantIdentifierResolver<String> {

	/** The tenant when no mode is bound: only the shared tables. */
	public static final String SHARED = "public";
	/** Start-up schema validation sees every table: live's and paper's (the same), and paper's own. */
	static final String VALIDATION_PATH = "live, paper, public";

	private final transient DataSource dataSource;

	public ModeConnectionProvider(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	// ---------------------------------------------------------------- which tenant

	@Override
	public String resolveCurrentTenantIdentifier() {
		return ModeContext.current().map(TradingMode::schema).orElse(SHARED);
	}

	@Override
	public boolean validateExistingCurrentSessions() {
		return true;
	}

	// ---------------------------------------------------------------- connections

	@Override
	public Connection getAnyConnection() throws SQLException {
		return withPath(dataSource.getConnection(), VALIDATION_PATH);
	}

	@Override
	public void releaseAnyConnection(Connection connection) throws SQLException {
		release(connection);
	}

	@Override
	public Connection getConnection(String tenant) throws SQLException {
		return withPath(dataSource.getConnection(), searchPath(tenant));
	}

	@Override
	public void releaseConnection(String tenant, Connection connection) throws SQLException {
		release(connection);
	}

	@Override
	public boolean supportsAggressiveRelease() {
		return false;
	}

	@Override
	public boolean isUnwrappableAs(Class<?> type) {
		return type.isInstance(this);
	}

	@Override
	public <T> T unwrap(Class<T> type) {
		if (type.isInstance(this)) {
			return type.cast(this);
		}
		throw new IllegalArgumentException("Cannot unwrap to " + type);
	}

	/** Only the known schemas: a tenant id never reaches SQL as free text. */
	static String searchPath(String tenant) {
		if (SHARED.equals(tenant)) {
			return SHARED;
		}
		for (TradingMode mode : TradingMode.values()) {
			if (mode.schema().equals(tenant)) {
				return mode.schema() + ", " + SHARED;
			}
		}
		throw new IllegalArgumentException("Unknown trading tenant: " + tenant);
	}

	private static Connection withPath(Connection connection, String path) throws SQLException {
		try (Statement s = connection.createStatement()) {
			s.execute("SET search_path TO " + path);
		} catch (SQLException | RuntimeException e) {
			connection.close();
			throw e;
		}
		return connection;
	}

	/** Back to the shared path; a connection that cannot be reset is thrown away, never reused. */
	private void release(Connection connection) throws SQLException {
		try (Statement s = connection.createStatement()) {
			s.execute("SET search_path TO " + SHARED);
		} catch (SQLException | RuntimeException e) {
			if (dataSource instanceof com.zaxxer.hikari.HikariDataSource hikari) {
				hikari.evictConnection(connection);
				return;
			}
			connection.close();
			throw e;
		}
		connection.close();
	}
}
