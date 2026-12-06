package com.garmin.analytics.chat.analytics.exception;

import org.springframework.dao.DataRetrievalFailureException;

/** A staged sleep projection could not be read as a JSON object. */
public class MalformedSleepDataException extends DataRetrievalFailureException {

  public MalformedSleepDataException(Throwable cause) {
    super("Garmin sleep data could not be read as a JSON object.", cause);
  }
}
