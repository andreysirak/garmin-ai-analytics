package com.garmin.analytics.chat.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.analytics.exception.MalformedSleepDataException;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.SimplePropertyRowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.JacksonException;

class SleepAnalyticsRepositoryTest {

  @Test
  void bindsProfileAndInclusiveDatesAndMapsTheOriginalPayload() throws Exception {
    long profile = 123L;
    var start = LocalDate.of(2026, 11, 8);
    var end = start.plusDays(1);
    String payload = """
        {"napTimeSeconds": null, "awakeSleepSeconds": 0, "avgSleepStress": 1.234567890123456789,
         "additionalGarminField": {"raw": true}}
        """;

    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    var row = mock(ResultSet.class);
    var metadata = mock(ResultSetMetaData.class);
    when(row.getMetaData()).thenReturn(metadata);
    when(metadata.getColumnCount()).thenReturn(2);
    when(row.findColumn("calendar_date")).thenReturn(1);
    when(row.findColumn("payload")).thenReturn(2);
    when(row.getObject(1, LocalDate.class)).thenReturn(end);
    when(row.getString(2)).thenReturn(payload);

    JdbcClient.MappedQuerySpec<SleepRow> query = mock();
    var mappedRow = new SimplePropertyRowMapper<>(SleepRow.class).mapRow(row, 0);
    when(query.list()).thenReturn(List.of(mappedRow));
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(SleepRow.class)).thenReturn(query);

    var result = new SleepAnalyticsRepository(jdbc, ChatTestSupport.JSON).findByPeriod(profile, start, end);

    var sql = ArgumentCaptor.forClass(String.class);
    var order = inOrder(jdbc, statement, query);
    order.verify(jdbc).sql(sql.capture());
    order.verify(statement).param("profileId", profile);
    order.verify(statement).param("startDate", start);
    order.verify(statement).param("endDate", end);
    order.verify(statement).query(SleepRow.class);
    order.verify(query).list();
    verifyNoMoreInteractions(jdbc, statement, query);
    assertThat(sql.getValue())
        .startsWith("SELECT sleep.calendar_date, sleep.payload::text AS payload")
        .contains("FROM staging.stg_garmin_sleep", "sleep.user_profile_id = :profileId",
            "sleep.calendar_date BETWEEN :startDate AND :endDate", "ORDER BY sleep.calendar_date")
        .doesNotContain("SELECT *", "jsonb_object_agg");
    assertThat(mappedRow).isEqualTo(new SleepRow(end, payload));
    assertThat(result).containsOnlyKeys(end);
    assertThat(result.get(end).napTimeSeconds()).isNull();
    assertThat(result.get(end).awakeSleepSeconds()).isZero();
    assertThat(result.get(end).avgSleepStress()).isEqualByComparingTo("1.234567890123456789");
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {
      "null", "[]", "17", "{", "{} []",
      "{\"napTimeSeconds\":30.5}",
      "{\"sleepStartTimestampGMT\":9223372036854775808}",
      "{\"sleepScores\":{\"overall\":[]}}"
  })
  void rejectsUndeserializablePayloadWithTheStagingDate(String payload) {
    var date = LocalDate.of(2026, 11, 9);
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    JdbcClient.MappedQuerySpec<SleepRow> query = mock();
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(SleepRow.class)).thenReturn(query);
    when(query.list()).thenReturn(List.of(new SleepRow(date, payload)));
    var repository = new SleepAnalyticsRepository(jdbc, ChatTestSupport.JSON);

    var error = assertThatThrownBy(() -> repository.findByPeriod(123L, date, date))
        .isInstanceOf(MalformedSleepDataException.class)
        .hasMessageContaining(date.toString());
    if (payload == null || payload.equals("null")) {
      error.hasNoCause();
    } else {
      error.hasCauseInstanceOf(JacksonException.class);
    }
  }
}
