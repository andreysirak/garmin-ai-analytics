package com.garmin.analytics.chat.analytics.garmin;

import static org.assertj.core.api.Assertions.assertThat;

import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import com.garmin.analytics.chat.support.ChatTestSupport;
import org.junit.jupiter.api.Test;

class GarminSleepPayloadTest {

  @Test
  void bindsNestedScoresAndIgnoresUnmodeledPayloadFields() {
    var payload = ChatTestSupport.JSON.readValue("""
        {
          "sleepTimeSeconds": 0,
          "napTimeSeconds": null,
          "avgSleepStress": 1.234567890123456789,
          "sleepScores": {
            "overall": {"value": 82, "qualifierKey": "GOOD", "extra": true},
            "deepPercentage": {"value": 15},
            "lightPercentage": {"value": null},
            "unknownComponent": {"value": 50}
          },
          "unrelated": {"history": [1, 2, 3]}
        }
        """, GarminSleepPayload.class);

    assertThat(payload.sleepTimeSeconds()).isZero();
    assertThat(payload.napTimeSeconds()).isNull();
    assertThat(payload.deepSleepSeconds()).isNull();
    assertThat(payload.avgSleepStress()).isEqualByComparingTo("1.234567890123456789");
    var scores = payload.sleepScores();
    assertThat(scores.overall().value()).isEqualTo(82L);
    assertThat(scores.overall().qualifierKey()).isEqualTo("GOOD");
    assertThat(scores.deepPercentage().value()).isEqualTo(15L);
    assertThat(scores.lightPercentage().value()).isNull();
    assertThat(scores.remPercentage()).isNull();
  }
}
