package com.garmin.analytics.chat.service.sleep;

import com.garmin.analytics.chat.model.sleep.GarminSleepRecord;
import java.time.LocalDate;
import java.util.List;

/** Retrieve Garmin sleep readings for the requested calendar date range. */
public interface GarminSleepService {
  List<GarminSleepRecord> getSleepData(LocalDate startDate, LocalDate endDate);
}
