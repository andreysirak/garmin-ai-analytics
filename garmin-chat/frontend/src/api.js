const root = '/api/conversations';

async function request(path = '', options = {}) {
  const response = await fetch(root + path, { cache: 'no-store', ...options });
  if (!response.ok) {
    const problem = await response.json().catch(() => null);
    const error = new Error(problem?.detail || `Request failed (${response.status}).`);
    error.status = response.status;
    throw error;
  }
  return response.status === 204 ? null : response.json();
}

export const listChats = () => request();
export const createChat = () => request('', { method: 'POST' });
export const deleteChat = id => request(`/${id}`, { method: 'DELETE' });
export const history = (id, before) =>
  request(`/${id}/messages` + (before ? `?before=${before}` : ''));
export const sendMessage = (id, message) => request(`/${id}/messages`, {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ message, requestId: crypto.randomUUID() }),
});
