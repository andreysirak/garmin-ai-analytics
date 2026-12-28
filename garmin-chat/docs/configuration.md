# Chat configuration reference

[Chat overview](../README.md) · [Setup](setup.md) · [Analytics reference](analytics-reference.md)

[Chart defaults](../../infrastructure/helm/garmin-chat/values.yaml) configure:

| Setting | Default / meaning |
| --- | --- |
| `chat.timezone` | `Europe/Oslo`; IANA timezone for relative dates |
| `chat.responseTokens` | 1024; answer token limit and reserved context space |
| `chat.memoryTokens` | 2048 estimated tokens for completed turns, set via `GARMIN_CHAT_MEMORY_TOKENS` |
| `chat.maxQueryDays` | 31 inclusive calendar days; rejects larger ranges before PostgreSQL |
| `chat.modelTimeoutSeconds` | 300 seconds per Ollama HTTP call |
| `frontend.proxyReadTimeoutSeconds` | 1800 seconds, Nginx upstream read inactivity timeout |
| `ollama.contextLength` | 8192; used by both Spring AI and Ollama |
| `ollama.model` | `qwen3:4b-instruct-2507-q4_K_M` |
| `ollama.resources` | CPU request 250m / limit 2; memory request 1536Mi / limit 4608Mi (4.5 GiB) |
| `database.url` | `jdbc:postgresql://garmin-postgresql.garmin-analytics.svc.cluster.local:5432/garmin_analytics` |
| `database.usernameKey` | `username` |
| `database.passwordKey` | `password` |
| `database.existingSecret` | `garmin-chat-database` |
| `database.profileIdKey` | `profile-id` |

The model is a [quantized Qwen3 4B Instruct model](https://ollama.com/library/qwen3:4b-instruct-2507-q4_K_M)
on pinned [Ollama 0.40.16](https://github.com/ollama/ollama/releases/tag/v0.40.16).
Inference uses CPU, one loaded model, one concurrent inference and one queued
request. Requests/limits/model are configurable. Keep the configured context
within the selected model's supported window and available memory.

For the Qwen2.5 fallback, set `OLLAMA_MODEL=qwen2.5:1.5b-instruct-q4_K_M`
for the backend or `ollama.model` to the same tag in Helm.

The configured Ollama model must support tool calling. Spring AI sends the seven
Garmin tool definitions and loops over model replies that request tools. A
direct answer uses one inference call. A question with tool calls uses at least
two. The frontend proxy timeout is configured independently of the model timeout.
It limits how long Nginx waits for data from the synchronous backend response.

Direct backend runs configure the Ollama HTTP read timeout with
`OLLAMA_REQUEST_TIMEOUT` (default `300s`). The HTTP connect timeout is five
seconds and the JDBC query timeout is ten seconds. Model transport timeouts
return HTTP 503 with a retry hint.

Optional deployment overrides:

```sh
cp garmin-chat/values.example.yaml garmin-chat/values.local.yaml
```

The local file is ignored by Git and optional. It can change model, context,
resources, timezone and response reserve. It contains no fixed dates or personal
profile ID. Existing overrides are preserved. Offline checks do not deploy workloads.

## Database settings

`make chat` enables `localBootstrap=true` for both Helm lint and deployment.
Helm checks the merged `database` object against the five defaults above.
Omitting these settings or specifying the same values works. A different
value or an extra database field stops automatic setup before PostgreSQL access.
The release uses chart defaults plus the current overrides. Keep any overrides
you need in the selected values file.

For a custom URL, Secret or key mapping, use the
[manual Helm path](setup.md#manual-helm-deployment). Store the login, password
and profile ID in the referenced Kubernetes Secret. Put only the credential-free
URL, Secret name and key names in the values file.

## Storage and context

The Boot datasource uses `GARMIN_CHAT_DB_URL`, `GARMIN_CHAT_DB_USERNAME`
and `GARMIN_CHAT_DB_PASSWORD` for the dedicated `garmin_chat_app` role. Its
single pool selects schema `chat` and allows four connections. Spring Session,
Spring AI and application repositories share the same datasource and transaction
manager. Garmin queries explicitly select staging tables and use read-only
transactions; the database role itself cannot write staging. Use a URL without
embedded credentials. The application does not run DDL.

The Spring AI JDBC repository and session service are wired explicitly. In the
installed 2.1.0 starter, dialect auto-detection opens a database connection at
startup; explicitly selecting the PostgreSQL dialect preserves startup when the
database is temporarily unavailable, using the same datasource and transaction
manager.

Choose a positive history window well below context length. Spring AI applies
a token window at turn boundaries, preserving at least the latest turn.
The synchronous guard checks each assembled prompt using Spring AI's CL100K
estimator, including system instructions, messages, tool calls and results.
It deducts tool names, descriptions and schemas, 32 tokens per tool, 16 per
message, the response allowance and 1/8 of context for template and tokenizer
differences. Estimates can differ from Qwen's tokenizer. A large latest turn
can exceed the target. HTTP 422 asks for a smaller request or a fresh chat
if the assembled input exceeds the estimate. No tool result is truncated.
See [conversations](conversations.md) for the persistence and failure policies.

## Model readiness

Chat calls Ollama directly without an extra `/api/show` capability check.
Spring Boot's standard health and readiness endpoints remain available.
Model connection and inference failures are handled by the HTTP transport.

The [opt-in Ollama smoke test](testing.md#live-ollama-tool-calling) checks
whether the configured model can call the movement tool and answer from
synthetic readings.

## Sources of truth

This is the single prose reference for chat configuration defaults. The executable
sources take precedence: [Helm values](../../infrastructure/helm/garmin-chat/values.yaml)
for Kubernetes deployments and [application.yaml](../backend/src/main/resources/application.yaml)
for direct backend runs. Update this page alongside changes to those defaults.
Do not copy the settings table into setup, testing or overview pages.

The profile and database credentials are supplied through the existing Secret, not
Helm values. See [application credentials](setup.md#application-login-and-schema).
