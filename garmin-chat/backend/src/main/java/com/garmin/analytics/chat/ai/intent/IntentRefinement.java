package com.garmin.analytics.chat.ai.intent;

import com.garmin.analytics.chat.ai.intent.IntentValidator.IncompletePeriod;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.AnalyticsSelection;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Resolves an analytical intent, including validation and at most one date repair. */
@Component
public class IntentRefinement {

  private static final Logger log = LoggerFactory.getLogger(IntentRefinement.class);

  private final IntentExtractor intentExtractor;
  private final IntentValidator intentValidator;

  public IntentRefinement(IntentExtractor intentExtractor, IntentValidator intentValidator) {
    this.intentExtractor = intentExtractor;
    this.intentValidator = intentValidator;
  }

  public AnalyticalIntent resolve(String question, LocalDate referenceDate,
      ChatExecutionContext executionContext) {
    long started = System.nanoTime();
    IntentOutput extracted = null;
    AnalyticalIntent intent = null;
    try {
      extracted = intentExtractor.extract(question, referenceDate, executionContext);
      intent = validateOrRevise(question, extracted, referenceDate, executionContext);
      log.info("chat_route_selected route={}", intent.getClass().getSimpleName());
      return intent;
    } finally {
      log.info("chat_routing route={} outcome={} elapsed_ms={}",
          extracted == null ? "unknown" : extracted.outcome(),
          intent == null ? "FAIL" : "PASS",
          (System.nanoTime() - started) / 1_000_000);
    }
  }

  private AnalyticalIntent validateOrRevise(String question, IntentOutput proposed,
      LocalDate referenceDate, ChatExecutionContext executionContext) {
    try {
      return intentValidator.validate(proposed, referenceDate);
    } catch (IncompletePeriod incomplete) {
      return revise(question, referenceDate, proposed.selection(), incomplete, executionContext);
    }
  }

  public AnalyticalIntent revise(String question, LocalDate referenceDate,
      AnalyticsSelection original, IncompletePeriod incomplete,
      ChatExecutionContext executionContext) {
    log.info("chat_intent_evaluation outcome=NEEDS_IMPROVEMENT reason=incomplete_period");
    var updated = intentExtractor.revise(
        question, referenceDate, incomplete.getMessage(), executionContext)
        .orElseThrow(incomplete::asRejection);
    return intentValidator.validateRevision(original, updated, question, referenceDate, incomplete);
  }
}
