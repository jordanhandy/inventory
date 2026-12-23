import { createHmac } from 'node:crypto';
import { createReadStream } from 'node:fs';
import http from 'node:http';
import { pipeline } from 'node:stream/promises';
import { HttpError, readJson, same, sendJson } from './http.mjs';
import { createWeb } from './web.mjs';

const patient = Symbol('patient');

/** Requests must arrive within [strangerMs]. With the sync token, they may take longer, but not pause for [idleMs]. */
export function createServer({
  store, syncToken, viewPassword, loginDelayMs, now, maxDeltaBytes = 64 * 2 ** 20, maxBlobBytes = 2048 * 2 ** 20, strangerMs = 30_000, idleMs = 120_000,
}) {
  const web = createWeb({ store, viewPassword, loginDelayMs, now });

  async function sync(request, response, url) {
    const route = `${request.method} ${url.pathname.slice('/sync/v1'.length)}`;
    if (route === 'GET /hello') {
      const nonce = url.searchParams.get('nonce') ?? '';
      if (!/^[0-9a-f]{32,128}$/i.test(nonce)) throw new HttpError(400, 'Invalid nonce', 'invalid');
      return sendJson(response, 200, { protocol: 1, proof: createHmac('sha256', syncToken).update(nonce).digest('hex') });
    }
    if (!same(request.headers.authorization ?? '', `Bearer ${syncToken}`)) throw new HttpError(401, 'Wrong sync token', 'unauthorized');
    if (request.method !== 'GET') {
      request[patient] = true;
      request.setTimeout(idleMs, () => request.destroy());
    }

    if (route === 'GET /health') return sendJson(response, 200, { ...store.health(), maxFileBytes: maxBlobBytes });
    if (route === 'GET /export') return sendJson(response, 200, store.exportAll());
    if (route === 'POST /delta') {
      store.applyDelta(await readJson(request, maxDeltaBytes, { drain: true }));
      return sendJson(response, 200, { missingBlobHashes: store.missingBlobs() });
    }
    const [, method, sha] = /^(GET|PUT) \/blobs\/([^/]+)$/.exec(route) ?? [];
    if (method === 'PUT') {
      await store.putBlob(sha, request, maxBlobBytes);
      return response.writeHead(204).end();
    }
    const file = method === 'GET' ? await store.soundBlobFile(sha) : null;
    if (!file) throw new HttpError(404, 'Not found', 'not_found');
    response.writeHead(200, { 'content-type': 'application/octet-stream', 'cache-control': 'no-store' });
    return pipeline(createReadStream(file), response);
  }

  const server = http.createServer(async (request, response) => {
    const { socket } = request;
    const deadline = setTimeout(() => { if (!request.complete && !request[patient]) socket.destroy(); }, strangerMs);
    request.once('end', () => clearTimeout(deadline));
    response.once('close', () => { if (request[patient]) socket.setTimeout(0); });
    try {
      const url = new URL(request.url, 'http://mirror');
      await (url.pathname.startsWith('/sync/v1/') ? sync : web)(request, response, url);
    } catch (error) {
      if (response.headersSent || response.destroyed) return response.destroy();
      if (error instanceof HttpError) return sendJson(response, error.status, { error: error.message, code: error.code });
      if (error.code === 'ENOSPC') return sendJson(response, 507, { error: 'The mirror has no free storage', code: 'no_storage' });
      console.error(`${request.method} failed: ${error.code ?? error.name}`); // No path or text: either could hold private data.
      sendJson(response, 500, { error: 'The mirror failed', code: 'error' });
    }
  });
  server.requestTimeout = 0; // The limits above replace it: one limit cannot fit both strangers and large videos.
  return server;
}
