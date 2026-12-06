package com.garmin.analytics.chat.model.sleep;

import java.time.LocalDate;

/** One recorded sleep entry, attributed to the staging calendar date. */
public record GarminSleepRecord(LocalDate calendarDate, GarminSleepPayload payload) {}
