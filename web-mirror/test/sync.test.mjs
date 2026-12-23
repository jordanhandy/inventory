import assert from 'node:assert/strict';
import { existsSync, mkdirSync, readdirSync, writeFileSync } from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import { test } from 'node:test';
import { readConfig } from '../src/config.mjs';
import { attachment, delta, item, proof, row, sha, start, TOKEN } from './helpers.mjs';

const files = (dir) => readdirSync(path.join(dir, 'blobs'), { recursive: true, withFileTypes: true }).filter((f) => f.isFile()).map((f) => f.name);
const photo = Buffer.from('photo bytes');

test('an empty mirror reports no inventory', async (t) => {
  const m = await start(t);
  const health = await (await m.sync('GET', '/health')).json();
  assert.deepEqual(health, { protocol: 1, inventoryId: null, version: 0, items: 0, attachments: 0, blobs: 0, lastSyncedAt: null, maxFileBytes: 2 ** 31 });
});

test('hello proves knowledge of the token without a login', async (t) => {
  const m = await start(t);
  const nonce = 'ab'.repeat(16);
  const response = await fetch(`${m.base}/sync/v1/hello?nonce=${nonce}`);
  assert.deepEqual(await response.json(), { protocol: 1, proof: proof(nonce) });
  for (const bad of ['', 'ab', 'zz'.repeat(16), 'a'.repeat(129)]) {
    assert.equal((await fetch(`${m.base}/sync/v1/hello?nonce=${bad}`)).status, 400);
  }
});

test('every other sync call needs the token', async (t) => {
  const m = await start(t);
  for (const [method, route] of [['GET', '/health'], ['POST', '/delta'], ['PUT', `/blobs/${sha('x')}`], ['GET', `/blobs/${sha('x')}`], ['GET', '/export']]) {
    for (const authorization of ['', 'Bearer wrong', `Basic ${TOKEN}`, `Bearer ${TOKEN}x`]) {
      const response = await m.sync(method, route, method === 'GET' ? undefined : {}, { authorization });
      assert.equal(response.status, 401, `${method} ${route} with "${authorization}"`);
    }
  }
  assert.equal((await (await m.sync('GET', '/health')).json()).inventoryId, null);
});

test('a first delta is stored and names the missing files', async (t) => {
  const m = await start(t, { now: () => 777 });
  const { status, body } = await m.push(delta(5, {
    locations: [row('garage')], labels: [row('tools')], items: [item('drill', { locationId: 'garage', labelIds: ['tools'] })],
    attachments: [attachment('a', 'drill', photo)],
  }));
  assert.equal(status, 200);
  assert.deepEqual(body, { missingBlobHashes: [sha(photo)] });
  assert.equal((await m.sync('PUT', `/blobs/${sha(photo)}`, photo)).status, 204);
  assert.deepEqual(await (await m.sync('GET', '/health')).json(),
    { protocol: 1, inventoryId: 'inv-1', version: 5, items: 1, attachments: 1, blobs: 1, lastSyncedAt: 777, maxFileBytes: 2 ** 31 });
  const back = await m.sync('GET', `/blobs/${sha(photo)}`);
  assert.deepEqual(Buffer.from(await back.arrayBuffer()), photo);
});

test('the same delta twice gives the same result', async (t) => {
  const m = await start(t);
  const body = delta(5, { items: [item('drill', { labelIds: ['l'] })], labels: [row('l')], attachments: [attachment('a', 'drill', photo)] });
  await m.push(body);
  const before = await (await m.sync('GET', '/export')).text();
  assert.equal((await m.push(body)).status, 200);
  assert.equal(await (await m.sync('GET', '/export')).text(), before);
});

