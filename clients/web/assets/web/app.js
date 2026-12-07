import { memoryRequest, post } from './api.js';

const byId = id => document.getElementById(id);
const pair = byId('pair');
const code = byId('code');
const draft = byId('draft');
const memories = byId('memories');
const dialog = byId('delete-dialog');
const page = new AbortController();
const encoder = new TextEncoder();
const dates = new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' });
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

const connectionLabels = {
  unpaired: '未配对',
  connecting: '正在请求配对',
  waiting: '等待 Android 确认',
  connected: '已连接',
  offline: '设备离线',
  revoked: '授权已撤销',
  expired: '会话失效',
  locked: '设备已锁定',
  storage: '设备存储不可用',
};

const failureMessages = {
  OFFLINE: '无法连接设备。请检查网络，并确认 Android 应用处于前台。',
  SERVICE_STOPPED: 'Android 上的浏览器服务已停止。请在设备上重新开启。',
  UNAUTHENTICATED: '凭据无效，请检查配对码或在 Android 上重新配对。',
  SESSION_EXPIRED: '会话已到期。请在 Android 上开启新配对窗口。',
  REVOKED: 'Android 已撤销这次授权。请重新配对。',
  PAIRING_EXPIRED: '配对窗口已关闭。请在 Android 上开启新窗口。',
  FORBIDDEN: '本次授权不允许这项操作。',
  DEVICE_LOCKED: '请解锁 Android 设备，然后检查连接。',
  KEY_UNAVAILABLE: '设备密钥不可用。请解锁设备后检查连接。',
  STORAGE_UNAVAILABLE: '设备暂时无法访问加密存储。请在 Android 上检查。',
  RATE_LIMITED: '请求过于频繁。请稍等后重试。',
  RECEIPT_LIMIT: '设备的请求回执已达上限。请稍后再试。',
  REQUEST_EXPIRED: '设备无法确认原请求。请先刷新列表并核对记录。',
  CONFLICT: '设备发现请求冲突。请先刷新列表并核对记录。',
  NOT_FOUND: '设备上已找不到这条记忆。请刷新列表。',
  INVALID_REQUEST: '设备拒绝了请求内容。请检查输入后再试。',
  INVALID_RESPONSE: '设备响应无法确认。请检查连接和开发版版本。',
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
    setFeedback('设备身份与配对时不同。请在 Android 上重新配对。', 'error');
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
    if (!page.signal.aborted) handleFailure(error, '本次变更尚未发送。');
    return;
  }
  if (page.signal.aborted) return;
  if (!uuid.test(ticket.mutation_request_id)) {
    handleFailure({ code: 'INVALID_RESPONSE' }, '本次变更尚未发送。');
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
  const label = isDelete ? '已删除' : deleted ? '这条记忆已在设备上删除' : '已保存';
  setFeedback(`${label} · 版本 ${receipt.revision} · ${receipt.memory_id}`, 'success');
  if (deleted) {
    deviceRecords = deviceRecords.filter(memory => memory.memory_id !== receipt.memory_id);
    renderRecords();
  }
  try {
    await loadMemories();
  } catch (error) {
    if (!page.signal.aborted) handleFailure(error, `${label}。列表暂未更新。`);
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
  setFeedback(prefix + (failureMessages[reason] ?? '设备未能处理请求。'), 'error');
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
  byId('bytes').textContent = bytes ? `${bytes} / 4096 字节` : '最多 4096 字节';
  byId('bytes').dataset.invalid = String(bytes > 4096);
  draft.disabled = !canMutate('memory:write');
  byId('save').disabled = draft.disabled || bytes === 0 || bytes > 4096;
  byId('refresh').disabled = busy;
  byId('more').hidden = !cursor;
  byId('more').disabled = busy || connection !== 'connected';
  for (const button of memories.querySelectorAll('button')) button.disabled = !canMutate('memory:delete');

  byId('unconfirmed').hidden = !pending && !reviewRequired;
  byId('unconfirmed-text').textContent = pending
    ? '设备可能已处理此操作。可刷新列表核对，也可使用同一请求确认结果。'
    : reviewRequired ? '请重新读取设备记忆，核对上一项操作后再提交新变更。' : '';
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
  summary.textContent = `${memory.source_kind === 'device' ? '来自设备' : '来自客户端'} · ${dates.format(memory.created_at)}`;
  const fields = document.createElement('dl');
  for (const [label, value] of [
    ['记录 ID', memory.memory_id], ['来源 ID', memory.source_id], ['版本', memory.revision],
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
    remove.textContent = '删除';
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
