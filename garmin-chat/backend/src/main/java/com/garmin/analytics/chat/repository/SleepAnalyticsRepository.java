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
            SELECT sleep.calendar_date, sleep.payload::text AS payload
            FROM staging.stg_garmin_sleep AS sleep
            WHERE sleep.user_profile_id = :profileId
              AND sleep.calendar_date BETWEEN :startDate AND :endDate
            ORDER BY sleep.calendar_date
            """)
        .param("profileId", profileId)
        .param("startDate", startDate)
        .param("endDate", endDate)
        .query(SleepRow.class)
        .list();
  }

  public record SleepRow(LocalDate calendarDate, String payload) {}
}
