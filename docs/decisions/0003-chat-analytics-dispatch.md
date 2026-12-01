# ADR 0003. Dispatch validated analytics requests by type

**Status** Superseded by [ADR 0004](0004-chat-chain-workflow.md).

## Context

Garmin Chat interprets a question, calculates scalar aggregates in PostgreSQL,
then asks Ollama to explain the verified values. The application should be able
to execute another analytical operation without changing its dispatch or relying
on scalar metric fields. Scalar aggregation is the sole supported operation
in [Story #84](https://github.com/andreysirak/garmin-ai-analytics/issues/84).

## Decision

```text
GarminChatServiceImpl
  -> ChatRequestExecutor / ChatDeadline
  -> GarminRequestRouter
       -> GarminChatPromptFactory -> Ollama structured output (Spring AI)
       -> strict DTO parsing and route shape checks
       -> GarminScalarAggregation -> validates catalog and resolves dates
  -> AnalysisDispatcher -> AnalysisHandler<QueryIntent>
       -> GarminScalarAggregation -> DailySummaryRepository -> fixed SQL
       <- AnalysisResult<QueryEvidence>
  -> EvidenceExplanation -> verified facts in a bounded Spring AI prompt
  -> ChatCompletion -> ChatAnswer
```

Keep routing outcomes sealed. An `Analyze` outcome carries a validated
`AnalysisRequest`. A concrete request record identifies the operation by its
Java type and defines its parameters. The scalar route maps only the existing
Garmin selection to `QueryIntent`. The profile comes from server configuration
in the repository. The model cannot supply a Java type, profile, method or SQL.

Spring injects a list of `AnalysisHandler<R>` strategies into
`AnalysisDispatcher`. Its immutable map indexes them by the declared request
type. Duplicate types fail at startup. Dispatch uses an exact class lookup and a
checked cast at the generic boundary. Missing registrations fail before execution.
An analytical handler owns deterministic execution and verification of its results.

Each handler returns typed `AnalysisEvidence` through an `AnalysisResult`.
The result carries optional response metadata for the existing date caption and
a user-facing message when there is no data. The prompt serializes only the
verified evidence payload. `QueryEvidence` keeps its scalar fields and JSON
shape, including coverage, units and the distinction between null and zero.

`GarminChatPromptFactory` uses the pinned Spring AI Ollama schema option for
format guidance and `ChatClient` with an advisor that receives each request deadline through the call context.
Strict parsing and Garmin validation remain server-side. The prompt catalog and
routing schema derive their allowed metric names from the same Garmin metric
enum. A registered handler becomes reachable from chat only after a reviewed
routing change exposes and validates its operation.

## Alternatives

| Alternative | Trade-off |
| --- | --- |
| Seal request and evidence types and switch on them centrally | Exhaustiveness helps a fixed set of route outcomes. An operation switch would require central changes whenever a handler is added. |
| Dispatch by a string sent by the model | Requires a second identifier and a mapping to the request type, and exposes a selection surface that the current schema does not need. |
| Put all parameters and evidence in generic maps | Hides validation and result shapes and makes scalar fields easy to reuse incorrectly. |
| Scan for methods or use Spring AI tool execution | Adds an invocation mechanism where a single, server-selected deterministic calculation suffices. |
| Add a provider factory, plugin framework or template superclass | Adds lifecycle and customization work before a second provider or shared algorithm exists. |

A future trend operation could define a typed request for a validated series
and time window and return evidence with ordered time buckets, observations and
coverage. It would need a reviewed capability schema, domain validation and
explanation instructions. The dispatcher and service flow would remain the same.
This is a design example only.

## Migration and verification

1. Add the small typed contracts and dispatch strategy. Verify exact-match
   dispatch, missing and duplicate registrations, and scalar evidence mapping.
2. Construct the typed request during routing and pass only verified evidence to
   explanation. Replay the frozen prompts and schema, test malformed selections
   and unsupported capabilities, and route a test-only handler through the service.
3. Run the offline suites and the read-only PostgreSQL tests with synthetic
   data. Keep standalone Ollama evaluation fixtures and grading contracts intact.
