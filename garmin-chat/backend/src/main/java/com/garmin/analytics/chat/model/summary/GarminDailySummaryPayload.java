package com.garmin.analytics.chat.model.summary;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.util.List;

/** Recorded Garmin Daily Summary V2 measurements. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GarminDailySummaryPayload(
    String uuid,
    Long userProfilePk,
    String calendarDate,
    String source,
    Boolean includesWellnessData,
    Boolean includesActivityData,
    WellnessChronology wellnessChronology,
    Movement movement,
    Calories calories,
    HeartRate heartRate,
    IntensityMinutes intensityMinutes,
    Stress stress,
    BodyBattery bodyBattery,
    Hydration hydration,
    Respiration respiration,
    PulseOx pulseOx,
    JetLag jetLag) {

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record WellnessChronology(
      String startTimestampGmt, String startTimestampLocal,
      String endTimestampGmt, String endTimestampLocal,
      Long totalDurationInMillis) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Movement(
      MovementValue steps, MovementValue pushes,
      MovementValue floorsAscended, MovementValue floorsDescended) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record MovementValue(BigDecimal goal, BigDecimal value, BigDecimal distanceInMeters) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Calories(
      BigDecimal burnedResting, BigDecimal burnedActive, BigDecimal burnedTotal,
      BigDecimal consumedGoal, BigDecimal consumedValue, BigDecimal consumedRemaining) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record HeartRate(
      BigDecimal minValue, BigDecimal maxValue, BigDecimal restingValue, Long alertCount) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record IntensityMinutes(
      BigDecimal goal, BigDecimal moderate, BigDecimal vigorous) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Stress(
      BigDecimal avgLevel, BigDecimal maxLevel,
      BigDecimal restProportion, BigDecimal activityProportion,
      BigDecimal uncategorizedProportion, BigDecimal lowStressProportion,
      BigDecimal mediumStressProportion, BigDecimal highStressProportion,
      String qualifier,
      Long totalDurationInMillis, Long restDurationInMillis,
      Long activityDurationInMillis, Long uncategorizedDurationInMillis,
      Long lowStressDurationInMillis, Long mediumStressDurationInMillis,
      Long highStressDurationInMillis) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record BodyBattery(
      BigDecimal minValue, BigDecimal maxValue, BigDecimal chargedValue,
      BigDecimal drainedValue, BigDecimal latestValue, BigDecimal endOfDayValue,
      String featureVersion, DynamicFeedbackEvent dynamicFeedbackEvent,
      DynamicFeedbackEvent endOfDayDynamicFeedbackEvent,
      List<BodyBatteryActivityEvent> activityEvents) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record DynamicFeedbackEvent(
      String eventTimestampGmt, String bodyBatteryLevel,
      String feedbackShortType, String feedbackLongType) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record BodyBatteryActivityEvent(
      String eventType, String eventStartTimeGmt, String eventStartTimeLocal,
      BigDecimal bodyBatteryImpact, String feedbackType, String shortFeedback,
      Long deviceId, String activityName, String activityType,
      Long activityId, Long durationInMillis) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Hydration(
      BigDecimal goalInMl, BigDecimal goalInFractionalMl,
      BigDecimal consumedInFractionalMl) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Respiration(
      BigDecimal avgValue, BigDecimal maxValue, BigDecimal minValue,
      BigDecimal latestValue, String latestTimestampGmt, Long algorithmVersion) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record PulseOx(
      BigDecimal avgValue, BigDecimal minValue, BigDecimal latestValue,
      String latestTimestampGmt, String latestTimestampLocal,
      BigDecimal avgAltitudeInMeters) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  public record JetLag(String tripName) {}
}
