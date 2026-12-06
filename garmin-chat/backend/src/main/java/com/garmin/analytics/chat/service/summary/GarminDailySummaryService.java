package com.garmin.analytics.chat.service.summary;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import java.time.LocalDate;
import java.util.List;

public interface GarminDailySummaryService {
  List<GarminDailySummaryRecord> getDailySummaryData(
      LocalDate startDate, LocalDate endDate);
}
