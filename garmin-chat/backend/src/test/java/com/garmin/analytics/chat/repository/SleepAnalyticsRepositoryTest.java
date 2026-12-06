package com.garmin.analytics.chat.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.model.DateRange;
import com.garmin.analytics.chat.repository.SleepAnalyticsRepository.SleepRow;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.sql.Date;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

class SleepAnalyticsRepositoryTest {

  @Test
  void bindsOnlyTheConfiguredProfileAndDatesAndReadsProjectedJson() throws Exception {
    var start = LocalDate.of(2026, 11, 8);
    var end = start.plusDays(1);
    var jdbc = mock(NamedParameterJdbcTemplate.class);
    var row = mock(ResultSet.class);
    when(row.getObject("calendar_date", LocalDate.class)).thenReturn(end);
    when(row.getString("measurements")).thenReturn("""
        {"napTimeSeconds": null, "awakeSleepSeconds": 0, "avgSleepStress": 1.234567890123456789}
        """);
    when(jdbc.query(anyString(), any(SqlParameterSource.class),
        ArgumentMatchers.<RowMapper<SleepRow>>any())).thenAnswer(invocation -> {
          String sql = invocation.getArgument(0);
          assertThat(sql).startsWith("SELECT sleep.calendar_date,")
              .contains("FROM staging.stg_garmin_sleep", "sleep.user_profile_id = :profileId",
                  "sleep.calendar_date BETWEEN :startDate AND :endDate", "AS measurements")
              .doesNotContain("SELECT *", "payload AS measurements");
          SqlParameterSource parameters = invocation.getArgument(1);
          assertThat(parameters.getParameterNames()).containsExactly("profileId", "startDate",
              "endDate");
          assertThat(parameters.getValue("profileId"))
              .isEqualTo(ChatTestSupport.PROPERTIES.profileId());
          assertThat(parameters.getValue("startDate")).isEqualTo(Date.valueOf(start));
          assertThat(parameters.getValue("endDate")).isEqualTo(Date.valueOf(end));
          RowMapper<SleepRow> mapper = invocation.getArgument(2);
          return List.of(mapper.mapRow(row, 0));
        });
    var repository = new SleepAnalyticsRepository(jdbc,
        new ClassPathResource("sql/sleep-analytics.sql"), ChatTestSupport.PROPERTIES,
        ChatTestSupport.JSON);

    var result = repository.findSleep(new DateRange(start, end));
    assertThat(result).extracting(SleepRow::calendarDate).containsExactly(end);
    var measurements = result.getFirst().measurements();
    assertThat(measurements.get("napTimeSeconds").isNull()).isTrue();
    assertThat(measurements.get("sleepTimeSeconds")).isNull();
    assertThat(measurements.get("awakeSleepSeconds").asLong()).isZero();
    assertThat(measurements.get("avgSleepStress").decimalValue())
        .isEqualByComparingTo("1.234567890123456789");
  }
}
