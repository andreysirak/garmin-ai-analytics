package com.garmin.analytics.chat.controller;

import com.garmin.analytics.chat.ai.model.exception.ChatModelUnavailableException;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.client.RestClientException;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = GarminChatController.class)
public class ChatExceptionHandler {

  @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
  public ProblemDetail invalidRequest(Exception failure) {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.BAD_REQUEST, "Provide a nonblank message in a JSON object.");
  }

  @ExceptionHandler(ChatModelUnavailableException.class)
  public ResponseEntity<ProblemDetail> chatUnavailable(ChatModelUnavailableException failure) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "10")
        .body(ProblemDetail.forStatusAndDetail(
            HttpStatus.SERVICE_UNAVAILABLE, failure.getMessage()));
  }

  @ExceptionHandler({RestClientException.class, TransientAiException.class,
      NonTransientAiException.class})
  public ResponseEntity<ProblemDetail> modelTransportError(RuntimeException failure) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "10")
        .body(ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
            "The chat model is unavailable or took too long to respond. Please retry shortly."));
  }

  @ExceptionHandler(RuntimeException.class)
  public ProblemDetail unexpectedError(RuntimeException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
        "The chat request could not be completed.");
  }

  @ExceptionHandler(DataAccessException.class)
  public ProblemDetail readingsUnavailable(DataAccessException failure) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
        "Garmin readings could not be loaded. Check the database and read-only account.");
  }
}
