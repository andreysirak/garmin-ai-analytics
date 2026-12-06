package com.garmin.analytics.chat.repository;

import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.model.DateRange;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;

@Repository
public class SleepAnalyticsRepository {

  public static final String SOURCE_TABLE = "staging.stg_garmin_sleep";

  private final NamedParameterJdbcTemplate jdbc;
  private final String query;
  private final GarminChatProperties properties;
  private final ObjectReader json;

  public SleepAnalyticsRepository(NamedParameterJdbcTemplate jdbc,
      @Value("classpath:sql/sleep-analytics.sql") Resource query, GarminChatProperties properties,
      ObjectMapper mapper) throws IOException {
    this.jdbc = jdbc;
    this.query = query.getContentAsString(StandardCharsets.UTF_8);
    this.properties = properties;
    this.json = mapper.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
  }

  /** The application JDBC template supplies the configured query timeout. */
  @Transactional(readOnly = true)
  public List<SleepRow> findSleep(DateRange range) {
    var parameters = new MapSqlParameterSource()
        .addValue("profileId", properties.profileId())
        .addValue("startDate", Date.valueOf(range.startDate()))
        .addValue("endDate", Date.valueOf(range.endDate()));
    return jdbc.query(query, parameters, (row, index) -> new SleepRow(
        row.getObject("calendar_date", LocalDate.class),
        json.readTree(row.getString("measurements"))));
  }

  public record SleepRow(LocalDate calendarDate, JsonNode measurements) {}
}
