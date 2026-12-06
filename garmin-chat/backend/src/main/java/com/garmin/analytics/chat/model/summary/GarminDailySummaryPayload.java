package com.garmin.analytics.chat.model.summary;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Supported measurements from Garmin's recorded daily summary. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GarminDailySummaryPayload(
    Long totalSteps,
    Long restingHeartRate,
    Long activeKilocalories,
    Long sleepingSeconds) {}
