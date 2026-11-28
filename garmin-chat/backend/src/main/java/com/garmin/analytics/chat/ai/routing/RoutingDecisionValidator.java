package com.garmin.analytics.chat.ai.routing;

import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import org.springframework.stereotype.Component;

/** Validates route-specific fields without interpreting the user's question. */
@Component
public class RoutingDecisionValidator {

  private static final int MAX_CLARIFICATION_LENGTH = 240;

  public void validateShape(RoutingOutput output) {
    boolean consistent = switch (output.route()) {
      case ANALYZE -> output.selection() != null && output.target() == null
          && output.question() == null && output.reason() == null;
      case CLARIFY -> output.selection() == null && output.target() != null
          && output.question() != null && !output.question().isBlank()
          && output.question().length() <= MAX_CLARIFICATION_LENGTH && output.reason() == null;
      case UNSUPPORTED -> output.selection() == null && output.target() == null
          && output.question() == null && output.reason() != null;
    };
    if (!consistent) {
      throw new InvalidAnalyticsRequest("The model returned an inconsistent routing decision. "
          + "Please try rephrasing your question.");
    }
  }
}
