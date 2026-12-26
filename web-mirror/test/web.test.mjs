import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { test } from 'node:test';
import { attachment, delta, item, PASSWORD, row, sha, start, TOKEN } from './helpers.mjs';

const login = (m, password = PASSWORD, headers = {}) =>
  fetch(`${m.base}/login`, { method: 'POST', headers: { 'content-type': 'application/json', ...headers }, body: JSON.stringify({ password }) });

/** A mirror with [rows] in it and a signed-in reader. */
async function opened(t, rows, options) {
  const m = await start(t, options);
  if (rows) assert.equal((await m.push(delta(1, rows))).status, 200);
  const cookie = (await login(m)).headers.get('set-cookie').split(';')[0];
  const get = (route, headers = {}) => fetch(m.base + route, { headers: { cookie, ...headers } });
  const names = async (query) => (await (await get(`/api/items?${query}`)).json()).items.map((i) => i.name);
  return { ...m, cookie, get, names };
}

test('the password opens a session with a protected cookie', async (t) => {
  const m = await start(t);
  const good = await login(m);
  assert.equal(good.status, 204);
  const cookie = good.headers.get('set-cookie');
  for (const flag of ['HttpOnly', 'SameSite=Strict', 'Path=/']) assert.ok(cookie.includes(flag), cookie);
  assert.ok(!cookie.includes('Secure'));
  assert.ok((await login(m, PASSWORD, { 'x-forwarded-proto': 'https' })).headers.get('set-cookie').includes('Secure'));
  for (const wrong of ['', 'nope', TOKEN, 7, null]) {
    const bad = await login(m, wrong);
    assert.equal(bad.status, 401);
    assert.equal(bad.headers.get('set-cookie'), null);
  }
});

test('data needs a session, and each secret opens only its own side', async (t) => {
  const m = await opened(t, { items: [item('drill')] });
  for (const route of ['/api/status', '/api/items', '/api/items/drill', '/api/locations', '/api/labels', `/files/${sha('x')}`]) {
    assert.equal((await fetch(m.base + route)).status, 401, route);
    assert.equal((await fetch(m.base + route, { headers: { cookie: 'mirror_session=guess' } })).status, 401, route);
    assert.equal((await fetch(m.base + route, { headers: { authorization: `Bearer ${TOKEN}` } })).status, 401, route);
  }
  assert.equal((await m.sync('GET', '/export', undefined, { authorization: `Bearer ${PASSWORD}`, cookie: m.cookie })).status, 401);
});

test('sessions end by logout and after 12 hours', async (t) => {
  let time = 1_000;
  const m = await opened(t, null, { now: () => time });
  assert.equal((await m.get('/api/status')).status, 200);
  time += 12 * 3_600_000 + 1;
  assert.equal((await m.get('/api/status')).status, 401);
  const cookie = (await login(m)).headers.get('set-cookie').split(';')[0];
  await fetch(`${m.base}/logout`, { method: 'POST', headers: { cookie } });
  assert.equal((await m.get('/api/status', { cookie })).status, 401);
});

test('wrong passwords are slow, and nobody can lock out the right one', async (t) => {
  const m = await start(t, { loginDelayMs: 400 });
  const attempt = (password) => fetch(`${m.base}/login`, { method: 'POST', body: JSON.stringify({ password }) });
  const started = Date.now();
  let answered = 0;
  const flood = Array.from({ length: 60 }, () => attempt('wrong-password').then((r) => { answered++; return r.status; }));
  await new Promise((done) => setTimeout(done, 100));
  assert.equal((await attempt(PASSWORD)).status, 204);
  assert.equal(answered, 0, 'the right password did not wait for the wrong ones');
  assert.deepEqual(new Set(await Promise.all(flood)), new Set([401]));
  assert.ok(Date.now() - started >= 390);
});

test('status feeds the banner', async (t) => {
  const m = await opened(t, { items: [item('drill')] }, { now: () => 5_000 });
  assert.deepEqual(await (await m.get('/api/status')).json(), { lastSyncedAt: 5_000, items: 1 });
});

