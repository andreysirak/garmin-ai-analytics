package com.garmin.analytics.chat.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.garmin.analytics.chat.GarminChatApplication;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.ai.intent.IntentExtractor;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import com.garmin.analytics.chat.model.QueryIntent;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@Tag("live-ollama")
class OllamaIntentSmokeIT {

  @Test
  void realOllamaUsesTheNativeSchemaAndReturnsTheExpectedValidatedIntent() {
    new ApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withUserConfiguration(GarminChatApplication.class)
        .withPropertyValues("spring.datasource.url=jdbc:postgresql://127.0.0.1:1/unused",
            "GARMIN_CHAT_DB_PASSWORD=synthetic-only", "GARMIN_CHAT_PROFILE_ID=123")
        .run(context -> {
          assertThat(context).hasNotFailed();
          var date = LocalDate.of(2026, 11, 16);
          var extractor = context.getBean(IntentExtractor.class);
          var validator = context.getBean(IntentValidator.class);
          var timeout = context.getBean(ChatExecutionProperties.class).timeout();
          var executionContext = new ChatExecutionContext(System.nanoTime() + timeout.toNanos());
          var output = extractor.extract(
              "What was my total step count yesterday?", date, executionContext);
          var intent = validator.validate(output, date);

          assertThat(intent).isEqualTo(new AnalyticalIntent.Analyze(new QueryIntent(
              List.of(Metric.TOTAL_STEPS), Aggregation.SUM,
              new DateRange(date.minusDays(1), date.minusDays(1)))));
        });
  }
}
