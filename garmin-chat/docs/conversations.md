# Conversations and memory

[Setup](setup.md) · [Configuration](configuration.md) · [Smoke test](testing.md#conversation-smoke-test)

## Access

**New chat** establishes an anonymous server-side HTTP session when needed.
Spring Session JDBC stores a random owner UUID under that session. Its
`GARMIN_CHAT_SESSION` cookie is HttpOnly, SameSite Strict and scoped to
`/api/conversations`. The idle timeout is 24 hours. An unexpired cookie works
across backend restarts against the same database. Losing the cookie, ending
the browser session or timing out loses access. Cross-device access and
recovery would require authentication. The browser retains only the selected
conversation ID in tab session storage.

This is a single-profile local demo. Everyone who can reach the backend can
ask about the configured Garmin profile. Keep the application private. Each
owner sees only their chats. Use a separate history database or clear old
sessions before switching profiles to avoid carrying prior readings forward.

## Browser contract

| Method and path | Result |
| --- | --- |
| `POST /api/conversations` | 201, new server UUID, title and timestamps |
| `GET /api/conversations` | 200, owned chats ordered by last change, empty for a fresh browser |
| `GET /api/conversations/{id}/messages?limit=20&before=123` | 200, chronological `turns`, exclusive `nextBefore` cursor or null, and `busy` |
| `POST /api/conversations/{id}/messages` | 200, final answer. Send JSON with a new UUID `requestId` and nonblank `message` up to 8000 characters |
| `DELETE /api/conversations/{id}` | 204, permanently removes the session, events, submission records and metadata |

Omit `before` to start at the latest page. Limits are 1–50 complete turns,
default 20. Each turn has `sequence`, `question` and `answer`. Prepend older
pages. New appends cannot shift an existing cursor. Malformed input returns
400. A missing or expired owner on a scoped request returns 401. A foreign or
absent conversation returns 404. Only explicit creation starts a new chat.

The evaluation CLI uses these same endpoints with a fresh anonymous session
and conversation for each trial, then deletes the conversation. It must target
an isolated synthetic deployment, not real user data.

## Storage and execution

The conversation ID is the Spring AI session ID. The conversation service checks
ownership in PostgreSQL and locks the metadata row for short operations.
The first completed question supplies up to 64 title characters. A submission
row records its request UUID, status and event positions. A partial unique
index permits one running request per chat. The reservation commits before
inference. Other chats may proceed within the configured Ollama limits.

Spring AI 2.1.0's [session advisors](https://docs.spring.io/spring-ai/reference/memory/session/chat-client.html)
write user, assistant and tool events through `DefaultSessionService` and
[`JdbcSessionRepository`](https://docs.spring.io/spring-ai/reference/integrations/stores/session-jdbc.html).
After a successful turn, the application records the first user and last
assistant positions from that turn. History joins those positions to the
full event log, excluding synthetic messages and intermediate tool traffic.
The model sees the active view. The built-in [window strategy](https://docs.spring.io/spring-ai/reference/memory/session/compaction.html)
adds boundaries between complete turns without summarizing or removing
completed events. The [prompt budget](configuration.md#storage-and-context)
applies inside the standard tool loop. Prior messages help resolve intent
and dates. Tools fetch measurements from staging under the server profile.

## Failures and retention

- Duplicate request IDs and sends or deletes during inference return 409.
  Request IDs remain consumed even after a failed turn. Check history before
  explicitly submitting a new request with a fresh UUID.
- A handled failure discards events after the reserved position in that chat,
  including partial tool exchanges. Failed questions appear only as transient
  UI errors. The transcript and next model request retain the preceding turns.
- A disconnected browser may leave the server finishing the request. Reload
  history to check the outcome. A process crash or storage outage can leave
  `busy` set. No timeout steals the reservation or replays an uncertain call.
  For confirmed abandoned requests, stop **all** backend instances, back up
  the database, inspect running submission IDs, then run
  [recover-interrupted.sql](../sql/recover-interrupted.sql) with psql and
  `ON_ERROR_STOP=1`. It discards all unfinished tails and marks those IDs
  failed. Restart the backend afterwards.
- Chat schema data includes sensitive messages and tool results. Protect
  database access and backups under the [PostgreSQL lifecycle](../../docs/database-storage.md).
  Expiring HTTP sessions removes access only. There is no automatic AI event
  purge. Spring AI's default expiry timestamp alone does not schedule one.
  Data stays until explicit deletion or administrative cleanup, including
  orphaned chats after cookie loss. Older backups follow their own retention.