test('search covers the standard fields, or the chosen ones', async (t) => {
  const m = await opened(t, { items: [
    item('Drill', { description: 'cordless', manufacturer: 'Makita', modelNumber: 'XPH14', serialNumber: 'ABC-123', assetId: 'A-0042' }),
    item('Saw', { notes: 'spare blade in café', purchaseFrom: 'Hammer Barn', customFields: { 'Lent to': 'Sam' } }),
    item('Gone', { deletedAt: 4, notes: 'cordless' }),
  ] });
  for (const [q, expected] of Object.entries({
    dri: ['Drill'], cordless: ['Drill'], makita: ['Drill'], xph: ['Drill'], 'abc-1': ['Drill'], 'A-0042': ['Drill'],
    cafe: ['Saw'], hammer: [], 'saw blade': ['Saw'], 'saw makita': [], makitta: ['Drill'], '': ['Drill', 'Saw'],
  })) assert.deepEqual(await m.names(`q=${encodeURIComponent(q)}`), expected, q);
  assert.deepEqual(await m.names('q=hammer&fields=name,purchaseFrom'), ['Saw']);
  assert.deepEqual(await m.names('q=sam&fields=customFields'), ['Saw']);
  assert.deepEqual(await m.names('q=makita&fields=name'), []);
  assert.deepEqual(await m.names('q=makita&fields='), ['Drill']);
  assert.equal((await m.get('/api/items?q=x&fields=secret')).status, 400);
  for (const odd of ['"', '*', 'a"b', 'NEAR(', 'AND', '- -', '(', 'name:x', '%']) {
    assert.equal((await m.get(`/api/items?q=${encodeURIComponent(odd)}`)).status, 200, odd);
  }
});

test('search finds names of locations and labels, best match first, in pages', async (t) => {
  const m = await opened(t, {
    locations: [row('g', { name: 'Garage' }), row('x', { name: 'Attic', deletedAt: 1 })], labels: [row('l', { name: 'Tools' })],
    items: [
      item('Saw', { locationId: 'g', labelIds: ['l'] }), item('Lamp', { locationId: 'x' }), item('Garage light'),
      ...Array.from({ length: 60 }, (_, i) => item(`z${String(i).padStart(2, '0')}`, { notes: 'bolt' })),
    ],
  });
  assert.deepEqual(await m.names('q=garage'), ['Garage light', 'Saw']);
  assert.deepEqual(await m.names('q=tools'), ['Saw']);
  assert.deepEqual(await m.names('q=attic'), []);
  const page = await (await m.get('/api/items?q=bolt&offset=50')).json();
  assert.deepEqual([page.total, page.items.length, page.items[0].name], [60, 10, 'z50']);
});

test('lists show the primary photo, or else the oldest', async (t) => {
  const files = Object.fromEntries(['old', 'new', 'doc', 'chosen', 'lost'].map((name) => [name, Buffer.from(name)]));
  const m = await opened(t, {
    items: [item('a'), item('b'), item('c')],
    attachments: [
      attachment('1', 'a', files.new, { createdAt: 9 }), attachment('2', 'a', files.old, { createdAt: 5 }),
      attachment('0', 'a', files.doc, { createdAt: 1, kind: 'DOCUMENT', mimeType: 'application/pdf' }),
      attachment('3', 'b', files.old, { createdAt: 1 }), attachment('4', 'b', files.chosen, { createdAt: 2, isPrimary: true }),
      attachment('5', 'c', files.lost),
    ],
  });
  for (const name of ['old', 'new', 'doc', 'chosen']) await m.sync('PUT', `/blobs/${sha(files[name])}`, files[name]);
  for (const query of ['', 'q=a']) {
    const { items } = await (await m.get(`/api/items?${query}`)).json();
    assert.equal(items.find((i) => i.id === 'a').photo, sha(files.old));
  }
  const { items } = await (await m.get('/api/items')).json();
  assert.deepEqual(items.map((i) => i.photo), [sha(files.old), sha(files.chosen), null]);
  const shown = await (await m.get('/api/items/a')).json();
  assert.deepEqual(shown.attachments.map((a) => a.id), ['0', '2', '1']);
});

test('search follows later changes', async (t) => {
  const m = await opened(t, { items: [item('a', { name: 'Hammer' }), item('b', { name: 'Hammock' })] });
  await m.push(delta(2, { items: [item('a', { name: 'Wrench' })] }, { baseVersion: 1 }));
  assert.deepEqual(await m.names('q=ham'), ['Hammock']);
  assert.deepEqual(await m.names('q=wrench'), ['Wrench']);
  await m.push(delta(1, { items: [item('c', { name: 'Tape' })] }, { inventoryId: 'inv-2', replaces: 'inv-1' }));
  assert.deepEqual(await m.names('q=ham'), []);
});

