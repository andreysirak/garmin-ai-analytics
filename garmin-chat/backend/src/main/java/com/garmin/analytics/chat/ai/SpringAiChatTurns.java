package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.execution.ChatDeadline;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/** Runs one synchronous, request-scoped model turn through Spring AI. */
@Component
public class SpringAiChatTurns {

  private final ChatClient client;
  private final ChatModelTurnAdvisor advisor;

  public SpringAiChatTurns(ChatClient.Builder client, ChatModelTurnAdvisor advisor) {
    this.client = client.build();
    this.advisor = advisor;
  }

  public ChatResponse call(Prompt prompt, ChatDeadline deadline) {
    var response = client.prompt(prompt)
        .advisors(spec -> spec.advisors(advisor).param(ChatModelTurnAdvisor.DEADLINE, deadline))
        .call().chatResponse();
    deadline.check();
    return response;
  }
}
