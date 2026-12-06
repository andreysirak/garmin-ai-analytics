package com.garmin.analytics.chat.config;

import com.garmin.analytics.chat.execution.ChatExecutionContext;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.jdbc.autoconfigure.JdbcProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SQLExceptionTranslator;

@Configuration(proxyBeanMethods = false)
class ChatJdbcConfiguration {

  @Bean
  JdbcTemplate jdbcTemplate(DataSource dataSource, JdbcProperties properties,
      ObjectProvider<SQLExceptionTranslator> exceptionTranslator) {
    var template = new JdbcTemplate(dataSource) {
      @Override
      protected void applyStatementSettings(Statement statement) throws SQLException {
        super.applyStatementSettings(statement);
        var context = ChatExecutionContext.current();
        if (context != null) {
          context.check();
          long remainingNanos = Math.max(1L, context.remainingNanos());
          // JDBC expresses statement timeouts in seconds. Zero would disable the timeout.
          long seconds = TimeUnit.NANOSECONDS.toSeconds(remainingNanos - 1) + 1;
          int configured = statement.getQueryTimeout();
          if (configured == 0 || seconds < configured) {
            statement.setQueryTimeout((int) Math.min(seconds, Integer.MAX_VALUE));
          }
        }
      }
    };
    var settings = properties.getTemplate();
    template.setIgnoreWarnings(settings.isIgnoreWarnings());
    template.setFetchSize(settings.getFetchSize());
    template.setMaxRows(settings.getMaxRows());
    if (settings.getQueryTimeout() != null) {
      template.setQueryTimeout((int) settings.getQueryTimeout().getSeconds());
    }
    template.setSkipResultsProcessing(settings.isSkipResultsProcessing());
    template.setSkipUndeclaredResults(settings.isSkipUndeclaredResults());
    template.setResultsMapCaseInsensitive(settings.isResultsMapCaseInsensitive());
    exceptionTranslator.ifUnique(template::setExceptionTranslator);
    return template;
  }
}