test('filters: nested location, label, archived and pages', async (t) => {
  const m = await opened(t, {
    locations: [row('house'), row('garage', { parentId: 'house' }), row('shelf', { parentId: 'garage' }), row('loop', { parentId: 'loop' }), row('old', { deletedAt: 3 })],
    labels: [row('tools', { colorHex: '#336699' }), row('gone', { deletedAt: 3 })],
    items: [
      item('Drill', { locationId: 'shelf', labelIds: ['tools', 'gone'] }), item('Lamp', { locationId: 'house' }),
      item('Tent', { archived: true }), item('Odd', { locationId: 'loop' }), ...Array.from({ length: 60 }, (_, i) => item(`z${String(i).padStart(2, '0')}`)),
    ],
  });
  assert.deepEqual(await m.names('location=garage'), ['Drill']);
  assert.deepEqual(await m.names('location=house'), ['Drill', 'Lamp']);
  assert.deepEqual(await m.names('location=loop'), ['Odd']);
  assert.deepEqual(await m.names('label=tools'), ['Drill']);
  assert.deepEqual(await m.names('archived=only'), ['Tent']);
  assert.ok(!(await m.names('')).includes('Tent'));
  assert.deepEqual(await m.names('q=tent&archived=all'), ['Tent']);
  const page = await (await m.get('/api/items?offset=50')).json();
  assert.deepEqual([page.total, page.items.length], [63, 13]);
  for (const offset of ['-1', 'x', '1e99']) assert.equal((await m.get(`/api/items?offset=${offset}`)).status, 200);

  assert.deepEqual((await (await m.get('/api/locations')).json()).map((l) => [l.id, l.parentId, l.items]).sort(),
    [['garage', 'house', 0], ['house', null, 1], ['loop', 'loop', 1], ['shelf', 'garage', 1]]);
  assert.deepEqual((await (await m.get('/api/labels')).json()).map((l) => [l.id, l.colorHex]), [['tools', '#336699']]);
});

test('details show names, not only IDs, and hide deleted parts', async (t) => {
  const photo = Buffer.from('p');
  const m = await opened(t, {
    locations: [row('g', { name: 'Garage' }), row('s', { name: 'Shelf', parentId: 'g' })], labels: [row('l', { name: 'Tools' }), row('x', { deletedAt: 1 })],
    items: [item('drill', { locationId: 's', labelIds: ['l', 'x'], notes: 'n', purchasePriceCents: 1299, currency: 'EUR' }), item('gone', { deletedAt: 1 })],
    attachments: [attachment('a', 'drill', photo), attachment('b', 'drill', Buffer.from('q'), { deletedAt: 1 })],
  });
  const shown = await (await m.get('/api/items/drill')).json();
  assert.deepEqual([shown.path, shown.labels.map((l) => l.name), shown.notes, shown.purchasePriceCents], [['Garage', 'Shelf'], ['Tools'], 'n', 1299]);
  assert.deepEqual(shown.attachments.map((a) => [a.id, a.available]), [['a', false]]);
  await m.sync('PUT', `/blobs/${sha(photo)}`, photo);
  assert.equal((await (await m.get('/api/items/drill')).json()).attachments[0].available, true);
  assert.equal((await m.get('/api/items/gone')).status, 404);
  assert.equal((await m.get('/api/items/%E0%A4%A')).status, 400);
});

test('files support seeking', async (t) => {
  const video = Buffer.from('0123456789');
  const m = await opened(t, { items: [item('i')], attachments: [attachment('v', 'i', video, { mimeType: 'video/mp4', kind: 'VIDEO' })] });
  await m.sync('PUT', `/blobs/${sha(video)}`, video);
  const url = `/files/${sha(video)}`;
  const whole = await m.get(url);
  assert.deepEqual([whole.status, whole.headers.get('content-type'), whole.headers.get('accept-ranges'), await whole.text()], [200, 'video/mp4', 'bytes', '0123456789']);
  for (const [range, status, body, header] of [
    ['bytes=2-4', 206, '234', 'bytes 2-4/10'], ['bytes=7-', 206, '789', 'bytes 7-9/10'], ['bytes=-3', 206, '789', 'bytes 7-9/10'],
    ['bytes=5-99', 206, '56789', 'bytes 5-9/10'], ['bytes=10-', 416, null, 'bytes */10'], ['bytes=4-2', 200, '0123456789', null], ['bytes=x', 200, '0123456789', null],
  ]) {
    const part = await m.get(url, { range });
    assert.deepEqual([part.status, part.headers.get('content-range')], [status, header], range);
    if (body !== null) assert.equal(await part.text(), body, range);
  }
  await m.push(delta(2, { items: [item('i', { deletedAt: 1 })] }, { baseVersion: 1 }));
  assert.equal((await m.get(url)).status, 404);
});

