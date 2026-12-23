import { createHash, timingSafeEqual } from 'node:crypto';

/** An error whose message may be shown to the caller. */
export class HttpError extends Error {
  constructor(status, message, code = 'error') {
    super(message);
    this.status = status;
    this.code = code;
  }
}

const digest = (text) => createHash('sha256').update(text).digest();
/** Hashing first gives equal lengths, so the comparison time reveals nothing. */
export const same = (a, b) => timingSafeEqual(digest(a), digest(b));

export function sendJson(response, status, body) {
  const data = Buffer.from(JSON.stringify(body));
  response.writeHead(status, { 'content-type': 'application/json; charset=utf-8', 'content-length': data.length, 'cache-control': 'no-store' });
  response.end(data);
}

/** With [drain], a refused body is still read to its end. Otherwise the caller may see a broken connection instead of the answer. */
export async function readJson(request, maxBytes, { drain = false } = {}) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size <= maxBytes) chunks.push(chunk);
    else if (!drain) break;
  }
  if (size > maxBytes) throw new HttpError(413, 'The request is too large for this mirror', 'too_large');
  try {
    return JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    throw new HttpError(400, 'Invalid JSON', 'invalid');
  }
}
