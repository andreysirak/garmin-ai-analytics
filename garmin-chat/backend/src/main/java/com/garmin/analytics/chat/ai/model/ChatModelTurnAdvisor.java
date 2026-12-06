package com.garmin.analytics.chat.ai.model;

import com.garmin.analytics.chat.ai.model.exception.ChatModelUnavailableException;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.stereotype.Component;

/** Applies model-only checks and diagnostics to each Spring AI call. */
@Component
public class ChatModelTurnAdvisor implements CallAdvisor {

  private static final Logger log = LoggerFactory.getLogger(ChatModelTurnAdvisor.class);

  private final GarminChatProperties garminChatProperties;
  private final ChatDiagnostics chatDiagnostics;
  private final PromptBudget promptBudget;

  public ChatModelTurnAdvisor(GarminChatProperties garminChatProperties,
      ChatDiagnostics chatDiagnostics, PromptBudget promptBudget) {
    this.garminChatProperties = garminChatProperties;
    this.chatDiagnostics = chatDiagnostics;
    this.promptBudget = promptBudget;
  }

  @Override
  public String getName() {
    return "Garmin model turn";
  }

  @Override
  public int getOrder() {
    // Run inside Spring AI's tool loop so each inference turn is counted.
    return ToolCallingAdvisor.DEFAULT_ORDER + 1;
  }

  @Override
  public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
    var executionContext = ChatExecutionContext.current();
    if (executionContext == null) {
      throw new IllegalStateException("A chat model call requires a request execution context");
    }
    executionContext.check();
    if (!promptBudget.fits(request.prompt())) {
      throw new InvalidAnalyticsRequest("This question and its readings exceed the model context. "
          + "Please shorten the question or choose a shorter period.");
    }
    int turn = executionContext.startModelCall();
    long started = System.nanoTime();
    recordRequest(turn, request.prompt());
    try {
      executionContext.check();
      var result = ModelTransport.call(() -> chain.nextCall(request));
      executionContext.check();
      var response = result.chatResponse();
      if (response == null || response.getResult() == null) {
        throw new ChatModelUnavailableException(null);
      }
      recordResponse(turn, started, response);
      return result;
    } catch (RuntimeException failure) {
      log.warn("model_failed turn={} elapsed_ms={} error_type={}",
          turn, elapsedMillis(started), failure.getClass().getSimpleName());
      throw failure;
    }
  }

  private void recordRequest(int turn, Prompt prompt) {
    int characters = prompt.getInstructions().stream().map(Message::getText)
        .mapToInt(text -> text == null ? 0 : text.length()).sum();
    log.info("model_started turn={} prompt_chars={} context_tokens={} response_tokens={} "
            + "prompt_sha256={}", turn, characters, garminChatProperties.contextTokens(),
        garminChatProperties.responseTokens(), fingerprint(prompt.getSystemMessage().getText()));
    if (chatDiagnostics.enabled()) {
      var options = prompt.getOptions();
      var tools = options instanceof ToolCallingChatOptions toolOptions
          && toolOptions.getToolCallbacks() != null
          ? toolOptions.getToolCallbacks().stream()
              .map(callback -> callback.getToolDefinition()).toList()
          : List.of();
      chatDiagnostics.record("model_request", Map.of(
          "turn", turn, "messages", prompt.getInstructions(),
          "options", options == null ? Map.of() : options, "tools", tools));
    }
  }

  private void recordResponse(int turn, long started, ChatResponse response) {
    var usage = response.getMetadata().getUsage();
    boolean usageKnown = usage != null && !(usage instanceof EmptyUsage);
    log.info("model_completed turn={} elapsed_ms={} model={} prompt_tokens={} "
            + "completion_tokens={} total_tokens={} finish_reason={} tool_calls={}",
        turn, elapsedMillis(started), response.getMetadata().getModel(),
        usageKnown ? usage.getPromptTokens() : null,
        usageKnown ? usage.getCompletionTokens() : null,
        usageKnown ? usage.getTotalTokens() : null,
        response.getResult().getMetadata().getFinishReason(),
        response.getResult().getOutput().getToolCalls().size());
    if (chatDiagnostics.enabled()) {
      chatDiagnostics.record("model_response", Map.of("turn", turn, "messages",
          response.getResults().stream().map(generation -> generation.getOutput()).toList()));
    }
  }

  private static String fingerprint(String system) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(system.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 unavailable", impossible);
    }
  }

  private static long elapsedMillis(long started) {
    return (System.nanoTime() - started) / 1_000_000;
  }
}
