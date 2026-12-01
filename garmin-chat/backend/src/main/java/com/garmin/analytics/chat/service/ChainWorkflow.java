package com.garmin.analytics.chat.service;

import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.EvaluatorOptimizer;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.analytics.garmin.EvidenceValidator;
import com.garmin.analytics.chat.analytics.garmin.MetricAggregationService;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import org.springframework.stereotype.Service;

@Service
public class ChainWorkflow implements GarminChatService {

  private final ChatRequestExecutor chatRequestExecutor;
  private final EvaluatorOptimizer evaluatorOptimizer;
  private final MetricAggregationService metricAggregationService;
  private final EvidenceValidator evidenceValidator;
  private final ChatCompletion chatCompletion;

  public ChainWorkflow(ChatRequestExecutor chatRequestExecutor,
      EvaluatorOptimizer evaluatorOptimizer,
      MetricAggregationService metricAggregationService, EvidenceValidator evidenceValidator,
      ChatCompletion chatCompletion) {
    this.chatRequestExecutor = chatRequestExecutor;
    this.evaluatorOptimizer = evaluatorOptimizer;
    this.metricAggregationService = metricAggregationService;
    this.evidenceValidator = evidenceValidator;
    this.chatCompletion = chatCompletion;
  }

  @Override
  public ChatAnswer answer(String question) {
    return chatRequestExecutor.execute(context -> runChain(question, context));
  }

  private ChatAnswer runChain(String question, ChatExecutionContext executionContext) {
    AnalyticalIntent intent;
    try {
      intent = evaluatorOptimizer.extractValidatedIntent(question, executionContext);
    } catch (InvalidAnalyticsRequest rejected) {
      return chatCompletion.failed(rejected.getMessage(), null);
    } catch (RuntimeException failure) {
      chatCompletion.executionFailed(false);
      throw failure;
    }

    return switch (intent) {
      case AnalyticalIntent.Clarify clarify -> chatCompletion.clarify(clarify.target());
      case AnalyticalIntent.Unsupported unsupported ->
          chatCompletion.unsupported(unsupported.reason());
      case AnalyticalIntent.Analyze analyze -> aggregateAndExplain(
          question, analyze.query(), executionContext);
    };
  }

  private ChatAnswer aggregateAndExplain(String question, QueryIntent query,
      ChatExecutionContext executionContext) {
    QueryEvidence evidence = null;
    try {
      executionContext.check();
      var readings = metricAggregationService.aggregate(query);
      executionContext.check();
      evidence = evidenceValidator.verify(query, readings);
      if (evidence.metrics().stream().allMatch(metric -> metric.value() == null)) {
        return chatCompletion.noData(evidence);
      }
      return evaluatorOptimizer.generateVerifiedExplanation(question, evidence, executionContext);
    } catch (RuntimeException failure) {
      chatCompletion.executionFailed(evidence != null);
      throw failure;
    }
  }
}
