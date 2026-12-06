package com.garmin.analytics.chat.repository.summary;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import java.time.LocalDate;
import java.util.List;

public interface GarminDailySummaryRepository {
  List<GarminDailySummaryRecord> findByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate);
  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Movement>> findMovementByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.HeartRate>> findHeartRateByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Calories>> findCaloriesByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Stress>> findStressByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.BodyBattery>> findBodyBatteryByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate);
}
