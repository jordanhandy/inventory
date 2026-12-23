import { createHash, createHmac, timingSafeEqual } from 'node:crypto';
import { createReadStream } from 'node:fs';
import http from 'node:http';
import { pipeline } from 'node:stream/promises';
import { HttpError } from './errors.mjs';

const digest = (text) => createHash('sha256').update(text).digest();
/** Hashing first gives equal lengths, so the comparison time reveals nothing. */
const same = (a, b) => timingSafeEqual(digest(a), digest(b));

function sendJson(response, status, body) {
  const data = Buffer.from(JSON.stringify(body));
  response.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'content-length': data.length, 'cache-control': 'no-store' });
  response.end(data);
}

async function readJson(request, maxBytes) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size > maxBytes) throw new HttpError(413, 'The request is too large for this mirror', 'too_large');
    chunks.push(chunk);
  }
  try {
    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    throw new HttpError(400, 'Invalid JSON', 'invalid');
  }
}

export function createServer({ store, syncToken, maxDeltaBytes = 64 * 2 ** 20, maxBlobBytes = 2048 * 2 ** 20 }) {
  async function sync(request, response, url) {
    const route = `${request.method} ${url.pathname.slice('/sync/v1'.length)}`;
    if (route === 'GET /hello') {
      const nonce = url.searchParams.get('nonce') ?? '';
      if (!/^[0-9a-f]{32,128}$/i.test(nonce)) throw new HttpError(400, 'Invalid nonce', 'invalid');
      return sendJson(response, 200, { protocol: 1, proof: createHmac('sha256', syncToken).update(nonce).digest('hex') });
    }
    if (!same(request.headers.authorization ?? '', `Bearer ${syncToken}`)) throw new HttpError(401, 'Wrong sync token', 'unauthorized');

    if (route === 'GET /health') return sendJson(response, 200, store.health());
    if (route === 'GET /export') return sendJson(response, 200, store.exportAll());
    if (route === 'POST /delta') {
      store.applyDelta(await readJson(request, maxDeltaBytes));
      return sendJson(response, 200, { missingBlobHashes: store.missingBlobs() });
    }
    const [, method, sha] = /^(GET|PUT) \/blobs\/([^/]+)$/.exec(route) ?? [];
    if (method === 'PUT') {
      await store.putBlob(sha, request, maxBlobBytes);
      return response.writeHead(204).end();
    }
    const file = method === 'GET' ? store.blobFile(sha) : null;
    if (!file) throw new HttpError(404, 'Not found', 'not_found');
    response.writeHead(200, { 'content-type': 'application/octet-stream', 'cache-control': 'no-store' });
    return pipeline(createReadStream(file), response);
  }

  return http.createServer(async (request, response) => {
    try {
      const url = new URL(request.url, 'http://mirror');
      if (!url.pathname.startsWith('/sync/v1/')) throw new HttpError(404, 'Not found', 'not_found');
      await sync(request, response, url);
    } catch (error) {
      if (response.headersSent || response.destroyed) return response.destroy();
      if (error instanceof HttpError) return sendJson(response, error.status, { error: error.message, code: error.code });
      if (error.code === 'ENOSPC') return sendJson(response, 507, { error: 'The mirror has no free storage', code: 'no_storage' });
      console.error(`${request.method} failed: ${error.code ?? error.name}`); // No path or text: either could hold private data.
      sendJson(response, 500, { error: 'The mirror failed', code: 'error' });
    }
  });
}
