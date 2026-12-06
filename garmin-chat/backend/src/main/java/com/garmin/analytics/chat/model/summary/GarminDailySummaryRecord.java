package com.garmin.analytics.chat.model.summary;

import java.time.LocalDate;

/** Typed daily-summary readings attributed to the staging calendar date. */
public record GarminDailySummaryRecord(
    LocalDate calendarDate, GarminDailySummaryPayload payload) {}
