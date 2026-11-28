package com.garmin.analytics.chat.model;

import com.fasterxml.jackson.annotation.JsonFormat;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

public record DateRange(
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate startDate,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate endDate) {

  public long inclusiveDays() {
    return ChronoUnit.DAYS.between(startDate, endDate) + 1;
  }
}
