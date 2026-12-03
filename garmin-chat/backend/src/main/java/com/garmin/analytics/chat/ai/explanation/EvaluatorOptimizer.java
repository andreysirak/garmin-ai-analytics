package com.garmin.analytics.chat.ai.explanation;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Assessment;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Evaluates an initial explanation and allows exactly one revision. */
@Component
public class EvaluatorOptimizer {

  private static final Logger log = LoggerFactory.getLogger(EvaluatorOptimizer.class);

  private final ExplanationEvaluator explanationEvaluator;
  private final EvidenceExplainer evidenceExplainer;
  private final ExplanationQualityEvaluator qualityEvaluator;
  private final boolean qualityEnabled;

  /** Existing test fixtures remain deterministic-only until explicitly opted in. */
  public EvaluatorOptimizer(ExplanationEvaluator explanationEvaluator,
      EvidenceExplainer evidenceExplainer) {
    this(explanationEvaluator, evidenceExplainer, null, false);
  }

  @Autowired
  public EvaluatorOptimizer(ExplanationEvaluator explanationEvaluator,
      EvidenceExplainer evidenceExplainer, ExplanationQualityEvaluator qualityEvaluator,
      @Value("${garmin.chat.quality-evaluation.enabled:false}") boolean qualityEnabled) {
    this.explanationEvaluator = explanationEvaluator;
    this.evidenceExplainer = evidenceExplainer;
    this.qualityEvaluator = qualityEvaluator;
    this.qualityEnabled = qualityEnabled;
  }

  public ReviewedExplanation evaluateAndRevise(String question, QueryEvidence evidence,
      LocalDate referenceDate, Candidate candidate, ChatExecutionContext executionContext) {
    var assessment = assess(question, candidate, evidence, referenceDate, executionContext, 1);
    if (assessment.evaluation() != Evaluation.NEEDS_IMPROVEMENT) {
      return reviewed(candidate, assessment);
    }
    var revision = evidenceExplainer.generate(
        question, evidence, assessment.feedback(), executionContext);
    if (revision.isEmpty()) {
      return reviewed(candidate, assessment);
    }
    var revised = revision.get();
    return reviewed(revised, assess(question, revised, evidence, referenceDate, executionContext, 2));
  }

  private static ReviewedExplanation reviewed(Candidate candidate, Review assessment) {
    return new ReviewedExplanation(assessment.evaluation(),
        assessment.evaluation() == Evaluation.PASS ? candidate.text().strip() : null);
  }

  private Review assess(String question, Candidate candidate, QueryEvidence evidence,
      LocalDate referenceDate, ChatExecutionContext context, int attempt) {
    context.check();
    Assessment facts = explanationEvaluator.evaluate(candidate, evidence, referenceDate);
    context.check();
    // Never ask the LLM to approve facts that did not pass the deterministic gate.
    if (facts.evaluation() != Evaluation.PASS || !qualityEnabled) {
      log.info("chat_explanation_evaluation attempt={} outcome={} failure={}",
          attempt, facts.evaluation(), facts.failure());
      return new Review(facts.evaluation(), facts.feedback());
    }

    var quality = qualityEvaluator.evaluate(question, candidate.text(), evidence, context);
    var evaluation = switch (quality.evaluation()) {
      case PASS -> Evaluation.PASS;
      case NEEDS_IMPROVEMENT -> Evaluation.NEEDS_IMPROVEMENT;
      case FAIL -> Evaluation.FAIL;
    };
    log.info("chat_explanation_evaluation attempt={} outcome={} phase=quality",
        attempt, evaluation);
    return new Review(evaluation, quality.feedback());
  }

  private record Review(Evaluation evaluation, String feedback) {}

  public record ReviewedExplanation(Evaluation evaluation, String verifiedText) {}
}
