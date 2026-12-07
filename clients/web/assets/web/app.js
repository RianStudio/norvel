import { memoryRequest, post } from './api.js';

const byId = id => document.getElementById(id);
const pair = byId('pair');
const code = byId('code');
const draft = byId('draft');
const memories = byId('memories');
const dialog = byId('delete-dialog');
const page = new AbortController();
const encoder = new TextEncoder();
const dates = new Intl.DateTimeFormat('en-US', { dateStyle: 'medium', timeStyle: 'short' });
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

const connectionLabels = {
  unpaired: 'Unpaired',
  connecting: 'Requesting pairing',
  waiting: 'Waiting for Android approval',
  connected: 'Connected',
  offline: 'Device offline',
  revoked: 'Authorization revoked',
  expired: 'Session expired',
  locked: 'Device locked',
  storage: 'Device storage unavailable',
};

const failureMessages = {
  OFFLINE: 'Unable to connect to the device. Check your network and make sure the Android app is in the foreground.',
  SERVICE_STOPPED: 'The browser service on Android has stopped. Restart it on the device.',
  UNAUTHENTICATED: 'Invalid credentials. Check the pairing code or pair again on Android.',
  SESSION_EXPIRED: 'Session expired. Start a new pairing window on Android.',
  REVOKED: 'Android revoked this authorization. Please pair again.',
  PAIRING_EXPIRED: 'Pairing window closed. Start a new window on Android.',
  FORBIDDEN: 'This operation is not permitted by the current authorization.',
  DEVICE_LOCKED: 'Unlock the Android device, then check the connection.',
  KEY_UNAVAILABLE: 'Device key unavailable. Unlock the device and check the connection.',
  STORAGE_UNAVAILABLE: 'The device is temporarily unable to access encrypted storage. Check on Android.',
  RATE_LIMITED: 'Too many requests. Please wait and try again.',
  RECEIPT_LIMIT: 'The device receipt limit has been reached. Please try again later.',
  REQUEST_EXPIRED: 'The device could not confirm the original request. Refresh the list and verify your records first.',
  CONFLICT: 'The device detected a request conflict. Refresh the list and verify your records first.',
  NOT_FOUND: 'This memory is no longer on the device. Refresh the list.',
  INVALID_REQUEST: 'The device rejected the request payload. Check your input and try again.',
  INVALID_RESPONSE: 'Could not verify the device response. Check the connection and app build.',
};

const invalidSession = {
  UNAUTHENTICATED: 'expired',
  SESSION_EXPIRED: 'expired',
  REVOKED: 'revoked',
};
const retryableMutation = new Set(['DEVICE_LOCKED', 'STORAGE_UNAVAILABLE', 'KEY_UNAVAILABLE', 'RATE_LIMITED']);

let session = null;
let connection = 'unpaired';
let busy = false;
let pending = null;
let reviewRequired = false;
let deviceRecords = [];
let cursor = null;
let listLoaded = false;
let selectedRecord = null;

pair.addEventListener('submit', event => {
  event.preventDefault();
  if (!code.validity.valid) return;
  const value = code.value.trim();
  run(() => startPairing(value));
});

byId('check').addEventListener('click', () => run(checkConnection));
byId('refresh').addEventListener('click', () => run(() => {
  setFeedback('');
  return loadMemories();
}));
byId('more').addEventListener('click', () => run(() => loadMemories(cursor)));

draft.addEventListener('input', syncControls);
byId('write').addEventListener('submit', event => {
  event.preventDefault();
  if (byId('save').disabled) return;
  run(() => startMutation('memory.create', { content: draft.value.trim() }));
});

byId('confirm-result').addEventListener('click', () => run(confirmMutation));
byId('finish-review').addEventListener('click', () => {
  if (byId('finish-review').disabled) return;
  reviewRequired = false;
  setFeedback('');
  syncControls();
});

