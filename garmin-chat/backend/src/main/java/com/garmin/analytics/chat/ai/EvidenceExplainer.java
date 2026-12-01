package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class EvidenceExplainer {

  private final SpringAiChatTurns springAiChatTurns;
  private final GarminChatPromptFactory garminChatPromptFactory;
  private final PromptBudget promptBudget;

  public EvidenceExplainer(SpringAiChatTurns springAiChatTurns,
      GarminChatPromptFactory garminChatPromptFactory, PromptBudget promptBudget) {
    this.springAiChatTurns = springAiChatTurns;
    this.garminChatPromptFactory = garminChatPromptFactory;
    this.promptBudget = promptBudget;
  }

  public Optional<Candidate> generate(String question, QueryEvidence evidence,
      String feedback, ChatExecutionContext executionContext) {
    executionContext.check();
    var prompt = garminChatPromptFactory.evaluatedAnalysis(
        question, evidence, feedback);
    if (!promptBudget.fits(prompt)) {
      return Optional.empty();
    }
    var response = springAiChatTurns.call(prompt, executionContext);
    var result = response.getResult();
    boolean truncated = "length".equalsIgnoreCase(result.getMetadata().getFinishReason());
    return Optional.of(new Candidate(result.getOutput().getText(), truncated,
        response.hasToolCalls()));
  }

  public record Candidate(String text, boolean truncated, boolean toolCall) {}
}
