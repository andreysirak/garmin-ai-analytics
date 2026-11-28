package com.garmin.analytics.chat.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

class AnalysisDispatcherTest {

  private final ExampleHandler handler = new ExampleHandler();
  private final AnalysisDispatcher dispatcher = new AnalysisDispatcher(List.of(handler));

  @Test
  void executesARegisteredRequestAndRetainsItsOwnEvidenceType() {
    var result = dispatcher.execute(new ExampleRequest("verified"));
    assertThat(result.evidence()).isEqualTo(new ExampleEvidence("verified"));
    assertThat(result.dateRange()).isNull();
  }

  @Test
  void rejectsUnknownAndMissingRequests() {
    assertThatThrownBy(() -> dispatcher.execute(new UnknownRequest()))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> dispatcher.execute(null))
        .isInstanceOf(InvalidAnalyticsRequest.class);
  }

  @Test
  void rejectsDuplicateRegistrationsDuringConstruction() {
    assertThatThrownBy(() -> new AnalysisDispatcher(List.of(handler, new ExampleHandler())))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Duplicate analytics handler");
  }

  private record ExampleRequest(String value) implements AnalysisRequest {}

  private record UnknownRequest() implements AnalysisRequest {}

  private record ExampleEvidence(String value) implements AnalysisEvidence {}

  private static class ExampleHandler implements AnalysisHandler<ExampleRequest> {

    @Override
    public Class<ExampleRequest> requestType() {
      return ExampleRequest.class;
    }

    @Override
    public AnalysisResult<ExampleEvidence> execute(ExampleRequest request) {
      return new AnalysisResult<>(new ExampleEvidence(request.value()), null, null);
    }
  }
}
