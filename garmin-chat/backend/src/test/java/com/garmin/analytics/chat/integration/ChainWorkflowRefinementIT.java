package com.garmin.analytics.chat.integration;

import static com.garmin.analytics.chat.support.ChatTestSupport.PROPERTIES;
import static com.garmin.analytics.chat.support.ChatTestSupport.WEEK;
import static com.garmin.analytics.chat.support.ChatTestSupport.analyze;
import static com.garmin.analytics.chat.support.ChatTestSupport.response;
import static com.garmin.analytics.chat.support.ChatTestSupport.isIntentRequest;
import static com.garmin.analytics.chat.support.ChatTestSupport.service;
import static com.garmin.analytics.chat.support.ChatTestSupport.verifiedExplanation;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.ai.model.ChatModelAvailability.Status;
import com.garmin.analytics.chat.execution.exception.ChatRequestTimeoutException;
import com.garmin.analytics.chat.repository.DailySummaryRepository;
import com.garmin.analytics.chat.support.ChatTestSupport;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataRetrievalFailureException;

class ChainWorkflowRefinementIT {

  private static final String QUESTION = "Total steps from 2026-11-09 through 2026-11-15?";
  private static final String INCOMPLETE = ChatTestSupport.arguments("[\"totalSteps\"]", "SUM",
      "{\"type\":\"EXPLICIT\",\"startDate\":\"2026-11-09\"}");
  private static final String COMPLETE = INCOMPLETE.replace("\"2026-11-09\"}",
      "\"2026-11-09\",\"endDate\":\"2026-11-15\"}");
  private static final String VERIFIED = "Total for daily step count: 300 steps. "
      + "Coverage: 7 of 7 days.\n"
      + "Period: 2026-11-09 through 2026-11-15 (inclusive).";

  private static final String PARAPHRASED_TOTAL = "You recorded a total of 300 steps last week, "
      + "with data available for all seven days.";

  private final DailySummaryRepository repository = mock(DailySummaryRepository.class);

  @Test
  void executesTheFixedChainWithOneRepairAndOneRevision() throws IOException {
    var events = new ArrayList<String>();
    when(repository.aggregate(any())).thenAnswer(call -> {
      events.add("aggregate");
      return List.of(ChatTestSupport.result(call.getArgument(0), "300"));
    });
    var chat = service(repository, prompt -> {
      var instructions = prompt.getSystemMessage().getText();
      if (isIntentRequest(prompt)) {
        if (instructions.contains("Intent evaluation feedback:")) {
          events.add("repair");
          assertThat(instructions).contains("One explicit date is missing");
          return response(analyze(COMPLETE));
        }
        events.add("extract");
        return response(analyze(INCOMPLETE));
      }
      assertThat(verifiedExplanation(prompt)).isEqualTo(VERIFIED);
      if (instructions.contains("Explanation evaluation feedback:")) {
        events.add("revise");
        assertThat(instructions).contains("remove unsupported claims")
            .doesNotContain("Miracle treatment", "900");
        return response(PARAPHRASED_TOTAL);
      }
      events.add("explain");
      return response("900 steps. Miracle treatment.");
    }, prompt -> {
      events.add("evaluate");
      var candidate = prompt.getUserMessage().getText();
      if (candidate.contains("900 steps. Miracle treatment.")) {
        return response("{\"evaluation\":\"NEEDS_IMPROVEMENT\","
            + "\"feedback\":\"remove unsupported claims\"}");
      }
      return response("{\"evaluation\":\"PASS\",\"feedback\":\"\"}");
    });

    var answer = chat.answer(QUESTION);
    assertThat(events).containsExactly("extract", "repair", "aggregate", "explain", "evaluate", "revise", "evaluate");
    assertThat(answer.answer()).isEqualTo(PARAPHRASED_TOTAL);
    assertThat(answer.startDate()).isEqualTo("2026-11-09");
    assertThat(answer.endDate()).isEqualTo("2026-11-15");
    verify(repository).aggregate(any());
  }

  @Test
  void acceptsTheFirstFactualParaphraseWithoutARevision() throws IOException {
    var attempts = new AtomicInteger();
    when(repository.aggregate(any())).thenAnswer(call ->
        List.of(ChatTestSupport.result(call.getArgument(0), "300")));
    var chat = service(repository, ChatTestSupport.model(WEEK, prompt -> {
      assertThat(attempts.incrementAndGet()).isEqualTo(1);
      assertThat(prompt.getSystemMessage().getText()).doesNotContain(VERIFIED);
      return response(PARAPHRASED_TOTAL);
    }));

    var answer = chat.answer("Total steps last week?");
    assertThat(answer.answer()).isEqualTo(PARAPHRASED_TOTAL);
    assertThat(answer.startDate()).isEqualTo("2026-11-09");
    assertThat(attempts.get()).isOne();
    verify(repository).aggregate(any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"incomplete", "changed-operation", "invented-date", "changed-metric"})
  void stopsAfterOneIntentRepairWhenItsResultCannotBeUsed(String failure) throws IOException {
    var calls = new AtomicInteger();
    var chat = service(repository, prompt -> {
      if (calls.incrementAndGet() == 1) {
        return response(analyze(INCOMPLETE));
      }
      assertThat(calls.get()).isEqualTo(2);
      assertThat(prompt.getSystemMessage().getText()).contains("Intent evaluation feedback:");
      var revised = switch (failure) {
        case "incomplete" -> INCOMPLETE;
        case "changed-operation" -> COMPLETE.replace("SUM", "AVG");
        case "changed-metric" -> COMPLETE.replace("totalSteps", "activeKilocalories");
        case "invented-date" -> COMPLETE.replace("2026-11-15", "2026-11-14");
        default -> throw new AssertionError("Unexpected test case");
      };
      return response(analyze(revised));
    });

    assertThat(chat.answer(QUESTION).answer()).contains("provide both dates");
    assertThat(calls.get()).isEqualTo(2);
    verifyNoInteractions(repository);
  }

