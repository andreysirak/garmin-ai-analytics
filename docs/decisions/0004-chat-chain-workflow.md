# ADR 0004. Use a fixed analytical chain with bounded refinement

**Status** Proposed in [PR #92](https://github.com/andreysirak/garmin-ai-analytics/pull/92) under [Issue #93](https://github.com/andreysirak/garmin-ai-analytics/issues/93). Supersedes [ADR 0003](0003-chat-analytics-dispatch.md).

## Decision

`GarminChatServiceImpl` is the sole application orchestrator and implements
the existing `GarminChatService` interface used by the controller. Chain
Workflow names the fixed sequence, so a separate `ChainWorkflow` service
would duplicate that responsibility. The service extracts intent, validates it,
runs scalar aggregation, verifies the evidence, generates and evaluates an
explanation, and completes the response. The validation gates can end a
request early. They cannot select a different analytical workflow or change
the order of the subsequent steps. The model cannot specify steps, SQL,
a profile, a Java class, or a tool. The current operation is called directly.
See the [workflow diagram](../architecture.md#garmin-chat-workflow) and the
[Spring AI examples](https://github.com/spring-projects/spring-ai-examples/tree/main/agentic-patterns).

## Intent and evidence

`IntentExtractor` calls Spring AI structured output. `IntentValidator`
checks the response shape, metric/calculation combinations and inclusive date
range. Clarification and unsupported intent produce server-authored responses
before SQL. Malformed output and invalid selections produce controlled failures.

`IntentRefinement` permits one repair only for a missing endpoint in an
otherwise valid explicit date selection. Java revalidates the revised response.
A revised analysis must preserve the metric list, calculation, period type and
supplied date. Both ISO dates must appear in the original question.
`MetricAggregationService` calls fixed, read-only SQL. `EvidenceValidator`
checks the returned measurements, dates, units and coverage before the model
sees them. No-data evidence ends the request with the selected dates.

## Explanation evaluation

`EvidenceExplainer` generates prose from the verified evidence. The
`ExplanationEvaluator` parses supported factual phrasings for readings,
aggregations, units, dates and coverage. For example, “You averaged 8,200
steps per day last week, with data available for all seven days” passes
when those claims match. It compares numbers as decimals, resolves relative
phrases with the same calendar rules as intent validation, and checks coverage
against the associated metric. Incomplete totals must be labeled partial.
Additional clauses and unsupported claims fail validation.

The grammar is intentionally limited to supported English phrasings. A valid
paraphrase outside the grammar can still be rejected. Rejection of an unknown
clause preserves the safety boundary. The checker can establish consistency
with the verified evidence for the accepted intent. It cannot establish that
the model interpreted every natural-language question correctly.

- **PASS** accepts the explanation if all clauses are verified and every metric
  has a value or explicit no-reading statement, coverage, and a verified period.
- **NEEDS_IMPROVEMENT** provides actionable feedback for a missing or rejected
  fact. `EvaluatorOptimizer` allows one revision and evaluates it with the same
  rules. If the revision still needs improvement or cannot fit the prompt
  budget, the service returns a deterministic summary from the evidence.
- **FAIL** stops refinement for an unexpected tool call and returns the existing
  controlled failure. If the initial prompt cannot fit the evidence, the
  existing context-limit guidance applies.

A separate structured Spring AI judge could help rank clarity or suggest more
specific revision feedback. Its `PASS` could not authorize prose whose facts
Java cannot verify. It would also add a model call and inherit the model's
grounding limits. This revision keeps verification deterministic pending
measured live benefit for a judge. The action feedback contains no raw
candidate text or private evidence.

## Model integration

The application depends on focused intent and explanation capabilities.
Spring AI's `ChatModel` is the provider boundary and `ChatClient` supplies
model interaction. A second provider gateway would duplicate those contracts.
`OllamaChatConfiguration` shares one configured client across two static
executors, one for intent and one for explanation. Changing the model for a
task would change that wiring. Specialized agents could later reuse the same
model boundary and trusted analytics separately from this chain.

`GarminChatPromptFactory` owns prompt content. The renamed
`garmin-intent-extraction-system.txt` retains its original text. Configuration
owns Ollama's native `format` for the intent schema, the output limit, and the
disabled tool-execution flag. The explanation uses the same generation
settings without the schema. The pinned integration keeps Ollama options in
configuration to preserve its wire and trace representation.
`PromptBudget` accounts for the configured schema size and estimates message
size conservatively in UTF-8 bytes for this local model. This is a heuristic
that needs review if the model, tokenizer or message format changes.

`ChatModelExecutor` executes one model call with the request context and
checks the deadline around that call. It exposes text, truncation, and
unexpected tool-call status. Registering `ChatModelTurnAdvisor` once on the
client preserves per-call accounting, correlation, transport error mapping
and scoped diagnostics. The overall lifecycle remains with
`ChatRequestExecutor`.

Availability uses Ollama's lightweight `/api/show`. Explicit metadata that
rules out text generation is incompatible. Missing or empty metadata leaves
capability compatibility unknown and allows an attempt. Actuator uses the
existing `ollamaModel` endpoint and `model` and `initialization` keys. Its
available status describes metadata readiness. The opt-in
[`OllamaIntentSmokeIT`](../../garmin-chat/docs/testing.md#live-ollama-structured-output)
tests the actual schema, generation, strict parser and deterministic intent
validator. Every production response goes through those same validation
steps. Future tool-using agents would supply their own capability requirements.

The external `route` JSON key and enum values, frozen evaluation fixtures,
existing diagnostic event names, and the safe HTTP error contract are
retained. The internal Java intent types describe resolution outcomes.

## Execution and errors

`ChatRequestExecutor` owns the request scope, propagates the correlation ID
and runs the service's sequential work on one virtual thread. The sole
workflow callback hands the work to that executor so it can cancel the worker
on expiry or interruption. `ChatExecutionContext` carries deadline,
cancellation and model-call accounting. The maximum remains four model turns
across intent extraction and repair, and explanation generation and revision.
Evaluation checks the same deadline before and after verification. Database,
model and timeout failures retain their causes and follow the centralized HTTP
mapping. Standalone evaluation fixtures and base prompt contracts stay
independent of runtime verification.

The callback is the submission boundary. The worker receives an explicit
request context and runs the complete business chain. The caller waits on its
`FutureTask` for the remaining budget and can cancel and interrupt the worker
when that wait expires or the caller is interrupted. The caller's wait is
bounded even when a synchronous dependency delays or ignores interruption.
Running the chain inline would make the caller subject to that dependency's
blocking behavior. Moving submission to the controller or binding the executor
to Garmin operations would couple HTTP or infrastructure to the workflow.
Keep the single callback at entry to the service and use ordinary method calls
for the chain itself.

## Verification and evolution

Offline replay used six frozen explanation cases and three candidates per case
(canonical answer, factual paraphrase, and deliberately corrupted paraphrase).
The old sentence check classified 12/18 correctly, rejecting six valid
paraphrases and six corrupt answers. This evaluator classified 18/18 correctly,
accepting all 12 valid candidates and rejecting all six corrupt ones. With
identical unsuccessful revisions replayed, those rejection counts imply
12/18 versus 6/18 deterministic fallbacks. A local warmed Java 25 loop
over three representative candidates measured approximately 0.23 µs per
candidate for sentence matching and 5.73 µs for factual parsing. That timing
covers only the in-process check. Live acceptance, fallback frequency and
end-to-end latency remain unverified.

Additional analytics should add explicit stages when their semantics are known.
Broader language coverage and optional judge feedback require separate tests
and a comparable real-model run.
