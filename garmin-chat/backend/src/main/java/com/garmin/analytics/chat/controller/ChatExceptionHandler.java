package com.garmin.analytics.chat.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(assignableTypes = {GarminChatController.class, ConversationController.class})
public class ChatExceptionHandler {
  private static final Logger LOG = LoggerFactory.getLogger(ChatExceptionHandler.class);

  @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
      MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class})
  public ProblemDetail invalidRequest(Exception failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
        "Check the message, request ID, conversation ID and pagination parameters.");
  }

  @ExceptionHandler(ResponseStatusException.class)
  public ProblemDetail rejected(ResponseStatusException failure) {
    return ProblemDetail.forStatusAndDetail(failure.getStatusCode(), failure.getReason());
  }

  @ExceptionHandler({RestClientException.class, TransientAiException.class,
      NonTransientAiException.class})
  public ResponseEntity<ProblemDetail> modelTransportError(RuntimeException failure) {
    LOG.warn("Chat request failed ({})", failure.getClass().getSimpleName());
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "10")
        .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
            "Model unavailable. Check history before submitting another request."));
  }

  @ExceptionHandler(RuntimeException.class)
  public ProblemDetail unexpectedError(RuntimeException failure) {
    LOG.warn("Chat request failed ({})", failure.getClass().getSimpleName());
    return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
        "Request failed. Reload history to check the result.");
  }

  @ExceptionHandler(DataAccessException.class)
  public ProblemDetail readingsUnavailable(DataAccessException failure) {
    LOG.warn("Database request failed ({})", failure.getClass().getSimpleName());
    return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
        "Database unavailable. Reload history to check the result.");
  }
}
