package com.garmin.analytics.chat.config;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.execution.ChatExecutionContext;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.jdbc.autoconfigure.JdbcProperties;
import org.springframework.jdbc.core.StatementCallback;
import org.springframework.jdbc.support.SQLExceptionTranslator;

class ChatJdbcConfigurationTest {

  @Test
  void capsTheJdbcStatementTimeoutByTheRemainingRequestBudget() throws Exception {
    var dataSource = mock(DataSource.class);
    var connection = mock(Connection.class);
    var statement = mock(Statement.class);
    when(dataSource.getConnection()).thenReturn(connection);
    when(connection.createStatement()).thenReturn(statement);
    when(statement.getQueryTimeout()).thenReturn(10);

    var properties = new JdbcProperties();
    properties.getTemplate().setQueryTimeout(Duration.ofSeconds(10));
    var translators = new DefaultListableBeanFactory().getBeanProvider(SQLExceptionTranslator.class);
    var jdbc = new ChatJdbcConfiguration().jdbcTemplate(dataSource, properties, translators);
    var context = new ChatExecutionContext(System.nanoTime() + Duration.ofSeconds(1).toNanos());

    context.run(() -> jdbc.execute((StatementCallback<Void>) query -> null));

    verify(statement).setQueryTimeout(10);
    verify(statement).setQueryTimeout(1);
  }
}
