package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.CLOCK;
import static com.garmin.analytics.chat.support.ChatTestSupport.DATES;
import static com.garmin.analytics.chat.support.ChatTestSupport.JSON;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.tool;
import static com.garmin.analytics.chat.support.ChatTestSupport.toolCalls;
import static org.assertj.core.api.Assertions.assertThat;

import com.garmin.analytics.chat.GarminChatApplication;
import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.session.SessionService;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;

@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ConversationPostgresIT {
  private final PostgreSQLContainer database = new PostgreSQLContainer("postgres:17.11-bookworm");
  private final List<Prompt> prompts = new CopyOnWriteArrayList<>();
  private final CountDownLatch entered = new CountDownLatch(1);
  private final CountDownLatch release = new CountDownLatch(1);
  private ConfigurableApplicationContext application;
  private String base;
  private JdbcClient jdbc;

  @BeforeAll
  void setup() throws Exception {
    database.start();
    // Colima may publish the host port after PostgreSQL reports readiness.
    Wait.forListeningPort().waitUntilReady(database);
    execute("""
        CREATE ROLE garmin_chat_writer LOGIN PASSWORD 'synthetic';
        CREATE ROLE garmin_chat_reader LOGIN PASSWORD 'synthetic';
        CREATE SCHEMA staging;
        CREATE TABLE staging.stg_garmin_daily_summary_v2 (
          user_profile_id bigint, calendar_date date, payload jsonb);
        GRANT USAGE ON SCHEMA staging TO garmin_chat_reader;
        GRANT SELECT ON staging.stg_garmin_daily_summary_v2 TO garmin_chat_reader;
        """);
    execute(Files.readString(Path.of("../sql/001-chat.sql")));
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
            "--spring.datasource.username=garmin_chat_reader", "--spring.datasource.password=synthetic",
            "--garmin.history.url=" + database.getJdbcUrl(),
            "--garmin.history.username=garmin_chat_writer", "--garmin.history.password=synthetic",
            "--garmin.chat.profile-id=123", "--garmin.history.memory-tokens=8",
            "--spring.ai.ollama.base-url=http://127.0.0.1:1");
    base = "http://127.0.0.1:" + application.getEnvironment().getProperty("local.server.port")
        + "/api/conversations";
    jdbc = application.getBean("chatJdbc", JdbcClient.class);
    assertThat(application.getBean("dataSource", HikariDataSource.class).isReadOnly()).isTrue();
    assertThat(jdbc.sql("SELECT current_user").query(String.class).single())
        .isEqualTo("garmin_chat_writer");
  }

  @AfterAll
  void close() {
    if (application != null) {
      application.close();
    }
    database.stop();
  }

  @Test
  void runtimeRolesCannotAccessOneAnothersSchemas() {
    assertThat(jdbc.sql("SELECT has_schema_privilege('garmin_chat_reader', 'chat', 'USAGE')")
        .query(Boolean.class).single()).isFalse();
    assertThat(jdbc.sql("SELECT has_schema_privilege(current_user, 'staging', 'USAGE')")
        .query(Boolean.class).single()).isFalse();
    assertThat(jdbc.sql("SELECT has_schema_privilege(current_user, 'chat', 'CREATE')")
        .query(Boolean.class).single()).isFalse();
  }

  @Test
  void reopensAfterRestartWithOnlyCompleteRecentTurnsAndPagesTheFullLog() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    browser.send(id, "old intent");
    browser.send(id, "steps");
    assertThat(prompts.getLast().getInstructions().getLast()).isInstanceOf(ToolResponseMessage.class);
    application.close();
    start();
    assertThat(browser.cookie).startsWith("GARMIN_CHAT_SESSION=");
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
    assertThat(jdbc.sql("SELECT count(*) FROM ai_session_event WHERE session_id = ?")
        .param(id.substring(1)).query(Long.class).single()).isZero();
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
  void preventsConcurrentTurnsAndReplayWithoutHoldingConnections() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    String independent = browser.create();
    String body = body("wait");
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var active = executor.submit(() -> browser.request("POST", id + "/messages", body, 200));
      try {
        assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(application.getBean("chatDataSource", HikariDataSource.class)
            .getHikariPoolMXBean().getActiveConnections()).isZero();
        browser.request("POST", id + "/messages", body("another"), 409);
        browser.request("DELETE", id, "", 409);
        assertThat(browser.get(id + "/messages").get("busy").asBoolean()).isTrue();
        browser.send(independent, "other");
      } finally {
        release.countDown();
      }
      active.get();
    }
    browser.request("POST", id + "/messages", body, 409);
    assertThat(browser.get(id + "/messages").get("turns")).hasSize(1);
  }

  @Test
  void removesPartialEventsAndNeverReplaysFailedOrInterruptedSubmissions() throws Exception {
    var browser = new Browser();
    String id = browser.create();
    browser.send(id, "ok");
    String failed = body("fail");
    browser.request("POST", id + "/messages", failed, 500);
    browser.request("POST", id + "/messages", failed, 409);
    var interrupted = UUID.randomUUID();
    jdbc.sql("""
        INSERT INTO submission(conversation_id, request_id, state, before_seq)
        SELECT ?, ?, 'running', max(seq) FROM ai_session_event WHERE session_id = ?
        """).params(id.substring(1), interrupted, id.substring(1)).update();
    // Simulate process death after the memory advisor persisted the question.
    application.getBean(SessionService.class).appendMessage(id.substring(1),
        new UserMessage("unfinished"));
    browser.request("POST", id + "/messages", body("blocked"), 409);
    assertThat(browser.get(id + "/messages").toString()).doesNotContain("unfinished");
    application.close();
    execute(Files.readString(Path.of("../sql/recover-interrupted.sql")));
    start();
    browser.request("POST", id + "/messages",
        JSON.writeValueAsString(Map.of("message", "again", "requestId", interrupted)), 409);
    browser.send(id, "next");
    assertThat(prompts.getLast().getInstructions()).hasSize(4);
    assertThat(browser.get(id + "/messages").get("turns")).hasSize(2);
  }

  @Test
  void rejectsLargeToolPayloadBeforeItReachesTheModelAndDiscardsThePartialTurn() throws Exception {
    execute("""
        INSERT INTO staging.stg_garmin_daily_summary_v2
        VALUES (123, '2026-11-15', jsonb_build_object('source', repeat(' synthetic', 10000)))
        """);
    var browser = new Browser();
    String id = browser.create();
    int before = prompts.size();
    browser.request("POST", id + "/messages", body("large"), 422);
    assertThat(prompts).hasSize(before + 1);
    assertThat(browser.get(id + "/messages").get("turns")).isEmpty();
    browser.send(id, "small");
    assertThat(prompts.getLast().getInstructions()).hasSize(2);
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
