package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.CLOCK;
import static com.garmin.analytics.chat.support.ChatTestSupport.DATES;
import static com.garmin.analytics.chat.support.ChatTestSupport.JSON;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.tool;
import static com.garmin.analytics.chat.support.ChatTestSupport.toolCalls;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.garmin.analytics.chat.GarminChatApplication;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.GarminChatService;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.aop.framework.Advised;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;

@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConversationPostgresIT {
  private final PostgreSQLContainer database = new PostgreSQLContainer("postgres:17.11-bookworm")
      .withDatabaseName("garmin_analytics");
  private final List<Prompt> prompts = new CopyOnWriteArrayList<>();
  private final CountDownLatch entered = new CountDownLatch(1);
  private final CountDownLatch release = new CountDownLatch(1);
  private ConfigurableApplicationContext application;
  private String base;
  private JdbcClient jdbc;

  @BeforeAll
  void setup() throws Exception {
    database.start();
    Wait.forListeningPort().waitUntilReady(database);
    execute("""
        CREATE SCHEMA staging;
        CREATE TABLE staging.stg_garmin_daily_summary_v2 (
          user_profile_id bigint, calendar_date date, payload jsonb);
        CREATE TABLE staging.stg_garmin_sleep (
          user_profile_id bigint, calendar_date date, payload jsonb);
        """);
    database.copyFileToContainer(MountableFile.forHostPath("../sql/create-app.sql"),
        "/tmp/create-app.sql");
    database.copyFileToContainer(MountableFile.forHostPath("../sql/001-chat.sql"),
        "/tmp/001-chat.sql");
    var unsafe = database.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1",
        "-U", database.getUsername(), "-d", database.getDatabaseName(), "-f", "/tmp/create-app.sql");
    assertThat(unsafe.getExitCode()).isNotZero();
    assertThat(unsafe.getStderr()).contains("excess privileges");
    execute("REVOKE TEMPORARY ON DATABASE garmin_analytics FROM PUBLIC");
    for (int i = 0; i < 2; i++) {
      var setup = database.execInContainer("psql", "-X", "-v", "ON_ERROR_STOP=1",
          "-U", database.getUsername(), "-d", database.getDatabaseName(), "-f", "/tmp/create-app.sql");
      assertThat(setup.getExitCode()).as(setup.getStderr()).isZero();
    }
    execute("ALTER ROLE garmin_chat_app PASSWORD 'synthetic'");
    start();
  }

  private void execute(String sql) throws Exception {
    try (var connection = DriverManager.getConnection(database.getJdbcUrl(),
        database.getUsername(), database.getPassword()); var statement = connection.createStatement()) {
      statement.execute(sql);
    }
  }

  private void start() {
    application = new SpringApplicationBuilder(GarminChatApplication.class)
        .initializers(context -> {
          var beans = (GenericApplicationContext) context;
          beans.registerBean("syntheticModel", ChatModel.class, SyntheticModel::new,
              bean -> bean.setPrimary(true));
          beans.registerBean("fixedClock", Clock.class, () -> CLOCK, bean -> bean.setPrimary(true));
        })
        .run("--server.port=0", "--server.address=127.0.0.1",
            "--spring.datasource.url=" + database.getJdbcUrl(),
            "--spring.datasource.username=garmin_chat_app", "--spring.datasource.password=synthetic",
            "--garmin.chat.profile-id=123", "--garmin.history.memory-tokens=8",
            "--spring.ai.ollama.base-url=http://127.0.0.1:1");
    base = "http://127.0.0.1:" + application.getEnvironment().getProperty("local.server.port")
        + "/api/conversations";
    jdbc = application.getBean(JdbcClient.class);
    assertThat(application.getBeansOfType(DataSource.class)).hasSize(1);
    assertThat(application.getBeansOfType(PlatformTransactionManager.class)).hasSize(1);
    assertThat(application.getBeansOfType(JdbcClient.class)).hasSize(1);
    assertThat(application.getBean(HikariDataSource.class).isReadOnly()).isFalse();
    assertThat(jdbc.sql("SELECT current_user").query(String.class).single())
        .isEqualTo("garmin_chat_app");
  }

  @AfterAll
  void close() {
    if (application != null) {
      application.close();
    }
    database.stop();
  }

  @Test
  void applicationRoleCanReadStagingButCannotModifyItOrCreateSchemaObjects() {
    assertThat(jdbc.sql("SELECT count(*) FROM staging.stg_garmin_daily_summary_v2")
        .query(Long.class).single()).isNotNegative();
    assertThat(jdbc.sql("SELECT count(*) FROM staging.stg_garmin_sleep")
        .query(Long.class).single()).isNotNegative();
    assertThatThrownBy(() -> jdbc.sql("INSERT INTO staging.stg_garmin_daily_summary_v2 "
        + "(user_profile_id) VALUES (123)").update()).isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> jdbc.sql("CREATE TABLE chat.forbidden (id int)").update())
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> jdbc.sql("CREATE TEMP TABLE forbidden (id int)").update())
        .isInstanceOf(RuntimeException.class);
    assertThatThrownBy(() -> jdbc.sql("CREATE SCHEMA forbidden").update())
        .isInstanceOf(RuntimeException.class);
    assertThat(jdbc.sql("SELECT has_table_privilege(current_user, "
        + "'staging.stg_garmin_daily_summary_v2', 'UPDATE,DELETE,TRUNCATE')")
        .query(Boolean.class).single()).isFalse();
    assertThat(jdbc.sql("SELECT has_table_privilege(current_user, 'chat.ai_session', 'INSERT')")
        .query(Boolean.class).single()).isTrue();
    assertThat(jdbc.sql("SELECT has_schema_privilege(current_user, 'chat', 'CREATE')")
        .query(Boolean.class).single()).isFalse();
  }

  @Test
  void sessionCreationJoinsTheApplicationTransactionAndInferenceRejectsOne() {
    var chat = application.getBean(GarminChatService.class);
    var sessions = application.getBean(SessionService.class);
    var owner = UUID.randomUUID();
    var transaction = new TransactionTemplate(application.getBean(PlatformTransactionManager.class));
    assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
      chat.create(owner);
      throw new IllegalStateException("rollback");
    })).hasMessage("rollback");
    assertThat(sessions.findByMetadata(SessionAttributes.PRINCIPAL_NAME, owner.toString())).isEmpty();
    var id = chat.create(owner).id();
    assertThatThrownBy(() -> transaction.executeWithoutResult(
        status -> chat.answer(owner, id, "not sent")))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThat(sessions.getEvents(id.toString())).isEmpty();
  }

  @Test
  void sessionDeletionParticipatesInAnExistingTransaction() {
    var chat = application.getBean(GarminChatService.class);
    var sessions = application.getBean(SessionService.class);
    var owner = UUID.randomUUID();
    var id = chat.create(owner).id();
    chat.answer(owner, id, "preserved");
    var transaction = new TransactionTemplate(application.getBean(PlatformTransactionManager.class));
    assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
      chat.delete(owner, id);
      assertThat(sessions.findById(id.toString())).isNull();
      throw new IllegalStateException("rollback");
    })).hasMessage("rollback");
    assertThat(chat.history(owner, id, Long.MAX_VALUE, 20).turns()).hasSize(1);
    chat.delete(owner, id);
    assertThat(sessions.findById(id.toString())).isNull();
  }

  @Test
  void garminRepositoriesRunInReadOnlyTransactions() {
    var date = LocalDate.of(2026, 11, 15);
    var sleep = application.getBean(GarminSleepRepository.class);
    var summary = application.getBean(GarminDailySummaryRepository.class);
    assertReadOnly(sleep, () -> sleep.findByPeriod(-1, date, date));
    assertReadOnly(summary, () -> summary.findByPeriod(-1, date, date));
    assertReadOnly(summary, () -> summary.findMovementByPeriod(-1, date, date));
    assertReadOnly(summary, () -> summary.findHeartRateByPeriod(-1, date, date));
    assertReadOnly(summary, () -> summary.findCaloriesByPeriod(-1, date, date));
    assertReadOnly(summary, () -> summary.findStressByPeriod(-1, date, date));
    assertReadOnly(summary, () -> summary.findBodyBatteryByPeriod(-1, date, date));
  }

  @Test
  void evaluationRequestsRemainIsolatedFromUserConversations() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    browser.send(id, "private context");
    for (String question : List.of("evaluation one", "evaluation two")) {
      var evaluation = new Browser();
      String evaluationId = evaluation.create();
      assertThat(evaluation.cookie).matches("GARMIN_CHAT_SESSION=[A-Za-z0-9+/=_-]+");
      evaluation.send(evaluationId, question);
      assertThat(prompts.getLast().getInstructions()).hasSize(2)
          .noneMatch(message -> String.valueOf(message.getText()).contains("private context"));
      if (question.equals("evaluation two")) {
        assertThat(prompts.getLast().getInstructions())
            .noneMatch(message -> String.valueOf(message.getText()).contains("evaluation one"));
      }
      evaluation.request("DELETE", evaluationId, "", 204);
    }
    assertThat(browser.get(id + "/messages").get("turns")).hasSize(1);
    var legacy = HttpRequest.newBuilder(URI.create(base.replace("/conversations", "/chat")))
        .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
    assertThat(HttpClient.newHttpClient().send(legacy, HttpResponse.BodyHandlers.ofString()).statusCode())
        .isEqualTo(404);
  }

  @Test
  void persistsFullHistoryAcrossRestartWhileCompactingTheModelContext() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    browser.send(id, "old intent");
    browser.send(id, "steps");
    assertThat(prompts.getLast().getInstructions().getLast()).isInstanceOf(ToolResponseMessage.class);
    application.close();
    start();
    assertThat(browser.get("").toString()).contains(id.substring(1), "old intent");
    browser.send(id, "first week?");
    var messages = prompts.getLast().getInstructions();
    assertThat(messages).hasSize(6);
    assertThat(messages.get(1).getText()).isEqualTo("steps");
    assertThat(((AssistantMessage) messages.get(2)).hasToolCalls()).isTrue();
    assertThat(messages.get(3)).isInstanceOf(ToolResponseMessage.class);
    assertThat(messages.get(4).getText()).isEqualTo("answer steps");
    var latest = browser.get(id + "/messages?limit=2");
    assertThat(latest.get("turns")).hasSize(2);
    assertThat(latest.toString()).contains("steps", "first week?").doesNotContain("get_movement");
    browser.send(id, "newer");
    assertThat(prompts.getLast().getInstructions()).hasSize(4)
        .noneMatch(message -> message instanceof ToolResponseMessage
            || message instanceof AssistantMessage assistant && assistant.hasToolCalls());
    var older = browser.get(id + "/messages?before=" + latest.get("nextBefore").asLong());
    assertThat(older.get("turns")).hasSize(1);
    assertThat(older.toString()).contains("old intent");
    browser.request("DELETE", id, "", 204);
    browser.request("GET", id + "/messages", "", 404);
    assertThat(application.getBean(SessionService.class).findById(id.substring(1))).isNull();
  }

  @Test
  void isolatesOwnersAndConversationsAndValidatesRequests() throws Exception {
    var first = new Browser();
    String id = first.create();
    first.send(id, "private");
    first.send(first.create(), "separate");
    assertThat(prompts.getLast().getInstructions()).hasSize(2);
    var other = new Browser();
    other.request("GET", id + "/messages", "", 401);
    other.create();
    assertThat(other.get("").toString()).doesNotContain(id.substring(1));
    other.request("GET", id + "/messages", "", 404);
    other.request("DELETE", id, "", 404);
    other.request("POST", id + "/messages", body("wrong owner"), 404);
    first.request("GET", "/invalid/messages", "", 400);
    first.request("GET", "/" + UUID.randomUUID() + "/messages", "", 404);
    first.request("GET", id + "/messages?limit=0", "", 400);
    first.request("POST", id + "/messages", "{}", 400);
    first.request("POST", id + "/messages", body(" "), 400);
    assertThat(first.get("")).hasSize(2);
    execute("UPDATE chat.spring_session SET expiry_time = 0, last_access_time = 0");
    first.request("POST", id + "/messages", body("expired"), 401);
  }

  @Test
  void differentConversationsCanProceedWithoutHoldingAConnectionDuringInference() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    String independent = browser.create();
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var active = executor.submit(() -> {
        browser.send(id, "wait");
        return null;
      });
      try {
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(application.getBean(HikariDataSource.class)
            .getHikariPoolMXBean().getActiveConnections()).isZero();
        browser.send(independent, "other");
      } finally {
        release.countDown();
      }
      active.get();
    }
    assertThat(browser.get(id + "/messages").get("turns")).hasSize(1);
  }

  @Test
  void failedModelCallsLeaveVisiblePartialHistoryAndAreNotRetried() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    browser.send(id, "ok");
    int calls = prompts.size();
    browser.request("POST", id + "/messages", body("fail"), 500);
    assertThat(prompts).hasSize(calls + 1);
    var history = browser.get(id + "/messages").get("turns");
    assertThat(history).hasSize(2);
    assertThat(history.get(1).get("question").asString()).isEqualTo("fail");
    assertThat(history.get(1).get("answer").isNull()).isTrue();
    browser.send(id, "next");
    assertThat(browser.get(id + "/messages").get("turns")).hasSize(3);
  }

  @Test
  void historyCursorRemainsStableWhenNewMessagesAreAppended() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    browser.send(id, "same");
    browser.send(id, "same");
    var latest = browser.get(id + "/messages?limit=1");
    long before = latest.get("nextBefore").asLong();
    browser.send(id, "new");
    var older = browser.get(id + "/messages?limit=1&before=" + before);
    assertThat(older.get("turns")).hasSize(1);
    assertThat(older.get("turns").get(0).get("question").asString()).isEqualTo("same");
    assertThat(older.get("turns").get(0).get("sequence").asLong()).isLessThan(before);
  }

  @Test
  void rejectsLargeToolPayloadBeforeItReachesTheModel() throws Exception {
    execute("""
        INSERT INTO staging.stg_garmin_daily_summary_v2
        VALUES (123, '2026-11-15', jsonb_build_object('source', repeat(' synthetic', 10000)))
        """);
    var browser = new Browser();
    String id = browser.create();
    int before = prompts.size();
    browser.request("POST", id + "/messages", body("large"), 422);
    assertThat(prompts).hasSize(before + 1);
    assertThat(browser.get(id + "/messages").toString()).contains("large");
  }

  private void assertReadOnly(Object repository, Runnable query) {
    var proxy = (Advised) repository;
    var invoked = new AtomicBoolean();
    MethodInterceptor check = invocation -> {
      invoked.set(true);
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
      assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
      assertThat(jdbc.sql("SHOW transaction_read_only").query(String.class).single()).isEqualTo("on");
      return invocation.proceed();
    };
    proxy.addAdvice(check);
    try {
      query.run();
    } finally {
      proxy.removeAdvice(check);
    }
    assertThat(invoked).isTrue();
    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
  }

  private String body(String question) {
    return JSON.writeValueAsString(Map.of("message", question, "requestId", UUID.randomUUID()));
  }

  private class Browser {
    private final HttpClient http = HttpClient.newHttpClient();
    private String cookie;

    String create() throws Exception {
      return "/" + request("POST", "", "", 201).get("id").asString();
    }

    JsonNode get(String path) throws Exception {
      return request("GET", path, "", 200);
    }

    void send(String id, String question) throws Exception {
      request("POST", id + "/messages", body(question), 200);
    }

    JsonNode request(String method, String path, String body, int status) throws Exception {
      var builder = HttpRequest.newBuilder(URI.create(base + path))
          .header("Content-Type", "application/json")
          .method(method, HttpRequest.BodyPublishers.ofString(body));
      if (cookie != null) {
        builder.header("Cookie", cookie);
      }
      var result = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
      assertThat(result.statusCode()).as("%s %s %s", method, path, result.body()).isEqualTo(status);
      if (status == 200) {
        assertThat(result.headers().firstValue("Cache-Control")).contains("no-store");
      }
      result.headers().firstValue("Set-Cookie").ifPresent(value -> cookie = value.split(";")[0]);
      return JSON.readTree(result.body());
    }
  }

  private class SyntheticModel implements ChatModel {
    @Override
    public OllamaChatOptions getOptions() {
      return OllamaChatOptions.builder().build();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      prompts.add(prompt);
      String question = prompt.getUserMessage().getText();
      if (question.equals("fail")) {
        throw new IllegalStateException("Synthetic failure");
      }
      if (question.equals("large")) {
        return toolCalls(tool("get_daily_summary_data", DATES));
      }
      if (question.equals("wait")) {
        entered.countDown();
        try {
          assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException failure) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(failure);
        }
      }
      if (question.equals("steps")
          && !(prompt.getInstructions().getLast() instanceof ToolResponseMessage)) {
        return toolCalls(tool("get_movement_data", DATES));
      }
      return response("answer " + question);
    }
  }
}
