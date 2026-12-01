package com.garmin.analytics.chat.ai.model;

import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/** Executes one LLM invocation using the supplied client's policy and task options. */
public class ChatModelExecutor {

  private final ChatClient chatClient;
  private final ChatOptions chatOptions;
  private final PromptBudget promptBudget;
  private final int structuredOutputBytes;

  public ChatModelExecutor(ChatClient chatClient, ChatOptions chatOptions,
      PromptBudget promptBudget, int structuredOutputBytes) {
    this.chatClient = chatClient;
    this.chatOptions = chatOptions;
    this.promptBudget = promptBudget;
    this.structuredOutputBytes = structuredOutputBytes;
  }

  public boolean fits(Prompt prompt) {
    return promptBudget.fits(withTaskOptions(prompt), structuredOutputBytes);
  }

  public Result call(Prompt prompt, ChatExecutionContext executionContext) {
    executionContext.check();
    var response = chatClient.prompt(withTaskOptions(prompt))
        .advisors(spec -> spec.param(ChatModelTurnAdvisor.EXECUTION_CONTEXT, executionContext))
        .call().chatResponse();
    executionContext.check();

    var generation = response.getResult();
    boolean truncated = "length".equalsIgnoreCase(generation.getMetadata().getFinishReason());
    return new Result(generation.getOutput().getText(), truncated, response.hasToolCalls());
  }

  private Prompt withTaskOptions(Prompt prompt) {
    return new Prompt(prompt.getInstructions(), chatOptions.copy());
  }

  public record Result(String text, boolean truncated, boolean toolCall) {}
}
