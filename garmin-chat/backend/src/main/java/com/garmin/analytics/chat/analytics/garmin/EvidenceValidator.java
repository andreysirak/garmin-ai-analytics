package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.diagnostics.ChatDiagnostics;
import com.garmin.analytics.chat.model.MetricAggregation;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.garmin.analytics.chat.model.QueryIntent;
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
          || (result.value() == null) != (result.coverage().daysWithData() == 0)) {
        throw new DataRetrievalFailureException(
            "Garmin aggregation results do not match the query");
      }
    }
  }
}
