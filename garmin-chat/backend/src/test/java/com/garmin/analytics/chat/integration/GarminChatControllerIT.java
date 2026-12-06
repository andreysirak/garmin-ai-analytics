package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.DATES;
import static com.garmin.analytics.chat.support.ChatTestSupport.YESTERDAY;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.service;
import static com.garmin.analytics.chat.support.ChatTestSupport.tool;
import static com.garmin.analytics.chat.support.ChatTestSupport.toolCalls;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.garmin.analytics.chat.ai.model.ChatModelAvailability.Status;
import com.garmin.analytics.chat.controller.ChatExceptionHandler;
import com.garmin.analytics.chat.controller.GarminChatController;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.Movement;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.MovementValue;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.GarminChatService;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;

class GarminChatControllerIT {

  @Test
  void acceptsTheExactQuestionAndReturnsAnswerAndObservedDates() throws Exception {
    var summary = mock(GarminDailySummaryRepository.class);
    var steps = new MovementValue(null, BigDecimal.ZERO, null);
    when(summary.findMovementByPeriod(123L, YESTERDAY, YESTERDAY))
        .thenReturn(List.of(new GarminDailySummarySectionRecord<>(
            YESTERDAY, new Movement(steps, null, null, null))));
    var mvc = mvc(service(summary, mock(GarminSleepRepository.class), prompt -> {
      assertThat(prompt.getUserMessage().getText())
          .isEqualTo("  Steps yesterday?  ");
      return prompt.getInstructions().getLast() instanceof ToolResponseMessage
          ? response("Garmin recorded 0 steps.") : toolCalls(tool("get_movement_data", DATES));
    }));

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"  Steps yesterday?  \"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("Garmin recorded 0 steps."))
        .andExpect(jsonPath("$.startDate").value("2026-11-15"))
        .andExpect(jsonPath("$.endDate").value("2026-11-15"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"message\":null}", "{\"message\":\"\"}",
      "{\"message\":\"  \\n\\t\"}", "{", "null"})
  void rejectsMissingBlankAndMalformedRequestsBeforeCallingTheService(String body) throws Exception {
    var mvc = mvc(question -> { throw new AssertionError("Invalid request reached the service"); });

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").value("Provide a nonblank message in a JSON object."));
  }

  @Test
  void returnsDirectTextWithNullableDates() throws Exception {
    var mvc = mvc(service(prompt -> response("Which dates should I check?")));

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"How did I sleep?\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("Which dates should I check?"))
        .andExpect(jsonPath("$.startDate").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.endDate").value(org.hamcrest.Matchers.nullValue()));
  }

  @Test
  void returns503WithoutLeakingModelFailureDetails() throws Exception {
    var mvc = mvc(service(prompt -> {
      throw new ResourceAccessException("private model details");
    }));

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"Steps?\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "10"))
        .andExpect(jsonPath("$.detail").value(
            "The chat model is initializing or unavailable. Please retry shortly. "
            + "Check the model-pull Job and Ollama status if this persists."));
  }

  @Test
  void returns503AndRetryHintForAnIncompatibleModel() throws Exception {
    var mvc = mvc(service(mock(GarminDailySummaryRepository.class), mock(GarminSleepRepository.class),
        prompt -> { throw new AssertionError("An incompatible model must not run inference"); },
        () -> Status.TEXT_GENERATION_UNSUPPORTED, Duration.ofSeconds(10)));

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"Total steps yesterday?\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "10"))
        .andExpect(jsonPath("$.detail").value(
            org.hamcrest.Matchers.containsString("does not advertise text generation")));
  }

  @Test
  void returnsSafe500ForAnUnexpectedApplicationFailure() throws Exception {
    var mvc = mvc(service(prompt -> {
      throw new IllegalStateException("private application details");
    }));

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"Steps?\"}"))
        .andExpect(status().isInternalServerError())
        .andExpect(header().doesNotExist("Retry-After"))
        .andExpect(jsonPath("$.detail").value("The chat request could not be completed."));
  }

  @ParameterizedTest
  @MethodSource("timeouts")
  void explainsModelTimeoutsWithoutLeakingTransportDetails(IOException timeout) throws Exception {
    var mvc = mvc(service(prompt -> {
      throw new ResourceAccessException("private model URL and request details", timeout);
    }));

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"How did I sleep last week?\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "10"))
        .andExpect(jsonPath("$.detail").value(
            "The local model took too long to respond. Please choose a shorter period "
            + "or retry when the model is less busy."));
  }

  private static Stream<IOException> timeouts() {
    return Stream.of(new HttpTimeoutException("private transport details"),
        new SocketTimeoutException("private transport details"));
  }

  @Test
  void returns503WithoutLeakingDatabaseFailureDetails() throws Exception {
    var summary = mock(GarminDailySummaryRepository.class);
    when(summary.findMovementByPeriod(123L, YESTERDAY, YESTERDAY))
        .thenThrow(new DataAccessResourceFailureException("private connection details"));
    var mvc = mvc(service(summary, mock(GarminSleepRepository.class), prompt -> {
      if (prompt.getInstructions().getLast() instanceof ToolResponseMessage) {
        throw new AssertionError("Database failure must stop tool calling");
      }
      return toolCalls(tool("get_movement_data", DATES));
    }));

    mvc.perform(post("/api/chat").contentType(MediaType.APPLICATION_JSON)
            .content("{\"message\":\"Steps?\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.detail").value(
            "Garmin readings could not be loaded. Check the database and read-only account."));
  }

  private MockMvc mvc(GarminChatService service) {
    return MockMvcBuilders.standaloneSetup(new GarminChatController(service))
        // Match Spring Boot's ISO date serialization in this standalone MVC test.
        .setMessageConverters(new JacksonJsonHttpMessageConverter(
            JsonMapper.builder().disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS)))
        .setControllerAdvice(new ChatExceptionHandler()).build();
  }
}
