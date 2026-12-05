package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.ai.AnalysisStages;
import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.util.List;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Component;

@Component
public class EvidenceValidator {

  private final ChatDiagnostics chatDiagnostics;

  public EvidenceValidator(ChatDiagnostics chatDiagnostics) {
    this.chatDiagnostics = chatDiagnostics;
  }

  public AnalysisStages.Verified verify(AnalysisStages.Aggregated aggregated) {
    aggregated.request().execution().check();
    return new AnalysisStages.Verified(aggregated.request(),
        verify(aggregated.request().query(), aggregated.readings()));
  }

  public QueryEvidence verify(QueryIntent intent, List<MetricAggregation> results) {
    validateResults(intent, results);
    var values = results.stream().map(result -> new QueryEvidence.MetricValue(
        result.metric().field(), result.value(), result.unit(), result.coverage())).toList();
    var evidence = new QueryEvidence(intent.aggregation(), intent.range(), values);
    chatDiagnostics.record("sql_evidence", evidence);
    return evidence;
  }

  private void validateResults(QueryIntent intent, List<MetricAggregation> results) {
    long expectedDays = intent.range().inclusiveDays();
    if (results == null || results.size() != intent.metrics().size()) {
      throw new DataRetrievalFailureException("Garmin aggregation results are incomplete");
    }
    for (int index = 0; index < results.size(); index++) {
      var result = results.get(index);
      var metric = intent.metrics().get(index);
      if (result == null || result.metric() != metric
          || result.aggregation() != intent.aggregation()
          || !intent.range().equals(result.range()) || !metric.unit().equals(result.unit())
          || result.coverage() == null || result.coverage().expectedDays() != expectedDays
          || !validEligibility(result, metric)) {
        throw new DataRetrievalFailureException(
            "Garmin aggregation results do not match the query");
      }
    }
  }

  private static boolean validEligibility(MetricAggregation result, Metric metric) {
    var coverage = result.coverage();
    if ((result.value() == null) != (coverage.eligibleDays() == 0)) {
      return false;
    }
    if (metric.requiresPositiveReading()) {
      return coverage.unconfirmedZeroDays() == coverage.zeroDays()
          && (result.value() == null || result.value().signum() > 0);
    }
    return coverage.unconfirmedZeroDays() == 0 && coverage.invalidValueDays() == 0;
  }
}
