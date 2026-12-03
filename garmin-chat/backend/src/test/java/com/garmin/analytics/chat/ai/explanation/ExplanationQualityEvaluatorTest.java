package com.garmin.analytics.chat.ai.explanation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.garmin.analytics.chat.ai.explanation.EvidenceExplainer.Candidate;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Assessment;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Evaluation;
import com.garmin.analytics.chat.ai.explanation.ExplanationEvaluator.Failure;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor;
import com.garmin.analytics.chat.ai.model.ChatModelExecutor.Result;
import com.garmin.analytics.chat.ai.prompt.GarminChatPromptFactory;
import com.garmin.analytics.chat.execution.ChatExecutionContext;
import com.garmin.analytics.chat.model.QueryEvidence;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.prompt.Prompt;

class ExplanationQualityEvaluatorTest {

  private final ChatModelExecutor model = mock(ChatModelExecutor.class);
  private final GarminChatPromptFactory prompts = mock(GarminChatPromptFactory.class);
  private final Prompt prompt = mock(Prompt.class);
  private final QueryEvidence evidence = mock(QueryEvidence.class);
  private final ChatExecutionContext context =
      new ChatExecutionContext(System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
  private final ExplanationQualityEvaluator judge =
      new ExplanationQualityEvaluator(model, prompts, new ObjectMapper());

  private void setup(String answer) {
    when(prompts.explanationEvaluation(eq("question"), eq(answer), eq(evidence)))
        .thenReturn(prompt);
    when(model.fits(prompt)).thenReturn(true);
  }

  @Test
  void acceptsStrictValidJsonOnly() {
    setup("answer");
    when(model.call(eq(prompt), eq(context))).thenReturn(
        new Result("{\"evaluation\":\"PASS\",\"feedback\":\"\"}", false, false));
    assertThat(judge.evaluate("question", "answer", evidence, context).evaluation())
        .isEqualTo(ExplanationQualityEvaluator.Evaluation.PASS);
  }

  @Test
  void rejectsMalformedAndToolCallResponses() {
    setup("answer");
    when(model.call(eq(prompt), eq(context))).thenReturn(new Result("not json", false, false));
    assertThat(judge.evaluate("question", "answer", evidence, context).evaluation())
        .isEqualTo(ExplanationQualityEvaluator.Evaluation.FAIL);
    when(model.call(eq(prompt), eq(context))).thenReturn(
        new Result("{\"evaluation\":\"PASS\",\"feedback\":\"\"}", false, true));
    assertThat(judge.evaluate("question", "answer", evidence, context).evaluation())
        .isEqualTo(ExplanationQualityEvaluator.Evaluation.FAIL);
  }

  @Test
  void preservesDeterministicFactGateEvenWhenQualityWouldPass() {
    var facts = mock(ExplanationEvaluator.class);
    var explainer = mock(EvidenceExplainer.class);
    var candidate = new Candidate("bad facts", false, false);
    when(facts.evaluate(eq(candidate), eq(evidence), any()))
        .thenReturn(new Assessment(Evaluation.NEEDS_IMPROVEMENT, Failure.WRONG_VALUE));
    when(explainer.generate(eq("question"), eq(evidence), any(), eq(context)))
        .thenReturn(Optional.empty());
    var optimizer = new EvaluatorOptimizer(facts, explainer, judge, true);
    var result = optimizer.evaluateAndRevise("question", evidence,
        LocalDate.parse("2026-11-16"), candidate, context);
    assertThat(result.evaluation()).isEqualTo(Evaluation.NEEDS_IMPROVEMENT);
    verify(model, never()).call(any(), any());
  }

  @Test
  void qualityNeedsImprovementTriggersAtMostOneRevision() {
    var facts = mock(ExplanationEvaluator.class);
    var explainer = mock(EvidenceExplainer.class);
    var first = new Candidate("answer", false, false);
    var revised = new Candidate("improved", false, false);
    when(facts.evaluate(any(), eq(evidence), any()))
        .thenReturn(new Assessment(Evaluation.PASS, Failure.NONE));
    setup("answer");
    when(prompts.explanationEvaluation(eq("question"), eq("improved"), eq(evidence)))
        .thenReturn(prompt);
    when(model.call(eq(prompt), eq(context)))
        .thenReturn(new Result("{\"evaluation\":\"NEEDS_IMPROVEMENT\",\"feedback\":\"Be concise\"}", false, false))
        .thenReturn(new Result("{\"evaluation\":\"PASS\",\"feedback\":\"\"}", false, false));
    when(explainer.generate(eq("question"), eq(evidence), eq("Be concise"), eq(context)))
        .thenReturn(Optional.of(revised));
    var optimizer = new EvaluatorOptimizer(facts, explainer, judge, true);
    var result = optimizer.evaluateAndRevise("question", evidence,
        LocalDate.parse("2026-11-16"), first, context);
    assertThat(result.evaluation()).isEqualTo(Evaluation.PASS);
    assertThat(result.verifiedText()).isEqualTo("improved");
    verify(explainer).generate(eq("question"), eq(evidence), eq("Be concise"), eq(context));
  }
}
