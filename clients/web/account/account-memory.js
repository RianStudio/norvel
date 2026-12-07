import { Aes128Gcm, CipherSuite, DhkemX25519HkdfSha256, HkdfSha256 } from './hpke.js';

const suite = new CipherSuite({ kem: new DhkemX25519HkdfSha256(), kdf: new HkdfSha256(), aead: new Aes128Gcm() });
const encoder = new TextEncoder();
const decoder = new TextDecoder('utf-8', { fatal: true });
const device = document.querySelector('#memory').dataset.device;
const csrf = document.querySelector('[name=csrfmiddlewaretoken]').value;
const controls = document.querySelector('#controls');
const status = document.querySelector('#status');
const marker = 'app.rianstudio.norvel.core.account.review.' + device;
const uuid = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const scopes = ['memory:delete', 'memory:read', 'memory:write'];
let active;

function reviewRequired() {
  try { return localStorage.getItem(marker) !== null; }
  catch { return true; }
}

function requireValue(value) {
  if (!value) throw new Error('invalid');
}

function show(message) {
  controls.replaceChildren();
  status.textContent = message;
}

function button(label, action) {
  const node = document.createElement('button');
  node.type = 'button';
  node.textContent = label;
  node.addEventListener('click', action);
  controls.append(node);
}

function text(value) {
  const node = document.createElement('p');
  node.textContent = value;
  controls.append(node);
}

function base64(raw) {
  return btoa(String.fromCharCode(...new Uint8Array(raw))).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
}

async function peer(key) {
  requireValue(typeof key === 'string' && /^[a-zA-Z0-9_-]{43}$/.test(key));
  const raw = Uint8Array.from(atob(key.replaceAll('-', '+').replaceAll('_', '/') + '='), char => char.charCodeAt(0));
  requireValue(base64(raw) === key);
  return suite.kem.deserializePublicKey(raw);
}

async function request(s, path, { body, binary = false } = {}) {
  const headers = { Accept: binary ? 'application/octet-stream' : 'application/json' };
  if (body !== undefined) {
    headers['X-CSRFToken'] = csrf;
    headers['Content-Type'] = headers.Accept;
  }
  const response = await fetch('/v1/account/' + path, {
    credentials: 'same-origin', redirect: 'error', cache: 'no-store', headers,
    method: body === undefined ? 'GET' : 'POST', body: binary || body === undefined ? body : JSON.stringify(body),
    signal: AbortSignal.any([s.controller.signal, AbortSignal.timeout(8000)]),
  });
  if (!response.ok) throw Object.assign(new Error('account'), { status: response.status });
  const limit = binary ? 512 * 1024 : 16 * 1024;
  const reader = response.body.getReader();
  const parts = [];
  let size = 0;
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      size += value.length;
      requireValue(size <= limit);
      parts.push(value);
    }
  } finally { await reader.cancel(); }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const part of parts) { bytes.set(part, offset); offset += part.length; }
  s.controller.signal.throwIfAborted();
  if (!binary) return JSON.parse(decoder.decode(bytes));
  if (response.status === 200) requireValue(response.headers.get('Content-Type') === headers.Accept);
  return { status: response.status, bytes };
}

function sameGrant(s, value) {
  return value.id === s.grant && value.device_id === device && value.client_key === s.publicKey &&
    value.device_key === s.deviceKey && Array.isArray(value.scopes) &&
    JSON.stringify([...value.scopes].sort()) === JSON.stringify(scopes);
}

async function verify(s) {
  requireValue(sameGrant(s, await request(s, 'memory-access/' + s.grant)));
}

