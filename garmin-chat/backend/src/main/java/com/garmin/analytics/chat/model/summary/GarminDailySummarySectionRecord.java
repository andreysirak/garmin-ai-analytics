package com.garmin.analytics.chat.model.summary;

import java.time.LocalDate;

/** One staging day and its selected Garmin daily-summary section. */
public record GarminDailySummarySectionRecord<T>(LocalDate calendarDate, T data) {}