test('later deltas change, relabel and delete', async (t) => {
  const m = await start(t);
  await m.push(delta(5, { labels: [row('l')], items: [item('drill', { labelIds: ['l'] }), item('saw')], attachments: [attachment('a', 'drill', photo)] }));
  await m.sync('PUT', `/blobs/${sha(photo)}`, photo);
  await m.push(delta(6, { items: [item('drill', { name: 'Big drill' })] }, { baseVersion: 5 }));
  let all = await (await m.sync('GET', '/export')).json();
  assert.equal(all.version, 6);
  assert.deepEqual(all.items.map((i) => [i.name, i.labelIds]), [['Big drill', []], ['saw', []]]);

  await m.push(delta(7, { items: [item('drill', { deletedAt: 9 })] }, { baseVersion: 6 }));
  assert.deepEqual(files(m.dir), [], 'the file of a deleted item is gone');
  all = await (await m.sync('GET', '/export')).json();
  assert.equal(all.items.find((i) => i.id === 'drill').deletedAt, 9, 'tombstones stay for recovery');
  assert.equal((await (await m.sync('GET', '/health')).json()).items, 1);
});

test('an empty delta still names files that failed earlier', async (t) => {
  const m = await start(t);
  await m.push(delta(5, { items: [item('drill')], attachments: [attachment('a', 'drill', photo)] }));
  assert.deepEqual((await m.push(delta(5, {}, { baseVersion: 5 }))).body.missingBlobHashes, [sha(photo)]);
});

test('conflicts change nothing', async (t) => {
  const m = await start(t);
  await m.push(delta(5, { items: [item('drill')] }));
  const before = await (await m.sync('GET', '/export')).text();
  const other = { items: [item('other')] };
  for (const [why, body] of Object.entries({
    'another inventory': delta(9, other, { inventoryId: 'inv-2' }),
    'replaces something else': delta(9, other, { inventoryId: 'inv-2', replaces: 'inv-3' }),
    'a gap in versions': delta(9, other, { baseVersion: 6 }),
    'an older phone': delta(4, other),
    'a partial replacement': delta(9, other, { inventoryId: 'inv-2', replaces: 'inv-1', baseVersion: 3 }),
  })) {
    const result = await m.push(body);
    assert.equal(result.status, 409, why);
    assert.equal(result.body.code, 'conflict');
  }
  assert.equal(await (await m.sync('GET', '/export')).text(), before);
});

test('a confirmed replacement removes every old row and file', async (t) => {
  const m = await start(t);
  await m.push(delta(5, { locations: [row('g')], labels: [row('l')], items: [item('drill')], attachments: [attachment('a', 'drill', photo)] }));
  await m.sync('PUT', `/blobs/${sha(photo)}`, photo);
  assert.equal((await m.push(delta(2, { items: [item('new')] }, { inventoryId: 'inv-2', replaces: 'inv-1' }))).status, 200);
  const all = await (await m.sync('GET', '/export')).json();
  assert.deepEqual([all.inventoryId, all.version, all.items.map((i) => i.id), all.locations, all.labels, all.attachments], ['inv-2', 2, ['new'], [], [], []]);
  assert.deepEqual(files(m.dir), []);
  assert.equal((await m.push(delta(1, {}, { inventoryId: 'inv-2', replaces: 'inv-2' }))).status, 200, 'an old phone may also replace its own newer copy');
});

test('one bad row rolls back the whole delta', async (t) => {
  const m = await start(t);
  await m.push(delta(5, { items: [item('drill')] }));
  const before = await (await m.sync('GET', '/export')).text();
  const good = item('good');
  for (const bad of [
    { items: [good, item('')] }, { items: [good, { ...item('x'), name: 7 }] }, { items: [good, { ...item('x'), labelIds: 'l' }] }, { items: [good, null] },
    { items: [good], attachments: [attachment('a', 'good', photo, { sha256: '../../etc/passwd' })] }, { items: 'x' },
  ]) {
    assert.equal((await m.push(delta(6, bad, { baseVersion: 5 }))).status, 400, JSON.stringify(bad));
  }
  for (const extra of [{ version: 'x' }, { version: -1 }, { inventoryId: '' }, { protocol: 2 }]) {
    assert.equal((await m.push(delta(6, {}, { baseVersion: 5, ...extra }))).status, 400, JSON.stringify(extra));
  }
  assert.equal((await m.sync('POST', '/delta', Buffer.from('{broken'))).status, 400);
  assert.equal(await (await m.sync('GET', '/export')).text(), before);
});

