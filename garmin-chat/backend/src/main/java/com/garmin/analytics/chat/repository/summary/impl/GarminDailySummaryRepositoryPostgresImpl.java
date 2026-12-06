package com.garmin.analytics.chat.repository.summary.impl;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import java.time.LocalDate;
import java.util.List;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Repository
public class GarminDailySummaryRepositoryPostgresImpl implements GarminDailySummaryRepository {

  private final JdbcClient jdbc;
  private final ObjectMapper mapper;

  public GarminDailySummaryRepositoryPostgresImpl(JdbcClient jdbc, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.mapper = mapper;
  }

  @Override
  @Transactional(readOnly = true)
  public List<GarminDailySummaryRecord> findByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate) {
    return jdbc.sql("""
            SELECT summary.calendar_date, summary.payload::text AS payload
            FROM staging.stg_garmin_daily_summary AS summary
            WHERE summary.user_profile_id = :profileId
              AND summary.calendar_date BETWEEN :startDate AND :endDate
            ORDER BY summary.calendar_date
            """)
        .param("profileId", profileId)
        .param("startDate", startDate)
        .param("endDate", endDate)
        .query(DailySummaryRow.class)
        .list().stream()
        .map(row -> {
          try {
            var payload = mapper.readTree(row.payload());
            if (payload == null || !payload.isObject()) {
              throw new DataRetrievalFailureException(
                  "Invalid Garmin daily summary for " + row.calendarDate());
            }
            return new GarminDailySummaryRecord(row.calendarDate(), payload);
          } catch (JacksonException failure) {
            throw new DataRetrievalFailureException(
                "Unreadable Garmin daily summary for " + row.calendarDate(), failure);
          }
        })
        .toList();
  }

  public record DailySummaryRow(LocalDate calendarDate, String payload) {}
}
