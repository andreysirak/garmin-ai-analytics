package com.garmin.analytics.chat.repository;

import com.garmin.analytics.chat.model.Conversation;
import com.garmin.analytics.chat.model.HistoryPage.Turn;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ConversationRepository {
  private final JdbcClient jdbc;

  public ConversationRepository(@Qualifier("chatJdbc") JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Conversation create(UUID owner, UUID id) {
    return jdbc.sql("""
        INSERT INTO conversation(id, owner_id) VALUES (?, ?)
        RETURNING id, title, created_at, updated_at
        """).params(id.toString(), owner).query(this::conversation).single();
  }

  public List<Conversation> list(UUID owner) {
    return jdbc.sql("""
        SELECT id, title, created_at, updated_at FROM conversation
        WHERE owner_id = ? ORDER BY updated_at DESC, id
        """).param(owner).query(this::conversation).list();
  }

  private Conversation conversation(ResultSet row, int index) throws SQLException {
    return new Conversation(UUID.fromString(row.getString("id")), row.getString("title"),
        row.getTimestamp("created_at").toInstant(), row.getTimestamp("updated_at").toInstant());
  }

  public boolean lockOwned(UUID owner, UUID id) {
    return jdbc.sql("SELECT id FROM conversation WHERE owner_id = ? AND id = ? FOR UPDATE")
        .params(owner, id.toString()).query(String.class).optional().isPresent();
  }

  public boolean busy(UUID id) {
    return jdbc.sql("""
        SELECT EXISTS (SELECT FROM submission WHERE conversation_id = ? AND state = 'running')
        """).param(id.toString()).query(Boolean.class).single();
  }

  public boolean start(UUID id, UUID requestId) {
    return jdbc.sql("""
        INSERT INTO submission(conversation_id, request_id, state, before_seq)
        SELECT ?, ?, 'running', coalesce(max(seq), 0) FROM ai_session_event WHERE session_id = ?
        ON CONFLICT DO NOTHING
        """).params(id.toString(), requestId, id.toString()).update() == 1;
  }

  // The advisors have finished all rounds. Only the outer two messages are visible.
  public void complete(UUID id, UUID requestId) {
    int changed = jdbc.sql("""
        UPDATE submission s SET state = 'done', (question_seq, answer_seq) = (
          SELECT min(seq) FILTER (WHERE message_type = 'USER'),
                 max(seq) FILTER (WHERE message_type = 'ASSISTANT')
          FROM ai_session_event
          WHERE session_id = s.conversation_id AND seq > s.before_seq
            AND event_type = 'MESSAGE' AND NOT synthetic
        ) WHERE conversation_id = ? AND request_id = ? AND state = 'running'
        """).params(id.toString(), requestId).update();
    if (changed != 1) {
      throw new IllegalStateException("Missing active submission");
    }
    jdbc.sql("""
        UPDATE conversation c SET updated_at = now(),
          title = CASE WHEN c.created_at = c.updated_at THEN left(trim(e.message_content), 64)
                       ELSE c.title END
        FROM submission s JOIN ai_session_event e
          ON e.session_id = s.conversation_id AND e.seq = s.question_seq
        WHERE c.id = ? AND s.conversation_id = c.id AND s.request_id = ?
        """).params(id.toString(), requestId).update();
  }

  public void discardIncomplete(UUID id, UUID requestId) {
    jdbc.sql("""
        WITH failed AS (
          UPDATE submission SET state = 'failed'
          WHERE conversation_id = ? AND request_id = ? AND state = 'running'
          RETURNING conversation_id, before_seq
        )
        DELETE FROM ai_session_event e USING failed f
        WHERE e.session_id = f.conversation_id AND e.seq > f.before_seq
        """).params(id.toString(), requestId).update();
  }

  public List<Turn> history(UUID id, long before, int limit) {
    return jdbc.sql("""
        SELECT s.answer_seq, q.message_content, a.message_content
        FROM submission s
        JOIN ai_session_event q ON q.session_id = s.conversation_id AND q.seq = s.question_seq
        JOIN ai_session_event a ON a.session_id = s.conversation_id AND a.seq = s.answer_seq
        WHERE s.conversation_id = ? AND s.state = 'done' AND s.answer_seq < ?
        ORDER BY s.answer_seq DESC LIMIT ?
        """).params(id.toString(), before, limit)
        .query((row, index) -> new Turn(row.getLong(1), row.getString(2), row.getString(3))).list();
  }
}
