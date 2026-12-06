package com.garmin.analytics.chat.repository.sleep.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.analytics.exception.MalformedSleepDataException;
import com.garmin.analytics.chat.repository.sleep.impl.GarminSleepRepositoryPostgresImpl.SleepRow;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;

class GarminSleepRepositoryPostgresImplTest {

  @Test
  void bindsProfileAndDatesAndDeserializesJsonb() {
    var date = LocalDate.of(2026, 11, 9);
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    JdbcClient.MappedQuerySpec<SleepRow> query = mock();
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(SleepRow.class)).thenReturn(query);
    when(query.list()).thenReturn(List.of(new SleepRow(date,
        "{\"awakeSleepSeconds\":0,\"sleepTimeSeconds\":null}")));

    var records = new GarminSleepRepositoryPostgresImpl(jdbc, ChatTestSupport.JSON)
        .findByPeriod(123L, date, date);
    var sql = ArgumentCaptor.forClass(String.class);
    var order = inOrder(jdbc, statement, query);
    order.verify(jdbc).sql(sql.capture());
    order.verify(statement).param("profileId", 123L);
    order.verify(statement).param("startDate", date);
    order.verify(statement).param("endDate", date);
    order.verify(statement).query(SleepRow.class);
    order.verify(query).list();
    assertThat(sql.getValue()).contains("user_profile_id = :profileId",
        "calendar_date BETWEEN :startDate AND :endDate", "ORDER BY sleep.calendar_date");
    assertThat(records).hasSize(1);
    assertThat(records.getFirst().calendarDate()).isEqualTo(date);
    assertThat(records.getFirst().payload().awakeSleepSeconds()).isZero();
    assertThat(records.getFirst().payload().sleepTimeSeconds()).isNull();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"null", "[]", "17", "{", "{} []"})
  void rejectsUnreadablePayload(String payload) {
    var date = LocalDate.of(2026, 11, 9);
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    JdbcClient.MappedQuerySpec<SleepRow> query = mock();
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(SleepRow.class)).thenReturn(query);
    when(query.list()).thenReturn(List.of(new SleepRow(date, payload)));
    assertThatThrownBy(() -> new GarminSleepRepositoryPostgresImpl(jdbc, ChatTestSupport.JSON)
        .findByPeriod(123L, date, date))
        .isInstanceOf(MalformedSleepDataException.class)
        .hasMessageContaining(date.toString());
  }
}
