package com.garmin.analytics.chat.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

class SleepAnalyticsRepositoryTest {

  @Test
  void bindsProfileAndInclusiveDatesAndReturnsOnlyTheProjection() throws Exception {
    long profile = 123L;
    var start = LocalDate.of(2026, 11, 8);
    var end = start.plusDays(1);
    String projection = """
        {"napTimeSeconds": null, "awakeSleepSeconds": 0, "avgSleepStress": 1.234567890123456789}
        """;
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    var row = mock(ResultSet.class);
    when(row.getObject("calendar_date", LocalDate.class)).thenReturn(end);
    when(row.getString("measurements")).thenReturn(projection);
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(ArgumentMatchers.<RowMapper<SleepRow>>any())).thenAnswer(invocation -> {
      RowMapper<SleepRow> mapper = invocation.getArgument(0);
      var rows = List.of(mapper.mapRow(row, 0));
      JdbcClient.MappedQuerySpec<SleepRow> query = mock();
      when(query.list()).thenReturn(rows);
      return query;
    });

    var result = new SleepAnalyticsRepository(jdbc).findByPeriod(profile, start, end);

    var sql = ArgumentCaptor.forClass(String.class);
    var order = inOrder(jdbc, statement);
    order.verify(jdbc).sql(sql.capture());
    order.verify(statement).param("profileId", profile);
    order.verify(statement).param("startDate", start);
    order.verify(statement).param("endDate", end);
    order.verify(statement).query(ArgumentMatchers.<RowMapper<SleepRow>>any());
    verifyNoMoreInteractions(jdbc, statement);
    assertThat(sql.getValue()).startsWith("SELECT sleep.calendar_date,")
        .contains("FROM staging.stg_garmin_sleep", "sleep.user_profile_id = :profileId",
            "sleep.calendar_date BETWEEN :startDate AND :endDate", "AS measurements",
            "ORDER BY sleep.calendar_date", "(sleep.payload -> fields.name) IS NOT NULL")
        .doesNotContain("SELECT *", "payload AS measurements");
    assertThat(result).containsExactly(new SleepRow(end, projection));
  }

}
