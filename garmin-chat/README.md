<a id="garmin-chat-in-kind-41"></a>

# Garmin chat

**Ask your Garmin watch.**

A React chat interface for questions about recorded Garmin sleep and daily
summaries. Spring AI lets the local Ollama model retrieve readings from
PostgreSQL and use them in its answer.

[Project overview](../README.md) · [Setup and deployment](docs/setup.md) ·
[Verification](docs/testing.md) · [Diagnostics](docs/chat-diagnostics.md)

## How it works

Spring AI sends the question to Ollama with seven read-only Garmin tools. Ollama
can answer ordinary questions directly or request one or more tools. Java
validates the dates and queries the server-configured profile. Spring AI sends
the tool results back to Ollama for a final answer. Choose **New chat** to start a separate
conversation. Select a saved chat to reopen it and ask a follow-up. Only recent
complete turns enter the prompt. **Load older messages** reads the saved transcript.
Keep the browser session cookie to retain access. See [conversations](docs/conversations.md)
for ownership, retention and recovery.

See the [workflow diagram](../docs/architecture.md#garmin-chat-workflow) and
[analytics reference](docs/analytics-reference.md).

## Supported questions and data

Ask about recorded overnight sleep, movement, heart rate, calories, stress,
Body Battery, or the full daily summary. For example, ask “How many steps did I
take yesterday?” or “How much did I walk and sleep last night?” Dates use the
configured timezone. “Last week” means the previous Monday through Sunday.

The model summarizes the returned readings. Verify exact totals, averages, and
comparisons over larger ranges using a dedicated calculation.

## Runtime and technology

The existing kind cluster runs three single-replica Deployments in
`garmin-analytics`, alongside the existing analytics database:

| Component | Responsibility |
| --- | --- |
| React / Nginx | Serves the production UI and proxies same-origin `/api` requests. |
| Spring Boot / Spring AI | Validates HTTP requests, runs the chat request and its tool calls and connects to internal Services. |
| Ollama | Runs the local CPU model and caches downloaded model files on a PVC. |
| Existing PostgreSQL | Serves Garmin staging through the reader and stores sessions and history in a separate writable schema. |

The backend uses Java 25, Spring JDBC, Bean Validation and Actuator; the frontend
uses React, Vite and Nginx. A custom Helm chart manages the chat components.
The pinned default model is quantized Qwen 2.5 1.5B Instruct; model and resource
settings are configurable. See [configuration and prerequisites](docs/setup.md#configuration-and-prerequisites)
and the [configuration reference](docs/configuration.md) before choosing a larger model or context window.

## Run locally

1. Complete the [project installation](../docs/getting-started.md) and load
   sleep and daily-summary records into PostgreSQL.
2. Follow [chat setup](docs/setup.md): check prerequisites, create or reuse the
   reader, set up the writer and schema, save private credentials and profile, and
   create or update the Kubernetes Secret as documented.
3. Run `make chat-up`. It builds/loads app images, deploys the Helm release,
   waits for model initialization and starts frontend forwarding.

Open the address printed by `kubectl`, normally **http://127.0.0.1:5173**.
Keep that terminal open. Ctrl+C stops forwarding; the Pods keep running.
Use `make chat-ui` to reconnect without rebuilding or deploying again.

Deployment and model initialization details, timeout settings, Secret migration
instructions and readiness commands are in the [setup guide](docs/setup.md).
The model cache survives Pod replacement; kind's node-local model storage does
not survive cluster deletion. See the [database storage guide](../docs/database-storage.md)
for the separate persistence behaviour of PostgreSQL.

## Quality and evaluation

Use the [verification guide](docs/testing.md) for offline checks and a live
Ollama smoke test with synthetic readings. The [standalone evaluation suite](../ai-evaluation-framework/README.md)
also supports HTTP captures against isolated synthetic deployments. Its frozen
model-mode prompts and the [November 2026 evaluation](../docs/evaluations/2026-11-19-garmin-chat/README.md)
describe the earlier fixed workflow.

## Next steps

- Improve routing and grounded answers ([#66](https://github.com/andreysirak/garmin-ai-analytics/issues/66)).
- Benchmark and improve response time ([#67](https://github.com/andreysirak/garmin-ai-analytics/issues/67)).
- Establish repeatable evaluation ([#74](https://github.com/andreysirak/garmin-ai-analytics/issues/74)).

See the [project board](https://github.com/users/andreysirak/projects/2) for tracked
work. This chat is not a medical diagnosis or treatment service.

## Documentation

| I want to… | Read |
| --- | --- |
| Choose model, limits and timeouts | [Configuration reference](docs/configuration.md) |
| Configure credentials and deploy | [Setup guide](docs/setup.md) |
| Understand tools and request execution | [Analytics reference](docs/analytics-reference.md) |
| Run offline or live Ollama checks | [Verification guide](docs/testing.md) |
| Inspect chat metrics and failures | [Diagnostics](docs/chat-diagnostics.md) |
| Contribute | [Contribution guide](../CONTRIBUTING.md) |

<details>
<summary>Links for existing chat README bookmarks</summary>

Detailed sections have moved; earlier links remain available here.

<a id="configuration-and-prerequisites"></a>

- [Configuration and prerequisites](docs/setup.md#configuration-and-prerequisites)

<a id="reader-login-and-secret-manual-setupreview"></a>

- [Reader login and Secret (manual setup/review)](docs/setup.md#reader-login-and-secret-manual-setupreview)

<a id="deploy-and-open-for-human-review"></a>

- [Deploy and open (for human review)](docs/setup.md#deploy-and-open-for-human-review)

<a id="analytics-selection-contract"></a>

- [Garmin tool inputs](docs/analytics-reference.md#garmin-tool-inputs)

<a id="postgresql-aggregation"></a>

- [PostgreSQL retrieval](docs/analytics-reference.md#daily-summary-retrieval-v2)

<a id="analytics-execution-evidence-and-context-budget"></a>

- [Request execution](docs/analytics-reference.md#request-execution)

<a id="backend-packages"></a>

- [Backend packages](docs/analytics-reference.md#backend-packages)

<a id="step-1-manual-verification-deployment-requires-approval"></a>

- [Step 1 manual verification (deployment requires approval)](docs/testing.md#step-1-manual-verification-deployment-requires-approval)

<a id="offline-verification"></a>

- [Offline verification](docs/testing.md#offline-verification)

</details>
