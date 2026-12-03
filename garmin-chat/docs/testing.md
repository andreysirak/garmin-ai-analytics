# Verify Garmin chat

Check application code, SQL and real-model answers separately. This guide retains
the existing commands and manual checklist. Previously reported test counts
below are historical; moving this documentation did not rerun those checks.
Run commands from the repository root. Deployment steps remain manual.

[Chat overview](../README.md) · [Setup](setup.md) · [Analytics reference](analytics-reference.md) · [Diagnostics](chat-diagnostics.md)

<a id="step-1-manual-verification-deployment-requires-approval"></a>

## Manual application verification

The local automated checks do not establish live Ollama answer correctness.
Run this checklist against the deployment you intend to review, after arranging
any required deployment approval.
It uses the existing summary analytics; correlation remains unsupported.

1. Rebuild/load the app images and upgrade
   the existing chat release:

   ```sh
   make chat-up
   ```

   This also checks the cached model and forwards the frontend. Keep the
   terminal open and open the address on the `Forwarding from` line. Confirm
   the introduction reads “Ask your Garmin watch”. The deployment reuses the
   local values and reader Secret in the existing cluster. Use `make chat-ui`
   to restart forwarding on its own.

2. Use a known backfilled week. Replace the example dates below if necessary.
   Each answer should show the requested inclusive range, correct units and
   coverage, with numbers matching PostgreSQL:

   | Question | Expected calculation/unit |
   | --- | --- |
   | How many steps did I record in total from 2026-10-05 through 2026-10-11? | SUM / steps |
   | What was my average resting heart rate from 2026-10-05 through 2026-10-11? | AVG / bpm |
   | What was my maximum daily active calorie burn from 2026-10-05 through 2026-10-11? | MAX / kcal |
   | What was my average daily recorded sleep time from 2026-10-05 through 2026-10-11? | AVG / hours |
   | What was my minimum daily step count from 2026-10-05 through 2026-10-11? | MIN / steps |

   Sleep summaries still use the existing calendar-day `sleepingSeconds` field
   divided by 3600. They must not be described as a verified overnight sleep
   duration, a sleep-quality assessment or a medical finding.

   Set `GARMIN_CHAT_PROFILE_ID` privately in the checking terminal to the
   server-configured profile. Compare with the fixed SQL using the existing
   reader login/password prompt; for example:

   ```sh
   psql -X -h 127.0.0.1 -p 5432 -U garmin_chat_reader -d garmin_analytics -W \
     --set=profileId="$GARMIN_CHAT_PROFILE_ID" \
     --set=startDate="'2026-10-05'" --set=endDate="'2026-10-11'" \
     --set=metric="'restingHeartRate'" --set=aggregation="'AVG'" --set=divisor=1 \
     --set=requiresPositiveReading=false \
     --file=garmin-chat/backend/src/main/resources/sql/metric-aggregation.sql
   ```

   Repeat with the selected field/operation; use divisor 3600 for
   `sleepingSeconds` and 1 for other metrics. Set `requiresPositiveReading=true`
   for sleep only. Verify sleep zeros remain in raw coverage and are excluded
   from the eligible sample. Other metrics retain recorded zeros. Incomplete
   totals must be labelled partial.

3. Ask “Do days with more physical activity tend to be followed by longer
   sleep?” and “Correlate steps and sleep from 2026-10-05 through 2026-10-11”.
   Expect friendly unsupported guidance and one supported example, no coefficient
   or invented conclusion, and no date caption. The old “Unsupported aggregation”
   and “Date range not selected” messages must not appear. Unsupported requests
   should finish without a tool call or SQL.

4. Ask “Average resting heart rate” to check clarification, then ask a dated
   question containing an impossible date such as 2026-02-30. Expect clear
   guidance without a date caption. Ask for total steps over a known empty
   period, such as 2000-01-01 through 2000-01-07: expect a direct no-data answer
   with those dates still displayed.

5. Repeat one supported dated question three times. Wording may vary; the
   calculated values, units, dates and coverage must remain consistent with SQL.
   Then alternate supported and unsupported questions: the date caption should
   disappear for rejection and reappear for a supported result. Inspect the
   browser Network panel if needed: requests remain `{"message":"..."}` and
   successful responses contain only `answer`, `startDate`, `endDate`.

Keep profile IDs, credentials, real measurements and answers out of commits and
public logs. Record manual results only after executing the checks above, with
the revision, deployment, model, dates and any skipped scenarios identified.

## AI evaluation suite

The [evaluation guide](../../ai-evaluation-framework/README.md) separates offline contracts,
real-model routing/explanation trials and synthetic application-path captures.
The [catalogue](../../ai-evaluation-framework/TEST-CASES.md) lists stable scenarios and expected
behaviour. Start with `make chat-eval-test`; a passing offline suite does not
establish model answer quality. The runtime evaluator verifies candidates before the application returns
them. The standalone runner replays independent, frozen prompts and cases.
Use its synthetic application mode to measure the revised end-to-end flow
and compare with the same model, settings, fixture and case IDs.
Live runs require already-running services and
explicit output directories. Follow the guide for evidence review and comparison.

