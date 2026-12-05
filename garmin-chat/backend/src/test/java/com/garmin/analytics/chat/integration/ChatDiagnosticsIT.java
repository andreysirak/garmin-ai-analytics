package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.WEEK;
import static com.garmin.analytics.chat.support.ChatTestSupport.model;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.result;
import static com.garmin.analytics.chat.support.ChatTestSupport.routed;
import static com.garmin.analytics.chat.support.ChatTestSupport.service;
import static com.garmin.analytics.chat.support.ChatTestSupport.toolCall;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.support.ChatTestSupport.AggregationLoader;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataAccessResourceFailureException;

class ChatDiagnosticsIT {

  @Test
  void optedInInfoPayloadLoggingIncludesQuestionEvidenceModelTextAndFinalAnswer()
      throws Exception {
    try (var payload = new Capture("com.garmin.analytics.chat.diagnostics.ChatDiagnostics",
        Level.INFO)) {
      var diagnostics = new com.garmin.analytics.chat.diagnostics.ChatDiagnostics(
          ChatTestSupport.JSON, true);
      diagnostics.record("model_request", java.util.Map.of("question", "private question\\nline"));
      diagnostics.record("sql_evidence", java.util.Map.of("value", 123));
      diagnostics.record("model_response", java.util.Map.of("answer", "private answer"));
      new com.garmin.analytics.chat.ai.ChatCompletion(diagnostics).analysis(
          "final answer", null);
      assertThat(payload.text()).contains("chat_payload event=model_request",
          "chat_payload event=sql_evidence", "chat_payload event=model_response",
          "chat_payload event=final_answer", "private question\\\\nline",
          "private answer", "final answer", "123");
      assertThat(payload.events.list).allSatisfy(event ->
          assertThat(event.getFormattedMessage()).doesNotContain("\n"));
    }
  }

  @Test
  void infoPayloadLoggingIsDisabledByDefault() {
    try (var payload = new Capture("com.garmin.analytics.chat.diagnostics.ChatDiagnostics",
        Level.INFO)) {
      var diagnostics = new com.garmin.analytics.chat.diagnostics.ChatDiagnostics(
          ChatTestSupport.JSON);
      diagnostics.record("model_request", java.util.Map.of("question", "private question"));
      assertThat(payload.text()).doesNotContain("private question", "chat_payload");
    }
  }

  @Test
  void correlatesBothCallsAndSqlWithoutLoggingQuestionOrModelText() throws Exception {
    try (var normal = new Capture("com.garmin.analytics.chat", Level.INFO);
         var trace = new Capture("garmin.chat.diagnostics", Level.OFF)) {
      var requestIds = new ArrayList<String>();
      var service = service((AggregationLoader) query -> List.of(result(query, "123")), prompt -> {
        requestIds.add(MDC.get("chatRequestId"));
        return response(ChatTestSupport.isIntentRequest(prompt)
            ? ChatTestSupport.analyze(WEEK) : ChatTestSupport.verifiedExplanation(prompt));
      });
      MDC.put("chatRequestId", "outer-request");
      try {
        service.answer("private user question");
        assertThat(MDC.get("chatRequestId")).isEqualTo("outer-request");
      } finally {
        MDC.remove("chatRequestId");
      }
      assertThat(requestIds).hasSize(2);
      assertThat(requestIds.getFirst()).isNotBlank().isNotEqualTo("outer-request");
      assertThat(requestIds.getLast()).isEqualTo(requestIds.getFirst());
      assertThat(normal.events.list).allSatisfy(event ->
          assertThat(event.getMDCPropertyMap())
              .containsEntry("chatRequestId", requestIds.getFirst()));
      assertThat(normal.text()).contains("model_started turn=1", "model_completed turn=3",
          "sql_completed", "chat_completed model_calls=3",
          "chat_stage stage=sql outcome=PASS",
          "chat_stage stage=evidence_validation outcome=PASS",
          "chat_stage stage=generation outcome=COMPLETE",
          "chat_stage stage=evaluation outcome=PASS",
          "chat_stage stage=completion outcome=ANALYZED",
          "chat_explanation_evaluation attempt=1 outcome=PASS",
          "chat_route_selected route=Analyze", "chat_completion status=analyzed",
          "elapsed_ms=", "prompt_sha256=",
          "prompt_tokens=null", "completion_tokens=null")
          .doesNotContain("private user question", "123 steps", "2026-11-09");
      assertThat(trace.events.list).isEmpty();
    }
  }

