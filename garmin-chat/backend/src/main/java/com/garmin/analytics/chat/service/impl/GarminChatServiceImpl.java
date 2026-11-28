package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.ai.ChatCompletion;
import com.garmin.analytics.chat.ai.EvidenceExplanation;
import com.garmin.analytics.chat.ai.routing.QuestionRouter;
import com.garmin.analytics.chat.ai.routing.RoutingDecision;
import com.garmin.analytics.chat.analytics.AnalysisDispatcher;
import com.garmin.analytics.chat.analytics.AnalysisRequest;
import com.garmin.analytics.chat.analytics.AnalysisResult;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.execution.ChatDeadline;
import com.garmin.analytics.chat.execution.ChatRequestExecutor;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.service.GarminChatService;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  private final ChatRequestExecutor requests;
  private final QuestionRouter router;
  private final AnalysisDispatcher analytics;
  private final EvidenceExplanation explanation;
  private final ChatCompletion completion;

  public GarminChatServiceImpl(ChatRequestExecutor requests, QuestionRouter router,
      AnalysisDispatcher analytics, EvidenceExplanation explanation, ChatCompletion completion) {
    this.requests = requests;
    this.router = router;
    this.analytics = analytics;
    this.explanation = explanation;
    this.completion = completion;
  }

  @Override
  public ChatAnswer answer(String question) {
    return requests.execute(deadline -> answerWithinDeadline(question, deadline));
  }

  private ChatAnswer answerWithinDeadline(String question, ChatDeadline deadline) {
    RoutingDecision decision;
    try {
      decision = router.route(question, deadline);
    } catch (InvalidAnalyticsRequest rejected) {
      return completion.failed(rejected.getMessage(), null);
    } catch (RuntimeException failure) {
      completion.executionFailed(false);
      throw failure;
    }
    return switch (decision) {
      case RoutingDecision.Clarify clarify -> completion.clarify(clarify.question());
      case RoutingDecision.Unsupported unsupported -> completion.unsupported(unsupported.reason());
      case RoutingDecision.Analyze analyze -> analyze(question, analyze.request(), deadline);
    };
  }

  private ChatAnswer analyze(String question, AnalysisRequest request, ChatDeadline deadline) {
    AnalysisResult<?> result = null;
    try {
      deadline.check();
      result = analytics.execute(request);
      deadline.check();
      if (result.noDataMessage() != null) {
        return completion.noData(result);
      }
      return explanation.explain(question, result, deadline);
    } catch (InvalidAnalyticsRequest rejected) {
      return completion.failed(rejected.getMessage(), result);
    } catch (RuntimeException failure) {
      completion.executionFailed(result != null);
      throw failure;
    }
  }
}