test('files are checked before they are kept', async (t) => {
  const m = await start(t);
  await m.push(delta(5, { items: [item('drill')], attachments: [attachment('a', 'drill', photo)] }));
  assert.equal((await m.sync('PUT', `/blobs/${sha(photo)}`, Buffer.from('other bytes'))).status, 422);
  assert.equal((await m.sync('PUT', `/blobs/${sha('stranger')}`, Buffer.from('stranger'))).status, 404);
  for (const name of ['..%2F..%2Fmirror.db', 'ABC', sha(photo).toUpperCase(), `${sha(photo)}x`]) {
    assert.equal((await m.sync('PUT', `/blobs/${name}`, photo)).status, 404, name);
    assert.equal((await m.sync('GET', `/blobs/${name}`)).status, 404, name);
  }
  assert.deepEqual(files(m.dir), []);
  assert.deepEqual(readdirSync(path.join(m.dir, 'tmp')), []);
  assert.equal((await m.sync('GET', `/blobs/${sha(photo)}`)).status, 404);
  assert.equal((await m.sync('PUT', `/blobs/${sha(photo)}`, photo)).status, 204);
  assert.equal((await m.sync('PUT', `/blobs/${sha(photo)}`, photo)).status, 204, 'sending it again is fine');
});

test('oversized requests are refused', async (t) => {
  const m = await start(t, { maxDeltaBytes: 2_000, maxBlobBytes: 20 });
  const big = Buffer.alloc(21);
  assert.equal((await m.push(delta(5, { items: [item('drill')], attachments: [attachment('a', 'drill', big)] }))).status, 200);
  assert.equal((await m.push(delta(6, { items: [item('x', { notes: 'n'.repeat(3_000) })] }))).status, 413);
  assert.equal((await m.sync('PUT', `/blobs/${sha(big)}`, big)).status, 413);
  assert.deepEqual(readdirSync(path.join(m.dir, 'tmp')), []);
});

test('a large update that is refused still gets its answer', async (t) => {
  const m = await start(t, { maxDeltaBytes: 1000, maxBlobBytes: 77 });
  assert.equal((await (await m.sync('GET', '/health')).json()).maxFileBytes, 77);
  const status = await new Promise((resolve, reject) => {
    const request = http.request(`${m.base}/sync/v1/delta`, { method: 'POST', headers: { authorization: `Bearer ${TOKEN}` } });
    let sent = false;
    request.on('error', reject).on('response', (response) => { response.resume(); resolve(sent ? response.statusCode : 'answered too early'); });
    request.end(Buffer.alloc(30_000_000, 32), () => { sent = true; });
  });
  assert.equal(status, 413);
});

test('a file that rotted on the mirror is dropped and asked for again', async (t) => {
  const m = await start(t);
  const data = Buffer.from('photo');
  await m.push(delta(1, { items: [item('i')], attachments: [attachment('a', 'i', data)] }));
  await m.sync('PUT', `/blobs/${sha(data)}`, data);
  writeFileSync(m.store.blobFile(sha(data)), 'rotted');
  assert.equal((await m.sync('GET', `/blobs/${sha(data)}`)).status, 404);
  assert.deepEqual((await m.push(delta(1, {}, { baseVersion: 1 }))).body.missingBlobHashes, [sha(data)]);
});

