package com.garmin.analytics.chat.service.sleep.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.model.sleep.GarminSleepPayload;
import com.garmin.analytics.chat.model.sleep.GarminSleepRecord;
import com.garmin.analytics.chat.repository.sleep.GarminSleepRepository;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

class GarminSleepServiceImplTest {

  private static final LocalDate DATE = LocalDate.of(2026, 11, 9);
  private final GarminSleepRepository repository = mock(GarminSleepRepository.class);
  private final GarminSleepServiceImpl service = new GarminSleepServiceImpl(
      repository, ChatTestSupport.PROPERTIES, ChatTestSupport.CLOCK);

  @Test
  void returnsRecordedPayloadWithoutChangingValues() {
    var payload = ChatTestSupport.JSON.readValue("""
        {"sleepTimeSeconds":null,"awakeSleepSeconds":0,
         "sleepScores":{"overall":{"value":82}}}
        """, GarminSleepPayload.class);
    var records = List.of(new GarminSleepRecord(DATE, payload));
    when(repository.findByPeriod(ChatTestSupport.PROPERTIES.profileId(), DATE, DATE.plusDays(1)))
        .thenReturn(records);

    assertThat(service.getSleepData(DATE, DATE.plusDays(1))).isEqualTo(records);
    assertThat(records.getFirst().payload().awakeSleepSeconds()).isZero();
    assertThat(records.getFirst().payload().sleepTimeSeconds()).isNull();
  }

  @Test
  void rejectsInvalidDatesWithoutQueryingRepository() {
    assertThatThrownBy(() -> service.getSleepData(null, DATE))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getSleepData(DATE, null))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getSleepData(DATE, DATE.minusDays(1)))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getSleepData(DATE.minusDays(31), DATE))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    assertThatThrownBy(() -> service.getSleepData(DATE, LocalDate.MAX))
        .isInstanceOf(InvalidAnalyticsRequest.class);
    verifyNoInteractions(repository);
  }

  @Test
  void observesConfiguredTimezoneAndInclusiveLimit() {
    var clock = Clock.fixed(Instant.parse("2026-11-15T23:30:00Z"), ZoneOffset.UTC);
    var oslo = new GarminSleepServiceImpl(repository, ChatTestSupport.PROPERTIES, clock);
    var today = LocalDate.of(2026, 11, 16);
    var start = today.minusDays(30);
    when(repository.findByPeriod(ChatTestSupport.PROPERTIES.profileId(), start, today))
        .thenReturn(List.of());
    assertThat(oslo.getSleepData(start, today)).isEmpty();
    assertThatThrownBy(() -> oslo.getSleepData(start, today.plusDays(1)))
        .isInstanceOf(InvalidAnalyticsRequest.class);
  }

  @Test
  void propagatesDatabaseFailures() {
    var failure = new QueryTimeoutException("timed out");
    when(repository.findByPeriod(ChatTestSupport.PROPERTIES.profileId(), DATE, DATE))
        .thenThrow(failure);
    assertThatThrownBy(() -> service.getSleepData(DATE, DATE)).isSameAs(failure);
  }
}
