package com.garmin.analytics.chat.ai.prompt;

import com.garmin.analytics.chat.config.GarminChatProperties;
import java.nio.charset.StandardCharsets;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.stereotype.Component;

@Component
public class PromptBudget {

  // Reserve space for role delimiters, chat templates and tokenizer-specific overhead.
  private static final int TEMPLATE_ALLOWANCE = 512;
  private final GarminChatProperties garminChatProperties;

  public PromptBudget(GarminChatProperties garminChatProperties) {
    if ((long) garminChatProperties.responseTokens() + TEMPLATE_ALLOWANCE >= garminChatProperties.contextTokens()) {
      throw new IllegalArgumentException(
          "Context must exceed response reserve plus template allowance");
    }
    this.garminChatProperties = garminChatProperties;
  }

  public boolean fits(Prompt prompt, int structuredOutputBytes) {
    long estimate = (long) garminChatProperties.responseTokens() + TEMPLATE_ALLOWANCE
        + structuredOutputBytes;
    if (prompt.getOptions() instanceof ToolCallingChatOptions options
        && options.getToolCallbacks() != null) {
      for (var callback : options.getToolCallbacks()) {
        var tool = callback.getToolDefinition();
        estimate += bytes(tool.name()) + bytes(tool.description()) + bytes(tool.inputSchema());
      }
    }
    for (var message : prompt.getInstructions()) {
      estimate += bytes(message.getText());
      if (message instanceof AssistantMessage assistant) {
        for (var call : assistant.getToolCalls()) {
          estimate += bytes(call.name()) + bytes(call.arguments());
        }
      } else if (message instanceof ToolResponseMessage tool) {
        for (var response : tool.getResponses()) {
          estimate += bytes(response.responseData());
        }
      }
    }
    return estimate <= garminChatProperties.contextTokens();
  }

  // Conservative UTF-8 byte estimate for the configured local model and prompt format.
  private long bytes(String value) {
    return value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
  }
}
