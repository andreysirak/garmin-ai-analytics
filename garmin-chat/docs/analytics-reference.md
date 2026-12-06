# Garmin chat analytics reference

[Chat overview](../README.md) · [Setup](setup.md) · [Verification](testing.md)

## Garmin tool inputs

All tools accept inclusive `startDate` and `endDate` arguments in
`YYYY-MM-DD` format. The services validate both dates, their order, and the
configured maximum range. The end date cannot be after today in the configured
timezone. Repositories use parameterized read-only queries for the
server-configured profile.

A missing date means the query returned no staging row for that day. A null
measurement is unavailable. A recorded zero is a valid measurement.

## Sleep Java API

`get_sleep_data` reads `staging.stg_garmin_sleep` and returns one
`GarminSleepRecord(calendarDate, payload)` per staging date, in date order.
Durations are in seconds. GMT and Garmin-local wall-clock timestamps retain
their original epoch-millisecond values.

## Daily Summary retrieval v2

`get_daily_summary_data` retrieves typed records from
`staging.stg_garmin_daily_summary_v2`. The full payload includes movement,
calories, heart rate, intensity minutes, stress, Body Battery, hydration,
respiration, pulse oximetry, and jet lag.

The same repository exposes focused queries for `get_movement_data`,
`get_heart_rate_data`, `get_calories_data`, `get_stress_data` and
`get_body_battery_data`. Each query returns the date and the selected section.
Absent sections are represented by null.

## Request execution and context budget

Spring AI handles the synchronous tool-calling loop. Each model turn and tool
read checks the request deadline. The caller waits up to the configured
deadline and interrupts the worker on timeout or cancellation. JDBC
statements use the smaller of the configured query timeout and the remaining
budget rounded up to a whole second.

The model-turn advisor checks estimated context usage before inference,
including tool definitions, prior messages, returned readings, and reserved
answer space. If the estimate exceeds the context window, chat asks for a
shorter question or range. Large ranges can require a dedicated calculation
for exact statistics.

Successful responses keep the `answer`, `startDate`, and `endDate` fields.
The date fields are populated when the completed reads agree on a contiguous
range of observed dates. Other answers use null dates.

## Backend packages

| Package | Responsibility |
| --- | --- |
| `controller` | HTTP request, response and error handling |
| `service` | Chat service and Garmin sleep/daily-summary validation |
| `tools` | Spring AI tool definitions for the Garmin services |
| `repository` | Sleep and daily-summary queries and typed record mapping |
| `ai.model`, `ai.prompt` | Ollama availability, transport, per-turn diagnostics and context budget |
| `execution` | Deadline, cancellation and per-request accounting |
| `config` | Chat client, HTTP and JDBC configuration |
