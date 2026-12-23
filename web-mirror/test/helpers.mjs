import { createHash, createHmac } from 'node:crypto';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { openStore } from '../src/store.mjs';
import { createServer } from '../src/server.mjs';

export const TOKEN = 'test-token-0123456789-0123456789-abc';
export const PASSWORD = 'view-password-1';
export const sha = (data) => createHash('sha256').update(data).digest('hex');
export const proof = (nonce) => createHmac('sha256', TOKEN).update(nonce).digest('hex');

export const row = (id, extra = {}) => ({ id, name: id, createdAt: 1, updatedAt: 1, deletedAt: null, syncVersion: 1, ...extra });
export const item = (id, extra = {}) => row(id, { quantity: 1, archived: false, customFields: {}, labelIds: [], locationId: null, ...extra });
export const attachment = (id, itemId, data, extra = {}) =>
  row(id, { itemId, sha256: sha(data), originalFilename: `${id}.jpg`, mimeType: 'image/jpeg', sizeBytes: data.length, kind: 'PHOTO', ...extra });
export const delta = (version, rows = {}, extra = {}) => ({
  protocol: 1, inventoryId: 'inv-1', replaces: null, baseVersion: 0, version,
  locations: [], labels: [], items: [], attachments: [], ...rows, ...extra,
});

/** A real server on a free port, with its data in a temporary folder. */
export async function start(t, options = {}) {
  const dir = options.dir ?? mkdtempSync(path.join(tmpdir(), 'mirror-'));
  const store = openStore(dir, { now: options.now });
  const server = createServer({ store, syncToken: TOKEN, viewPassword: PASSWORD, loginDelayMs: 1, ...options });
  await new Promise((done) => server.listen(0, '127.0.0.1', done));
  const base = `http://127.0.0.1:${server.address().port}`;
  let open = true;
  const stop = async () => {
    if (!open) return;
    open = false;
    server.closeAllConnections();
    await new Promise((done) => server.close(done));
    store.close();
  };
  t.after(async () => { await stop(); rmSync(dir, { recursive: true, force: true }); });
  const sync = (method, route, body, headers = {}) => fetch(`${base}/sync/v1${route}`, {
    method, body: body === undefined || body instanceof Uint8Array ? body : JSON.stringify(body),
    headers: { authorization: `Bearer ${TOKEN}`, ...headers },
  });
  return { base, dir, store, stop, sync, push: async (body) => { const r = await sync('POST', '/delta', body); return { status: r.status, body: await r.json() }; } };
}
