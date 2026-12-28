package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.config.ConversationMemory;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.service.ConversationService;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private final ChatClient chatClient;
  private final GarminChatProperties properties;
  private final Clock clock;
  private final ConversationService conversations;
  private final ConversationMemory memory;

  public GarminChatServiceImpl(ChatClient garminChatClient,
      GarminChatProperties properties, Clock clock,
      ConversationService conversations, ConversationMemory memory) {
    this.conversations = conversations;
    this.memory = memory;
    this.chatClient = garminChatClient;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public ChatAnswer answer(String question) {
    return ask(UUID.randomUUID(), question, memory.isolatedAdvisors());
  }

  @Override
  public ChatAnswer answer(UUID owner, UUID conversation, UUID requestId, String question) {
    conversations.begin(owner, conversation, requestId);
    try {
      var result = ask(conversation, question, memory.advisors());
      conversations.complete(conversation, requestId);
      return result;
    } catch (RuntimeException failure) {
      conversations.fail(conversation, requestId);
      throw failure;
    }
  }

  private ChatAnswer ask(UUID id, String question, List<Advisor> advisors) {
    var today = LocalDate.now(clock.withZone(properties.timezone()));
    var response = chatClient.prompt()
        .system(spec -> spec.param("today", today).param("timezone", properties.timezone())
            .param("maxQueryDays", properties.maxQueryDays()))
        .advisors(advisors)
        .advisors(SessionAdvisors.session(id.toString()))
        .user(question)
        .call()
        .chatResponse();
    if (response == null || response.getResults().size() != 1) {
      throw new IllegalStateException("Expected one assistant answer");
    }
    var result = response.getResult();
    String reason = result.getMetadata().getFinishReason();
    String answer = result.getOutput().getText();
    if (answer == null || answer.isBlank() || result.getOutput().hasToolCalls()
        || ToolCallLimitExceededException.FINISH_REASON.equals(reason)
        || ToolExecutionResult.FINISH_REASON.equals(reason)) {
      throw new IllegalStateException("Missing final answer");
    }
    return new ChatAnswer(answer, null, null);
  }
}