dialog.addEventListener('close', () => {
  const record = selectedRecord;
  selectedRecord = null;
  byId('delete-preview').textContent = '';
  if (dialog.returnValue === 'delete' && record && canMutate('memory:delete')) {
    run(() => startMutation('memory.delete', { memory_id: record.memory_id }));
  }
});

window.addEventListener('offline', () => {
  if (!session) return;
  setConnection('offline');
  resetList();
  setFeedback(failureMessages.OFFLINE, 'warning');
  syncControls();
});

window.addEventListener('pagehide', () => {
  page.abort();
  clearSession();
  setConnection('unpaired');
  reviewRequired = false;
  setFeedback('');
  syncControls();
});

window.addEventListener('pageshow', event => {
  if (event.persisted) location.reload();
});

syncControls();

async function run(action) {
  if (busy || page.signal.aborted) return;
  busy = true;
  syncControls();
  try {
    await action();
  } catch (error) {
    if (!page.signal.aborted) handleFailure(error);
  } finally {
    busy = false;
    if (!page.signal.aborted) syncControls();
  }
}

async function startPairing(value) {
  clearSession();
  setConnection('connecting');
  setFeedback('');
  try {
    const candidate = await post('/api/v1/pairing/request', `Pairing ${value}`, page.signal);
    if (page.signal.aborted) return;
    if (!uuid.test(candidate.device_id) || !/^[0-9]{6}$/.test(candidate.verification) || !candidate.claim) {
      throw { code: 'INVALID_RESPONSE' };
    }
    byId('digits').textContent = candidate.verification;
    byId('device').textContent = candidate.device_id;
    setConnection('waiting');
    syncControls();
    const deadline = performance.now() + 120_000;
    while (!page.signal.aborted && performance.now() < deadline) {
      await new Promise(resolve => setTimeout(resolve, 2_000));
      if (page.signal.aborted || performance.now() >= deadline) break;
      const grant = await post('/api/v1/pairing/claim', `Claim ${candidate.claim}`, page.signal);
      if (page.signal.aborted) return;
      if (grant.state === 'pending') continue;
      if (!grant.token || !Array.isArray(grant.scopes) || !grant.scopes.includes('device:read')) {
        throw { code: 'INVALID_RESPONSE' };
      }
      session = { token: grant.token, scopes: new Set(grant.scopes), deviceId: candidate.device_id };
      byId('digits').textContent = '';
      byId('device').textContent = '';
      byId('session-device').textContent = session.deviceId;
      setConnection('connected');
      if (allows('memory:read')) await loadMemories();
      return;
    }
    if (!page.signal.aborted) handleFailure({ code: 'PAIRING_EXPIRED' });
  } catch (error) {
    if (!page.signal.aborted) handleFailure(error);
  }
}

async function checkConnection() {
  if (!session) return;
  const info = await post('/api/v1/device/status', `Bearer ${session.token}`, page.signal);
  if (page.signal.aborted) return;
  if (info.device_id !== session.deviceId) {
    abandonSession('expired');
    setFeedback('Device identity differs from when it was paired. Pair again on Android.', 'error');
    return;
  }
  setConnection('connected');
  setFeedback('');
  if (!listLoaded && allows('memory:read')) await loadMemories();
}

async function loadMemories(after = null) {
  if (!allows('memory:read')) return;
  const result = await callMemory(memoryRequest('memory.list', after ? { cursor: after } : {}));
  if (page.signal.aborted) return;
  if (!Array.isArray(result.items) || !result.items.every(isMemory) ||
      (result.next_cursor !== null && typeof result.next_cursor !== 'string')) {
    throw { code: 'INVALID_RESPONSE' };
  }
  const records = new Map((after ? deviceRecords : []).map(memory => [memory.memory_id, memory]));
  for (const memory of result.items) records.set(memory.memory_id, memory);
  deviceRecords = Array.from(records.values());
  cursor = result.next_cursor;
  listLoaded = true;
  setConnection('connected');
  renderRecords();
}

