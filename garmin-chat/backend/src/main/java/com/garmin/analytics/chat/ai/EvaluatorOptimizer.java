package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.ai.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.ai.intent.IntentExtractor;
import com.garmin.analytics.chat.ai.intent.IntentOutput;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.ai.intent.IntentValidator.IncompletePeriod;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.AnalyticsSelection;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Each stage can generate its original candidate and make at most one revision. */
@Component
public class EvaluatorOptimizer {

  private static final Logger log = LoggerFactory.getLogger(EvaluatorOptimizer.class);

  private final IntentExtractor intentExtractor;
  private final IntentValidator intentValidator;
  private final EvidenceExplainer evidenceExplainer;
  private final ChatCompletion chatCompletion;

  public EvaluatorOptimizer(IntentExtractor intentExtractor, IntentValidator intentValidator,
      EvidenceExplainer evidenceExplainer, ChatCompletion chatCompletion) {
    this.intentExtractor = intentExtractor;
    this.intentValidator = intentValidator;
    this.evidenceExplainer = evidenceExplainer;
    this.chatCompletion = chatCompletion;
  }

  public AnalyticalIntent extractValidatedIntent(String question,
      ChatExecutionContext executionContext) {
    var referenceDate = intentValidator.referenceDate();
    long started = System.nanoTime();
    var route = "unknown";
    var outcome = Evaluation.FAIL;
    try {
      var original = intentExtractor.extract(question, referenceDate, executionContext);
      route = original.route().name();
      var intent = validateOrRevise(question, referenceDate, original, executionContext);
      outcome = Evaluation.PASS;
      log.info("chat_route_selected route={}", intent.getClass().getSimpleName());
      return intent;
    } finally {
      log.info("chat_routing route={} outcome={} elapsed_ms={}", route, outcome,
          (System.nanoTime() - started) / 1_000_000);
    }
  }

  public ChatAnswer generateVerifiedExplanation(String question, QueryEvidence evidence,
      ChatExecutionContext executionContext) {
    var sentences = evidenceExplainer.verifiedSentences(evidence);
    var original = evidenceExplainer.generate(
        question, evidence, sentences, null, executionContext);
    if (original.isEmpty()) {
      return chatCompletion.evidenceContextLimit(evidence);
    }

    var candidate = original.get();
    var assessment = assess(candidate, sentences, 1);
    return switch (assessment.evaluation()) {
      case PASS -> chatCompletion.analysis(candidate.text().strip(), evidence);
      case FAIL -> chatCompletion.unexpectedToolCall(evidence);
      case NEEDS_IMPROVEMENT -> reviseExplanation(
          question, evidence, sentences, assessment.feedback(), executionContext);
    };
  }

  private AnalyticalIntent validateOrRevise(String question, LocalDate referenceDate,
      IntentOutput original, ChatExecutionContext executionContext) {
    try {
      return intentValidator.validate(original, referenceDate);
    } catch (IncompletePeriod incomplete) {
      log.info("chat_intent_evaluation outcome={} reason=incomplete_period",
          Evaluation.NEEDS_IMPROVEMENT);
      return reviseIntent(
          question, referenceDate, original.selection(), incomplete, executionContext);
    }
  }

  private AnalyticalIntent reviseIntent(String question, LocalDate referenceDate,
      AnalyticsSelection original, IncompletePeriod incomplete,
      ChatExecutionContext executionContext) {
    var updated = intentExtractor.revise(
        question, referenceDate, incomplete.getMessage(), executionContext)
        .orElseThrow(incomplete::asRejection);
    return intentValidator.validateRevision(original, updated, question, referenceDate, incomplete);
  }

  private ChatAnswer reviseExplanation(String question, QueryEvidence evidence,
      List<String> sentences, String feedback, ChatExecutionContext executionContext) {
    var revision = evidenceExplainer.generate(
        question, evidence, sentences, feedback, executionContext);
    if (revision.isEmpty()) {
      return chatCompletion.fallback(String.join("\n", sentences), evidence);
    }

    var candidate = revision.get();
    if (assess(candidate, sentences, 2).evaluation() == Evaluation.PASS) {
      return chatCompletion.analysis(candidate.text().strip(), evidence);
    }
    return candidate.toolCall() ? chatCompletion.unexpectedToolCall(evidence)
        : chatCompletion.fallback(String.join("\n", sentences), evidence);
  }

  private static Assessment assess(Candidate candidate, List<String> sentences, int attempt) {
    var assessment = evaluate(candidate, sentences);
    if (attempt == 2 && assessment.evaluation() == Evaluation.NEEDS_IMPROVEMENT) {
      assessment = new Assessment(Evaluation.FAIL, assessment.feedback());
    }
    log.info("chat_explanation_evaluation attempt={} outcome={} feedback={}",
        attempt, assessment.evaluation(), assessment.feedback());
    return assessment;
  }

  private static Assessment evaluate(Candidate candidate, List<String> sentences) {
    if (candidate.toolCall()) {
      return new Assessment(Evaluation.FAIL, "Attempted tool execution cannot be revised.");
    }
    if (candidate.truncated() || candidate.text() == null || candidate.text().isBlank()) {
      return new Assessment(Evaluation.NEEDS_IMPROVEMENT,
          "The answer was empty or truncated. Return every verified sentence on its own line.");
    }

    var received = candidate.text().lines().map(String::strip).filter(line -> !line.isEmpty())
        .toList();
    if (!sentences.containsAll(received)) {
      return new Assessment(Evaluation.NEEDS_IMPROVEMENT,
          "The answer adds a claim or changes verified wording. "
              + "Use the supplied sentences exactly.");
    }
    if (sentences.size() != received.size() || !new HashSet<>(received).containsAll(sentences)) {
      return new Assessment(Evaluation.NEEDS_IMPROVEMENT,
          "The answer omits or repeats facts. Include each verified sentence once.");
    }
    return new Assessment(Evaluation.PASS, "");
  }

  public enum Evaluation {
    PASS,
    NEEDS_IMPROVEMENT,
    FAIL
  }

  private record Assessment(Evaluation evaluation, String feedback) {}
}
