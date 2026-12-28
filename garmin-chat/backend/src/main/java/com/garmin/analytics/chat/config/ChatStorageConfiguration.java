package com.garmin.analytics.chat.config;

import javax.sql.DataSource;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.jdbc.JdbcSessionRepository;
import org.springframework.ai.session.jdbc.PostgresJdbcSessionRepositoryDialect;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;
import org.springframework.session.web.http.DefaultCookieSerializer;

@Configuration(proxyBeanMethods = false)
public class ChatStorageConfiguration {

  @Bean
  JdbcSessionRepository aiSessionRepository(DataSource source,
      PlatformTransactionManager transactions) {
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
