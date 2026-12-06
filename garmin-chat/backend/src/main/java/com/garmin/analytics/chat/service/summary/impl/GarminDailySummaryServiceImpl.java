package com.garmin.analytics.chat.service.summary.impl;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.service.summary.GarminDailySummaryService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class GarminDailySummaryServiceImpl implements GarminDailySummaryService {

  private final GarminDailySummaryRepository repository;
  private final GarminChatProperties properties;
  private final Clock clock;

  public GarminDailySummaryServiceImpl(GarminDailySummaryRepository repository,
      GarminChatProperties properties, Clock clock) {
    this.repository = repository;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public List<GarminDailySummaryRecord> getDailySummaryData(
      LocalDate startDate, LocalDate endDate) {
    validateDates(startDate, endDate);
    return repository.findByPeriod(properties.profileId(), startDate, endDate);
  }
  @Override
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Movement>> getMovementData(
      LocalDate startDate, LocalDate endDate) {
    validateDates(startDate, endDate);
    return repository.findMovementByPeriod(properties.profileId(), startDate, endDate);
  }

  @Override
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.HeartRate>> getHeartRateData(
      LocalDate startDate, LocalDate endDate) {
    validateDates(startDate, endDate);
    return repository.findHeartRateByPeriod(properties.profileId(), startDate, endDate);
  }

  @Override
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Calories>> getCaloriesData(
      LocalDate startDate, LocalDate endDate) {
    validateDates(startDate, endDate);
    return repository.findCaloriesByPeriod(properties.profileId(), startDate, endDate);
  }

  @Override
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Stress>> getStressData(
      LocalDate startDate, LocalDate endDate) {
    validateDates(startDate, endDate);
    return repository.findStressByPeriod(properties.profileId(), startDate, endDate);
  }

  @Override
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.BodyBattery>> getBodyBatteryData(
      LocalDate startDate, LocalDate endDate) {
    validateDates(startDate, endDate);
    return repository.findBodyBatteryByPeriod(properties.profileId(), startDate, endDate);
  }

  private void validateDates(LocalDate startDate, LocalDate endDate) {
    if (startDate == null || endDate == null) {
      throw new InvalidAnalyticsRequest("Provide both daily summary dates.");
    }
    LocalDate today = LocalDate.now(clock.withZone(properties.timezone()));
    if (startDate.getYear() < 1 || endDate.getYear() > 9999
        || endDate.isBefore(startDate) || endDate.isAfter(today)) {
      throw new InvalidAnalyticsRequest("Provide ordered daily summary dates no later than today.");
    }
    var range = new DateRange(startDate, endDate);
    if (range.inclusiveDays() > properties.maxQueryDays()) {
      throw new InvalidAnalyticsRequest("Choose at most " + properties.maxQueryDays()
          + " calendar days (inclusive).");
    }
  }
}
