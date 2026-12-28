package com.garmin.analytics.chat.repository.summary.impl;

import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Repository
public class GarminDailySummaryRepositoryPostgresImpl implements GarminDailySummaryRepository {

  private final JdbcClient jdbc;
  private final ObjectReader payloadReader;
  private final ObjectMapper mapper;

  public GarminDailySummaryRepositoryPostgresImpl(
      @Qualifier("jdbcClient") JdbcClient jdbc, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.mapper = mapper;
    this.payloadReader = mapper.readerFor(GarminDailySummaryPayload.class);
  }

  @Override
  @Transactional(transactionManager = "transactionManager", readOnly = true)
  public List<GarminDailySummaryRecord> findByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate) {
    return jdbc.sql("""
            SELECT summary.calendar_date, summary.payload::text AS payload
            FROM staging.stg_garmin_daily_summary_v2 AS summary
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
            GarminDailySummaryPayload payload = payloadReader.readValue(row.payload());
            if (payload == null) {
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

  @Override
  @Transactional(transactionManager = "transactionManager", readOnly = true)
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Movement>> findMovementByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate) {
    return findSectionByPeriod(profileId, startDate, endDate, "movement",
        GarminDailySummaryPayload.Movement.class);
  }

  @Override
  @Transactional(transactionManager = "transactionManager", readOnly = true)
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.HeartRate>> findHeartRateByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate) {
    return findSectionByPeriod(profileId, startDate, endDate, "heartRate",
        GarminDailySummaryPayload.HeartRate.class);
  }

  @Override
  @Transactional(transactionManager = "transactionManager", readOnly = true)
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Calories>> findCaloriesByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate) {
    return findSectionByPeriod(profileId, startDate, endDate, "calories",
        GarminDailySummaryPayload.Calories.class);
  }

  @Override
  @Transactional(transactionManager = "transactionManager", readOnly = true)
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.Stress>> findStressByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate) {
    return findSectionByPeriod(profileId, startDate, endDate, "stress",
        GarminDailySummaryPayload.Stress.class);
  }

  @Override
  @Transactional(transactionManager = "transactionManager", readOnly = true)
  public List<GarminDailySummarySectionRecord<GarminDailySummaryPayload.BodyBattery>> findBodyBatteryByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate) {
    return findSectionByPeriod(profileId, startDate, endDate, "bodyBattery",
        GarminDailySummaryPayload.BodyBattery.class);
  }

  private <T> List<GarminDailySummarySectionRecord<T>> findSectionByPeriod(
      long profileId, LocalDate startDate, LocalDate endDate,
      String section, Class<T> type) {
    var reader = mapper.readerFor(type);
    return jdbc.sql("""
            SELECT summary.calendar_date, (summary.payload -> CAST(:section AS text))::text
              AS payload
            FROM staging.stg_garmin_daily_summary_v2 AS summary
            WHERE summary.user_profile_id = :profileId
              AND summary.calendar_date BETWEEN :startDate AND :endDate
            ORDER BY summary.calendar_date
            """)
        .param("section", section)
        .param("profileId", profileId)
        .param("startDate", startDate)
        .param("endDate", endDate)
        .query(DailySummaryRow.class)
        .list().stream()
        .map(row -> {
          if (row.payload() == null) {
            return new GarminDailySummarySectionRecord<T>(row.calendarDate(), null);
          }
          try {
            T sectionData = reader.readValue(row.payload());
            return new GarminDailySummarySectionRecord<>(row.calendarDate(), sectionData);
          } catch (JacksonException failure) {
            throw new DataRetrievalFailureException(
                "Unreadable Garmin " + section + " for " + row.calendarDate(), failure);
          }
        })
        .toList();
  }

  public record DailySummaryRow(LocalDate calendarDate, String payload) {}
}