function isMemory(memory) {
  return memory && uuid.test(memory.memory_id) && uuid.test(memory.source_id) &&
    typeof memory.content === 'string' && ['device', 'client'].includes(memory.source_kind) &&
    Number.isFinite(new Date(memory.created_at).valueOf()) && Number.isSafeInteger(memory.revision);
}

async function startMutation(operation, payload) {
  let ticket;
  setFeedback('');
  try {
    ticket = await callMemory(memoryRequest('memory.prepare', { operation }));
  } catch (error) {
    if (!page.signal.aborted) handleFailure(error, 'Change was not sent. ');
    return;
  }
  if (page.signal.aborted) return;
  if (!uuid.test(ticket.mutation_request_id)) {
    handleFailure({ code: 'INVALID_RESPONSE' }, 'Change was not sent. ');
    return;
  }
  pending = memoryRequest(operation, payload, ticket.mutation_request_id);
  await confirmMutation();
}

async function confirmMutation() {
  if (!pending || !session) return;
  const request = pending;
  let receipt;
  try {
    receipt = await callMemory(request);
  } catch (error) {
    if (page.signal.aborted) return;
    if (invalidSession[error.code]) {
      handleFailure(error);
      return;
    }
    if (error.code === 'REQUEST_EXPIRED' || error.code === 'CONFLICT') {
      requireReview();
    } else if (!error.uncertain && !retryableMutation.has(error.code) && error.code !== 'SERVICE_STOPPED') {
      pending = null;
    }
    handleFailure(error);
    return;
  }
  if (page.signal.aborted) return;
  const isDelete = request.operation === 'memory.delete';
  if (!uuid.test(receipt.memory_id) || !Number.isSafeInteger(receipt.revision) || !Number.isSafeInteger(receipt.committed_at) ||
      !['present', 'deleted'].includes(receipt.state) ||
      (isDelete && (receipt.state !== 'deleted' || receipt.memory_id !== request.payload.memory_id))) {
    handleFailure({ code: 'INVALID_RESPONSE' });
    return;
  }

  pending = null;
  setConnection('connected');
  if (request.operation === 'memory.create') draft.value = '';
  const deleted = receipt.state === 'deleted';
  const label = isDelete ? 'Deleted' : deleted ? 'This memory was already deleted on the device' : 'Saved';
  setFeedback(`${label} · Revision ${receipt.revision} · ${receipt.memory_id}`, 'success');
  if (deleted) {
    deviceRecords = deviceRecords.filter(memory => memory.memory_id !== receipt.memory_id);
    renderRecords();
  }
  try {
    await loadMemories();
  } catch (error) {
    if (!page.signal.aborted) handleFailure(error, `${label}. List not yet updated. `);
  }
}

function callMemory(request) {
  return post('/api/v1/memory', `Bearer ${session.token}`, page.signal, request);
}

function handleFailure(error, prefix = '') {
  const reason = error.code;
  if (!session) {
    byId('digits').textContent = '';
    byId('device').textContent = '';
    setConnection('unpaired');
  }
  if (session && invalidSession[reason]) {
    abandonSession(invalidSession[reason]);
  } else if (reason === 'OFFLINE' || reason === 'SERVICE_STOPPED') {
    setConnection('offline');
    resetList();
  } else if (session && reason === 'DEVICE_LOCKED') {
    setConnection('locked');
    resetList();
  } else if (session && (reason === 'KEY_UNAVAILABLE' || reason === 'STORAGE_UNAVAILABLE')) {
    setConnection('storage');
    resetList();
  }
  setFeedback(prefix + (failureMessages[reason] ?? 'The device could not process the request.'), 'error');
}

function abandonSession(nextState) {
  if (pending) requireReview();
  clearSession();
  setConnection(nextState);
}

function requireReview() {
  pending = null;
  reviewRequired = true;
  resetList();
}

function clearSession() {
  session = null;
  pending = null;
  code.value = '';
  draft.value = '';
  byId('session-device').textContent = '';
  byId('device').textContent = '';
  byId('digits').textContent = '';
  resetList();
}

