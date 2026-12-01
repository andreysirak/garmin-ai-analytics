# ADR 0004. Use a fixed analytical chain with bounded refinement

**Status** Proposed in the local architecture revision of [PR #92](https://github.com/andreysirak/garmin-ai-analytics/pull/92). Supersedes [ADR 0003](0003-chat-analytics-dispatch.md).

## Decision

Use [Chain Workflow and Evaluator–Optimizer](https://github.com/spring-projects/spring-ai-examples/tree/main/agentic-patterns).
The Java chain has a fixed order. `IntentExtractor` asks the model for
structured intent. `IntentValidator` checks the response shape, approved
metric/calculation pairs and inclusive dates. `MetricAggregationService`
executes the validated scalar query once, and `EvidenceValidator` checks the
result. `EvidenceExplainer` generates a candidate and `EvaluatorOptimizer`
checks it before `ChatCompletion` builds the response. See the
[sequence diagram](../architecture.md#garmin-chat-workflow).

The application has a single data operation. `ChainWorkflow` invokes its
service directly, so the request marker, handler interface and dispatcher
serve no runtime selection role. The existing wire schema still distinguishes
analysis, clarification and unsupported intent. The last two are terminal
outcomes. The model cannot specify steps, SQL, a profile, a Java class or a tool.

## Evaluation and stopping conditions

- **PASS** accepts a validated intent or an explanation containing all verified
  statements exactly once.
- **NEEDS_IMPROVEMENT** allows one revision with fixed feedback. Intent repair
  applies only to an otherwise valid explicit range missing one date when the
  other date is valid. Java revalidates the response, requires any repaired
  analysis to retain the metrics, calculation, period type and known endpoint,
  and checks that both ISO dates appear in the original question. A revised
  clarification or unsupported outcome ends the request without SQL.
- **FAIL** is terminal. Malformed output, invalid or unsupported calculations,
  and invalid complete ranges cannot enter the intent repair path. A failed
  explanation revision returns the verified facts in deterministic order.
  Unexpected tool calls return the existing controlled failure response and
  never trigger execution or revision.

The runtime explanation prompt supplies sentences built from verified evidence.
Ollama can order them to emphasize the requested metric. The evaluator
requires the same set of complete lines, so changing a value, unit, date,
coverage count or adding another claim causes rejection. No LLM judge is
needed. If a revision exceeds the context budget, Java returns the verified
facts. If the initial explanation prompt exceeds the budget, the existing
context-limit guidance is returned. No-data cases skip explanation entirely.
Clarification uses server-authored wording scoped to the validated target.

## Execution and errors

`ChatRequestExecutor` creates a `ChatExecutionContext` per request and
propagates the correlation ID into one virtual worker. The context holds
only deadline, cancellation and model-turn accounting. All turns share the
same deadline, with at most four calls across intent extraction, intent
repair, explanation and explanation revision. Expiry or caller interruption
cancels the worker. SQL and HTTP retain their own transport timeouts.
Model availability, database and evidence failures continue through the
existing HTTP exception mapping. Untrusted parse details remain internal.

## Verification and evolution

Keep the standalone evaluation runner and frozen v1 scenarios independent.
The original routing schema, intent prompt and base explanation templates
remain available for comparison. Runtime feedback and the verified-sentence
constraint are versioned in the backend prompt factory. Synthetic tests show
that the runtime withheld wrong values, dates, units, coverage and unsupported
claims. Live quality and retry rates require a real-model run.

Future analytics can add explicit stages after their semantics and evidence
contracts are known. The current model can still misinterpret a natural-language
question as a different but valid scalar intent. The evaluator verifies facts
for the accepted intent. Explanation and clarification text are currently
English and constrained by server-authored wording. A request with retries may
run longer within the unchanged overall timeout.