test('only known media types open in the browser', async (t) => {
  const kinds = { 'image/svg+xml': false, 'text/html': false, 'IMAGE/JPEG': true, 'image/png; x="<script>"': false, 'application/pdf': true, 'text/html\r\nx: y': false };
  const rows = Object.keys(kinds).map((mimeType, i) => attachment(`f${i}`, 'i', Buffer.from(`file ${i}`), { mimeType, originalFilename: 'a"b\r\nX-Evil: 1;é.jpg' }));
  const m = await opened(t, { items: [item('i')], attachments: rows });
  for (const [i, [type, inline]] of Object.entries(kinds).entries()) {
    const data = Buffer.from(`file ${i}`);
    await m.sync('PUT', `/blobs/${sha(data)}`, data);
    const response = await m.get(`/files/${sha(data)}`);
    assert.equal(response.status, 200, type);
    assert.equal(response.headers.get('content-type'), inline ? type.toLowerCase() : 'application/octet-stream', type);
    assert.ok(response.headers.get('content-disposition').startsWith(inline ? 'inline' : 'attachment'), type);
    assert.equal(response.headers.get('x-content-type-options'), 'nosniff');
    assert.equal(response.headers.get('x-evil'), null);
    assert.match(response.headers.get('content-security-policy') ?? '', /^default-src 'none';/);
  }
});

test('the page is self-contained and never writes HTML from data', async (t) => {
  const m = await start(t);
  const page = await fetch(`${m.base}/`);
  assert.equal(page.status, 200);
  const policy = page.headers.get('content-security-policy');
  assert.ok(policy.includes("default-src 'none'") && policy.includes("font-src 'self'") && !policy.includes('unsafe'), policy);
  const html = await page.text();
  assert.ok(html.includes('<title>Catalogic – Fallback Mirror</title>'));
  assert.ok(!html.includes('<h1>Inventory</h1>'));
  assert.ok(html.includes('<select id="theme"'));
  for (const [file, type] of [
    ['app.js', 'text/javascript'],
    ['styles.css', 'text/css'],
    ['favicon.svg', 'image/svg+xml'],
    ['favicon.ico', 'image/x-icon'],
    ['fonts/BricolageGrotesque-SemiBold.woff2', 'font/woff2'],
    ['fonts/BricolageGrotesque-Bold.woff2', 'font/woff2'],
    ['fonts/IBMPlexSans-Regular.woff2', 'font/woff2'],
    ['fonts/IBMPlexSans-Medium.woff2', 'font/woff2'],
    ['fonts/IBMPlexSans-SemiBold.woff2', 'font/woff2'],
    ['fonts/IBMPlexMono-SemiBold.woff2', 'font/woff2'],
  ]) {
    const response = await fetch(`${m.base}/${file}`);
    assert.equal(response.status, 200, file);
    assert.ok(response.headers.get('content-type').startsWith(type), file);
    assert.equal(response.headers.get('x-content-type-options'), 'nosniff', file);
  }
  const folder = new URL('../public/', import.meta.url);
  for (const entry of readdirSync(folder, { withFileTypes: true })) {
    if (!entry.isFile()) continue;
    const text = readFileSync(new URL(entry.name, folder), 'utf8');
    assert.doesNotMatch(text, /innerHTML|outerHTML|insertAdjacentHTML|document\.write|\beval\(|https?:\/\/(?!www\.w3\.org)|(?:src|href)="\/\//, entry.name);
  }
  for (const route of ['/../src/server.mjs', '/%2e%2e/package.json', '/src/main.mjs', '/fonts/../../src/main.mjs', '/nothing']) assert.equal((await fetch(m.base + route)).status, 404, route);
});

test('report summarizes active items, currencies, price tiers, and location rollups', async (t) => {
  const m = await opened(t, {
    locations: [row('home', { name: 'Home' }), row('office', { name: 'Office', parentId: 'home' })],
    labels: [row('tech', { name: 'Tech', colorHex: '#000000' })],
    items: [
      item('i1', { name: 'Laptop', locationId: 'office', quantity: 1, purchasePriceCents: 120000, currency: 'USD' }),
      item('i2', { name: 'Cable', locationId: 'office', quantity: 3, purchasePriceCents: 1000, currency: 'CAD' }),
      item('i3', { name: 'Box', locationId: null, quantity: 2, purchasePriceCents: null }),
      item('i4', { name: 'Old', locationId: 'home', quantity: 1, purchasePriceCents: 50000, archived: true }),
    ],
  });
  const res = await m.get('/api/report');
  assert.equal(res.status, 200);
  const report = await res.json();
  assert.equal(report.totalItems, 3);
  assert.equal(report.totalUnits, 6);
  assert.equal(report.pricedItems, 2);
  assert.equal(report.unpricedItems, 1);
  assert.equal(report.archivedItems, 1);
  assert.equal(report.currencyTotals.length, 2);
  assert.equal(report.topValuedItems[0].itemId, 'i1');
  const homeRow = report.locationSummaries.find((r) => r.locationId === 'home');
  assert.equal(homeRow.itemCount, 2);
  assert.equal(homeRow.unitCount, 4);
});
