package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.analytics.AnalysisResult;
import com.garmin.analytics.chat.execution.ChatDeadline;
import com.garmin.analytics.chat.model.ChatAnswer;
import org.springframework.stereotype.Component;

/** Renders verified facts and requests a single grounded explanation. */
@Component
public class EvidenceExplanation {

  private final SpringAiChatTurns model;
  private final GarminChatPromptFactory prompts;
  private final PromptBudget budget;
  private final ChatCompletion completion;

  public EvidenceExplanation(SpringAiChatTurns model, GarminChatPromptFactory prompts,
      PromptBudget budget, ChatCompletion completion) {
    this.model = model;
    this.prompts = prompts;
    this.budget = budget;
    this.completion = completion;
  }

  public ChatAnswer explain(String question, AnalysisResult<?> analysis, ChatDeadline deadline) {
    var prompt = prompts.analysis(question, analysis.evidence());
    if (!budget.fits(prompt)) {
      return completion.evidenceContextLimit(analysis);
    }
    var response = model.call(prompt, deadline);
    if (response.hasToolCalls()) {
      return completion.unexpectedToolCall(analysis);
    }
    var result = response.getResult();
    return completion.analysis(result.getOutput().getText(), analysis,
        "length".equalsIgnoreCase(result.getMetadata().getFinishReason()));
  }
}
