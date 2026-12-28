package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.service.ConversationService;
import com.garmin.analytics.chat.service.GarminChatService;
import java.util.UUID;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private final ChatClient chatClient;
  private final ConversationService conversations;

  public GarminChatServiceImpl(ChatClient garminChatClient, ConversationService conversations) {
    this.chatClient = garminChatClient;
    this.conversations = conversations;
  }

  @Override
  public ChatAnswer answer(UUID owner, UUID conversationId, UUID requestId, String question) {
    conversations.begin(owner, conversationId, requestId);
    try {
      var result = ask(question, conversationId);
      conversations.complete(conversationId, requestId);
      return result;
    } catch (RuntimeException failure) {
      conversations.fail(conversationId, requestId);
      throw failure;
    }
  }

  private ChatAnswer ask(String question, UUID conversationId) {
    var response = chatClient.prompt()
        .advisors(SessionAdvisors.session(conversationId.toString()))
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
