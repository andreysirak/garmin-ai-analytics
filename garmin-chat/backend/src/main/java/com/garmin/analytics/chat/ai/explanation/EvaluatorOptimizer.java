package com.garmin.analytics.chat.ai.explanation;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Assessment;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Evaluates an initial explanation and allows exactly one revision. */
@Component
public class EvaluatorOptimizer {

  private static final Logger log = LoggerFactory.getLogger(EvaluatorOptimizer.class);

  private final ExplanationEvaluator explanationEvaluator;
  private final EvidenceExplainer evidenceExplainer;

  public EvaluatorOptimizer(ExplanationEvaluator explanationEvaluator,
      EvidenceExplainer evidenceExplainer) {
    this.explanationEvaluator = explanationEvaluator;
    this.evidenceExplainer = evidenceExplainer;
  }

  public ReviewedExplanation evaluateAndRevise(String question, QueryEvidence evidence,
      LocalDate referenceDate, Candidate candidate, ChatExecutionContext executionContext) {
    var assessment = assess(candidate, evidence, referenceDate, executionContext, 1);
    if (assessment.evaluation() != Evaluation.NEEDS_IMPROVEMENT) {
      return reviewed(candidate, assessment);
    }
    var revision = evidenceExplainer.generate(
        question, evidence, assessment.feedback(), executionContext);
    if (revision.isEmpty()) {
      return reviewed(candidate, assessment);
    }
    var revised = revision.get();
    return reviewed(revised, assess(revised, evidence, referenceDate, executionContext, 2));
  }

  private static ReviewedExplanation reviewed(Candidate candidate, Assessment assessment) {
    return new ReviewedExplanation(assessment.evaluation(),
        assessment.evaluation() == Evaluation.PASS ? candidate.text().strip() : null);
  }

  private Assessment assess(Candidate candidate, QueryEvidence evidence, LocalDate referenceDate,
      ChatExecutionContext executionContext, int attempt) {
    executionContext.check();
    var assessment = explanationEvaluator.evaluate(candidate, evidence, referenceDate);
    executionContext.check();
    log.info("chat_explanation_evaluation attempt={} outcome={} failure={} feedback={}",
        attempt, assessment.evaluation(), assessment.failure(), assessment.feedback());
    return assessment;
  }

  public record ReviewedExplanation(Evaluation evaluation, String verifiedText) {}
}
