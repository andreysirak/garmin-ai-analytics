package com.garmin.analytics.chat.repository.sleep;

import com.garmin.analytics.chat.model.sleep.GarminSleepRecord;
import java.time.LocalDate;
import java.util.List;

/** Access profile-scoped Garmin sleep data stored in PostgreSQL. */
public interface GarminSleepRepository {
  List<GarminSleepRecord> findByPeriod(long profileId, LocalDate startDate, LocalDate endDate);
}
