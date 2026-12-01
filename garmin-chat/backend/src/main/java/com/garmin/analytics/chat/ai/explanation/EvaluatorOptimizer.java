package com.garmin.analytics.chat.ai.explanation;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Assessment;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.time.LocalDate;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Generates and verifies an explanation, with at most one revision. */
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

  public ExplanationOutcome explain(String question, QueryEvidence evidence,
      LocalDate referenceDate, ChatExecutionContext executionContext) {
    var initial = evidenceExplainer.generateInitial(question, evidence, executionContext);
    if (initial.isEmpty()) {
      return new ExplanationOutcome.InitialContextLimit();
    }

    var candidate = initial.get();
    var assessment = assess(candidate, evidence, referenceDate, executionContext, 1);
    if (assessment.evaluation() == Evaluation.NEEDS_IMPROVEMENT) {
      var revision = evidenceExplainer.revise(
          question, evidence, assessment.feedback(), executionContext);
      if (revision.isPresent()) {
        var revised = revision.get();
        return outcome(revised, assess(revised, evidence, referenceDate, executionContext, 2));
      }
    }
    return outcome(candidate, assessment);
  }

  private static ExplanationOutcome outcome(Candidate candidate, Assessment assessment) {
    return switch (assessment.evaluation()) {
      case PASS -> new ExplanationOutcome.Verified(candidate.text().strip());
      case NEEDS_IMPROVEMENT -> new ExplanationOutcome.FallbackRequired();
      case FAIL -> new ExplanationOutcome.Rejected();
    };
  }

  private Assessment assess(Candidate candidate, QueryEvidence evidence, LocalDate referenceDate,
      ChatExecutionContext executionContext, int attempt) {
    executionContext.check();
    var assessment = explanationEvaluator.evaluate(candidate, evidence, referenceDate);
    executionContext.check();
    log.info("chat_explanation_evaluation attempt={} outcome={} feedback={}",
        attempt, assessment.evaluation(), assessment.feedback());
    return assessment;
  }

  public sealed interface ExplanationOutcome {

    record Verified(String text) implements ExplanationOutcome {
      public Verified {
        Objects.requireNonNull(text);
      }
    }

    record FallbackRequired() implements ExplanationOutcome {}
    record Rejected() implements ExplanationOutcome {}
    record InitialContextLimit() implements ExplanationOutcome {}
  }
}
