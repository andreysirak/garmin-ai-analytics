package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.ai.prompt.PromptBudget;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.DataCoverage;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryEvidence.MetricValue;
import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.util.ArrayList;
import java.util.List;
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

  List<String> verifiedSentences(QueryEvidence evidence) {
    var sentences = new ArrayList<String>();
    for (var metric : evidence.metrics()) {
      sentences.add(summarize(metric, evidence.aggregation()));
    }
    sentences.add("Period: " + evidence.dateRange().startDate() + " through "
        + evidence.dateRange().endDate() + " (inclusive).");
    return List.copyOf(sentences);
  }

  Optional<Candidate> generate(String question, QueryEvidence evidence,
      List<String> verifiedSentences, String feedback, ChatExecutionContext executionContext) {
    executionContext.check();
    var prompt = garminChatPromptFactory.evaluatedAnalysis(
        question, evidence, verifiedSentences, feedback);
    if (!promptBudget.fits(prompt)) {
      return Optional.empty();
    }
    var response = springAiChatTurns.call(prompt, executionContext);
    var result = response.getResult();
    boolean truncated = "length".equalsIgnoreCase(result.getMetadata().getFinishReason());
    return Optional.of(new Candidate(result.getOutput().getText(), truncated,
        response.hasToolCalls()));
  }

  private static String summarize(MetricValue metric, Aggregation aggregation) {
    var coverage = metric.coverage();
    var name = Metric.fromField(metric.metric()).orElseThrow().meaning();
    if (metric.value() == null) {
      return "No numeric readings for " + name + ". " + describeCoverage(coverage);
    }
    var calculation = switch (aggregation) {
      case AVG -> "Average";
      case MAX -> "Maximum";
      case MIN -> "Minimum";
      case SUM -> coverage.complete() ? "Total" : "Partial total";
    };
    var value = metric.value().stripTrailingZeros().toPlainString();
    return calculation + " for " + name + ": " + value + " "
        + metric.unit() + ". " + describeCoverage(coverage);
  }

  private static String describeCoverage(DataCoverage coverage) {
    var counts = new ArrayList<String>();
    addCount(counts, coverage.missingSummaryDays(), "missing summary day");
    addCount(counts, coverage.missingMetricDays(), "absent field");
    addCount(counts, coverage.nullMetricDays(), "null reading");
    addCount(counts, coverage.invalidTypeDays(), "invalid reading");
    addCount(counts, coverage.zeroDays(), "recorded zero");
    return "Coverage: " + coverage.daysWithData() + " of " + coverage.expectedDays()
        + " days with numeric data"
        + (counts.isEmpty() ? "" : " (" + String.join(", ", counts) + ")")
        + ".";
  }

  private static void addCount(List<String> counts, int count, String label) {
    if (count > 0) {
      counts.add(count + " " + label + (count == 1 ? "" : "s"));
    }
  }

  record Candidate(String text, boolean truncated, boolean toolCall) {}
}
