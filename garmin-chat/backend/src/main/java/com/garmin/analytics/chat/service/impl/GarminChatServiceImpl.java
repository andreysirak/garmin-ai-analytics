package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer;
import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer;
import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.EvaluatorOptimizer.ReviewedExplanation;
import com.garmin.analytics.chat.ai.intent.AnalyticalIntent;
import com.garmin.analytics.chat.ai.intent.IntentExtractor;
import com.garmin.analytics.chat.ai.intent.IntentOutput;
import com.garmin.analytics.chat.ai.intent.IntentRefinement;
import com.garmin.analytics.chat.ai.intent.IntentValidator.IncompletePeriod;
import com.garmin.analytics.chat.ai.intent.IntentValidator;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.analytics.garmin.EvidenceValidator;
import com.garmin.analytics.chat.analytics.garmin.MetricAggregationService;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private static final Logger log = LoggerFactory.getLogger(GarminChatServiceImpl.class);

  // Retain the logger category used by existing execution diagnostics.
  private static final Logger executionLog =
      LoggerFactory.getLogger("com.garmin.analytics.chat.execution.ChatRequestExecutor");
  private static final String REQUEST_ID = "chatRequestId";

  private final long timeoutNanos;
  private final IntentExtractor intentExtractor;
  private final IntentValidator intentValidator;
  private final IntentRefinement intentRefinement;
  private final MetricAggregationService metricAggregationService;
  private final EvidenceValidator evidenceValidator;
  private final EvidenceExplainer evidenceExplainer;
  private final EvaluatorOptimizer evaluatorOptimizer;
  private final ChatCompletion chatCompletion;

  public GarminChatServiceImpl(ChatExecutionProperties executionProperties,
      IntentExtractor intentExtractor, IntentValidator intentValidator,
      IntentRefinement intentRefinement, MetricAggregationService metricAggregationService,
      EvidenceValidator evidenceValidator, EvidenceExplainer evidenceExplainer,
      EvaluatorOptimizer evaluatorOptimizer, ChatCompletion chatCompletion) {
    this.timeoutNanos = executionProperties.timeout().toNanos();
    this.intentExtractor = intentExtractor;
    this.intentValidator = intentValidator;
    this.intentRefinement = intentRefinement;
    this.metricAggregationService = metricAggregationService;
    this.evidenceValidator = evidenceValidator;
    this.evidenceExplainer = evidenceExplainer;
    this.evaluatorOptimizer = evaluatorOptimizer;
    this.chatCompletion = chatCompletion;
  }

  @Override
  public ChatAnswer answer(String question) {
    long started = System.nanoTime();
    var executionContext = new ChatExecutionContext(started + timeoutNanos);
    String requestId = UUID.randomUUID().toString();
    String previousId = MDC.get(REQUEST_ID);
    MDC.put(REQUEST_ID, requestId);
    executionLog.info("chat_started");
    log.info("chat_stage stage=request outcome=START");
    try {
      executionContext.check();
      var task = submit(question, executionContext, requestId);
      ChatAnswer result = await(task, executionContext);
      executionLog.info("chat_completed model_calls={} elapsed_ms={}",
          executionContext.modelCalls(), elapsedMillis(started));
      log.info("chat_stage stage=request outcome=PASS model_calls={} elapsed_ms={}",
          executionContext.modelCalls(), elapsedMillis(started));
      return result;
    } catch (RuntimeException failure) {
      executionLog.warn("chat_failed error_type={} model_calls={} elapsed_ms={}",
          failure.getClass().getSimpleName(), executionContext.modelCalls(),
          elapsedMillis(started));
      log.warn("chat_stage stage=request outcome=FAIL error_type={} model_calls={} elapsed_ms={}",
          failure.getClass().getSimpleName(), executionContext.modelCalls(),
          elapsedMillis(started));
      throw failure;
    } finally {
      restoreRequestId(previousId);
    }
  }

  private FutureTask<ChatAnswer> submit(String question, ChatExecutionContext executionContext,
      String requestId) {
    // Synchronous model and JDBC calls can outlast the caller's remaining budget.
    var task = new FutureTask<>(() -> {
      try (var correlation = MDC.putCloseable(REQUEST_ID, requestId)) {
        executionContext.check();
        ChatAnswer result = runChain(question, executionContext);
        executionContext.check();
        return result;
      }
    });
    Thread.startVirtualThread(task);
    return task;
  }

  private static ChatAnswer await(FutureTask<ChatAnswer> task,
      ChatExecutionContext executionContext) {
    try {
      return task.get(executionContext.remainingNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException expired) {
      cancel(task, executionContext);
      throw new ChatRequestTimeoutException(expired);
    } catch (InterruptedException interrupted) {
      cancel(task, executionContext);
      Thread.currentThread().interrupt();
      throw new ChatRequestInterruptedException(interrupted);
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (failure.getCause() instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Unexpected chat worker failure", failure);
    }
  }

  private static void cancel(FutureTask<ChatAnswer> task, ChatExecutionContext executionContext) {
    executionContext.cancel();
    task.cancel(true);
  }

  private static void restoreRequestId(String previousId) {
    if (previousId == null) {
      MDC.remove(REQUEST_ID);
    } else {
      MDC.put(REQUEST_ID, previousId);
    }
  }

  private static long elapsedMillis(long started) {
    return (System.nanoTime() - started) / 1_000_000;
  }

  private ChatAnswer runChain(String question, ChatExecutionContext context) {
    final AnalyticalIntent intent;
    try {
      intent = resolveIntent(question, context);
    } catch (InvalidAnalyticsRequest rejected) {
      log.info("chat_stage stage=completion outcome=INTENT_REJECTED");
      return chatCompletion.failed(rejected.getMessage(), null);
    }

    if (intent instanceof AnalyticalIntent.Clarify clarify) {
      log.info("chat_stage stage=completion outcome=CLARIFICATION");
      return chatCompletion.clarify(clarify.target());
    }
    if (intent instanceof AnalyticalIntent.Unsupported unsupported) {
      log.info("chat_stage stage=completion outcome=UNSUPPORTED");
      return chatCompletion.unsupported(unsupported.reason());
    }
    return analyze(new AnalysisRequest(question, ((AnalyticalIntent.Analyze) intent).query(), context));
  }

  private AnalyticalIntent resolveIntent(String question, ChatExecutionContext executionContext) {
    var referenceDate = intentValidator.referenceDate();
    long started = System.nanoTime();
    IntentOutput extracted = null;
    AnalyticalIntent intent = null;
    try {
      extracted = intentExtractor.extract(question, referenceDate, executionContext);
      intent = validateIntent(question, extracted, referenceDate, executionContext);
      log.info("chat_stage stage=intent_validation outcome=PASS intent_type={}",
          intent.getClass().getSimpleName());
      return intent;
    } finally {
      log.info("chat_stage stage=intent_resolution intent_outcome={} outcome={} elapsed_ms={}",
          extracted == null ? "unknown" : extracted.outcome(),
          intent == null ? "FAIL" : "PASS", elapsedMillis(started));
    }
  }

  /**
   * A fixed chain: each stage consumes one typed result from the previous stage.
   * Early exits are completion decisions, not alternative processing workflows.
   */
  private ChatAnswer analyze(AnalysisRequest request) {
    var verified = verify(aggregate(request));
    if (verified.evidence().metrics().stream().allMatch(metric -> metric.value() == null)) {
      log.info("chat_stage stage=explanation outcome=SKIPPED reason=no_data");
      return chatCompletion.noData(verified.evidence());
    }

    var generated = generate(verified);
    if (generated.isEmpty()) {
      return chatCompletion.evidenceContextLimit(verified.evidence());
    }
    return complete(review(generated.orElseThrow()));
  }

  private AggregatedAnalysis aggregate(AnalysisRequest request) {
    request.execution().check();
    long started = System.nanoTime();
    var readings = metricAggregationService.aggregate(request.query());
    log.info("chat_stage stage=sql outcome=PASS elapsed_ms={}", elapsedMillis(started));
    return new AggregatedAnalysis(request, readings);
  }

  private VerifiedAnalysis verify(AggregatedAnalysis aggregated) {
    aggregated.request().execution().check();
    long started = System.nanoTime();
    var evidence = evidenceValidator.verify(aggregated.request().query(), aggregated.readings());
    log.info("chat_stage stage=evidence_validation outcome=PASS elapsed_ms={}",
        elapsedMillis(started));
    return new VerifiedAnalysis(aggregated.request(), evidence);
  }

  private Optional<GeneratedAnalysis> generate(VerifiedAnalysis verified) {
    long started = System.nanoTime();
    var candidate = evidenceExplainer.generate(
        verified.request().question(), verified.evidence(), null, verified.request().execution());
    if (candidate.isEmpty()) {
      log.info("chat_stage stage=generation outcome=CONTEXT_LIMIT elapsed_ms={}",
          elapsedMillis(started));
      return Optional.empty();
    }
    log.info("chat_stage stage=generation outcome=COMPLETE elapsed_ms={}",
        elapsedMillis(started));
    return Optional.of(new GeneratedAnalysis(verified, candidate.orElseThrow()));
  }

  private ReviewedAnalysis review(GeneratedAnalysis generated) {
    var verified = generated.verified();
    long started = System.nanoTime();
    var reviewed = evaluatorOptimizer.evaluateAndRevise(
        verified.request().question(), verified.evidence(),
        generated.candidate(), verified.request().execution());
    log.info("chat_stage stage=evaluation outcome={} elapsed_ms={}",
        reviewed.evaluation(), elapsedMillis(started));
    return new ReviewedAnalysis(verified.evidence(), reviewed);
  }

  private ChatAnswer complete(ReviewedAnalysis result) {
    var reviewed = result.reviewed();
    log.info("chat_stage stage=completion outcome={}",
        reviewed.evaluation() == EvaluatorOptimizer.Verdict.PASS
            ? "ANALYZED" : "VERIFIED_FALLBACK");
    return switch (reviewed.evaluation()) {
      case PASS -> chatCompletion.analysis(reviewed.verifiedText(), result.evidence());
      case NEEDS_IMPROVEMENT, FAIL -> chatCompletion.fallback(result.evidence());
    };
  }

  private record AnalysisRequest(String question, QueryIntent query,
                                 ChatExecutionContext execution) {}

  private record AggregatedAnalysis(AnalysisRequest request,
                                    List<MetricAggregation> readings) {}

  private record VerifiedAnalysis(AnalysisRequest request, QueryEvidence evidence) {}

  private record GeneratedAnalysis(VerifiedAnalysis verified, Candidate candidate) {}

  private record ReviewedAnalysis(QueryEvidence evidence, ReviewedExplanation reviewed) {}

  private AnalyticalIntent validateIntent(String question, IntentOutput extracted,
      LocalDate referenceDate, ChatExecutionContext executionContext) {
    try {
      return intentValidator.validate(extracted, referenceDate);
    } catch (IncompletePeriod incomplete) {
      return intentRefinement.revise(
          question, referenceDate, extracted.selection(), incomplete, executionContext);
    }
  }
}
