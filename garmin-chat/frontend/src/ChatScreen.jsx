import React, { useEffect, useRef, useState } from 'react';
import { createChat, deleteChat, listChats } from './api';
import Transcript from './Transcript';

const selectionKey = 'garmin.selectedChat';

export default function ChatScreen() {
  const [chats, setChats] = useState([]);
  const [selected, setSelected] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [pending, setPending] = useState({});
  const [sendErrors, setSendErrors] = useState({});
  const revision = useRef(0);

  function select(id) {
    if (id) sessionStorage.setItem(selectionKey, id);
    else sessionStorage.removeItem(selectionKey);
    setSelected(id);
    setError('');
  }

  function unavailable(message) {
    revision.current++;
    setChats([]);
    select(null);
    setError(message);
  }

  async function refresh() {
    const current = ++revision.current;
    try {
      const list = await listChats();
      if (current !== revision.current) return;
      setChats(list);
      const saved = sessionStorage.getItem(selectionKey);
      if (saved && !list.some(chat => chat.id === saved)) {
        select(null);
        setError('Saved chat unavailable. The browser session may have expired.');
      } else {
        select(saved);
      }
    } catch (failure) {
      if (current !== revision.current) return;
      if (failure.status === 401) unavailable(failure.message);
      else setError(failure.message);
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => { refresh(); }, []);

  async function change(action) {
    if (loading) return;
    if (action === 'delete' && !window.confirm('Delete this chat and all its messages?')) return;
    revision.current++;
    setLoading(true);
    try {
      if (action === 'create') {
        const chat = await createChat();
        select(chat.id);
      } else {
        await deleteChat(selected);
        select(null);
      }
      await refresh();
    } catch (failure) {
      if (failure.status === 401) unavailable(failure.message);
      else setError(failure.message);
    } finally {
      setLoading(false);
    }
  }

  const active = chats.find(chat => chat.id === selected);
  function setChatPending(id, message) {
    setPending(previous => {
      const next = { ...previous };
      if (message) next[id] = message;
      else delete next[id];
      return next;
    });
  }

  function setChatSendError(id, message) {
    setSendErrors(previous => {
      const next = { ...previous };
      if (message) next[id] = message;
      else delete next[id];
      return next;
    });
  }

  return (
    <main>
      <aside>
        <h1>Garmin chat</h1>
        <button onClick={() => change('create')} disabled={loading}>New chat</button>
        <nav aria-label="Conversations">
          {chats.map(chat => (
            <button key={chat.id} disabled={loading} aria-current={chat.id === selected}
              onClick={() => select(chat.id)}>
              {chat.title}
              <small>{new Date(chat.updatedAt).toLocaleString()}</small>
            </button>
          ))}
        </nav>
        {loading && <p role="status">Loading chats…</p>}
        {error && <p role="alert">{error}</p>}
        <button className="secondary" disabled={loading} onClick={refresh}>Reload list</button>
      </aside>
      {active ? (
        <Transcript key={active.id} chat={active} onSent={refresh}
          pending={pending[active.id] || ''} setPending={message => setChatPending(active.id, message)}
          sendError={sendErrors[active.id] || ''}
          setSendError={message => setChatSendError(active.id, message)}
          onExpired={unavailable} onDelete={() => change('delete')} />
      ) : (
        <section className="empty">
          <h2>Ask your Garmin watch</h2>
          {!loading && <p>Start a new chat or select a saved conversation.</p>}
        </section>
      )}
    </main>
  );
}
