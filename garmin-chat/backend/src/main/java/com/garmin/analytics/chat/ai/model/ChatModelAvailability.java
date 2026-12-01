package com.garmin.analytics.chat.ai.model;

import com.garmin.analytics.chat.ai.model.exception.ChatModelUnavailableException;

public interface ChatModelAvailability {

  Status status();

  default void requireAvailable() {
    switch (status()) {
      case AVAILABLE, CAPABILITIES_UNKNOWN -> { }
      case UNAVAILABLE -> throw new ChatModelUnavailableException(null);
      case TEXT_GENERATION_UNSUPPORTED -> throw ChatModelUnavailableException.textGenerationUnsupported();
    }
  }

  /** Metadata about accessibility and text generation. Native schema support is verified separately. */
  enum Status {
    AVAILABLE, CAPABILITIES_UNKNOWN, UNAVAILABLE, TEXT_GENERATION_UNSUPPORTED
  }
}
