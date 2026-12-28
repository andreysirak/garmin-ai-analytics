package com.garmin.analytics.chat.config;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.jdbc.JdbcSessionRepository;
import org.springframework.ai.session.jdbc.PostgresJdbcSessionRepositoryDialect;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.session.jdbc.config.annotation.SpringSessionDataSource;
import org.springframework.session.jdbc.config.annotation.SpringSessionTransactionManager;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;
import org.springframework.session.web.http.DefaultCookieSerializer;

@Configuration(proxyBeanMethods = false)
public class ChatStorageConfiguration {

  // Leave Boot's spring.datasource, jdbcClient and transactionManager on the Garmin reader.
  @Bean(defaultCandidate = false)
  @SpringSessionDataSource
  HikariDataSource chatDataSource(@Value("${garmin.history.url}") String url,
      @Value("${garmin.history.username}") String username,
      @Value("${garmin.history.password}") String password) {
    var pool = new HikariDataSource();
    pool.setJdbcUrl(url);
    pool.setUsername(username);
    pool.setPassword(password);
    pool.setSchema("chat");
    pool.setMaximumPoolSize(4);
    pool.setConnectionTimeout(5000);
    return pool;
  }

  @Bean(defaultCandidate = false)
  @SpringSessionTransactionManager
  JdbcTransactionManager chatTransactionManager(@Qualifier("chatDataSource") DataSource source) {
    return new JdbcTransactionManager(source);
  }

  @Bean(defaultCandidate = false)
  JdbcClient chatJdbc(@Qualifier("chatDataSource") DataSource source) {
    return JdbcClient.create(source);
  }

  @Bean
  JdbcSessionRepository aiSessionRepository(@Qualifier("chatDataSource") DataSource source,
      @Qualifier("chatTransactionManager") JdbcTransactionManager transactions) {
    return JdbcSessionRepository.builder().dataSource(source).transactionManager(transactions)
        .dialect(new PostgresJdbcSessionRepositoryDialect()).build();
  }

  @Bean
  DefaultSessionService aiSessions(JdbcSessionRepository repository) {
    return DefaultSessionService.builder().sessionRepository(repository).build();
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
  @EnableJdbcHttpSession(maxInactiveIntervalInSeconds = 86400)
  static class BrowserSessions {
    @Bean
    DefaultCookieSerializer cookieSerializer() {
      var cookie = new DefaultCookieSerializer();
      cookie.setCookieName("GARMIN_CHAT_SESSION");
      cookie.setCookiePath("/api/conversations");
      cookie.setUseHttpOnlyCookie(true);
      cookie.setSameSite("Strict");
      return cookie;
    }
  }
}
