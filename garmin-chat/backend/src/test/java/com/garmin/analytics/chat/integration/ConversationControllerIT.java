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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.garmin.analytics.chat.controller.ChatExceptionHandler;
import com.garmin.analytics.chat.controller.ConversationController;
import com.garmin.analytics.chat.model.HistoryPage;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.Movement;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload.MovementValue;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.GarminChatService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.databind.json.JsonMapper;

class ConversationControllerIT {

  private UUID conversation = UUID.randomUUID();
  private static final UUID OWNER = UUID.randomUUID();

  @Test
  void acceptsTheExactQuestionAndReturnsAnswerAndNullDates() throws Exception {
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

    mvc.perform(send("{\"message\":\"  Steps yesterday?  \"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("Garmin recorded 0 steps."))
        .andExpect(jsonPath("$.startDate").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.endDate").value(org.hamcrest.Matchers.nullValue()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"{}", "{\"message\":null}", "{\"message\":\"\"}",
      "{\"message\":\"  \\n\\t\"}", "{", "null"})
  void rejectsMissingBlankAndMalformedRequestsBeforeCallingTheService(String body) throws Exception {
    var service = mock(GarminChatService.class);
    var mvc = mvc(service);

    mvc.perform(send(body))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.detail").exists());
    org.mockito.Mockito.verifyNoInteractions(service);
  }

  @Test
  void rejectsOverlongMessagesBeforeCallingTheService() throws Exception {
    var service = mock(GarminChatService.class);
    mvc(service).perform(send("{\"message\":\"" + "x".repeat(8001) + "\"}"))
        .andExpect(status().isBadRequest());
    org.mockito.Mockito.verifyNoInteractions(service);
  }

  @Test
  void returnsHistoryWithoutSubmissionState() throws Exception {
    var service = mock(GarminChatService.class);
    when(service.history(OWNER, conversation, Long.MAX_VALUE, 20))
        .thenReturn(new HistoryPage(List.of(), null));

    mvc(service).perform(get("/api/conversations/{id}/messages", conversation)
            .sessionAttr("chatOwner", OWNER))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.turns").isArray())
        .andExpect(jsonPath("$.nextBefore").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.busy").doesNotHaveJsonPath());
  }

  @Test
  void returnsDirectTextWithNullableDates() throws Exception {
    var mvc = mvc(service(prompt -> response("Which dates should I check?")));

    mvc.perform(send("{\"message\":\"How did I sleep?\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("Which dates should I check?"))
        .andExpect(jsonPath("$.startDate").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.endDate").value(org.hamcrest.Matchers.nullValue()));
  }

  @Test
  void returns503WithoutModelDetails() throws Exception {
    var mvc = mvc(service(prompt -> {
      throw new ResourceAccessException("private model details");
    }));

    mvc.perform(send("{\"message\":\"Steps?\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "10"))
        .andExpect(jsonPath("$.detail").value(
            org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private"))));
  }

  @Test
  void returns500WithoutApplicationDetails() throws Exception {
    var mvc = mvc(service(prompt -> {
      throw new IllegalStateException("private application details");
    }));

    mvc.perform(send("{\"message\":\"Steps?\"}"))
        .andExpect(status().isInternalServerError())
        .andExpect(header().doesNotExist("Retry-After"))
        .andExpect(jsonPath("$.detail").value(
            org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private"))));
  }

  @Test
  void hidesModelTimeoutCause() throws Exception {
    var mvc = mvc(service(prompt -> {
      throw new ResourceAccessException("private model URL and request details",
          new java.net.http.HttpTimeoutException("private transport details"));
    }));

    mvc.perform(send("{\"message\":\"How did I sleep last week?\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(header().string("Retry-After", "10"))
        .andExpect(jsonPath("$.detail").value(
            org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private"))));
  }

  @Test
  void returns503WithoutDatabaseDetails() throws Exception {
    var summary = mock(GarminDailySummaryRepository.class);
    when(summary.findMovementByPeriod(123L, YESTERDAY, YESTERDAY))
        .thenThrow(new DataAccessResourceFailureException("private connection details"));
    var mvc = mvc(service(summary, mock(GarminSleepRepository.class), prompt -> {
      if (prompt.getInstructions().getLast() instanceof ToolResponseMessage) {
        throw new AssertionError("Database failure must stop tool calling");
      }
      return toolCalls(tool("get_movement_data", DATES));
    }));

    mvc.perform(send("{\"message\":\"Steps?\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.detail").value(
            org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private"))));
  }

  private MockMvc mvc(GarminChatService service) {
    if (!org.mockito.Mockito.mockingDetails(service).isMock()) {
      conversation = service.create(OWNER).id();
    }
    return MockMvcBuilders.standaloneSetup(new ConversationController(service))
        .setMessageConverters(new JacksonJsonHttpMessageConverter(JsonMapper.builder()))
        .setControllerAdvice(new ChatExceptionHandler()).build();
  }

  private MockHttpServletRequestBuilder send(String body) {
    return post("/api/conversations/{id}/messages", conversation)
        .sessionAttr("chatOwner", OWNER).contentType(MediaType.APPLICATION_JSON).content(body);
  }
}
