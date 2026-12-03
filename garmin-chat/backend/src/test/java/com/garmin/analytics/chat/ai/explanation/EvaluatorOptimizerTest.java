package com.garmin.analytics.chat.ai.explanation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor.Result;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.execution.exception.ChatRequestInterruptedException;
import com.garmin.analytics.chat.model.QueryEvidence;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;

class EvaluatorOptimizerTest {

  private final ChatModelExecutor model = mock(ChatModelExecutor.class);
  private final GarminChatPromptFactory prompts = mock(GarminChatPromptFactory.class);
  private final EvidenceExplainer generator = mock(EvidenceExplainer.class);
  private final QueryEvidence evidence = mock(QueryEvidence.class);
  private final Prompt prompt = mock(Prompt.class);
  private final ChatExecutionContext context =
      new ChatExecutionContext(System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
  private final EvaluatorOptimizer optimizer =
      new EvaluatorOptimizer(model, prompts, new ObjectMapper(), generator);
  private final Candidate first = new Candidate("First answer", false, false);

  private void acceptPrompt(String text) {
    when(prompts.explanationEvaluation(eq("question"), eq(text), eq(evidence)))
        .thenReturn(prompt);
    when(model.fits(prompt)).thenReturn(true);
  }

  private static Result verdict(String status, String feedback) {
    return new Result("{\"evaluation\":\"" + status + "\",\"feedback\":\""
        + feedback + "\"}", false, false);
  }

  @Test
  void acceptsFirstAnswerWhenJudgePasses() {
    acceptPrompt(first.text());
    when(model.call(eq(prompt), eq(context))).thenReturn(verdict("PASS", ""));
    var answer = optimizer.evaluateAndRevise("question", evidence, first, context);
    assertThat(answer.evaluation()).isEqualTo(EvaluatorOptimizer.Verdict.PASS);
    assertThat(answer.verifiedText()).isEqualTo("First answer");
    verifyNoInteractions(generator);
  }

  @Test
  void revisesExactlyOnceUsingJudgeFeedbackAndReviewsRevisionAgain() {
    var revised = new Candidate("Improved answer", false, false);
    acceptPrompt(first.text());
    when(prompts.explanationEvaluation(eq("question"), eq(revised.text()), eq(evidence)))
        .thenReturn(prompt);
    when(model.call(eq(prompt), eq(context))).thenReturn(
        verdict("NEEDS_IMPROVEMENT", "Remove unsupported claims."),
        verdict("PASS", ""));
    when(generator.generate(eq("question"), eq(evidence),
        eq("Remove unsupported claims."), eq(context))).thenReturn(Optional.of(revised));
    var answer = optimizer.evaluateAndRevise("question", evidence, first, context);
    assertThat(answer.evaluation()).isEqualTo(EvaluatorOptimizer.Verdict.PASS);
    assertThat(answer.verifiedText()).isEqualTo("Improved answer");
    verify(generator).generate("question", evidence, "Remove unsupported claims.", context);
    verify(model, org.mockito.Mockito.times(2)).call(prompt, context);
  }

  @Test
  void rejectsIfRevisedTextStillNeedsImprovementWithoutThirdAttempt() {
    acceptPrompt(first.text());
    when(model.call(eq(prompt), eq(context))).thenReturn(
        verdict("NEEDS_IMPROVEMENT", "Shorten it."),
        verdict("NEEDS_IMPROVEMENT", "Still unclear."));
    when(generator.generate(eq("question"), eq(evidence), eq("Shorten it"), eq(context)))
        .thenReturn(Optional.of(new Candidate(first.text(), false, false)));
    var answer = optimizer.evaluateAndRevise("question", evidence, first, context);
    assertThat(answer.evaluation()).isEqualTo(EvaluatorOptimizer.Verdict.NEEDS_IMPROVEMENT);
    assertThat(answer.verifiedText()).isNull();
    verify(model, org.mockito.Mockito.times(2)).call(prompt, context);
  }

  @Test
  void refusesMalformedVerdictsAndUnexpectedJudgeToolCalls() {
    acceptPrompt(first.text());
    for (var result : new Result[] {
        new Result("not-json", false, false),
        new Result("{\"evaluation\":\"PASS\",\"feedback\":\"\",\"extra\":1}", false, false),
        new Result("{\"evaluation\":\"PASS\",\"feedback\":\"\"}", false, true),
        new Result("{\"evaluation\":\"PASS\",\"feedback\":\"\"}", true, false),
        new Result("{\"evaluation\":\"NEEDS_IMPROVEMENT\",\"feedback\":\"\"}", false, false)
    }) {
      when(model.call(eq(prompt), eq(context))).thenReturn(result);
      assertThat(optimizer.evaluateAndRevise("question", evidence, first, context).evaluation())
          .isEqualTo(EvaluatorOptimizer.Verdict.FAIL);
    }
    verifyNoInteractions(generator);
  }

  @Test
  void rejectsBadCandidateBeforeCallingJudge() {
    var malformed = new Candidate("No text", true, false);
    assertThat(optimizer.evaluateAndRevise("question", evidence, malformed, context).evaluation())
        .isEqualTo(EvaluatorOptimizer.Verdict.FAIL);
    verifyNoInteractions(model, prompts, generator);
  }

  @Test
  void cannotAcceptAnAnswerAfterRequestCancellation() {
    context.cancel();
    assertThatThrownBy(() -> optimizer.evaluateAndRevise("question", evidence, first, context))
        .isInstanceOf(ChatRequestInterruptedException.class);
    verifyNoInteractions(model, prompts, generator);
  }

  @Test
  void doesNotReviseWhenJudgeRejectsCandidate() {
    acceptPrompt(first.text());
    when(model.call(eq(prompt), eq(context))).thenReturn(verdict("FAIL", "Unsupported facts."));
    var answer = optimizer.evaluateAndRevise("question", evidence, first, context);
    assertThat(answer.evaluation()).isEqualTo(EvaluatorOptimizer.Verdict.FAIL);
    assertThat(answer.verifiedText()).isNull();
    verifyNoInteractions(generator);
  }
}
