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

`EvidenceExplainer` generates plain-language answers from validated structured
evidence. `EvaluatorOptimizer` calls the LLM again to judge grounding and
clarity; the same optimizer permits at most one feedback-guided revision using
`EvidenceExplainer`, then judges that revision once. No Java regex parser
tries to interpret the generated English sentences.

The verdict contract is strict JSON with `PASS`, `NEEDS_IMPROVEMENT` or
`FAIL` and actionable feedback. Malformed JSON, missing feedback for a
revision, an unexpected tool call or incomplete output fails closed.
Only PASS returns generated text. Other outcomes return the evidence-only
deterministic fallback, except an oversized initial explanation prompt, which
still returns the existing context-budget guidance.

Java validates SQL results, metric identity, aggregation, coverage, dates
and units **before** any LLM explanation. This guarantees the evidence provided
to the LLM is trustworthy, but cannot guarantee that the LLM's generated
English is trustworthy. LLM-as-judge can miss hallucinations; strict factual
guarantees require keeping the response itself deterministic or verifying
structured claims. Do not treat PASS as a formal proof.

The new review turn increases model calls and latency; the shared deadline,
cancellation and per-request accounting cover those additional calls.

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
and scoped diagnostics. `GarminChatServiceImpl.answer` owns the overall request lifecycle.

Availability uses Ollama's lightweight `/api/show`. Explicit metadata that
rules out text generation is incompatible. Missing or empty metadata leaves
capability compatibility unknown and allows an attempt. Actuator uses the
existing `ollamaModel` endpoint and `model` and `initialization` keys. Its
available status describes metadata readiness. The opt-in
[`OllamaIntentSmokeIT`](../../garmin-chat/docs/testing.md#live-ollama-structured-output)
tests the actual schema, generation, strict parser and deterministic intent
validator. Every production response goes through those same validation
steps. Future tool-using agents would supply their own capability requirements.

The external `outcome` JSON key and enum values, frozen evaluation fixtures,
existing diagnostic event names, and the safe HTTP error contract are
retained. The internal Java intent types describe resolution outcomes.

## Execution and errors

`GarminChatServiceImpl.answer` owns the request scope and propagates the correlation ID.
It runs `runChain` on a virtual thread, waits up to the remaining deadline,
and requests worker cancellation on expiry or caller interruption.
`ChatExecutionContext` carries deadline, cancellation and model-call accounting. The maximum is six model turns: up to two intent calls, two explanation generations and two explanation evaluations.
Evaluation checks the same deadline before and after verification. Database,
model and timeout failures retain their causes and follow the centralized HTTP
mapping. Standalone evaluation fixtures and base prompt contracts stay
independent of runtime verification.

## Verification and evolution

The previous regex-paraphrase acceptance experiment is historical and does not
measure the new LLM judge. The new design needs offline regression tests and
live Ollama evaluation to quantify hallucinations, fallback frequency,
performance, deadline behavior and consistent verdict formatting. The
deterministic fallback remains the trusted presentation when review fails.