  @Test
  void overlappingRequestsKeepCorrelationAndModelCallTotalsSeparate() throws Exception {
    try (var normal = new Capture("com.garmin.analytics.chat", Level.INFO)) {
      var routingStarted = new CountDownLatch(2);
      var workerIds = new ConcurrentHashMap<String, String>();
      var chat = service((AggregationLoader) query -> List.of(result(query, "123")), prompt -> {
        var question = prompt.getUserMessage().getText();
        assertThat(Thread.currentThread().isVirtual()).isTrue();
        if (ChatTestSupport.isIntentRequest(prompt)) {
          workerIds.put(question, MDC.get("chatRequestId"));
          routingStarted.countDown();
          try {
            assertThat(routingStarted.await(5, TimeUnit.SECONDS)).isTrue();
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
          }
          return response(question.equals("Clarify") ? ChatTestSupport.clarify("METRIC", "Metric?")
              : ChatTestSupport.analyze(WEEK));
        }
        assertThat(MDC.get("chatRequestId")).isEqualTo(workerIds.get(question));
        return response(ChatTestSupport.verifiedExplanation(prompt));
      });

      var clarify = new FutureTask<>(() -> {
        try (var correlation = MDC.putCloseable("chatRequestId", "outer-clarify")) {
          var answer = chat.answer("Clarify");
          assertThat(MDC.get("chatRequestId")).isEqualTo("outer-clarify");
          return answer;
        }
      });
      var analyze = new FutureTask<>(() -> {
        var answer = chat.answer("Analyze");
        assertThat(MDC.get("chatRequestId")).isNull();
        return answer;
      });
      Thread.startVirtualThread(clarify);
      Thread.startVirtualThread(analyze);
      assertThat(clarify.get(10, TimeUnit.SECONDS).startDate()).isNull();
      assertThat(analyze.get(10, TimeUnit.SECONDS).startDate()).isNotNull();

      var clarifyId = workerIds.get("Clarify");
      var analyzeId = workerIds.get("Analyze");
      assertThat(clarifyId).isNotBlank().isNotEqualTo("outer-clarify").isNotEqualTo(analyzeId);
      assertThat(analyzeId).isNotBlank();
      assertThat(normal.events.list)
          .filteredOn(event -> event.getFormattedMessage().startsWith("chat_completed"))
          .hasSize(2)
          .anySatisfy(event -> {
            assertThat(event.getMDCPropertyMap()).containsEntry("chatRequestId", clarifyId);
            assertThat(event.getFormattedMessage()).startsWith("chat_completed model_calls=1 ");
          })
          .anySatisfy(event -> {
            assertThat(event.getMDCPropertyMap()).containsEntry("chatRequestId", analyzeId);
            assertThat(event.getFormattedMessage()).startsWith("chat_completed model_calls=3 ");
          });
    }
  }

  @Test
  void optInCapturesExactMessagesResponsesAndSqlEvidenceAsEscapedJson() throws Exception {
    try (var trace = new Capture("garmin.chat.diagnostics", Level.DEBUG)) {
      var service = service((AggregationLoader) query -> List.of(result(query, "123")),
          model(WEEK, prompt -> response("private answer\nsecond line")));
      service.answer("private question\nsecond line");
      assertThat(trace.text()).contains("event=model_request", "event=model_response",
          "event=sql_request", "event=sql_evidence", "\"turn\":1", "\"turn\":2",
          "private question\\nsecond line",
          "private answer\\nsecond line", "123")
          .doesNotContain("profileId", "postgres_password");
      assertThat(trace.events.list).allSatisfy(event ->
          assertThat(event.getFormattedMessage()).doesNotContain("\n"));
      assertThat(MDC.get("chatRequestId")).isNull();
    }
  }

  @Test
  void modelAndSqlFailuresLogStageAndTypeWithoutExceptionContents() throws Exception {
    try (var normal = new Capture("com.garmin.analytics.chat", Level.INFO);
         var trace = new Capture("garmin.chat.diagnostics", Level.OFF)) {
      AggregationLoader unused = query -> { throw new AssertionError("Must not query"); };
      var modelFailure = service(unused,
          prompt -> { throw new IllegalStateException("password=private-value"); });
      assertThatThrownBy(() -> modelFailure.answer("private question"))
          .isInstanceOf(IllegalStateException.class);
      var sqlFailure = service((AggregationLoader) query -> {
        throw new DataAccessResourceFailureException("password=private-value");
      }, routed(WEEK, prompt -> toolCall(WEEK)));
      assertThatThrownBy(() -> sqlFailure.answer("private question"))
          .isInstanceOf(DataAccessResourceFailureException.class);
      assertThat(normal.text()).contains("model_failed turn=1", "sql_failed", "outcome=FAIL",
          "error_type=IllegalStateException", "chat_failed")
          .doesNotContain("private-value", "private question");
      assertThat(MDC.get("chatRequestId")).isNull();
      assertThat(trace.events.list).isEmpty();
    }
  }

  @Test
  void invalidPeriodExplainsValidationFailureWithoutQueryingOrLeakingModelJson() throws Exception {
    try (var normal = new Capture(IntentValidator.class.getName(), Level.INFO);
         var trace = new Capture("garmin.chat.diagnostics", Level.OFF)) {
      AggregationLoader unused = query -> { throw new AssertionError("Must not query"); };
      var invalid = WEEK.replace("LAST_WEEK", "EXPLICIT")
          .replace("\"startDate\":\"\"", "\"startDate\":\"private-invalid-date\"");
      var service = service(unused, prompt -> response(ChatTestSupport.analyze(invalid)));
      assertThat(service.answer("private question").answer())
          .contains("selected an invalid analysis");
      assertThat(normal.text()).contains("chat_routing_validation_rejected",
              "outcome=invalid_analytics_arguments",
              "valid, ordered dates")
          .doesNotContain("private-invalid-date", "private question");
      assertThat(MDC.get("chatRequestId")).isNull();
    }
  }

  private static final class Capture implements AutoCloseable {
    private final Logger logger;
    private final Level previous;
    private final ListAppender<ILoggingEvent> events = new ListAppender<>() {
      @Override
      protected void append(ILoggingEvent event) {
        event.prepareForDeferredProcessing();
        super.append(event);
      }
    };

    Capture(String name, Level level) {
      logger = (Logger) LoggerFactory.getLogger(name);
      previous = logger.getLevel();
      logger.setLevel(level);
      events.start();
      logger.addAppender(events);
    }

    String text() {
      return events.list.stream().map(ILoggingEvent::getFormattedMessage)
          .collect(java.util.stream.Collectors.joining("\n"));
    }

    @Override
    public void close() {
      logger.detachAppender(events);
      logger.setLevel(previous);
      events.stop();
    }
  }
}
