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
  void loadsTypedV2PayloadAndKeepsZerosAndNulls() {
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    JdbcClient.MappedQuerySpec<DailySummaryRow> query = mock();
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(DailySummaryRow.class)).thenReturn(query);
    when(query.list()).thenReturn(List.of(new DailySummaryRow(DATE,
        """
            {"uuid":"test","userProfilePk":123,
             "movement":{"steps":{"goal":10000,"value":0}},
             "heartRate":{"restingValue":null},
             "bodyBattery":{"activityEvents":[{"eventType":"ACTIVITY","bodyBatteryImpact":-8}]},
             "extraGarminField":42}
            """)));

    var result = new GarminDailySummaryRepositoryPostgresImpl(jdbc, ChatTestSupport.JSON)
        .findByPeriod(123L, DATE, DATE);
    var order = inOrder(jdbc, statement, query);
    order.verify(jdbc).sql(org.mockito.ArgumentMatchers.argThat(sql ->
        sql.contains("staging.stg_garmin_daily_summary_v2")
            && sql.contains("user_profile_id = :profileId")
            && sql.contains("ORDER BY summary.calendar_date")));
    order.verify(statement).param("profileId", 123L);
    order.verify(statement).param("startDate", DATE);
    order.verify(statement).param("endDate", DATE);
    order.verify(statement).query(DailySummaryRow.class);
    order.verify(query).list();

    assertThat(result).hasSize(1);
    assertThat(result.getFirst().calendarDate()).isEqualTo(DATE);
    assertThat(result.getFirst().payload().movement().steps().value()).isZero();
    assertThat(result.getFirst().payload().heartRate().restingValue()).isNull();
    assertThat(result.getFirst().payload().calories()).isNull();
    assertThat(result.getFirst().payload().bodyBattery().activityEvents().getFirst()
        .bodyBatteryImpact()).isEqualByComparingTo("-8");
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
  @Test
  void selectsOnlyRequestedJsonSectionAndPreservesMissingMeasurements() {
    var jdbc = mock(JdbcClient.class);
    var statement = mock(JdbcClient.StatementSpec.class, RETURNS_SELF);
    JdbcClient.MappedQuerySpec<DailySummaryRow> query = mock();
    when(jdbc.sql(anyString())).thenReturn(statement);
    when(statement.query(DailySummaryRow.class)).thenReturn(query);
    when(query.list()).thenReturn(List.of(
        new DailySummaryRow(DATE, "{\"steps\":{\"value\":0}}"),
        new DailySummaryRow(DATE.plusDays(1), null)));

    var records = new GarminDailySummaryRepositoryPostgresImpl(jdbc, ChatTestSupport.JSON)
        .findMovementByPeriod(123L, DATE, DATE.plusDays(1));
    var order = inOrder(jdbc, statement, query);
    order.verify(jdbc).sql(org.mockito.ArgumentMatchers.argThat(sql ->
        sql.contains("payload -> CAST(:section AS text)")
            && sql.contains("staging.stg_garmin_daily_summary_v2")
            && !sql.contains("summary.payload::text")));
    order.verify(statement).param("section", "movement");
    order.verify(statement).param("profileId", 123L);
    order.verify(statement).param("startDate", DATE);
    order.verify(statement).param("endDate", DATE.plusDays(1));
    order.verify(statement).query(DailySummaryRow.class);
    order.verify(query).list();

    assertThat(records.getFirst().data().steps().value()).isZero();
    assertThat(records.get(1).calendarDate()).isEqualTo(DATE.plusDays(1));
    assertThat(records.get(1).data()).isNull();
  }
}
