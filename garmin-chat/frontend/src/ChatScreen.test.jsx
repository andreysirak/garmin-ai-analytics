import React from 'react';
import { afterEach, expect, it, vi } from 'vitest';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import ChatScreen from './ChatScreen';

const a = { id: 'a', title: 'Steps', updatedAt: '2026-10-01T00:00:00Z' };
const b = { ...a, id: 'b', title: 'Sleep' };
const empty = { turns: [], nextBefore: null, busy: false };
const turn = { sequence: 3, question: 'First week?', answer: 'A saved answer' };
const ok = data => ({ ok: true, json: async () => data });
const choose = async title => fireEvent.click(await screen.findByText(title));
const submit = text => {
  fireEvent.change(screen.getByLabelText('Your question'), { target: { value: text } });
  fireEvent.click(screen.getByText('Send'));
};

function start(...responses) {
  const fetch = vi.fn();
  responses.forEach(response => fetch.mockResolvedValueOnce(response));
  vi.stubGlobal('fetch', fetch);
  render(<ChatScreen />);
  return fetch;
}

afterEach(() => {
  cleanup();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

it('creates a chat and submits the exact question once with a unique request ID', async () => {
  const fetch = start(ok([]), ok(a), ok([a]), ok(empty));
  await screen.findByText(/Start a new chat/);
  await choose('New chat');
  await screen.findByText('No messages yet.');
  expect(fetch.mock.calls[1][1].method).toBe('POST');
  expect(screen.getByText('Send').disabled).toBe(true);
  submit('    ');
  expect(fetch).toHaveBeenCalledTimes(4);
  const pending = Promise.withResolvers();
  fetch.mockReturnValueOnce(pending.promise).mockResolvedValueOnce(ok([a]))
    .mockResolvedValueOnce(ok({ ...empty, turns: [turn] }));
  submit('  First week?  ');
  fireEvent.click(screen.getByText('Send'));
  expect(fetch).toHaveBeenCalledTimes(5);
  expect(fetch.mock.calls[4][0]).toBe('/api/conversations/a/messages');
  expect(JSON.parse(fetch.mock.calls[4][1].body)).toEqual({
    message: '  First week?  ', requestId: expect.stringMatching(/^[a-f0-9-]{36}$/),
  });
  pending.resolve(ok({ answer: turn.answer }));
  await screen.findByText(turn.answer);
});

it('restores selection, prepends older history and switches without mixing turns', async () => {
  sessionStorage.setItem('garmin.selectedChat', 'a');
  const older = { sequence: 1, question: 'Early', answer: 'Old answer' };
  const fetch = start(ok([a, b]), ok({ ...empty, turns: [turn], nextBefore: 3 }),
    ok({ ...empty, turns: [older] }), ok(empty));
  await screen.findByText(turn.answer);
  await choose('Load older messages');
  await screen.findByText(older.answer);
  expect(screen.getAllByRole('article').map(row => row.textContent))
    .toEqual([expect.stringContaining(older.answer), expect.stringContaining(turn.answer)]);
  expect(fetch.mock.calls[2][0]).toBe('/api/conversations/a/messages?before=3');
  await choose('Sleep');
  await screen.findByText('No messages yet.');
  expect(screen.queryByText(turn.answer)).toBeNull();
  expect(sessionStorage.getItem('garmin.selectedChat')).toBe('b');
});

it('ignores late history from another chat', async () => {
  const pending = Promise.withResolvers();
  start(ok([a, b]), pending.promise, ok(empty));
  await choose('Steps');
  await choose('Sleep');
  await screen.findByText('No messages yet.');
  await act(async () => pending.resolve(ok({ ...empty, turns: [turn] })));
  expect(screen.queryByText(turn.answer)).toBeNull();
});

it('deletes the selected chat after confirmation and clears selection', async () => {
  vi.stubGlobal('confirm', () => true);
  const fetch = start(ok([a]), ok(empty), { ok: true, status: 204 }, ok([]));
  await choose('Steps');
  await screen.findByText('No messages yet.');
  await choose('Delete chat');
  await waitFor(() => expect(screen.queryByText('Steps')).toBeNull());
  expect(fetch.mock.calls[2][1].method).toBe('DELETE');
  expect(sessionStorage.getItem('garmin.selectedChat')).toBeNull();
});

it('keeps the transcript on an uncertain send and requires an explicit history check', async () => {
  const fetch = start(ok([a]), ok({ ...empty, turns: [turn] }));
  await choose('Steps');
  await screen.findByText(turn.answer);
  fetch.mockRejectedValueOnce(new Error('Network unavailable'))
    .mockResolvedValueOnce(ok({ ...empty, busy: true })).mockResolvedValueOnce(ok(empty));
  submit('Again?');
  expect((await screen.findByRole('alert')).textContent).toContain('Network unavailable');
  expect(screen.getByText(turn.answer)).toBeTruthy();
  expect(screen.getByLabelText('Your question').disabled).toBe(true);
  await choose('Reload history');
  await screen.findByText(/Request pending/);
  expect(screen.getByText('Delete chat').disabled).toBe(true);
  await choose('Reload history');
  await screen.findByText('No messages yet.');
  expect(fetch.mock.calls.filter(([, options]) => options.method === 'POST')).toHaveLength(1);
});

it('clears unavailable saved selection and never silently creates a replacement', async () => {
  sessionStorage.setItem('garmin.selectedChat', 'lost');
  const fetch = start(ok([]));
  expect((await screen.findByRole('alert')).textContent).toMatch(/expired/);
  expect(fetch).toHaveBeenCalledTimes(1);
  expect(sessionStorage.getItem('garmin.selectedChat')).toBeNull();
});

it('reports non-JSON errors and clears private history on session expiry', async () => {
  start({ ok: false, status: 502, json: async () => { throw new Error(); } }, ok([a]), ok({ ...empty, turns: [turn] }),
    { ok: false, status: 401, json: async () => ({ detail: 'Session expired' }) });
  expect((await screen.findByRole('alert')).textContent).toContain('502');
  await choose('Reload list');
  await choose('Steps');
  await screen.findByText(turn.answer);
  await choose('Reload history');
  expect((await screen.findByRole('alert')).textContent).toBe('Session expired');
  expect(screen.queryByText(turn.answer)).toBeNull();
});

it('keeps the selected chat when another conversation finishes in the background', async () => {
  const pending = Promise.withResolvers();
  const fetch = start(ok([a, b]), ok(empty), pending.promise,
    ok({ ...empty, turns: [turn] }), ok([a, b]));
  await choose('Steps');
  await screen.findByText('No messages yet.');
  submit('Pending question');
  await choose('Sleep');
  await screen.findByText(turn.answer);
  await act(async () => pending.resolve(ok({ answer: 'Background answer' })));
  expect(screen.queryByText('Background answer')).toBeNull();
  expect(screen.getByText(turn.answer)).toBeTruthy();
  expect(fetch).toHaveBeenCalledTimes(5);
  expect(sessionStorage.getItem('garmin.selectedChat')).toBe('b');
});

it('keeps a conversation disabled while its request runs after switching away and back', async () => {
  const pending = Promise.withResolvers();
  const fetch = start(ok([a, b]), ok(empty), pending.promise, ok(empty), ok(empty));
  await choose('Steps');
  await screen.findByText('No messages yet.');
  submit('Pending question');
  await choose('Sleep');
  await screen.findByText('No messages yet.');
  await choose('Steps');
  expect((await screen.findByLabelText('Your question')).disabled).toBe(true);
  expect(screen.getByText('Delete chat').disabled).toBe(true);
  fetch.mockResolvedValueOnce(ok([a, b])).mockResolvedValueOnce(ok({
    ...empty, turns: [{ sequence: 1, question: 'Pending question', answer: 'Done' }],
  }));
  await act(async () => pending.resolve(ok({ answer: 'Done' })));
  await screen.findByText('Done');
  expect(screen.getByLabelText('Your question').disabled).toBe(false);
});

it('retains a failed background request until that conversation reloads its history', async () => {
  const pending = Promise.withResolvers();
  const fetch = start(ok([a, b]), ok(empty), pending.promise, ok(empty));
  await choose('Steps');
  await screen.findByText('No messages yet.');
  submit('Pending question');
  await choose('Sleep');
  await screen.findByText('No messages yet.');
  await act(async () => pending.reject(new Error('Network unavailable')));
  fetch.mockResolvedValueOnce(ok(empty)).mockResolvedValueOnce(ok(empty));
  await choose('Steps');
  expect((await screen.findByRole('alert')).textContent).toContain('Network unavailable');
  expect(screen.getByLabelText('Your question').disabled).toBe(true);
  await choose('Reload history');
  await waitFor(() => expect(screen.getByLabelText('Your question').disabled).toBe(false));
  expect(screen.queryByRole('alert')).toBeNull();
  expect(fetch.mock.calls.filter(([, options]) => options.method === 'POST')).toHaveLength(1);
});

it('shows a saved question without inventing a missing answer', async () => {
  start(ok([a]), ok({ ...empty, turns: [{ sequence: 1, question: 'Failed?', answer: null }] }));
  await choose('Steps');
  await screen.findByText('Failed?');
  expect(screen.getByText('No answer was recorded.')).toBeTruthy();
});
