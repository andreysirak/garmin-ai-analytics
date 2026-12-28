# Verify Garmin chat

[Chat overview](../README.md) · [Setup](setup.md) · [Analytics reference](analytics-reference.md) · [Diagnostics](chat-diagnostics.md)

<a id="step-1-manual-verification-deployment-requires-approval"></a>

## Manual application verification

After deploying against an isolated synthetic dataset, try the following cases
with dates in that dataset.

| Question | Check |
| --- | --- |
| What is a kilometre? | The model answers without calling Garmin tools. |
| How many steps did I take on 2026-11-15? | The answer matches the movement reading, including a recorded zero. |
| How much did I walk and sleep on 2026-11-15? | The model uses movement and overnight sleep readings in a single answer. |
| How many steps did I take on 2000-01-01? | If the date has no readings, the answer reports missing data and the date caption is absent. |
| How much did I sleep on 2026-02-30? | The answer asks for valid dates. |

### Conversation smoke test

1. Choose **New chat**. Ask “How many steps did I take from November 1 to
   November 14, 2026?” Check the answer against the synthetic records.
2. Create another chat. Confirm it starts empty, ask an unrelated question,
   then reopen the first chat. Verify the transcript contains only its own turns.
3. Refresh the page. Verify the same selection and history. Restart only the
   backend with the same database and profile, retaining the browser cookie.
   Reload the page and ask “What about the first week?” Verify that fresh
   tool readings for November 1–7 support the answer.
4. After more than 20 completed turns, load older messages. Check that the
   first question is still visible and that tool exchanges remain hidden.
5. Open a private browser window. Verify an empty list and no access using
   the original conversation ID. In the first window delete the chat and refresh.
   Check the other chat still opens. Clear its session cookie and verify the
   expired selection warning. See the [API contract](conversations.md).

## Offline verification

Run from the repository root with Java 25.

```sh
make chat-unit-test
make chat-integration-test
mvn -B -ntp -f garmin-chat/backend/pom.xml clean verify

npm --prefix garmin-chat/frontend ci
npm --prefix garmin-chat/frontend test
npm --prefix garmin-chat/frontend run build

python3 -m venv /tmp/garmin-chat-checks
/tmp/garmin-chat-checks/bin/python -m pip install -r garmin-chat/tests/requirements.txt
PATH="/tmp/garmin-chat-checks/bin:$PATH" make chat-validate
```

Maven runs unit tests with Surefire and offline integration tests with Failsafe.
The tests use a fixed clock, synthetic readings, fake Ollama responses and
stubbed repository or JDBC boundaries. They cover tool selection and results,
date and profile validation, zero versus missing readings, transport errors,
Spring wiring and the HTTP contract.

The evaluation workflow also runs `make chat-eval-test`,
`make chat-eval-component-test`, and `make chat-eval-list`. See the
[standalone evaluation guide](../../ai-evaluation-framework/README.md) for
synthetic application captures and historical model fixtures.

## Isolated PostgreSQL verification

With Java 25 and Docker available, run the separate Testcontainers suite.

```sh
mvn -B -ntp -f garmin-chat/backend/pom.xml -Pchat-postgres verify
```

The suite creates a disposable PostgreSQL 17 container, applies the schema,
starts the real HTTP server with a synthetic model, then restarts the server
against the same container. It exercises scoped cookies, permissions, isolation,
compaction with tools, cursor paging, oversized results, duplicate and concurrent
sends, failure cleanup, interruption recovery and deletion. It never needs a
local analytics database, Kubernetes credentials or an installed model.
Testcontainers may pull images on the first run.

### Local verification for #61

The Java 25 offline suite passed with a mocked model. Eight PostgreSQL tests
passed on PostgreSQL 17.11 with an embedded HTTP server, including role setup,
transaction rollback, evaluation isolation, backend restart, owner isolation,
failure recovery and concurrent requests. React component tests, the production
frontend build and offline Helm checks also passed. The Colima run used explicit
Testcontainers shutdown with Ryuk disabled. No test containers remained.
Live Ollama and browser smoke checks against a deployment were not run.
These results verify context assembly and storage only. Follow-up answer
quality still needs the manual checks above.

## Live Ollama tool calling

Run with a local Ollama deployment and a preloaded tool-capable model.

```sh
mvn -B -ntp -f garmin-chat/backend/pom.xml -Pchat-live-ollama verify
```

`OllamaToolCallingSmokeIT` calls the configured model using the application
client, a fixed clock and a repository stub. It checks that the model requests
movement data and uses the synthetic step value in its final answer.
