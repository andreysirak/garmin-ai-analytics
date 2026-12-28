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
| `GET /api/conversations/{id}/messages?limit=20&before=123` | 200, chronological `turns`, exclusive `nextBefore` cursor or null; `busy` is always false |
| `POST /api/conversations/{id}/messages` | 200, final answer. Send JSON with a new UUID `requestId` and nonblank `message` up to 8000 characters |
| `DELETE /api/conversations/{id}` | 204, permanently removes the session, events and metadata |

Omit `before` to start at the latest page. Limits are 1–50 turns, default 20.
Each turn has `sequence`, `question` and a nullable `answer` when no answer was
recorded. Prepend older pages. New appends cannot shift an existing cursor.
For compatibility the request still requires `requestId`, but it is not stored
or used for deduplication. Malformed input returns
400. A missing or expired owner on a scoped request returns 401. A foreign or
absent conversation returns 404. Only explicit creation starts a new chat.

The evaluation CLI uses these same endpoints with a fresh anonymous session
and conversation for each trial, then deletes the conversation. It must target
an isolated synthetic deployment, not real user data.

## Storage and execution

The conversation ID is the Spring AI session ID. The server stores the owner
as indexed session metadata and checks it before reading, deleting or sending.
The first saved question supplies up to 64 title characters; the latest message
timestamp orders the chat list.

Spring AI 2.1.0's [session advisors](https://docs.spring.io/spring-ai/reference/memory/session/chat-client.html)
write user, assistant and tool events through `DefaultSessionService` and
[`JdbcSessionRepository`](https://docs.spring.io/spring-ai/reference/integrations/stores/session-jdbc.html).
History reads the full event log through `SessionService`, projects user
questions and final assistant answers, and excludes synthetic messages and tool
traffic. Its cursor is a position in the append-only event log. The native API
does not provide this form of pagination: listing and paging read events into
memory, suitable for a small local MVP but not large histories. The model sees
the active view. The built-in [window strategy](https://docs.spring.io/spring-ai/reference/memory/session/compaction.html)
adds boundaries between complete turns without summarizing or removing
completed events. The [prompt budget](configuration.md#storage-and-context)
applies inside the standard tool loop. Prior messages help resolve intent
and dates. Tools fetch measurements from staging under the server profile.

## Failures and retention

- The UI prevents another send or deletion in the same conversation while its
  request is pending in that tab, including after switching chats. Other tabs,
  windows, direct API clients and backend instances are not coordinated.
  Concurrent requests to one session can interleave and corrupt its context.
- There is no durable request idempotency, automatic rollback or partial-turn
  recovery. A failed or interrupted request may leave a question or tool events
  in history and in the next model context. Spring AI guards incomplete tool
  exchanges, but it does not guarantee request-level recovery.
- A disconnected browser may leave the server finishing the request. No
  automatic retry is performed. Reload history and check the result before
  deciding whether to send again; a missing answer does not prove execution
  stopped. Use a new chat if the previous context is uncertain.
- Chat schema data includes sensitive messages and tool results. Protect
  database access and backups under the [PostgreSQL lifecycle](../../docs/database-storage.md).
  Expiring HTTP sessions removes access only. There is no automatic AI event
  purge. Spring AI's default expiry timestamp alone does not schedule one.
  Data stays until explicit deletion or administrative cleanup, including
  orphaned chats after cookie loss. Older backups follow their own retention.
