import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { history, sendMessage } from './api';

export default function Transcript({
  chat, onSent, onExpired, onDelete, pending, setPending, sendError, setSendError,
}) {
  const [page, setPage] = useState(null);
  const [message, setMessage] = useState('');
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const transcript = useRef(null);
  const oldHeight = useRef(0);
  const mounted = useRef(false);
  const previousPending = useRef(pending);

  function report(failure) {
    if (!mounted.current) return;
    if (failure.status === 401) onExpired(failure.message);
    else {
      if (failure.status === 404) setPage(null);
      setError(failure.message);
    }
  }

  async function load(before, acknowledgeFailure = false) {
    setLoading(true);
    setError('');
    try {
      const result = await history(chat.id, before);
      if (!mounted.current) return;
      oldHeight.current = before ? transcript.current.scrollHeight : 0;
      setPage(previous => before
        ? { ...result, turns: [...result.turns, ...previous.turns] }
        : result);
      if (!before && acknowledgeFailure) setSendError('');
    } catch (failure) {
      report(failure);
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => {
    mounted.current = true;
    load();
    return () => { mounted.current = false; };
  }, [chat.id]);

  useEffect(() => {
    const finished = previousPending.current && !pending;
    previousPending.current = pending;
    if (finished && !sendError) load();
  }, [pending]);

  useLayoutEffect(() => {
    const box = transcript.current;
    box.scrollTop = box.scrollHeight - oldHeight.current;
    oldHeight.current = 0;
  }, [page, pending]);

  const blocked = loading || !!pending || !page || page.busy || !!sendError;
  async function submit(event) {
    event.preventDefault();
    if (blocked || !message.trim()) return;
    setPending(message);
    setMessage('');
    setError('');
    try {
      await sendMessage(chat.id, message);
      onSent();
      if (!mounted.current) return;
    } catch (failure) {
      if (failure.status === 401) onExpired(failure.message);
      else {
        setSendError(failure.message || 'Message failed. Reload history to check the result.');
        if (mounted.current && failure.status === 404) setPage(null);
      }
    } finally {
      setPending('');
    }
  }

  return (
    <section>
      <header>
        <h2>{chat.title}</h2>
        <button className="secondary" disabled={loading || !!pending} onClick={() => load(undefined, true)}>
          Reload history
        </button>
        <button className="danger" disabled={blocked} onClick={onDelete}>Delete chat</button>
      </header>
      <div ref={transcript} className="transcript" aria-label="Chat history" role="log">
        {page?.nextBefore && (
          <button className="secondary" disabled={loading || !!pending || !!sendError}
            onClick={() => load(page.nextBefore)}>
            Load older messages
          </button>
        )}
        {page?.turns.map(turn => (
          <article key={turn.sequence}>
            <p className="question"><strong>You</strong>{turn.question}</p>
            <p><strong>Garmin chat</strong>
              {turn.answer ?? (pending && turn === page.turns.at(-1)
                ? 'Awaiting an answer…' : 'No answer was recorded.')}
            </p>
          </article>
        ))}
        {pending && !(page?.turns.at(-1)?.question === pending && !page?.turns.at(-1)?.answer)
          && <p className="question"><strong>You</strong>{pending}</p>}
        {!pending && !page?.busy && page?.turns.length === 0 && <p>No messages yet.</p>}
      </div>
      {pending ? <p role="status">Preparing your answer…</p>
        : loading && <p role="status">Loading history…</p>}
      {page?.busy && <p>Request pending. Reload history to check its status.</p>}
      {(error || sendError) && <p role="alert">{error || sendError}</p>}
      {sendError && !loading && <p>Reload history before sending again.</p>}
      <form onSubmit={submit}>
        <label htmlFor="message">Your question</label>
        <div className="question-row">
          <input id="message" value={message} maxLength={8000} disabled={blocked}
            onChange={event => setMessage(event.target.value)}
            placeholder="Ask about a date range or follow up…" />
          <button type="submit" disabled={blocked || !message.trim()}>Send</button>
        </div>
      </form>
    </section>
  );
}
