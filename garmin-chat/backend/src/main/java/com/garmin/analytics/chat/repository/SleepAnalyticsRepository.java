package com.garmin.analytics.chat.repository;

import com.garmin.analytics.chat.analytics.exception.MalformedSleepDataException;
import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Repository
public class SleepAnalyticsRepository {

  private final JdbcClient jdbc;
  private final ObjectReader payloadReader;

  public SleepAnalyticsRepository(JdbcClient jdbc, ObjectMapper mapper) {
    this.jdbc = jdbc;
    this.payloadReader = mapper.readerFor(GarminSleepPayload.class)
        .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .without(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
  }

  @Transactional(readOnly = true)
  public Map<LocalDate, GarminSleepPayload> findByPeriod(long profileId, LocalDate startDate,
      LocalDate endDate) {
    var rows = jdbc.sql("""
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

    var days = new LinkedHashMap<LocalDate, GarminSleepPayload>();
    for (var row : rows) {
      days.put(row.calendarDate(), readPayload(row));
    }
    return days;
  }

  private GarminSleepPayload readPayload(SleepRow row) {
    if (row.payload() == null) {
      throw new MalformedSleepDataException(row.calendarDate(), "JSON payload is absent.");
    }
    try {
      GarminSleepPayload payload = payloadReader.readValue(row.payload());
      if (payload == null) {
        throw new MalformedSleepDataException(row.calendarDate(), "Expected a JSON object.");
      }
      return payload;
    } catch (JacksonException failure) {
      throw new MalformedSleepDataException(row.calendarDate(), "JSON payload is unreadable.",
          failure);
    }
  }

  public record SleepRow(LocalDate calendarDate, String payload) {}
}
