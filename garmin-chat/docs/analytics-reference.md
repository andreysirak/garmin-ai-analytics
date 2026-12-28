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

## Request execution

Spring AI handles the synchronous tool-calling loop. Ollama HTTP calls and JDBC
queries use the timeouts in the [configuration reference](configuration.md).
Large ranges can require a dedicated calculation for exact statistics.

Successful responses contain `answer`, `startDate`, and `endDate`. Both date
fields are currently null.

## Backend packages

| Package | Responsibility |
| --- | --- |
| `controller` | HTTP request, response and error handling |
| `service` | Conversation ownership and lifecycle, chat service and Garmin sleep/daily-summary validation |
| `tools` | Spring AI tool definitions for the Garmin services |
| `repository` | Conversation history, sleep and daily-summary queries and typed record mapping |
| `config` | Datasources, HTTP and AI sessions, context policy, chat client and tools |
