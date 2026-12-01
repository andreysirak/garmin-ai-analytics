package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.util.ArrayList;
import java.util.List;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.stereotype.Component;

@Component
public class EvidenceValidator {

  private final ChatDiagnostics chatDiagnostics;

  public EvidenceValidator(ChatDiagnostics chatDiagnostics) {
    this.chatDiagnostics = chatDiagnostics;
  }

  public QueryEvidence verify(QueryIntent intent, List<MetricAggregation> results) {
    long expectedDays = intent.range().inclusiveDays();
    if (results == null || results.size() != intent.metrics().size()) {
      throw new DataRetrievalFailureException("Garmin aggregation results are incomplete");
    }
    var metrics = intent.metrics();
    var values = new ArrayList<QueryEvidence.MetricValue>(metrics.size());
    for (int index = 0; index < metrics.size(); index++) {
      values.add(verifyMetric(intent, metrics.get(index), results.get(index), expectedDays));
    }
    var evidence = new QueryEvidence(intent.aggregation(), intent.range(), values);
    chatDiagnostics.record("sql_evidence", evidence);
    return evidence;
  }

  private static QueryEvidence.MetricValue verifyMetric(QueryIntent intent, Metric metric,
      MetricAggregation result, long expectedDays) {
    if (result == null || result.metric() != metric || result.aggregation() != intent.aggregation()
        || !intent.range().equals(result.range()) || !metric.unit().equals(result.unit())
        || !hasConsistentCoverage(result, expectedDays)) {
      throw new DataRetrievalFailureException("Garmin aggregation results do not match the query");
    }
    return new QueryEvidence.MetricValue(
        metric.field(), result.value(), result.unit(), result.coverage());
  }

  private static boolean hasConsistentCoverage(MetricAggregation result, long expectedDays) {
    var coverage = result.coverage();
    return coverage != null && coverage.expectedDays() == expectedDays
        && (result.value() == null) == (coverage.daysWithData() == 0);
  }
}
