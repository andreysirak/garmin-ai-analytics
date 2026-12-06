package com.garmin.analytics.chat.service.summary;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import java.time.LocalDate;
import java.util.List;

public interface GarminDailySummaryService {
  List<GarminDailySummaryRecord> getDailySummaryData(
      LocalDate startDate, LocalDate endDate);
  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Movement>> getMovementData(
      LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.HeartRate>> getHeartRateData(
      LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Calories>> getCaloriesData(
      LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Stress>> getStressData(
      LocalDate startDate, LocalDate endDate);

  List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.BodyBattery>> getBodyBatteryData(
      LocalDate startDate, LocalDate endDate);
}
