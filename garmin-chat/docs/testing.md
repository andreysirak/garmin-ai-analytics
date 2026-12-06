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

The browser sends `{"message":"..."}` to `POST /api/chat`. Successful
responses contain `answer`, `startDate`, and `endDate`. The date fields
can be null.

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
date and profile validation, zero versus missing readings, timeouts,
cancellation, logging, wiring and the HTTP contract.

The evaluation workflow also runs `make chat-eval-test`,
`make chat-eval-component-test`, and `make chat-eval-list`. See the
[standalone evaluation guide](../../ai-evaluation-framework/README.md) for
synthetic application captures and historical model fixtures.

## Live Ollama tool calling

Run with a local Ollama deployment and a preloaded tool-capable model.

```sh
mvn -B -ntp -f garmin-chat/backend/pom.xml -Pchat-live-ollama verify
```

`OllamaToolCallingSmokeIT` calls the configured model using the application
client, a fixed clock and a repository stub. It checks that the model requests
movement data and uses the synthetic step value in its final answer.
