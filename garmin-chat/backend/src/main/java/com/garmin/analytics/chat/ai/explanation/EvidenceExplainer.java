package com.garmin.analytics.chat.ai.explanation;

import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.util.Optional;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
public class EvidenceExplainer {

  private final ChatModelExecutor chatModelExecutor;
  private final GarminChatPromptFactory garminChatPromptFactory;

  public EvidenceExplainer(
      @Qualifier("explanationModelExecutor") ChatModelExecutor chatModelExecutor,
      GarminChatPromptFactory garminChatPromptFactory) {
    this.chatModelExecutor = chatModelExecutor;
    this.garminChatPromptFactory = garminChatPromptFactory;
  }

  Optional<Candidate> generateInitial(String question, QueryEvidence evidence,
      ChatExecutionContext executionContext) {
    executionContext.check();
    return generate(garminChatPromptFactory.initialExplanation(question, evidence), executionContext);
  }

  Optional<Candidate> revise(String question, QueryEvidence evidence,
      String feedback, ChatExecutionContext executionContext) {
    executionContext.check();
    return generate(garminChatPromptFactory.reviseExplanation(question, evidence, feedback),
        executionContext);
  }

  // A candidate is absent only when the complete prompt exceeds the context budget.
  private Optional<Candidate> generate(Prompt prompt, ChatExecutionContext executionContext) {
    if (!chatModelExecutor.fits(prompt)) {
      return Optional.empty();
    }
    var result = chatModelExecutor.call(prompt, executionContext);
    return Optional.of(new Candidate(result.text(), result.truncated(), result.toolCall()));
  }

  public record Candidate(String text, boolean truncated, boolean toolCall) {}
}
