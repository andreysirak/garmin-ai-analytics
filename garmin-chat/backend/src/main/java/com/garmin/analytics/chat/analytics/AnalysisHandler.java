package com.garmin.analytics.chat.analytics;

/** Executes one kind of validated request and returns verified evidence. */
public interface AnalysisHandler<R extends AnalysisRequest> {

  Class<R> requestType();

  AnalysisResult<?> execute(R request);
}
