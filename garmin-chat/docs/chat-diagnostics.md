# Chat diagnostics and local model evaluation (#66)

## Normal operation

Each request gets a `request_id` shared by the HTTP thread, model turns and
tool execution. Use it to follow `chat_started`, `model_started`,
`model_completed` or `model_failed`, and `chat_completed` or `chat_failed`.
The request summary includes elapsed time and the number of model calls.

Model logs include input size, token budgets, a SHA-256 fingerprint of the
system instructions, provider usage, finish reason and tool-call count.
Questions, dates, tool arguments, readings and answers are private.

## Explicit local sensitive diagnostics

Add to your existing, ignored `garmin-chat/values.local.yaml` and deploy manually:

```yaml
chat:
  diagnosticsEnabled: true
```

Keep any other existing `chat` overrides in that same mapping. `make chat-up`
rolls out the backend with the `chat-diagnostics` Spring profile. It writes
`/tmp/chat-diagnostics/chat.log` **inside the backend container**, not stdout.
The Docker entrypoint uses `umask 077` (directory 0700 and file 0600 on creation).
The non-root backend owns the files. No new Secret, PVC or external service is
created. Files are ephemeral; collect needed traces before Pod replacement.

The dedicated logger has no console propagation. The active file rolls at 5 MB
or a date boundary, archives retain two days and are capped at 20 MB; allow for
the active file and the event that crosses a threshold. Retention is evaluated
as logging/rollover occurs, not by an independent deletion timer.

Each trace event is one JSON line with the request ID.

- `model_request` records the turn number, messages, model options and tool
  definitions. A later turn includes the earlier tool calls and their results.
- `model_response` records the turn number and assistant messages, including
  proposed tool calls and the final answer.

These files can contain personal health information and user-supplied text.
Keep them local and out of Git and PR attachments.

Find the current backend Pod and view a trace privately:

```sh
kubectl --context kind-garmin-ai-analytics -n garmin-analytics get pods \
  -l app.kubernetes.io/instance=garmin-chat,app.kubernetes.io/component=backend
# Substitute the Pod name; do not paste sensitive output into an issue.
kubectl --context kind-garmin-ai-analytics -n garmin-analytics \
  exec POD_NAME -- cat /tmp/chat-diagnostics/chat.log
```

When finished, set `diagnosticsEnabled: false` and redeploy. Pod replacement
removes its ephemeral traces. Delete any private copies you made as well.
For a directly launched backend, use `SPRING_PROFILES_ACTIVE=chat-diagnostics`,
`GARMIN_CHAT_DIAGNOSTIC_DIRECTORY` pointing at a private directory, and launch
Java with `umask 077`. Broad application DEBUG is not needed.

## Evaluating tool calling

Use the cases in the [verification guide](testing.md). Check the first model
response for the requested tool names and dates, and the follow-up model
request for the returned readings. Compare the final answer with those results.

The [November 2026 evaluation](../../docs/evaluations/2026-11-19-garmin-chat/README.md)
records results for the earlier fixed workflow.
