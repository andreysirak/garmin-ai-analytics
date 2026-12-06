package com.garmin.analytics.chat.repository;

import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class SleepAnalyticsRepository {

  public static final String SOURCE_TABLE = "staging.stg_garmin_sleep";

  private final JdbcClient jdbc;

  public SleepAnalyticsRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public List<SleepRow> findByPeriod(long profileId, LocalDate startDate, LocalDate endDate) {
    return jdbc.sql("""
            SELECT sleep.calendar_date,
                   COALESCE((
                       SELECT jsonb_object_agg(fields.name, sleep.payload -> fields.name)
                       FROM unnest(ARRAY[
                           'id', 'calendarDate', 'sleepFromDevice', 'sleepTimeSeconds',
                           'sleepScores', 'deepSleepSeconds', 'lightSleepSeconds', 'remSleepSeconds',
                           'awakeSleepSeconds', 'unmeasurableSleepSeconds',
                           'sleepStartTimestampGMT', 'sleepEndTimestampGMT',
                           'sleepStartTimestampLocal', 'sleepEndTimestampLocal', 'avgSleepStress',
                           'averageRespirationValue', 'lowestRespirationValue',
                           'highestRespirationValue', 'napTimeSeconds'
                       ]) AS fields(name)
                       -- JSON null survives this check. An absent key yields SQL NULL.
                       WHERE (sleep.payload -> fields.name) IS NOT NULL
                   ), '{}'::jsonb) AS measurements
            FROM staging.stg_garmin_sleep AS sleep
            WHERE sleep.user_profile_id = :profileId
              AND sleep.calendar_date BETWEEN :startDate AND :endDate
            ORDER BY sleep.calendar_date
            """)
        .param("profileId", profileId)
        .param("startDate", startDate)
        .param("endDate", endDate)
        .query((row, index) -> new SleepRow(row.getObject("calendar_date", LocalDate.class),
            row.getString("measurements")))
        .list();
  }

  public record SleepRow(LocalDate calendarDate, String projectedJson) {}
}
