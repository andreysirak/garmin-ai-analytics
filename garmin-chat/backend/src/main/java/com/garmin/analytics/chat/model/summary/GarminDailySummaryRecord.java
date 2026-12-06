package com.garmin.analytics.chat.model.summary;

import java.time.LocalDate;
import tools.jackson.databind.JsonNode;

/** Full daily-summary payload attributed to the staging calendar date. */
public record GarminDailySummaryRecord(LocalDate calendarDate, JsonNode payload) {}
