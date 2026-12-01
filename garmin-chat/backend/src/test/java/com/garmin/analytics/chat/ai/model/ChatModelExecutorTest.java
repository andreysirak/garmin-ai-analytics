package com.garmin.analytics.chat.ai.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.ai.model.exception.ChatModelUnavailableException;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.OllamaChatConfiguration;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.web.client.ResourceAccessException;

class ChatModelExecutorTest {

  private final OllamaChatConfiguration configuration = new OllamaChatConfiguration();
  private final PromptBudget promptBudget = new PromptBudget(ChatTestSupport.PROPERTIES);
  private final ChatRequestExecutor chatRequestExecutor =
      new ChatRequestExecutor(new ChatExecutionProperties(Duration.ofSeconds(5)));

  @Test
  void configuredAdvisorRejectsAnAbsentOrWrongContextBeforeCallingTheModel() {
    var client = client(prompt -> {
      throw new AssertionError("Missing context must prevent model execution");
    }, new ChatDiagnostics(ChatTestSupport.JSON));

    assertThatThrownBy(() -> client.prompt("Synthetic").call().chatResponse())
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("request execution context");
    assertThatThrownBy(() -> client.prompt("Synthetic")
        .advisors(spec -> spec.param(ChatModelTurnAdvisor.EXECUTION_CONTEXT, "wrong type"))
        .call().chatResponse()).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void mapsEmptyResponsesToModelUnavailability() {
    var executor = executor(prompt -> new ChatResponse(List.of()));

    assertThatThrownBy(() -> chatRequestExecutor.execute(
        context -> executor.call(new Prompt("Synthetic"), context)))
        .isInstanceOf(ChatModelUnavailableException.class);
  }

  @Test
  void preservesTransportFailureTypesAndCauses() {
    var timeout = new HttpTimeoutException("synthetic timeout");
    var transportFailure = new ResourceAccessException("private transport detail", timeout);
    var executor = executor(prompt -> { throw transportFailure; });

    assertThatThrownBy(() -> chatRequestExecutor.execute(
        context -> executor.call(new Prompt("Synthetic"), context)))
        .isInstanceOf(ChatRequestTimeoutException.class).hasCause(transportFailure)
        .hasRootCause(timeout);
  }

  @Test
  void exposesTruncationAndUnexpectedToolCallsToBothTasks() {
    var message = AssistantMessage.builder().content("Partial").toolCalls(
        List.of(new AssistantMessage.ToolCall("1", "function", "synthetic", "{}"))).build();
    var generation = new Generation(message,
        ChatGenerationMetadata.builder().finishReason("length").build());
    var executor = executor(prompt -> new ChatResponse(List.of(generation)));

    var result = chatRequestExecutor.execute(
        context -> executor.call(new Prompt("Synthetic"), context));

    assertThat(result).isEqualTo(new ChatModelExecutor.Result("Partial", true, true));
  }

  @Test
  void diagnosticsSupportProviderIndependentOptionsAndCountOneModelCall() {
    var diagnostics = mock(ChatDiagnostics.class);
    when(diagnostics.enabled()).thenReturn(true);
    var chatClient = client(prompt -> ChatTestSupport.response("Synthetic reply"), diagnostics);
    var options = ChatOptions.builder().build();
    var executor = new ChatModelExecutor(chatClient, options, promptBudget, 0);

    var result = chatRequestExecutor.execute(
        context -> executor.call(new Prompt("Synthetic"), context));

    assertThat(result.text()).isEqualTo("Synthetic reply");
    verify(diagnostics).record(eq("model_request"),
        argThat(value -> value instanceof Map<?, ?> payload
            && payload.get("turn").equals(1) && payload.get("tools").equals(List.of())));
    verify(diagnostics).record(eq("model_response"),
        any());
  }

  private ChatModelExecutor executor(ChatModel model) {
    var chatClient = client(model, new ChatDiagnostics(ChatTestSupport.JSON));
    return configuration.explanationModelExecutor(
        chatClient, ChatTestSupport.PROPERTIES, promptBudget);
  }

  private ChatClient client(ChatModel chatModel, ChatDiagnostics chatDiagnostics) {
    return configuration.garminChatClient(ChatClient.builder(chatModel),
        new ChatModelTurnAdvisor(ChatTestSupport.PROPERTIES, chatDiagnostics));
  }
}
