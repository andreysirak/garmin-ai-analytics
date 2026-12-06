package com.garmin.analytics.chat.repository.summary;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import java.time.LocalDate;
import java.util.List;

public interface GarminDailySummaryRepository {
  List<GarminDailySummaryRecord> findByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate);
}
