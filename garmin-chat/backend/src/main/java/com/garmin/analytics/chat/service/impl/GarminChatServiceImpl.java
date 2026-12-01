package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer.ExplanationOutcome;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.ai.intent.IntentExtractor;
import com.garmin.analytics.chat.ai.intent.IntentOutput;
import com.garmin.analytics.chat.ai.intent.IntentRefinement;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.ai.intent.IntentValidator.IncompletePeriod;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.analytics.garmin.EvidenceValidator;
import com.garmin.analytics.chat.analytics.garmin.MetricAggregationService;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private static final Logger log = LoggerFactory.getLogger(GarminChatServiceImpl.class);

  private final ChatRequestExecutor chatRequestExecutor;
  private final IntentExtractor intentExtractor;
  private final IntentValidator intentValidator;
  private final IntentRefinement intentRefinement;
  private final MetricAggregationService metricAggregationService;
  private final EvidenceValidator evidenceValidator;
  private final EvaluatorOptimizer evaluatorOptimizer;
  private final ChatCompletion chatCompletion;

  public GarminChatServiceImpl(ChatRequestExecutor chatRequestExecutor,
      IntentExtractor intentExtractor, IntentValidator intentValidator,
      IntentRefinement intentRefinement, MetricAggregationService metricAggregationService,
      EvidenceValidator evidenceValidator, EvaluatorOptimizer evaluatorOptimizer,
      ChatCompletion chatCompletion) {
    this.chatRequestExecutor = chatRequestExecutor;
    this.intentExtractor = intentExtractor;
    this.intentValidator = intentValidator;
    this.intentRefinement = intentRefinement;
    this.metricAggregationService = metricAggregationService;
    this.evidenceValidator = evidenceValidator;
    this.evaluatorOptimizer = evaluatorOptimizer;
    this.chatCompletion = chatCompletion;
  }

  @Override
  public ChatAnswer answer(String question) {
    return chatRequestExecutor.execute(context -> runChain(question, context));
  }

  private ChatAnswer runChain(String question, ChatExecutionContext executionContext) {
    var referenceDate = intentValidator.referenceDate();
    long started = System.nanoTime();
    IntentOutput extracted = null;
    AnalyticalIntent intent = null;
    try {
      extracted = intentExtractor.extract(question, referenceDate, executionContext);
      intent = validateOrRefineIntent(question, extracted, referenceDate, executionContext);
      log.info("chat_route_selected route={}", intent.getClass().getSimpleName());
    } catch (InvalidAnalyticsRequest rejected) {
      return chatCompletion.failed(rejected.getMessage(), null);
    } finally {
      log.info("chat_routing route={} outcome={} elapsed_ms={}",
          extracted == null ? "unknown" : extracted.outcome(), intent == null ? "FAIL" : "PASS",
          (System.nanoTime() - started) / 1_000_000);
    }
    return switch (intent) {
      case AnalyticalIntent.Clarify clarify -> chatCompletion.clarify(clarify.target());
      case AnalyticalIntent.Unsupported unsupported -> chatCompletion.unsupported(unsupported.reason());
      case AnalyticalIntent.Analyze analyze ->
          answerAnalysis(question, analyze.query(), referenceDate, executionContext);
    };
  }

  private ChatAnswer answerAnalysis(String question, QueryIntent query, LocalDate referenceDate,
      ChatExecutionContext executionContext) {
    executionContext.check();
    var readings = metricAggregationService.aggregate(query);
    executionContext.check();
    var evidence = evidenceValidator.verify(query, readings);
    if (evidence.metrics().stream().allMatch(metric -> metric.value() == null)) {
      return chatCompletion.noData(evidence);
    }

    return switch (evaluatorOptimizer.explain(question, evidence, referenceDate, executionContext)) {
      case ExplanationOutcome.Verified verified -> chatCompletion.analysis(verified.text(), evidence);
      case ExplanationOutcome.FallbackRequired ignored -> chatCompletion.fallback(evidence);
      case ExplanationOutcome.Rejected ignored -> chatCompletion.unexpectedToolCall(evidence);
      case ExplanationOutcome.InitialContextLimit ignored -> chatCompletion.evidenceContextLimit(evidence);
    };
  }

  private AnalyticalIntent validateOrRefineIntent(String question, IntentOutput extracted,
      LocalDate referenceDate, ChatExecutionContext executionContext) {
    try {
      return intentValidator.validate(extracted, referenceDate);
    } catch (IncompletePeriod incomplete) {
      return intentRefinement.revise(
          question, referenceDate, extracted.selection(), incomplete, executionContext);
    }
  }
}
