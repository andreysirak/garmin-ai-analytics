package com.garmin.analytics.chat.ai.explanation;

import com.garmin.analytics.chat.ai.AnalysisStages;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.util.Optional;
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

  public Optional<AnalysisStages.Generated> generate(AnalysisStages.Verified verified) {
    return generate(verified.request().question(), verified.evidence(), null,
        verified.request().execution())
        .map(candidate -> new AnalysisStages.Generated(verified, candidate));
  }

  public Optional<Candidate> generate(String question, QueryEvidence evidence,
      String feedback, ChatExecutionContext executionContext) {
    executionContext.check();
    var prompt = garminChatPromptFactory.evaluatedAnalysis(
        question, evidence, feedback);
    if (!chatModelExecutor.fits(prompt)) {
      return Optional.empty();
    }
    var result = chatModelExecutor.call(prompt, executionContext);
    return Optional.of(new Candidate(result.text(), result.truncated(), result.toolCall()));
  }

  public record Candidate(String text, boolean truncated, boolean toolCall) {}
}
