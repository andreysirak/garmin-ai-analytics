package com.garmin.analytics.chat.diagnostics;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

@Component
public class ChatDiagnostics {

  private static final Logger log = LoggerFactory.getLogger(ChatDiagnostics.class);
  private static final Logger trace = LoggerFactory.getLogger("garmin.chat.diagnostics");

  private final ObjectWriter json;
  private final boolean payloadLoggingEnabled;

  /** Constructor for standalone tests with sensitive payload logging disabled. */
  public ChatDiagnostics(ObjectMapper mapper) {
    this(mapper, false);
  }

  @Autowired
  public ChatDiagnostics(ObjectMapper mapper,
      @Value("${garmin.chat.payload-logging.enabled:false}") boolean payloadLoggingEnabled) {
    this.json = mapper.writer().without(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    this.payloadLoggingEnabled = payloadLoggingEnabled;
  }

  public boolean enabled() {
    return payloadLoggingEnabled || trace.isDebugEnabled();
  }

  public void record(String event, Object value) {
    if (enabled()) {
      try {
        String data = json.writeValueAsString(value);
        // INFO payloads are explicitly opted into: never enabled in shared deployments.
        if (payloadLoggingEnabled) {
          log.info("chat_payload event={} data={}", event, data);
        }
        if (trace.isDebugEnabled()) {
          trace.debug("event={} data={}", event, data);
        }
      } catch (JsonProcessingException failure) {
        log.warn("diagnostic_serialization_failed event={}", event);
      }
    }
  }
}
