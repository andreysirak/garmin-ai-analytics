package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.ai.intent.IntentRefinement;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.analytics.garmin.EvidenceValidator;
import com.garmin.analytics.chat.analytics.garmin.MetricAggregationService;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private final ChatRequestExecutor chatRequestExecutor;
  private final IntentValidator intentValidator;
  private final IntentRefinement intentRefinement;
  private final MetricAggregationService metricAggregationService;
  private final EvidenceValidator evidenceValidator;
  private final EvaluatorOptimizer evaluatorOptimizer;
  private final ChatCompletion chatCompletion;

  public GarminChatServiceImpl(ChatRequestExecutor chatRequestExecutor,
      IntentValidator intentValidator, IntentRefinement intentRefinement,
      MetricAggregationService metricAggregationService,
      EvidenceValidator evidenceValidator, EvaluatorOptimizer evaluatorOptimizer,
      ChatCompletion chatCompletion) {
    this.chatRequestExecutor = chatRequestExecutor;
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
    AnalyticalIntent intent;
    try {
      intent = intentRefinement.resolve(question, referenceDate, executionContext);
    } catch (InvalidAnalyticsRequest rejected) {
      return chatCompletion.failed(rejected.getMessage(), null);
    }
    return answerForIntent(question, intent, referenceDate, executionContext);
  }

  private ChatAnswer answerAnalysis(String question, QueryIntent query, LocalDate referenceDate,
      ChatExecutionContext executionContext) {
    executionContext.check();
    var readings = metricAggregationService.aggregate(query);
    executionContext.check();
    var evidence = evidenceValidator.verify(query, readings);
    if (!evidence.hasNumericReadings()) {
      return chatCompletion.noData(evidence);
    }

    var explanation = evaluatorOptimizer.explain(question, evidence, referenceDate, executionContext);
    return chatCompletion.complete(explanation, evidence);
  }
  private ChatAnswer answerForIntent(String question, AnalyticalIntent intent,
      LocalDate referenceDate, ChatExecutionContext executionContext) {
    return switch (intent) {
      case AnalyticalIntent.Clarify clarify -> chatCompletion.clarify(clarify.target());
      case AnalyticalIntent.Unsupported unsupported ->
          chatCompletion.unsupported(unsupported.reason());
      case AnalyticalIntent.Analyze analyze ->
          answerAnalysis(question, analyze.query(), referenceDate, executionContext);
    };
  }
}
