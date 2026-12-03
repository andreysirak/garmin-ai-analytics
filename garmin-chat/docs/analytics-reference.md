# Garmin chat analytics reference

The scalar workflow uses structured intent extraction, Java validation,
parameterized SQL and evidence-checked explanation.

[Chat overview](../README.md) · [Setup](setup.md) · [Verification](testing.md)

## Approved target architecture — December 3, 2026

The [approved Garmin Chat Chain Workflow diagram](../../docs/architecture.md#garmin-chat-workflow) is the design reference, also reproduced in the [chat README](../README.md#approved-target-chain-workflow-and-evaluator-optimizer). This section distinguishes the **target** from the current implementation documented below.

| Target stage | Responsibility |
| --- | --- |
| `GarminChatServiceImpl` | Sole application facade: explicit sequence, early exits and request execution boundary |
| `IntentExtractor`, `IntentValidator`, `IntentRefinement` | LLM intent extraction, deterministic validation, bounded date repair |
| SQL construction | Trusted catalog and parameter selection, **not** unrestricted model-generated SQL |
| SQL execution | Existing `MetricAggregationService` and PostgreSQL repository execute fixed read-only parameterized SQL |
| `EvidenceValidator` | Verify metric identity, exact values, units, dates and measurement coverage |
| `EvaluatorOptimizer` | Nested generator → grounding → qualitative LLM evaluator → feedback → at most one revision |
| `ChatCompletion`, `VerifiedSummaryFormatter` | Construct accepted response or safe, evidence-only fallback |

The generator must produce natural language, not only reorder metric identifiers. A qualitative LLM evaluator assesses clarity, relevance and completeness, but a PASS is insufficient without independent factual grounding. Neither a self-reported structured-claim list nor a second LLM judgment alone guarantees that arbitrary prose is grounded. Any unsupported output must fall back safely. Reuse current SQL abstraction boundaries instead of adding a class for each diagram box. Preserve deadlines, cancellation, model-call accounting, request isolation, HTTP contracts, provisional sleep eligibility and SOLID/SRP/DRY/KISS/YAGNI principles.

**Status:** The documented architecture is approved as a target. At the baseline, the application still uses Java regex-based deterministic explanation evaluation and has no dedicated qualitative evaluator LLM. The latter and its model-call cost require implementation and verification; do not present future behavior as already shipped.

## Analytics selection contract

The model proposes metric, calculation and period fields. Java validates them
before calling the aggregation service.

```json
{
  "metrics": ["restingHeartRate"],
  "aggregation": "AVG",
  "period": {"type": "LAST_WEEK"}
}
```

| Canonical field | Evidence unit | Allowed aggregations |
| --- | --- | --- |
| `totalSteps` | steps | SUM, AVG, MIN, MAX |
| `restingHeartRate` | bpm | AVG, MIN, MAX |
| `activeKilocalories` | kcal | SUM, AVG, MIN, MAX |
| `sleepingSeconds` | hours (SQL conversion from seconds) | SUM, AVG, MIN, MAX |

One operation applies independently to one to four distinct metrics. Profile,
field metadata, units and conversion divisors come from server configuration
and the Java catalog, never the model. Unknown properties, fields and operations,
duplicate metrics, incorrect JSON types, contradictory periods
and invalid/future dates are rejected. The reference date and timezone stay in
the system message; the question is passed verbatim as the user message.

The Java metric catalog generates the system context before routing.
It lists field meaning, units, synonyms, allowed aggregations and limitations
for the four supported fields. The model should clarify ambiguity without
querying the database, including questions about work productivity. The service covers
scalar aggregations over a single period. Sleep quality, medical conclusions,
correlation, period comparisons, trends, rankings and thresholds are outside
that scope.

`garmin.chat.max-query-days` / `GARMIN_CHAT_MAX_QUERY_DAYS` is a positive server
setting, default 31; Helm exposes `chat.maxQueryDays`. Count both boundary dates.
No period is silently shortened. Existing relative-date semantics are retained:
last N days excludes today, last week is the previous Monday–Sunday, and explicit
dates require a four-digit year. Shared period rules live in one prompt resource.

Coverage contract implemented by aggregation SQL and the `DataCoverage` record:

| Disjoint day category, per metric | Definition |
| --- | --- |
| `missingSummaryDays` | No row for the configured profile and expected date |
| `missingMetricDays` | Summary exists but the selected key is absent |
| `nullMetricDays` | Summary and key exist; the value is JSON null |
| `invalidTypeDays` | Key contains a non-null value whose JSON type is not number; numeric strings are invalid |
| `daysWithData` | Key contains a JSON number, including recorded zero |

Each expected calendar day belongs to exactly one category. `expectedDays` is
the inclusive date count; `summaryDays = expectedDays - missingSummaryDays`.
`missingDays = missingSummaryDays + missingMetricDays + nullMetricDays`, excluding
invalid types. Consequently `expectedDays = daysWithData + missingDays + invalidTypeDays`.
`zeroDays` is a subset of `daysWithData`. For daily-summary sleep duration, the
provisional policy counts numeric zeros in `unconfirmedZeroDays` and negative
durations in `invalidValueDays`. Both are excluded from sleep calculations and
remain present in the raw payload and numeric counts. Positive durations are
eligible daily-summary readings. Overnight sleep confirmation requires different
evidence. Other metrics continue to include numeric zeros.

`eligibleDays = daysWithData - unconfirmedZeroDays - invalidValueDays`.
AVG uses the eligible sample size. Every aggregation returns null if no
eligible readings exist. `complete()` requires an eligible reading for every
expected day. Incomplete sums are labelled partial.

### PostgreSQL aggregation

`DailySummaryRepository.aggregate(QueryIntent)` returns one `MetricAggregation`
per requested metric: typed metric/operation, PostgreSQL `numeric` as Java
`BigDecimal` (nullable), unit, date range and coverage. It takes the profile from
`GarminChatProperties`, not the intent or a caller-supplied ID. The repository
also rejects reversed or oversized ranges before JDBC.

One [fixed SQL template](../backend/src/main/resources/sql/metric-aggregation.sql)
runs per metric in a short read-only, repeatable-read transaction. Profile,
inclusive dates, catalog field key, allowed operation, conversion divisor and
positive-reading policy are bound parameters; SQL text never comes from the model. Expected calendar
dates are left-joined to staging so completely absent summaries remain visible.
Only JSON numbers are cast, and PostgreSQL performs SUM/AVG/MIN/MAX before
dividing sleep seconds by 3600. Decimal precision is retained without Java
rounding. Numeric strings, booleans, arrays and objects are invalid types.
Numeric plausibility or medical interpretation is outside this query's scope.

## Analytics execution, evidence and context budget

`GarminChatServiceImpl` runs a fixed Chain Workflow. `IntentExtractor` uses
Spring AI and Ollama's native structured-output schema. `IntentValidator`
checks the response shape, metric/calculation compatibility and dates.
Clarification uses server-authored wording for the validated target.
Unsupported requests return the existing guidance.

An otherwise valid explicit period missing exactly one endpoint may be
revised once. A repaired analysis must keep its metric list, calculation,
period type and supplied date. Both dates must appear as ISO tokens in the
question, and the entire revision must pass validation. Malformed payloads,
unsupported operations and invalid complete periods end before SQL.

`MetricAggregationService` calls the existing fixed, parameterized SQL for
the server-configured profile. `EvidenceValidator` verifies the result before
the model sees it. Intent and explanation each have a configured
`ChatModelExecutor` backed by the shared Spring AI `ChatClient`. The executor
attaches the request context and returns normalized text, truncation and
tool-call status. The advisor handles call accounting and diagnostics.
Unexpected tool calls are rejected.

Named periods require only their type. `LAST_N_DAYS` additionally needs `days`;
`EXPLICIT` needs `startDate` and `endDate`. Omitted auxiliary fields use neutral
Java defaults. Conflicting nonempty dates or nonzero counts for named periods
remain invalid. Existing full objects with neutral fields still decode.

The synchronous request uses one virtual worker so the HTTP caller can
return when its deadline expires. The worker checks the deadline before
checking Ollama availability, before each model turn and before and after analytics execution.
Expiration or interruption of the waiting caller interrupts the worker.
Spring's JDK HTTP transport attempts cancellation while waiting for an exchange.
In-flight HTTP and JDBC operations remain subject to their own timeouts.
A client disconnect on the synchronous servlet endpoint may only be noticed
when the server writes the response.

Verified `QueryEvidence` supplies the response dates and data coverage.
The payload below uses synthetic values.

```json
{
  "aggregation": "AVG",
  "dateRange": {"startDate": "2024-02-26", "endDate": "2024-03-03"},
  "metrics": [{
    "metric": "sleepingSeconds", "value": 2.25, "unit": "hours",
    "coverage": {
      "expectedDays": 7, "summaryDays": 6, "daysWithData": 3, "zeroDays": 1,
      "eligibleDays": 2, "unconfirmedZeroDays": 1, "invalidValueDays": 0,
      "missingSummaryDays": 1, "missingMetricDays": 1, "nullMetricDays": 1,
      "invalidTypeDays": 1, "missingDays": 3, "complete": false
    }
  }]
}
```

The explanation prompt contains the original question and the complete
verified evidence JSON. The evaluator accepts supported factual paraphrases.
It parses readings and calculation names, checks units and exact or canonically rounded decimal values,
resolves the period against the same request reference date, and verifies
coverage for each metric. It also checks any stated missing or invalid data
counts and requires sleep exclusions to be disclosed. Rounded claims must be
marked as approximate. An incomplete total must be labeled partial. A candidate with an
extra claim or an omitted fact receives feedback and at most one revision.
If verification still fails, the application returns a deterministic
summary. Tool calls end the request with the existing controlled response.
The checker accepts a limited set of English phrasings. It may reject valid
wording outside those forms.

A request with no eligible readings returns a no-data response
and selected dates without an explanation turn.

Before each inference turn, `PromptBudget` estimates one token per UTF-8 byte
of the messages and the routing schema when present.
It also reserves 512 tokens for template overhead and `chat.responseTokens`
for output. Oversized questions stop before Ollama and SQL. If the first explanation prompt exceeds the budget, the backend requests a
shorter question or fewer metrics. If only the revision prompt exceeds the
budget, Java returns a deterministic answer from the verified facts.

`POST /api/chat` accepts `{"message":"..."}` and returns `answer`, `startDate`
and `endDate`. Dates come from successfully executed evidence and describe
the inclusive range, including gaps. Clarification and unsupported answers
without a query have null dates. Blank requests return HTTP 400, and
database and model failures return safe HTTP 503s.

## Backend packages

The backend uses packages under `com.garmin.analytics.chat`.

| Package | Responsibility |
| --- | --- |
| `controller` | HTTP validation and error responses |
| `service.impl` | Fixed application workflow in `GarminChatServiceImpl` |
| `execution` | Request correlation, deadline and cancellation |
| `ai` | Application response formatting |
| `ai.model` | Per-call execution, advisor, transport and availability contracts |
| `ai.model.impl` | Ollama metadata and health integration |
| `ai.explanation` | Explanation generation, deterministic evaluation and bounded revision |
| `ai.intent` | Structured intent extraction, validation and missing-date repair |
| `ai.prompt` | Prompt assembly from resources and context budgeting |
| `analytics.garmin` | Scalar execution and evidence verification |
| `repository` | Fixed SQL, bound parameters and result mapping |
| `model` | Shared records and metric catalog |
| `diagnostics` | Opt-in structured diagnostics |
| `config` | Application wiring, task options and native Ollama schema configuration |

See the [Chain Workflow ADR](../../docs/decisions/0004-chat-chain-workflow.md)
for the extension boundary and current live-model risks. The legacy full-summary
repository method remains available to existing callers. Chat uses aggregation.
