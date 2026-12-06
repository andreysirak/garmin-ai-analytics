package com.garmin.analytics.chat.analytics.exception;

import java.time.LocalDate;
import org.springframework.dao.DataRetrievalFailureException;

/** A staged sleep projection could not be read as a JSON object. */
public class MalformedSleepDataException extends DataRetrievalFailureException {

  public MalformedSleepDataException(LocalDate date, String problem) {
    super(message(date, problem));
  }

  public MalformedSleepDataException(LocalDate date, String problem, Throwable cause) {
    super(message(date, problem), cause);
  }

  private static String message(LocalDate date, String problem) {
    return "Malformed Garmin sleep projection for " + date + ". " + problem;
  }
}
