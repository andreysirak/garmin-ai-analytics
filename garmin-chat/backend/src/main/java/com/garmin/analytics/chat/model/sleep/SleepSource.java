package com.garmin.analytics.chat.model.sleep;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.LocalDate;

/** Source metadata from an existing staging row. A null source indicates an absent row. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SleepSource(
    Long garminSleepId,
    @JsonFormat(shape = JsonFormat.Shape.STRING) LocalDate garminCalendarDate,
    Boolean sleepFromDevice) {}
