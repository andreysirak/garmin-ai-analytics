package com.garmin.analytics.chat.repository.summary.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.repository.summary.impl.GarminDailySummaryRepositoryPostgresImpl.DailySummaryRow;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;

class GarminDailySummaryRepositoryPostgresImplTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);

  @Test
  void loadsFullPayloadAndKeepsZerosAndNulls() {
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    JdbcClient.MappedQuerySpec<DailySummaryRow> query = mock();
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(DailySummaryRow.class)).thenReturn(query);
    when(query.list()).thenReturn(List.of(new DailySummaryRow(DATE,
        "{\"totalSteps\":0,\"restingHeartRate\":null,\"extraGarminField\":42}")));

    var result = new GarminDailySummaryRepositoryPostgresImpl(jdbc, ChatTestSupport.JSON)
        .findByPeriod(123L, DATE, DATE);
    var order = inOrder(jdbc, statement, query);
    order.verify(jdbc).sql(org.mockito.ArgumentMatchers.argThat(sql ->
        sql.contains("staging.stg_garmin_daily_summary")
            && sql.contains("user_profile_id = :profileId")
            && sql.contains("ORDER BY summary.calendar_date")));
    order.verify(statement).param("profileId", 123L);
    order.verify(statement).param("startDate", DATE);
    order.verify(statement).param("endDate", DATE);
    order.verify(statement).query(DailySummaryRow.class);
    order.verify(query).list();

    assertThat(result).hasSize(1);
    assertThat(result.getFirst().calendarDate()).isEqualTo(DATE);
    assertThat(result.getFirst().payload().path("totalSteps").asInt()).isZero();
    assertThat(result.getFirst().payload().path("restingHeartRate").isNull()).isTrue();
    assertThat(result.getFirst().payload().path("extraGarminField").asInt()).isEqualTo(42);
  }

  @Test
  void rejectsInvalidPayload() {
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    JdbcClient.MappedQuerySpec<DailySummaryRow> query = mock();
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(DailySummaryRow.class)).thenReturn(query);
    when(query.list()).thenReturn(List.of(new DailySummaryRow(DATE, "[]")));
    assertThatThrownBy(() -> new GarminDailySummaryRepositoryPostgresImpl(
        jdbc, ChatTestSupport.JSON).findByPeriod(123L, DATE, DATE))
        .isInstanceOf(DataRetrievalFailureException.class);
  }
}
