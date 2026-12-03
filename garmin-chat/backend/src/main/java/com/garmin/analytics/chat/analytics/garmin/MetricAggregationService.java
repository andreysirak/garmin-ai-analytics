package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.ai.AnalysisStages;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.repository.DailySummaryRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

@Service
public class MetricAggregationService {

  private static final Logger log = LoggerFactory.getLogger(MetricAggregationService.class);

  private final DailySummaryRepository dailySummaryRepository;
  private final ChatDiagnostics chatDiagnostics;

  public MetricAggregationService(DailySummaryRepository dailySummaryRepository,
      ChatDiagnostics chatDiagnostics) {
    this.dailySummaryRepository = dailySummaryRepository;
    this.chatDiagnostics = chatDiagnostics;
  }

  public AnalysisStages.Aggregated aggregate(AnalysisStages.Request request) {
    request.execution().check();
    return new AnalysisStages.Aggregated(request, aggregate(request.query()));
  }

  public List<MetricAggregation> aggregate(QueryIntent intent) {
    chatDiagnostics.record("sql_request", intent);
    long started = System.nanoTime();
    try {
      var readings = dailySummaryRepository.aggregate(intent);
      log.info("sql_completed query=metric-aggregation metrics={} aggregation={} days={} "
              + "elapsed_ms={}", intent.metrics(), intent.aggregation(),
          intent.range().inclusiveDays(), (System.nanoTime() - started) / 1_000_000);
      return readings;
    } catch (RuntimeException failure) {
      log.warn("sql_failed query=metric-aggregation elapsed_ms={} error_type={}",
          (System.nanoTime() - started) / 1_000_000, failure.getClass().getSimpleName());
      if (failure instanceof TransactionException transactionFailure) {
        throw new DataRetrievalFailureException("Garmin aggregation transaction failed",
            transactionFailure);
      }
      throw failure;
    }
  }
}
