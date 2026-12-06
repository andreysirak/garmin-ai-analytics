package com.garmin.analytics.chat.ai.model;

import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import org.springframework.ai.chat.client.AdvisorParams;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/** Executes one LLM invocation using the supplied client's policy and task options. */
public class ChatModelExecutor {

  private final ChatClient chatClient;
  private final ChatOptions.Builder<?> chatOptions;
  private final PromptBudget promptBudget;
  private final int structuredOutputBytes;

  public ChatModelExecutor(ChatClient chatClient, ChatOptions.Builder<?> chatOptions,
      PromptBudget promptBudget, int structuredOutputBytes) {
    this.chatClient = chatClient;
    this.chatOptions = chatOptions;
    this.promptBudget = promptBudget;
    this.structuredOutputBytes = structuredOutputBytes;
  }

  public boolean fits(Prompt prompt) {
    return promptBudget.fits(new Prompt(prompt.getInstructions(), chatOptions.build()),
        structuredOutputBytes);
  }

  public Result call(Prompt prompt, ChatExecutionContext executionContext) {
    executionContext.check();
    var response = chatClient.prompt()
        .messages(prompt.getInstructions())
        .options(chatOptions.clone())
        // The workflow handles any tool calls returned by the model.
        .advisors(AdvisorParams.toolCallingAdvisorAutoRegister(false))
        .advisors(spec -> spec.param(ChatModelTurnAdvisor.EXECUTION_CONTEXT, executionContext))
        .call().chatResponse();
    executionContext.check();

    var generation = response.getResult();
    boolean truncated = "length".equalsIgnoreCase(generation.getMetadata().getFinishReason());
    return new Result(generation.getOutput().getText(), truncated, response.hasToolCalls());
  }

  public record Result(String text, boolean truncated, boolean toolCall) {}
}
