package com.garmin.analytics.chat.config;

import com.garmin.analytics.chat.ai.intent.IntentOutputSchema;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.model.ChatModelTurnAdvisor;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import java.nio.charset.StandardCharsets;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.util.json.JsonParser;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "ollama", matchIfMissing = true)
public class OllamaChatConfiguration {

  @Bean
  public ChatClient garminChatClient(ChatClient.Builder chatClientBuilder,
      ChatModelTurnAdvisor chatModelTurnAdvisor) {
    return chatClientBuilder.defaultAdvisors(chatModelTurnAdvisor).build();
  }

  @Bean
  public ChatModelExecutor intentModelExecutor(@Qualifier("garminChatClient") ChatClient chatClient,
      GarminChatProperties garminChatProperties, PromptBudget promptBudget) {
    var schema = IntentOutputSchema.generate();
    var options = generationOptions(garminChatProperties).format(schema).build();
    int schemaBytes = JsonParser.toJson(schema).getBytes(StandardCharsets.UTF_8).length;
    return new ChatModelExecutor(chatClient, options, promptBudget, schemaBytes);
  }

  @Bean
  public ChatModelExecutor explanationModelExecutor(
      @Qualifier("garminChatClient") ChatClient chatClient,
      GarminChatProperties garminChatProperties, PromptBudget promptBudget) {
    return new ChatModelExecutor(chatClient, generationOptions(garminChatProperties).build(),
        promptBudget, 0);
  }

  private static OllamaChatOptions.Builder generationOptions(
      GarminChatProperties garminChatProperties) {
    return OllamaChatOptions.builder()
        .numPredict(garminChatProperties.responseTokens())
        .internalToolExecutionEnabled(false);
  }
}
