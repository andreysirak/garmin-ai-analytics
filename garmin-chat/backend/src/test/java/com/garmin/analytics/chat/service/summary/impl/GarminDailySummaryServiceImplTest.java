package com.garmin.analytics.chat.service.summary.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryPayload;
import com.garmin.analytics.chat.model.summary.GarminDailySummaryRecord;
import com.garmin.analytics.chat.model.summary.GarminDailySummarySectionRecord;
import com.garmin.analytics.chat.repository.summary.GarminDailySummaryRepository;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class GarminDailySummaryServiceImplTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);
  private final GarminDailySummaryRepository repository = mock(GarminDailySummaryRepository.class);
  private final GarminDailySummaryServiceImpl service = new GarminDailySummaryServiceImpl(
      repository, ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK);

  @Test
  void delegatesWithoutTransformingPayload() {
    var records = List.of(new GarminDailySummaryRecord(DATE,
        ChatTestSupport.JSON.readValue("""
            {"movement":{"steps":{"value":0}}}
            """, GarminDailySummaryPayload.class)));
    when(repository.findByPeriod(ChatTestSupport.PROPERTIES.profileId(), DATE, DATE))
        .thenReturn(records);
    assertThat(service.getDailySummaryData(DATE, DATE)).isSameAs(records);
  }

  @Test
  void rejectsBadDatesBeforeAccessingRepository() {
    assertThatThrownBy(() -> service.getDailySummaryData(null, DATE))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getDailySummaryData(DATE, null))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getDailySummaryData(DATE, DATE.minusDays(1)))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getDailySummaryData(DATE.minusDays(31), DATE))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getDailySummaryData(DATE, LocalDate.MAX))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    verifyNoInteractions(repository);
  }

  @Test
  void usesConfiguredTimezone() {
    var clock = Clock.fixed(Instant.parse("2026-11-15T23:30:00Z"), ZoneOffset.UTC);
    var serviceInOslo = new GarminDailySummaryServiceImpl(
        repository, ChatTestSupport.PROPERTIES, clock);
    var todayInOslo = LocalDate.of(2026, 11, 16);
    serviceInOslo.getDailySummaryData(todayInOslo, todayInOslo);
    assertThatThrownBy(() -> serviceInOslo.getDailySummaryData(
        todayInOslo, todayInOslo.plusDays(1))).isInstanceOf(InvalidAnalyticsRequest.class);
  }
  @Test
  void specializedRequestsUseTheSameDateValidationAndProfile() {
    var readings = List.of(new GarminDailySummarySectionRecord<GarminDailySummaryPayload.Movement>(
        DATE, null));
    when(repository.findMovementByPeriod(ChatTestSupport.PROPERTIES.profileId(), DATE, DATE))
        .thenReturn(readings);
    assertThat(service.getMovementData(DATE, DATE)).isSameAs(readings);
    assertThatThrownBy(() -> service.getHeartRateData(DATE, DATE.minusDays(1)))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getCaloriesData(null, DATE))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getStressData(DATE.minusDays(31), DATE))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getBodyBatteryData(DATE, LocalDate.MAX))
        .isInstanceOf(InvalidAnalyticsRequest.class);
  }
}