async function exchange(s, operation, payload, id = crypto.randomUUID()) {
  const delivery = crypto.randomUUID();
  const route = 'memory-access/' + s.grant + '/exchange/' + delivery;
  const context = 'norvel-account-memory-v1/' + device + '/' + s.grant + '/' + delivery + '/';
  const sender = await suite.createSenderContext({
    recipientPublicKey: s.peer, senderKey: s.keys, info: encoder.encode(context + 'request'),
  });
  const json = encoder.encode(JSON.stringify({ protocol_version: 1, request_id: id, operation, payload }));
  requireValue(json.length <= 16384);
  const ciphertext = await sender.seal(json);
  const packet = new Uint8Array(sender.enc.byteLength + ciphertext.byteLength);
  packet.set(new Uint8Array(sender.enc));
  packet.set(new Uint8Array(ciphertext), sender.enc.byteLength);
  requireValue((await request(s, route, { body: packet, binary: true })).status === 202);
  const deadline = performance.now() + 60000;
  while (performance.now() < deadline) {
    const { status, bytes } = await request(s, route, { binary: true });
    if (status === 202) { await new Promise(resolve => setTimeout(resolve, 900)); continue; }
    requireValue(status === 200 && bytes.length > 48);
    const receiver = await suite.createRecipientContext({
      recipientKey: s.keys, senderPublicKey: s.peer, enc: bytes.slice(0, 32), info: encoder.encode(context + 'response'),
    });
    const plain = new Uint8Array(await receiver.open(bytes.slice(32)));
    s.controller.signal.throwIfAborted();
    requireValue(plain.length > 2);
    const code = plain[0] * 256 + plain[1];
    const response = JSON.parse(decoder.decode(plain.subarray(2)));
    requireValue(response.protocol_version === 1 && response.request_id === id);
    if (code !== 200 || response.ok !== true) throw Object.assign(new Error('device'), { deviceCode: response.error?.code });
    requireValue(response.result && typeof response.result === 'object');
    return response.result;
  }
  throw new Error('timeout');
}

function validRecord(row) {
  return row && uuid.test(row.memory_id) && uuid.test(row.source_id) && ['device', 'client'].includes(row.source_kind) &&
    typeof row.content === 'string' && row.content.trim() && encoder.encode(row.content).length <= 4096 &&
    Number.isSafeInteger(row.revision) && row.revision > 0 && Number.isSafeInteger(row.created_at) && row.created_at > 0 &&
    Number.isSafeInteger(row.updated_at) && row.updated_at >= row.created_at;
}

function run(s, action) {
  if (s !== active || s.busy) return;
  s.busy = true;
  show('Accessing device…');
  Promise.resolve().then(action).catch(error => {
    if (s !== active) return;
    if ([401, 403, 404].includes(error.status) || error.deviceCode) {
      reset();
      status.textContent = error.deviceCode === 'DEVICE_LOCKED' ? 'Device is locked. Unlock it and try again.' : 'Device authorization or state changed. Please reopen.';
    } else if (s.pending) {
      show('Device receipt not yet confirmed.');
      button('Confirm with Original Request', () => run(s, () => commit(s)));
    } else {
      show('Unable to access device memories. Check that the device is online and your browser supports X25519.');
      button('Retry', () => { reset(); begin(); });
    }
  }).finally(() => { s.busy = false; });
}

async function list(s, cursor = null, message = '') {
  const payload = { limit: 10 };
  if (cursor) payload.cursor = cursor;
  const page = await exchange(s, 'memory.list', payload);
  requireValue(Array.isArray(page.items) && page.items.length <= 10 && page.items.every(validRecord) &&
    new Set(page.items.map(item => item.memory_id)).size === page.items.length &&
    (page.next_cursor === null || (typeof page.next_cursor === 'string' && page.next_cursor.length > 0 &&
      page.next_cursor.length <= 1024 && page.next_cursor !== cursor && page.items.length > 0)));
  s.controller.signal.throwIfAborted();
  show(message);
  if (!page.items.length) text('No memories on this device');
  for (const row of page.items) button(row.content, () => run(s, () => detail(s, row.memory_id, cursor)));
  if (page.next_cursor) button('Next Page', () => run(s, () => list(s, page.next_cursor)));
  button(cursor ? 'Back to First Page' : 'Refresh Memories', () => run(s, () => list(s)));
  if (reviewRequired()) {
    text('Please review the previous change on the source device first.');
    button('I Have Reviewed on Source Device', () => run(s, () => { localStorage.removeItem(marker); return list(s); }));
  } else {
    const label = document.createElement('label');
    label.textContent = 'New memory content';
    const draft = document.createElement('textarea');
    draft.maxLength = 4096;
    draft.id = 'draft';
    draft.autocomplete = 'off';
    label.htmlFor = draft.id;
    controls.append(label, draft);
    button('Save to Device', () => {
      const content = draft.value.trim();
      if (!content || encoder.encode(content).length > 4096) { status.textContent = 'Enter 1 to 4,096 bytes of content.'; return; }
      run(s, () => prepare(s, 'memory.create', { content }));
    });
  }
}

