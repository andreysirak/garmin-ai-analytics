package com.garmin.analytics.chat.analytics;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.stereotype.Component;

@Component
public class AnalysisDispatcher {

  private final Map<Class<? extends AnalysisRequest>, AnalysisHandler<?>> handlers;

  public AnalysisDispatcher(List<AnalysisHandler<?>> handlers) {
    var byType = new HashMap<Class<? extends AnalysisRequest>, AnalysisHandler<?>>();
    for (var handler : handlers) {
      var type = handler.requestType();
      if (byType.putIfAbsent(type, handler) != null) {
        throw new IllegalStateException("Duplicate analytics handler for " + type.getName());
      }
    }
    this.handlers = Map.copyOf(byType);
  }

  public AnalysisResult<?> execute(AnalysisRequest request) {
    if (request == null) {
      throw new InvalidAnalyticsRequest("Choose a supported analysis.");
    }
    var handler = handlers.get(request.getClass());
    if (handler == null) {
      throw new InvalidAnalyticsRequest("Choose a supported analysis.");
    }
    return execute(handler, request);
  }

  private static <R extends AnalysisRequest> AnalysisResult<?> execute(
      AnalysisHandler<R> handler, AnalysisRequest request) {
    return Objects.requireNonNull(handler.execute(handler.requestType().cast(request)));
  }
}
