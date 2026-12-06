# Chat observability

Spring AI provides Micrometer observations for chat, model, and tool calls.
Garmin Chat logs request failures through SLF4J using the exception type.
Prompt, completion, and tool payload content logging is disabled by default.

Use the synthetic cases in the [verification guide](testing.md) to check tool
selection and compare final answers with known readings.

The [November 2026 evaluation](../../docs/evaluations/2026-11-19-garmin-chat/README.md)
records results for the earlier fixed workflow.
