package com.garmin.analytics.chat.ai;

import com.garmin.analytics.chat.model.QueryIntent.Aggregation;
import com.garmin.analytics.chat.model.QueryIntent.Metric;
import java.math.BigDecimal;
import java.math.RoundingMode;

/** The same display precision is used for deterministic answers and verified model claims. */
public final class MetricDisplay {

  private MetricDisplay() {}

  public static BigDecimal value(Metric metric, Aggregation aggregation, BigDecimal exact) {
    int scale = switch (metric) {
      case TOTAL_STEPS -> aggregation == Aggregation.AVG ? 2 : exact.scale();
      case RESTING_HEART_RATE, ACTIVE_KILOCALORIES -> 1;
      case SLEEPING_SECONDS -> 2;
    };
    var rounded = exact.setScale(scale, RoundingMode.HALF_UP);
    return (rounded.signum() == 0 && exact.signum() != 0 ? exact : rounded).stripTrailingZeros();
  }
}
