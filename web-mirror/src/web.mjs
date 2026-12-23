import { randomBytes } from 'node:crypto';
import { createReadStream, readFileSync, statSync } from 'node:fs';
import { pipeline } from 'node:stream/promises';
import { setTimeout as wait } from 'node:timers/promises';
import { HttpError, readJson, same, sendJson } from './http.mjs';

const SESSION_MS = 12 * 3_600_000;
const MAX_LOGIN_DELAY_MS = 5_000;
const MAX_WAITING_LOGINS = 20;
const COOKIE = 'mirror_session';

const PAGE_HEADERS = {
  'content-security-policy': "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; media-src 'self'; connect-src 'self'; " +
    "form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
  'x-content-type-options': 'nosniff',
  'referrer-policy': 'no-referrer',
  'cache-control': 'no-cache',
};
const page = (name, type) => ({ type, data: readFileSync(new URL(`../public/${name}`, import.meta.url)) });

/** SVG and HTML are missing on purpose: they can run script. */
const INLINE = new Set([
  'image/jpeg', 'image/png', 'image/webp', 'image/gif', 'image/heic', 'video/mp4', 'video/webm', 'video/quicktime', 'video/3gpp', 'application/pdf',
]);

/** The first and last byte to send, null for the whole file, or undefined if the range lies outside it. */
function parseRange(header, size) {
  const [, from, to] = /^bytes=(\d*)-(\d*)$/.exec(header ?? '') ?? [];
  if (from === undefined || (from === '' && to === '')) return null;
  const start = from === '' ? Math.max(0, size - Number(to)) : Number(from);
  const end = from === '' || to === '' ? size - 1 : Math.min(Number(to), size - 1);
  if (from !== '' && to !== '' && Number(to) < start) return null;
  return start < size ? { start, end } : undefined;
}

/** The read-only pages for people. */
export function createWeb({ store, viewPassword, loginDelayMs = 250, now = Date.now }) {
  const pages = {
    '/': page('index.html', 'text/html; charset=utf-8'),
    '/app.js': page('app.js', 'text/javascript; charset=utf-8'),
    '/styles.css': page('styles.css', 'text/css; charset=utf-8'),
  };
  const sessions = new Map();
  let failures = 0;
  let waiting = 0;
  let turn = Promise.resolve();

  const sessionOf = (request) => new RegExp(`(?:^|; )${COOKIE}=([0-9a-f]+)`).exec(request.headers.cookie ?? '')?.[1];

  /** One password at a time for everybody, so sending many at once does not help. Addresses are no guide behind a proxy. */
  async function checkPassword(password) {
    if (waiting >= MAX_WAITING_LOGINS) throw new HttpError(429, 'Too many login attempts. Wait a moment.', 'busy');
    waiting++;
    const before = turn;
    let done;
    turn = new Promise((resolve) => { done = resolve; });
    try {
      await before;
      if (typeof password === 'string' && same(password, viewPassword)) {
        failures = 0;
        return;
      }
      await wait(Math.min(MAX_LOGIN_DELAY_MS, loginDelayMs * 2 ** Math.min(failures++, 20)));
      throw new HttpError(401, 'Wrong password', 'unauthorized');
    } finally {
      waiting--;
      done();
    }
  }

  async function login(request, response) {
    await checkPassword((await readJson(request, 10_000))?.password);
    for (const [id, expires] of sessions) if (expires <= now()) sessions.delete(id);
    const id = randomBytes(32).toString('hex');
    sessions.set(id, now() + SESSION_MS);
    const secure = request.headers['x-forwarded-proto'] === 'https' ? '; Secure' : '';
    response.writeHead(204, { 'set-cookie': `${COOKIE}=${id}; Path=/; HttpOnly; SameSite=Strict; Max-Age=${SESSION_MS / 1000}${secure}` }).end();
  }

  async function sendFile(request, response, sha) {
    const file = store.blobFile(sha);
    if (!file) throw new HttpError(404, 'Not found', 'not_found');
    const info = store.fileInfo(sha);
    const type = info.mimeType.toLowerCase();
    const inline = INLINE.has(type);
    const { size } = statSync(file);
    const range = parseRange(request.headers.range, size);
    if (range === undefined) return response.writeHead(416, { 'content-range': `bytes */${size}` }).end();
    response.writeHead(range ? 206 : 200, {
      'content-type': inline ? type : 'application/octet-stream',
      'content-disposition': `${inline ? 'inline' : 'attachment'}; filename*=UTF-8''${encodeURIComponent(String(info.originalFilename ?? 'file').toWellFormed())}`,
      'content-length': range ? range.end - range.start + 1 : size,
      ...(range && { 'content-range': `bytes ${range.start}-${range.end}/${size}` }),
      'accept-ranges': 'bytes',
      'x-content-type-options': 'nosniff',
      'cache-control': 'private, max-age=3600',
    });
    return pipeline(createReadStream(file, range ?? {}), response).catch((error) => {
      if (error.code !== 'ERR_STREAM_PREMATURE_CLOSE') throw error; // A player that seeks drops the old request.
    });
  }

  return async function web(request, response, url) {
    const { pathname, searchParams } = url;
    if (request.method === 'GET' && Object.hasOwn(pages, pathname)) {
      return response.writeHead(200, { ...PAGE_HEADERS, 'content-type': pages[pathname].type }).end(pages[pathname].data);
    }
    if (request.method === 'POST' && pathname === '/login') return login(request, response);
    if (request.method === 'POST' && pathname === '/logout') {
      sessions.delete(sessionOf(request));
      return response.writeHead(204, { 'set-cookie': `${COOKIE}=; Path=/; HttpOnly; SameSite=Strict; Max-Age=0` }).end();
    }
    if (request.method !== 'GET' || !/^\/(api|files)\//.test(pathname)) throw new HttpError(404, 'Not found', 'not_found');
    if (!((sessions.get(sessionOf(request)) ?? 0) > now())) throw new HttpError(401, 'Log in first', 'unauthorized');

    if (pathname.startsWith('/files/')) return sendFile(request, response, pathname.slice('/files/'.length));
    if (pathname === '/api/status') return sendJson(response, 200, store.status());
    if (pathname === '/api/locations') return sendJson(response, 200, store.locations());
    if (pathname === '/api/labels') return sendJson(response, 200, store.labels());
    if (pathname === '/api/items') {
      const { offset, ...filters } = Object.fromEntries(searchParams);
      return sendJson(response, 200, store.searchItems({ ...filters, offset: /^\d{1,9}$/.test(offset ?? '') ? Number(offset) : 0 }));
    }
    const [, id] = /^\/api\/items\/([^/]+)$/.exec(pathname) ?? [];
    let decoded;
    try {
      decoded = id && decodeURIComponent(id);
    } catch {
      throw new HttpError(400, 'Invalid address', 'invalid');
    }
    const item = decoded ? store.item(decoded) : null;
    if (!item) throw new HttpError(404, 'Not found', 'not_found');
    return sendJson(response, 200, item);
  };
}