function resetList() {
  selectedRecord = null;
  if (dialog.open) dialog.close();
  byId('delete-preview').textContent = '';
  listLoaded = false;
  deviceRecords = [];
  cursor = null;
  renderRecords();
}

function setConnection(nextState) {
  if (connection === nextState) return;
  connection = nextState;
  byId('connection').dataset.state = connection;
  byId('connection').textContent = connectionLabels[connection];
}

function setFeedback(message, tone = 'neutral') {
  byId('feedback').textContent = message;
  byId('feedback').dataset.tone = tone;
}

function allows(scope) {
  return session?.scopes.has(scope) ?? false;
}

function canMutate(scope) {
  return allows(scope) && connection === 'connected' && !busy && !pending && !reviewRequired;
}

function syncControls() {
  const readable = allows('memory:read');
  const waiting = !session && connection === 'waiting';
  byId('pairing').hidden = Boolean(session);
  pair.hidden = waiting;
  byId('verification').hidden = !waiting;
  byId('submit').disabled = busy;
  code.disabled = busy;
  byId('session').hidden = !session;
  byId('check').disabled = busy;
  byId('limited').hidden = !session || readable;
  byId('workspace').hidden = !readable;
  byId('compose').hidden = !allows('memory:write');

  const bytes = encoder.encode(draft.value.trim()).length;
  byId('bytes').textContent = bytes ? `${bytes} / 4096 bytes` : 'Up to 4,096 bytes';
  byId('bytes').dataset.invalid = String(bytes > 4096);
  draft.disabled = !canMutate('memory:write');
  byId('save').disabled = draft.disabled || bytes === 0 || bytes > 4096;
  byId('refresh').disabled = busy;
  byId('more').hidden = !cursor;
  byId('more').disabled = busy || connection !== 'connected';
  for (const button of memories.querySelectorAll('button')) button.disabled = !canMutate('memory:delete');

  byId('unconfirmed').hidden = !pending && !reviewRequired;
  byId('unconfirmed-text').textContent = pending
    ? 'The device may have already processed this operation. Refresh the list to check, or confirm the result using the same request.'
    : reviewRequired ? 'Reload device memories and verify the previous operation before submitting a new change.' : '';
  byId('confirm-result').hidden = !pending;
  byId('confirm-result').disabled = busy;
  byId('finish-review').hidden = !reviewRequired || !readable;
  byId('finish-review').disabled = busy || !listLoaded || connection !== 'connected';
}

function renderRecords() {
  byId('empty').hidden = !listLoaded || deviceRecords.length > 0;
  memories.replaceChildren(...deviceRecords.map(renderRecord));
}

function renderRecord(memory) {
  const item = document.createElement('li');
  const content = document.createElement('p');
  content.className = 'memory-content';
  content.textContent = memory.content;

  const metadata = document.createElement('details');
  const summary = document.createElement('summary');
  summary.textContent = `From ${memory.source_kind === 'device' ? 'device' : 'client'} · ${dates.format(memory.created_at)}`;
  const fields = document.createElement('dl');
  for (const [label, value] of [
    ['Record ID', memory.memory_id], ['Source ID', memory.source_id], ['Revision', memory.revision],
  ]) {
    const name = document.createElement('dt');
    const detail = document.createElement('dd');
    name.textContent = label;
    detail.className = 'machine-value';
    detail.textContent = value;
    fields.append(name, detail);
  }
  metadata.append(summary, fields);
  item.append(content, metadata);
  if (allows('memory:delete')) {
    const remove = document.createElement('button');
    remove.type = 'button';
    remove.className = 'plain danger';
    remove.textContent = 'Delete';
    remove.disabled = !canMutate('memory:delete');
    remove.addEventListener('click', () => {
      if (!canMutate('memory:delete')) return;
      selectedRecord = memory;
      byId('delete-preview').textContent = memory.content;
      dialog.returnValue = '';
      dialog.showModal();
    });
    item.append(remove);
  }
  return item;
}
