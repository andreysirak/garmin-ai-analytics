package com.garmin.analytics.chat.service.impl;

import com.garmin.analytics.chat.ai.model.ChatModelAvailability;
import com.garmin.analytics.chat.ai.model.exception.ChatModelUnavailableException;
import com.garmin.analytics.chat.analytics.exception.InvalidAnalyticsRequest;
import com.garmin.analytics.chat.config.ChatExecutionProperties;
import com.garmin.analytics.chat.config.GarminChatProperties;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.model.ChatAnswer;
import com.garmin.analytics.chat.service.GarminChatService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.stereotype.Service;

@Service
public class GarminChatServiceImpl implements GarminChatService {

  // Retain the logger category used by existing execution diagnostics.
  private static final Logger executionLog =
      LoggerFactory.getLogger("com.garmin.analytics.chat.execution.ChatRequestExecutor");
  private static final String REQUEST_ID = "chatRequestId";

  private final long timeoutNanos;
  private final ChatClient chatClient;
  private final ChatModelAvailability modelAvailability;
  private final GarminChatProperties properties;
  private final Clock clock;

  public GarminChatServiceImpl(ChatExecutionProperties executionProperties,
      ChatClient garminChatClient, ChatModelAvailability modelAvailability,
      GarminChatProperties properties, Clock clock) {
    this.timeoutNanos = executionProperties.timeout().toNanos();
    this.chatClient = garminChatClient;
    this.modelAvailability = modelAvailability;
    this.properties = properties;
    this.clock = clock;
  }

  @Override
  public ChatAnswer answer(String question) {
    long started = System.nanoTime();
    var executionContext = new ChatExecutionContext(started + timeoutNanos);
    String requestId = UUID.randomUUID().toString();
    String previousId = MDC.get(REQUEST_ID);
    MDC.put(REQUEST_ID, requestId);
    executionLog.info("chat_started");
    try {
      executionContext.check();
      var task = submit(question, executionContext, requestId);
      ChatAnswer result = await(task, executionContext);
      executionLog.info("chat_completed model_calls={} elapsed_ms={}",
          executionContext.modelCalls(), elapsedMillis(started));
      return result;
    } catch (RuntimeException failure) {
      executionLog.warn("chat_failed error_type={} model_calls={} elapsed_ms={}",
          failure.getClass().getSimpleName(), executionContext.modelCalls(),
          elapsedMillis(started));
      throw failure;
    } finally {
      restoreRequestId(previousId);
    }
  }

  private FutureTask<ChatAnswer> submit(String question, ChatExecutionContext executionContext,
      String requestId) {
    // Synchronous model and JDBC calls can outlast the caller's remaining budget.
    var task = new FutureTask<>(() -> {
      try (var correlation = MDC.putCloseable(REQUEST_ID, requestId)) {
        executionContext.check();
        ChatAnswer result = executionContext.run(() -> askModel(question, executionContext));
        executionContext.check();
        return result;
      }
    });
    Thread.startVirtualThread(task);
    return task;
  }

  private static ChatAnswer await(FutureTask<ChatAnswer> task,
      ChatExecutionContext executionContext) {
    try {
      return task.get(executionContext.remainingNanos(), TimeUnit.NANOSECONDS);
    } catch (TimeoutException expired) {
      cancel(task, executionContext);
      throw new ChatRequestTimeoutException(expired);
    } catch (InterruptedException interrupted) {
      cancel(task, executionContext);
      Thread.currentThread().interrupt();
      throw new ChatRequestInterruptedException(interrupted);
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof RuntimeException runtime) {
        throw runtime;
      }
      if (failure.getCause() instanceof Error error) {
        throw error;
      }
      throw new IllegalStateException("Unexpected chat worker failure", failure);
    }
  }

  private static void cancel(FutureTask<ChatAnswer> task, ChatExecutionContext executionContext) {
    executionContext.cancel();
    task.cancel(true);
  }

  private static void restoreRequestId(String previousId) {
    if (previousId == null) {
      MDC.remove(REQUEST_ID);
    } else {
      MDC.put(REQUEST_ID, previousId);
    }
  }

  private static long elapsedMillis(long started) {
    return (System.nanoTime() - started) / 1_000_000;
  }

  private ChatAnswer askModel(String question, ChatExecutionContext executionContext) {
    modelAvailability.requireAvailable();
    executionContext.check();
    var today = LocalDate.now(clock.withZone(properties.timezone()));
    try {
      var response = chatClient.prompt()
          .system(spec -> spec.param("today", today).param("timezone", properties.timezone())
              .param("maxQueryDays", properties.maxQueryDays()))
          .user(question)
          .call().chatResponse();
      executionContext.check();
      var generation = response.getResult();
      String answer = generation.getOutput().getText();
      if (response.hasToolCalls() || answer == null || answer.isBlank()
          || "length".equalsIgnoreCase(generation.getMetadata().getFinishReason())
          || ToolCallLimitExceededException.FINISH_REASON.equals(
              generation.getMetadata().getFinishReason())) {
        throw new ChatModelUnavailableException(null);
      }
      var range = executionContext.readingsRange();
      return new ChatAnswer(answer, range == null ? null : range.startDate(),
          range == null ? null : range.endDate());
    } catch (InvalidAnalyticsRequest tooLarge) {
      return new ChatAnswer(tooLarge.getMessage(), null, null);
    }
  }
}