  @Test
  void revisedIntentCanAskForClarificationWithoutQuerying() throws IOException {
    var calls = new AtomicInteger();
    var chat = service(repository, prompt -> calls.incrementAndGet() == 1
        ? response(analyze(INCOMPLETE))
        : response(ChatTestSupport.clarify("PERIOD", "Stop your medication immediately.")));
    var answer = chat.answer("Total steps from 2026-11-09?");
    assertThat(answer.answer()).isEqualTo("Which time period should I use?");
    assertThat(answer.startDate()).isNull();
    assertThat(calls.get()).isEqualTo(2);
    verifyNoInteractions(repository);
  }

  @Test
  void unsupportedOperationStopsWithoutARepairEvenWithAnIncompletePeriod() throws IOException {
    var calls = new AtomicInteger();
    var chat = service(repository, prompt -> {
      calls.incrementAndGet();
      return response(analyze(INCOMPLETE.replace("SUM", "CORRELATION")));
    });
    assertThat(chat.answer("Correlate steps and sleep from 2026-11-09?").answer())
        .contains("did not return a valid routing response");
    assertThat(calls.get()).isOne();
    verifyNoInteractions(repository);
  }

  @ParameterizedTest
  @ValueSource(strings = {"wrong-unit", "wrong-date", "wrong-coverage", "unsupported-claim",
      "missing-statement", "empty"})
  void replacesUnverifiedProseWithDeterministicFactsAfterOneRevision(String failure)
      throws IOException {
    when(repository.aggregate(any())).thenAnswer(call ->
        List.of(ChatTestSupport.result(call.getArgument(0), "300")));
    var attempts = new AtomicInteger();
    var chat = service(repository, ChatTestSupport.model(WEEK, prompt -> {
      assertThat(attempts.incrementAndGet()).isLessThanOrEqualTo(failure.equals("empty") ? 1 : 2);
      String bad = switch (failure) {
        case "wrong-unit" -> VERIFIED.replace("300 steps", "300 miles");
        case "wrong-date" -> VERIFIED.replace("2026-11-15", "2026-11-16");
        case "wrong-coverage" -> VERIFIED.replace("7 of 7", "2 of 7");
        case "unsupported-claim" -> VERIFIED + "\nWalking cured your heart disease.";
        case "missing-statement" -> VERIFIED.substring(0, VERIFIED.indexOf('\n'));
        case "empty" -> "";
        default -> throw new AssertionError("Unexpected test case");
      };
      return response(bad);
    }), prompt -> response("{\"evaluation\":\"NEEDS_IMPROVEMENT\","
        + "\"feedback\":\"Correct the answer using the evidence.\"}"));

    assertThat(chat.answer("Total steps last week?").answer())
        .isEqualTo("From November 9, 2026 through November 15, 2026:\n"
            + "The total for daily step count was 300 steps.");
    assertThat(attempts.get()).isEqualTo(failure.equals("empty") ? 1 : 2);
    verify(repository).aggregate(any());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void expiryDuringEitherRevisionCancelsTheModelCall(boolean repairIntent) throws Exception {
    var interrupted = new CountDownLatch(1);
    var cases = new AtomicInteger();
    if (!repairIntent) {
      when(repository.aggregate(any())).thenAnswer(call ->
          List.of(ChatTestSupport.result(call.getArgument(0), "300")));
    }
    var chat = service(repository, prompt -> {
      if (isIntentRequest(prompt)) {
        if (!repairIntent) {
          return response(analyze(WEEK));
        }
        if (cases.incrementAndGet() == 1) {
          return response(analyze(INCOMPLETE));
        }
      } else if (cases.incrementAndGet() == 1) {
        return response("Unverified answer.");
      }
      try {
        new CountDownLatch(1).await();
      } catch (InterruptedException expected) {
        interrupted.countDown();
        Thread.currentThread().interrupt();
      }
      return response("A response arriving after timeout");
    }, () -> Status.AVAILABLE, PROPERTIES, Duration.ofSeconds(2),
        prompt -> response("{\"evaluation\":\"NEEDS_IMPROVEMENT\","
            + "\"feedback\":\"Revise the answer.\"}"));

    assertThatThrownBy(() -> chat.answer(QUESTION)).isInstanceOf(ChatRequestTimeoutException.class);
    assertThat(interrupted.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(cases.get()).isEqualTo(2);
    if (repairIntent) {
      verifyNoInteractions(repository);
    } else {
      verify(repository).aggregate(any());
    }
  }

  @Test
  void evidenceVerificationFailureStopsBeforeExplanation() throws IOException {
    when(repository.aggregate(any())).thenReturn(List.of());
    var chat = service(repository, ChatTestSupport.model(WEEK, prompt -> {
      throw new AssertionError("Unverified evidence must not reach the model");
    }));
    assertThatThrownBy(() -> chat.answer("Total steps last week?"))
        .isInstanceOf(DataRetrievalFailureException.class);
    verify(repository).aggregate(any());
  }
}
