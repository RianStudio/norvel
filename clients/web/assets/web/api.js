// Transport errors leave the outcome of a dispatched mutation unknown.
class ResponseFailure extends Error {
  constructor(code, uncertain = false) {
    super(code);
    this.code = code;
    this.uncertain = uncertain;
  }
}

export async function post(path, authorization, signal, request) {
  const headers = { Authorization: authorization };
  if (request) headers['Content-Type'] = 'application/json';

  let response;
  try {
    response = await fetch(path, {
      method: 'POST',
      headers,
      body: request ? JSON.stringify(request) : undefined,
      credentials: 'omit',
      cache: 'no-store',
      redirect: 'error',
      signal: AbortSignal.any([signal, AbortSignal.timeout(7_000)]),
    });
  } catch {
    throw new ResponseFailure('OFFLINE', true);
  }

  let body;
  try {
    body = await response.json();
  } catch {
    throw new ResponseFailure('INVALID_RESPONSE', true);
  }
  if (body?.protocol_version !== 1) throw new ResponseFailure('INVALID_RESPONSE', true);
  if (!response.ok && body.ok === false && typeof body.error?.code === 'string') {
    if (body.request_id !== undefined && request && body.request_id !== request.request_id) {
      throw new ResponseFailure('INVALID_RESPONSE', true);
    }
    throw new ResponseFailure(body.error.code);
  }
  if (!response.ok || body.ok !== true || !body.result || typeof body.result !== 'object' ||
      (request && body.request_id !== request.request_id)) {
    throw new ResponseFailure('INVALID_RESPONSE', true);
  }
  return body.result;
}

export function memoryRequest(operation, payload, id = crypto.randomUUID()) {
  return { protocol_version: 1, request_id: id, operation, payload };
}
