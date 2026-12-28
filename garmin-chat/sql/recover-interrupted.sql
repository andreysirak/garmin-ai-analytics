-- OFFLINE ONLY. Stop all backend processes and confirm no inference is active.
-- Discard incomplete tails and keep request IDs consumed. Never replay a request.
BEGIN;
DELETE FROM chat.ai_session_event e USING chat.submission s
WHERE s.state = 'running' AND e.session_id = s.conversation_id AND e.seq > s.before_seq;
UPDATE chat.submission SET state = 'failed' WHERE state = 'running';
COMMIT;
