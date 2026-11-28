package com.garmin.analytics.chat.ai.routing;

import com.garmin.analytics.chat.execution.ChatDeadline;

/** Interprets a question and returns a validated application decision. */
public interface QuestionRouter {

  RoutingDecision route(String question, ChatDeadline deadline);
}