async function detail(s, id, cursor) {
  const row = await exchange(s, 'memory.get', { memory_id: id });
  requireValue(validRecord(row) && row.memory_id === id);
  s.controller.signal.throwIfAborted();
  show('');
  text(row.content); text('Revision ' + row.revision); text('Record ID  ' + row.memory_id);
  if (!reviewRequired()) button('Delete Memory', () => {
    show('Delete this device memory?');
    button('Cancel', () => run(s, () => detail(s, id, cursor)));
    button('Confirm Delete', () => run(s, () => prepare(s, 'memory.delete', { memory_id: id })));
  });
  button('Back to Memories', () => run(s, () => list(s, cursor)));
}

async function prepare(s, operation, payload) {
  requireValue(!reviewRequired());
  const ticket = await exchange(s, 'memory.prepare', { operation });
  requireValue(uuid.test(ticket.mutation_request_id) && Number.isSafeInteger(ticket.expires_at) && ticket.expires_at > 0);
  s.controller.signal.throwIfAborted();
  localStorage.setItem(marker, '1');
  s.pending = { operation, payload, id: ticket.mutation_request_id };
  await commit(s);
}

async function commit(s) {
  await verify(s);
  const { operation, payload, id } = s.pending;
  const receipt = await exchange(s, operation, payload, id);
  requireValue(uuid.test(receipt.memory_id) && ['present', 'deleted'].includes(receipt.state) &&
    Number.isSafeInteger(receipt.revision) && receipt.revision > 0 && Number.isSafeInteger(receipt.committed_at) &&
    receipt.committed_at > 0 && (operation !== 'memory.delete' || (receipt.memory_id === payload.memory_id && receipt.state === 'deleted')));
  s.controller.signal.throwIfAborted();
  localStorage.removeItem(marker);
  s.pending = null;
  await list(s, null, 'Device receipt · Revision ' + receipt.revision);
}

function release(id, keepalive = false) {
  return fetch('/v1/account/memory-access/' + id + '/release', {
    method: 'POST', credentials: 'same-origin', cache: 'no-store', redirect: 'error', keepalive,
    headers: { 'Content-Type': 'application/json', 'X-CSRFToken': csrf }, body: '{}',
  });
}

function reset() {
  const s = active;
  active = null;
  if (s) {
    s.controller.abort();
    clearInterval(s.timer);
    if (s.grant) release(s.grant, true).catch(() => {});
    s.pending = s.keys = s.peer = null;
  }
  show('');
  button('Open Device Memories', begin);
}

function begin() {
  if (active || document.hidden) return;
  const s = { controller: new AbortController(), busy: false };
  active = s;
  run(s, async () => {
    s.keys = await suite.kem.generateKeyPair();
    s.publicKey = base64(await suite.kem.serializePublicKey(s.keys.publicKey));
    const opened = await request(s, 'devices/' + device + '/memory-access', { body: {} });
    requireValue(uuid.test(opened.id) && opened.device_id === device);
    if (opened.client_key && opened.client_key !== s.publicKey) {
      show('Another page in this session already has this device’s memories open.');
      button('End Previous Session and Open Here', () => run(s, async () => {
        await request(s, 'memory-access/' + opened.id + '/release', { body: {} });
        reset(); begin();
      }));
      return;
    }
    const bound = await request(s, 'memory-access/' + opened.id + '/key', { body: { key: s.publicKey } });
    requireValue(bound.id === opened.id && bound.client_key === s.publicKey && bound.device_id === device);
    s.grant = opened.id;
    s.deviceKey = bound.device_key;
    requireValue(sameGrant(s, bound));
    s.peer = await peer(bound.device_key);
    s.timer = setInterval(async () => {
      if (s !== active || s.busy || s.checking) return;
      s.checking = true;
      try { await verify(s); }
      catch (error) {
        if (s === active) {
          if (s.pending && (!error.status || error.status >= 500)) {
            show('Device receipt not yet confirmed.');
            button('Confirm with Original Request', () => run(s, () => commit(s)));
          } else { reset(); status.textContent = 'Unable to confirm the current authorization. Please reopen device memories.'; }
        }
      } finally { s.checking = false; }
    }, 4000);
    await list(s);
  });
}

document.addEventListener('visibilitychange', () => { if (document.hidden) reset(); });
window.addEventListener('pagehide', reset);
window.addEventListener('pageshow', event => { if (event.persisted) reset(); });
reset();
begin();