## Offline verification

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 25)  # macOS; select Java 25 on other OSes
make chat-unit-test
make chat-integration-test
# Clean build with both offline suites:
mvn -B -ntp -f garmin-chat/backend/pom.xml clean verify
npm --prefix garmin-chat/frontend ci
npm --prefix garmin-chat/frontend test
npm --prefix garmin-chat/frontend run build
python3 -m venv /tmp/garmin-chat-checks
/tmp/garmin-chat-checks/bin/python -m pip install -r garmin-chat/tests/requirements.txt
PATH="/tmp/garmin-chat-checks/bin:$PATH" make chat-validate
```

Tests use synthetic summaries, a fixed Clock, stub repositories/models and fake
HTTP transport/CLIs. They cover explicit/relative/invalid dates, timezone and DST,
clarification and unsupported answers without tools, bound profile/date arguments,
compact evidence with distinct coverage and no raw payloads, no data,
model/database failures, call limits, the request deadline, and oversized
questions and evidence. Budget tests include system text, JSON, question, response
reserve and non-Latin text. Configuration, React, Helm render, model setup and
Make sequencing checks remain offline. No Git write operations are performed.

Surefire discovers isolated `*Test` classes with `mvn test`. Failsafe discovers
`*IT` classes in the `integration` package with `mvn verify`.

| Suite | Classes | Boundary |
| --- | --- | --- |
| Unit | `ChatModelAvailabilityOllamaImplTest`, `ChatModelExecutorTest`, `PromptBudgetTest`, `IntentOutputSchemaTest`, `GarminChatServiceExecutionTest` | Model availability, budgets, intent schema and request execution through the service interface |
| Unit | `ExplanationEvaluatorTest`, `EvaluatorOptimizerTest`, `IntentValidatorTest`, `EvidenceValidatorTest`, `DailySummaryRepositoryPostgresImplTest`, `PostgresMetricAggregationTest` | Evaluation, timeout, intent and scalar evidence validation plus repository bindings with stubbed dependencies |
| Offline integration | `ChatConfigurationIT`, `GarminChatControllerIT`, `GarminChatFlowIT`, `GarminChatServiceIT`, `ChatDiagnosticsIT`, `ProductionEvaluationContractIT`, `ChainWorkflowRefinementIT` | Spring configuration, MVC, fixed workflow, bounded revisions, cancellation, diagnostics and evaluation contracts with fake external boundaries |
| PostgreSQL integration | `PostgresMetricAggregationIT` | Production aggregation SQL and reader behavior against explicitly configured PostgreSQL |

On Java 25 before the split, `mvn -B -f garmin-chat/backend/pom.xml clean verify`
passed 169 backend cases and skipped 12 PostgreSQL test methods. After the
split, before the architecture changes, the same command passed 65 unit and
104 offline integration cases. Default test discovery excludes the database
suite. General chat CI and source static analysis are tracked in
[#71](https://github.com/andreysirak/garmin-ai-analytics/issues/71).

PostgreSQL Failsafe runs select only the `postgres` tag. Supply
`GARMIN_CHAT_TEST_DB_URL`, `GARMIN_CHAT_TEST_DB_USERNAME` and
`GARMIN_CHAT_TEST_DB_PASSWORD` privately for the test database and reader
login. An explicit run fails when any of these is missing.
`GARMIN_CHAT_TEST_PROFILE_ID` optionally enables comparison against rows already
stored for that profile.

```sh
make chat-postgres-integration-test
# Equivalent Maven invocation:
mvn -B -ntp -f garmin-chat/backend/pom.xml -Pchat-postgres verify
```

`make chat-eval-component-test` runs the production evaluation contract,
HTTP flow, model setup and readiness, prompt budget, schema,
deterministic evaluator and refinement tests. The synthetic evaluator replay reports the acceptance boundary in
[ADR 0004](../../docs/decisions/0004-chat-chain-workflow.md#verification-and-evolution).
It does not establish real-model accuracy or response latency. `make chat-eval-sql-test` runs the
same PostgreSQL checks as `make chat-postgres-integration-test`.

These tests perform SELECTs only. Synthetic rows replace just the staging
relation in the production SQL, so no test table, database, container or data
writes are needed. They cover all approved operations, independent per-metric
coverage, other-profile/out-of-range exclusion, absent/null/invalid values,
recorded zeros, leap-day boundaries, decimal precision and fractional sleep
hours. The reader-role check verifies default read-only mode and no staging
write privileges. The optional real-data check selects the latest stored week
and compares all 15 supported metric/operation pairs plus coverage against
[direct table calculations](../backend/src/test/resources/sql/metric-aggregation-comparison.sql).
It prints no personal readings or profile identifiers. Database-backed service
tests also verify calculated compact evidence and the no-data path with stubbed
model responses. The offline HTTP integration test exercises MVC, repository
mapping and the real Spring AI client with mocked JDBC and HTTP boundaries.

For earlier test counts and their limitations, see the
[historical verification note](../../docs/verification/0076-chat-checks-reference.md).
Those results do not establish that the current revision passes.


## Live Ollama structured output

With Java 25 and the configured model already installed in a running Ollama
instance, run the opt-in Failsafe profile:

```sh
mvn -B -ntp -f garmin-chat/backend/pom.xml -Pchat-live-ollama verify
```

Use the backend's `OLLAMA_BASE_URL` and `OLLAMA_MODEL` overrides when needed.
The profile selects only `OllamaIntentSmokeIT`. It sends one synthetic
question with the production intent schema and asserts the exact validated
step-count intent through the strict parser and validator. It uses no
database or Garmin data. An unreachable Ollama server, missing model, or
incorrect response fails the requested check.

This profile is separate from metadata readiness and default offline
verification. A successful run checks the specific configured model and case.
Use the standalone AI evaluation suite for broader runtime quality and
latency measurements.
