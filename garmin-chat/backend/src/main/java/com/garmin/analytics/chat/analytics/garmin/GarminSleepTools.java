package com.garmin.analytics.chat.analytics.garmin;

import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.SleepResults.Naps;
import com.garmin.analytics.chat.model.sleep.SleepResults.Respiration;
import com.garmin.analytics.chat.model.sleep.SleepResults.Schedule;
import com.garmin.analytics.chat.model.sleep.SleepResults.Scores;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepDay;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepDetails;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepSeries;
import com.garmin.analytics.chat.model.sleep.SleepResults.SleepSummary;
import com.garmin.analytics.chat.model.sleep.SleepResults.Stages;
import com.garmin.analytics.chat.model.sleep.SleepResults.Stress;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

/** Read-only sleep analytics for the server-selected Garmin profile. Ranges are inclusive. */
@Component
public class GarminSleepTools {

  private final SleepAnalyticsService analytics;

  public GarminSleepTools(SleepAnalyticsService analytics) {
    this.analytics = analytics;
  }

  public SleepDay<SleepDetails> getSleepByDate(LocalDate date) {
    return analytics.getSleepByDate(date);
  }

  public SleepSummary getSleepSummary(DateRange range) {
    return analytics.getSleepSummary(range);
  }

  public SleepSeries<Scores> getSleepScores(DateRange range) {
    return analytics.getSleepScores(range);
  }

  public SleepSeries<Stages> getSleepStages(DateRange range) {
    return analytics.getSleepStages(range);
  }

  public SleepSeries<Schedule> getSleepSchedule(DateRange range) {
    return analytics.getSleepSchedule(range);
  }

  public SleepSeries<Stress> getSleepStress(DateRange range) {
    return analytics.getSleepStress(range);
  }

  public SleepSeries<Respiration> getSleepRespiration(DateRange range) {
    return analytics.getSleepRespiration(range);
  }

  /** Returns daily nap totals. The staged payload provides no individual nap records. */
  public SleepSeries<Naps> getSleepNaps(DateRange range) {
    return analytics.getSleepNaps(range);
  }
}