/** Sends [chunks] with [gap] ms between them. Resolves to the status, or 'cut' when the server closes the connection. */
const trickle = (url, method, headers, chunks, gap) => new Promise((resolve) => {
  const request = http.request(url, { method, headers });
  request.on('error', () => resolve('cut')).on('response', (response) => { response.resume(); if (method === 'PUT') resolve(response.statusCode); response.on('close', () => resolve('cut')); });
  (async () => {
    for (const chunk of chunks) { if (request.destroyed) return; request.write(chunk); await new Promise((done) => setTimeout(done, gap)); }
    request.end();
  })();
});

test('strangers cannot hold a connection open, and uploads may take their time', { timeout: 15_000 }, async (t) => {
  const m = await start(t, { strangerMs: 300, idleMs: 400 });
  const data = Buffer.from('0123456789');
  await m.push(delta(1, { items: [item('i')], attachments: [attachment('a', 'i', data)] }));
  const parts = [...data].map((byte) => Buffer.from([byte]));
  const auth = { authorization: `Bearer ${TOKEN}`, 'content-length': 10 };
  const url = `${m.base}/sync/v1/blobs/${sha(data)}`;
  const begin = Date.now();
  const [login, wrongToken, stalled, slow] = await Promise.all([
    trickle(`${m.base}/login`, 'POST', { 'content-length': 40 }, Array(40).fill('x'), 100),
    trickle(`${m.base}/sync/v1/delta`, 'POST', { 'content-length': 40 }, Array(40).fill('x'), 100),
    trickle(url, 'PUT', auth, parts.slice(0, 2), 900),
    trickle(url, 'PUT', auth, parts, 100),
  ]);
  assert.deepEqual([login, wrongToken, stalled, slow], ['cut', 'cut', 'cut', 204]);
  assert.ok(Date.now() - begin < 3_000);
});

test('data survives a restart and leftovers are cleaned', async (t) => {
  const m = await start(t);
  await m.push(delta(5, { items: [item('drill')], attachments: [attachment('a', 'drill', photo)] }));
  await m.sync('PUT', `/blobs/${sha(photo)}`, photo);
  await m.stop();
  mkdirSync(path.join(m.dir, 'tmp'), { recursive: true });
  writeFileSync(path.join(m.dir, 'tmp', 'half'), 'x');
  const again = await start(t, { dir: m.dir });
  const health = await (await again.sync('GET', '/health')).json();
  assert.deepEqual([health.inventoryId, health.version, health.blobs], ['inv-1', 5, 1]);
  assert.equal(existsSync(path.join(m.dir, 'tmp', 'half')), false);
});

test('settings are checked and never repeated in the error', () => {
  const good = { SYNC_TOKEN: 't'.repeat(32), VIEW_PASSWORD: 'p'.repeat(12) };
  assert.deepEqual(readConfig(good), {
    syncToken: good.SYNC_TOKEN, viewPassword: good.VIEW_PASSWORD, dataDir: './data', port: 8080, maxDeltaBytes: 64 * 2 ** 20, maxBlobBytes: 2048 * 2 ** 20,
  });
  const same = 's'.repeat(40);
  for (const [env, name] of [
    [{ ...good, SYNC_TOKEN: undefined }, 'SYNC_TOKEN'], [{ ...good, SYNC_TOKEN: 'secret-short' }, 'SYNC_TOKEN'],
    [{ ...good, VIEW_PASSWORD: 'secret' }, 'VIEW_PASSWORD'], [{ SYNC_TOKEN: same, VIEW_PASSWORD: same }, 'VIEW_PASSWORD'],
    [{ ...good, PORT: 'x' }, 'PORT'], [{ ...good, MAX_FILE_MB: '0' }, 'MAX_FILE_MB'], [{ ...good, MAX_DELTA_MB: '-1' }, 'MAX_DELTA_MB'],
  ]) {
    assert.throws(() => readConfig(env), (e) => e.message.includes(name) && !e.message.includes('secret') && !e.message.includes(same));
  }
});
