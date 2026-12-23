package com.algotrade.orderservice.mode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Connection;
import java.sql.Statement;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class ModeConnectionProviderTest {

	@Test
	void eachTenantSeesItsOwnSchemaAndTheSharedOne() {
		assertThat(ModeConnectionProvider.searchPath("paper")).isEqualTo("paper, public");
		assertThat(ModeConnectionProvider.searchPath("live")).isEqualTo("live, public");
		assertThat(ModeConnectionProvider.searchPath("public")).isEqualTo("public");
	}

	@Test
	void anUnknownTenantNeverReachesSql() {
		assertThatThrownBy(() -> ModeConnectionProvider.searchPath("live; DROP TABLE x"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> ModeConnectionProvider.searchPath("pg_catalog")).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void theTenantIsTheBoundSideOrTheSharedTables() {
		ModeConnectionProvider provider = new ModeConnectionProvider(mock(DataSource.class));

		assertThat(provider.resolveCurrentTenantIdentifier()).isEqualTo("public");
		assertThat(ModeContext.call(TradingMode.PAPER, provider::resolveCurrentTenantIdentifier)).isEqualTo("paper");
		assertThat(ModeContext.call(TradingMode.LIVE, provider::resolveCurrentTenantIdentifier)).isEqualTo("live");
	}

	@Test
	void aConnectionGoesBackToThePoolOnTheSharedPath() throws Exception {
		DataSource dataSource = mock(DataSource.class);
		Connection connection = mock(Connection.class);
		Statement statement = mock(Statement.class);
		when(dataSource.getConnection()).thenReturn(connection);
		when(connection.createStatement()).thenReturn(statement);
		ModeConnectionProvider provider = new ModeConnectionProvider(dataSource);

		Connection got = provider.getConnection("live");
		provider.releaseConnection("live", got);

		InOrder order = inOrder(statement, connection);
		order.verify(statement).execute("SET search_path TO live, public");
		order.verify(statement).execute("SET search_path TO public");
		order.verify(connection).close();
	}

	@Test
	void validationSeesEveryTable() throws Exception {
		DataSource dataSource = mock(DataSource.class);
		Connection connection = mock(Connection.class);
		Statement statement = mock(Statement.class);
		when(dataSource.getConnection()).thenReturn(connection);
		when(connection.createStatement()).thenReturn(statement);
		when(statement.execute(anyString())).thenReturn(false);

		new ModeConnectionProvider(dataSource).getAnyConnection();

		org.mockito.Mockito.verify(statement).execute("SET search_path TO live, paper, public");
	}
}
