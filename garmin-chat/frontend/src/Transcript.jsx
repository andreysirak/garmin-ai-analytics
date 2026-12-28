import React, { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { history, sendMessage } from './api';

export default function Transcript({ chat, onSent, onExpired, onDelete }) {
  const [page, setPage] = useState(null);
  const [message, setMessage] = useState('');
  const [pending, setPending] = useState('');
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [uncertain, setUncertain] = useState(false);
  const transcript = useRef(null);
  const oldHeight = useRef(0);
  const mounted = useRef(false);

  function report(failure) {
    if (!mounted.current) return;
    if (failure.status === 401) onExpired(failure.message);
    else {
      if (failure.status === 404) setPage(null);
      setError(failure.message);
    }
  }

  async function load(before) {
    setLoading(true);
    setError('');
    try {
      const result = await history(chat.id, before);
      if (!mounted.current) return;
      oldHeight.current = before ? transcript.current.scrollHeight : 0;
      setPage(previous => before
        ? { ...result, turns: [...result.turns, ...previous.turns] }
        : result);
      if (!before) setUncertain(false);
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

  useLayoutEffect(() => {
    const box = transcript.current;
    box.scrollTop = box.scrollHeight - oldHeight.current;
    oldHeight.current = 0;
  }, [page, pending]);

  const blocked = loading || !!pending || !page || page.busy || uncertain;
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
      setUncertain(true);
      await load();
    } catch (failure) {
      setUncertain(true);
      report(failure);
    } finally {
      setPending('');
    }
  }

  return (
    <section>
      <header>
        <h2>{chat.title}</h2>
        <button className="secondary" disabled={loading || !!pending} onClick={() => load()}>
          Reload history
        </button>
        <button className="danger" disabled={blocked} onClick={onDelete}>Delete chat</button>
      </header>
      <div ref={transcript} className="transcript" aria-label="Chat history" role="log">
        {page?.nextBefore && (
          <button className="secondary" disabled={loading || !!pending || uncertain}
            onClick={() => load(page.nextBefore)}>
            Load older messages
          </button>
        )}
        {page?.turns.map(turn => (
          <article key={turn.sequence}>
            <p className="question"><strong>You</strong>{turn.question}</p>
            <p><strong>Garmin chat</strong>{turn.answer}</p>
          </article>
        ))}
        {pending && <p className="question"><strong>You</strong>{pending}</p>}
        {!pending && !page?.busy && page?.turns.length === 0 && <p>No messages yet.</p>}
      </div>
      {pending ? <p role="status">Preparing your answer…</p>
        : loading && <p role="status">Loading history…</p>}
      {page?.busy && <p>Request pending. Reload history to check its status.</p>}
      {error && <p role="alert">{error}</p>}
      {uncertain && !loading && <p>Reload history before sending again.</p>}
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
