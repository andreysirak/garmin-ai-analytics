package com.garmin.analytics.chat.analytics.garmin;

import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.INVALID_VALUE;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.JSON_NULL;
import static com.garmin.analytics.chat.model.sleep.SleepFieldIssue.MISSING_PROPERTY;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.garmin.analytics.chat.model.sleep.SleepFieldIssue;
import java.math.BigDecimal;
import java.util.function.Function;
import tools.jackson.core.JsonParser;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.exc.MismatchedInputException;

/** The Garmin sleep fields used by analytics, with the original JSON field names. */
@JsonIgnoreProperties(ignoreUnknown = true)
record GarminSleepPayload(
    Field<Long> id, Field<String> calendarDate, Field<Boolean> sleepFromDevice,
    Field<Long> sleepTimeSeconds, Field<SleepScores> sleepScores, Field<Long> deepSleepSeconds,
    Field<Long> lightSleepSeconds, Field<Long> remSleepSeconds, Field<Long> awakeSleepSeconds,
    Field<Long> unmeasurableSleepSeconds, Field<Long> sleepStartTimestampGMT,
    Field<Long> sleepEndTimestampGMT, Field<Long> sleepStartTimestampLocal,
    Field<Long> sleepEndTimestampLocal, Field<BigDecimal> avgSleepStress,
    Field<BigDecimal> averageRespirationValue, Field<BigDecimal> lowestRespirationValue,
    Field<BigDecimal> highestRespirationValue, Field<Long> napTimeSeconds) {

  @JsonIgnoreProperties(ignoreUnknown = true)
  record SleepScores(
      Field<Score> overall, Field<Score> deepPercentage, Field<Score> lightPercentage,
      Field<Score> remPercentage, Field<Score> totalDuration, Field<Score> stress,
      Field<Score> awakeCount, Field<Score> restlessness) {}

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Score(Field<Long> value, Field<String> qualifierKey) {}

  @JsonDeserialize(using = FieldDeserializer.class)
  record Field<T>(T value, SleepFieldIssue issue) {

    <R> Field<R> flatMap(Function<T, Field<R>> child) {
      return issue == null ? child.apply(value) : new Field<>(null, issue);
    }
  }

  /**
   * Jackson binds the underlying Java types. This adapter preserves the separate missing, null,
   * and invalid field states instead of letting a bad field prevent reading the entire record.
   */
  static final class FieldDeserializer extends ValueDeserializer<Field<?>> {

    private final JavaType valueType;

    FieldDeserializer() {
      this(null);
    }

    private FieldDeserializer(JavaType valueType) {
      this.valueType = valueType;
    }

    @Override
    public ValueDeserializer<?> createContextual(DeserializationContext context,
        BeanProperty property) {
      return new FieldDeserializer(property.getType().containedType(0));
    }

    @Override
    public Field<?> getNullValue(DeserializationContext context) {
      return new Field<>(null, JSON_NULL);
    }

    @Override
    public Field<?> getAbsentValue(DeserializationContext context) {
      return new Field<>(null, MISSING_PROPERTY);
    }

    @Override
    public Field<?> deserialize(JsonParser parser, DeserializationContext context) {
      Class<?> type = valueType.getRawClass();
      // Reject coercions such as strings to numbers and fractional values to whole seconds.
      boolean expectedToken = switch (parser.currentToken()) {
        case VALUE_NUMBER_INT -> type == Long.class || type == BigDecimal.class;
        case VALUE_NUMBER_FLOAT -> type == BigDecimal.class;
        case VALUE_STRING -> type == String.class;
        case VALUE_TRUE, VALUE_FALSE -> type == Boolean.class;
        case START_OBJECT -> type == SleepScores.class || type == Score.class;
        default -> false;
      };
      if (!expectedToken) {
        parser.skipChildren();
        return new Field<>(null, INVALID_VALUE);
      }
      try {
        Object value = context.readValue(parser, valueType);
        return value == null ? new Field<>(null, INVALID_VALUE) : new Field<>(value, null);
      } catch (MismatchedInputException | InputCoercionException invalidField) {
        return new Field<>(null, INVALID_VALUE);
      }
    }
  }
}
