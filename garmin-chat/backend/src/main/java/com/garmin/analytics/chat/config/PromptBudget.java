package com.garmin.analytics.chat.config;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.session.compaction.EventText;
import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Check each fully assembled round, including the system prompt and current tool results. */
final class PromptBudget implements CallAdvisor {
  private static final JTokkitTokenCountEstimator TOKENS = new JTokkitTokenCountEstimator();
  private final int available;

  PromptBudget(int contextLength, int outputTokens, ToolCallback[] tools) {
    // Allow for the chat template and tokenizer differences (CL100K is an estimate).
    int remaining = contextLength - outputTokens - contextLength / 8;
    for (var tool : tools) {
      var definition = tool.getToolDefinition();
      remaining -= 32 + TOKENS.estimate(definition.name()) + TOKENS.estimate(definition.description())
          + TOKENS.estimate(definition.inputSchema());
    }
    if (remaining <= 0) {
      throw new IllegalArgumentException("Insufficient context for Garmin tools and response");
    }
    available = remaining;
  }

  @Override
  public int getOrder() {
    return SessionMemoryAdvisor.DEFAULT_ORDER + 1;
  }

  @Override
  public String getName() {
    return "GarminPromptBudget";
  }

  @Override
  public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
    int remaining = available;
    for (var message : request.prompt().getInstructions()) {
      remaining -= 16 + TOKENS.estimate(EventText.of(message));
      if (remaining < 0) {
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT,
            "Model context is full. Shorten the question, narrow the dates or start a new chat.");
      }
    }
    return chain.nextCall(request);
  }
}
