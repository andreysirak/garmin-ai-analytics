package com.garmin.analytics.chat.service.sleep.impl;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.sleep.GarminSleepRecord;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.service.sleep.GarminSleepService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;

/** Validates sleep requests and retrieves the recorded Garmin data. */
@Service
public class GarminSleepServiceImpl implements GarminSleepService {

  private final GarminSleepRepository repository;
  private final GarminChatProperties properties;
  private final Clock clock;

  public GarminSleepServiceImpl(GarminSleepRepository repository, GarminChatProperties properties,
      Clock clock) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public List<GarminSleepRecord> getSleepData(LocalDate startDate, LocalDate endDate) {
    if (startDate == null || endDate == null) {
      throw new InvalidAnalyticsRequest("Provide both sleep dates.");
    }
    var range = new DateRange(startDate, endDate);
    LocalDate today = LocalDate.now(clock.withZone(properties.timezone()));
    if (startDate.getYear() < 1 || endDate.getYear() > 9999
        || endDate.isBefore(startDate) || endDate.isAfter(today)) {
      throw new InvalidAnalyticsRequest("Provide valid, ordered sleep dates no later than today.");
    }
    if (range.inclusiveDays() > properties.maxQueryDays()) {
      throw new InvalidAnalyticsRequest("Choose at most " + properties.maxQueryDays()
          + " calendar days (inclusive).");
    }
    return repository.findByPeriod(properties.profileId(), startDate, endDate);
  }
}
