package com.garmin.analytics.chat.diagnostics;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.cfg.DateTimeFeature;

@Component
public class ChatDiagnostics {

  private static final Logger log = LoggerFactory.getLogger(ChatDiagnostics.class);
  private static final Logger trace = LoggerFactory.getLogger("garmin.chat.diagnostics");

  private final ObjectWriter json;

  public ChatDiagnostics(ObjectMapper mapper) {
    this.json = mapper.writer().without(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS);
  }

  public boolean enabled() {
    return trace.isDebugEnabled();
  }

  public void record(String event, Object value) {
    if (enabled()) {
      try {
        trace.debug("event={} data={}", event, json.writeValueAsString(value));
      } catch (JacksonException failure) {
        log.warn("diagnostic_serialization_failed event={}", event);
      }
    }
  }
}
