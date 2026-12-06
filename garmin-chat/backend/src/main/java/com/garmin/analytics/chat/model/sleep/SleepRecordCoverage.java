package com.garmin.analytics.chat.model.sleep;

public record SleepRecordCoverage(int expectedDays, int recordedDays, int missingRecordDays) {}
