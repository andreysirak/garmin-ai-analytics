package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.execution.ChatExecutionContext;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/** Runs one synchronous, request-scoped model turn through Spring AI. */
@Component
public class SpringAiChatTurns {

  private final ChatClient chatClient;
  private final ChatModelTurnAdvisor chatModelTurnAdvisor;

  public SpringAiChatTurns(ChatClient.Builder chatClientBuilder,
      ChatModelTurnAdvisor chatModelTurnAdvisor) {
    this.chatClient = chatClientBuilder.build();
    this.chatModelTurnAdvisor = chatModelTurnAdvisor;
  }

  public ChatResponse call(Prompt prompt, ChatExecutionContext executionContext) {
    var response = chatClient.prompt(prompt)
        .advisors(spec -> spec.advisors(chatModelTurnAdvisor)
            .param(ChatModelTurnAdvisor.EXECUTION_CONTEXT, executionContext))
        .call().chatResponse();
    executionContext.check();
    return response;
  }
}
