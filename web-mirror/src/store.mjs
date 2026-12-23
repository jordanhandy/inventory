import { createHash, randomUUID } from 'node:crypto';
import { createWriteStream, existsSync, mkdirSync, readdirSync, renameSync, rmSync } from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { HttpError } from './errors.mjs';

const SHA256 = /^[0-9a-f]{64}$/;

// Each row is kept as the JSON the phone sent, so recovery returns exactly that. The columns exist for queries.
const SCHEMA = `
  CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value ANY) STRICT, WITHOUT ROWID;
  CREATE TABLE IF NOT EXISTS locations (id TEXT PRIMARY KEY, deleted INTEGER NOT NULL, json TEXT NOT NULL) STRICT;
  CREATE TABLE IF NOT EXISTS labels (id TEXT PRIMARY KEY, deleted INTEGER NOT NULL, json TEXT NOT NULL) STRICT;
  CREATE TABLE IF NOT EXISTS items (
    n INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE, name TEXT NOT NULL, locationId TEXT,
    archived INTEGER NOT NULL, deleted INTEGER NOT NULL, json TEXT NOT NULL
  ) STRICT;
  CREATE INDEX IF NOT EXISTS items_location ON items (locationId);
  CREATE TABLE IF NOT EXISTS item_labels (itemId TEXT NOT NULL, labelId TEXT NOT NULL, PRIMARY KEY (itemId, labelId)) STRICT, WITHOUT ROWID;
  CREATE TABLE IF NOT EXISTS attachments (
    id TEXT PRIMARY KEY, itemId TEXT NOT NULL, sha256 TEXT NOT NULL, deleted INTEGER NOT NULL, json TEXT NOT NULL
  ) STRICT;
  CREATE INDEX IF NOT EXISTS attachments_item ON attachments (itemId);
  CREATE INDEX IF NOT EXISTS attachments_sha ON attachments (sha256);
`;

/** Deleting an item leaves its attachments untouched on the phone, so both rows decide whether a file is in use. */
const ACTIVE_FILES = 'FROM attachments a JOIN items i ON i.id = a.itemId WHERE a.deleted = 0 AND i.deleted = 0';

const invalid = (what) => new HttpError(400, `Invalid ${what}`, 'invalid');
const isId = (value) => typeof value === 'string' && value.length > 0 && value.length <= 200;
const isVersion = (value) => Number.isSafeInteger(value) && value >= 0;

function checkRows(delta, kind, isValid) {
  const rows = delta[kind];
  if (!Array.isArray(rows)) throw invalid(kind);
  for (const row of rows) {
    const deletedAt = row?.deletedAt ?? null;
    if (!isId(row?.id) || (deletedAt !== null && !Number.isSafeInteger(deletedAt)) || !isValid(row)) throw invalid(kind);
  }
}

function checkDelta(delta) {
  if (delta?.protocol !== 1) throw invalid('protocol version');
  if (!isId(delta.inventoryId) || (delta.replaces !== null && !isId(delta.replaces))) throw invalid('inventory ID');
  if (!isVersion(delta.version) || !isVersion(delta.baseVersion)) throw invalid('version');
  const named = (row) => typeof row.name === 'string';
  checkRows(delta, 'locations', named);
  checkRows(delta, 'labels', named);
  checkRows(delta, 'items', (row) => named(row) && Array.isArray(row.labelIds) && row.labelIds.every(isId) && (row.locationId == null || isId(row.locationId)));
  checkRows(delta, 'attachments', (row) => isId(row.itemId) && SHA256.test(row.sha256) && typeof row.mimeType === 'string');
}

export function openStore(dataDir, { now = Date.now } = {}) {
  const blobs = path.join(dataDir, 'blobs');
  const temporary = path.join(dataDir, 'tmp');
  mkdirSync(blobs, { recursive: true });
  rmSync(temporary, { recursive: true, force: true }); // Left behind if the server stopped during an upload.
  mkdirSync(temporary);

  const db = new DatabaseSync(path.join(dataDir, 'mirror.db'));
  db.exec('PRAGMA journal_mode = WAL; PRAGMA synchronous = FULL;');
  db.exec(SCHEMA);

  const statements = new Map();
  const sql = (text) => {
    if (!statements.has(text)) statements.set(text, db.prepare(text));
    return statements.get(text);
  };
  const meta = (key) => sql('SELECT value FROM meta WHERE key = ?').get(key)?.value ?? null;
  const setMeta = (key, value) => sql('INSERT OR REPLACE INTO meta (key, value) VALUES (?, ?)').run(key, value);
  const count = (query) => sql(`SELECT count(*) AS n ${query}`).get().n;
  const fileOf = (sha) => path.join(blobs, sha.slice(0, 2), sha);
  const isUsed = (sha) => SHA256.test(sha) && sql(`SELECT 1 ${ACTIVE_FILES} AND a.sha256 = ? LIMIT 1`).get(sha) !== undefined;
  const activeFiles = () => sql(`SELECT DISTINCT a.sha256 ${ACTIVE_FILES} ORDER BY a.sha256`).all().map((row) => row.sha256);
  const rows = (table) => sql(`SELECT json FROM ${table} ORDER BY id`).all().map((row) => JSON.parse(row.json));

  function transaction(work) {
    db.exec('BEGIN IMMEDIATE');
    try {
      work();
      db.exec('COMMIT');
    } catch (error) {
      db.exec('ROLLBACK');
      throw error;
    }
  }

  function checkOrder(delta) {
    const current = meta('inventoryId');
    const replacing = delta.replaces !== null;
    const fits = replacing
      ? delta.replaces === current && delta.baseVersion === 0
      : (current === null && delta.baseVersion === 0) ||
        (current === delta.inventoryId && delta.baseVersion <= meta('version') && delta.version >= meta('version'));
    if (!fits) throw new HttpError(409, 'The mirror holds another inventory or a newer version', 'conflict');
    if (replacing) for (const table of ['locations', 'labels', 'items', 'item_labels', 'attachments']) db.exec(`DELETE FROM ${table}`);
  }

  function saveItem(item) {
    sql(`INSERT INTO items (id, name, locationId, archived, deleted, json) VALUES (?, ?, ?, ?, ?, ?)
         ON CONFLICT (id) DO UPDATE SET name = excluded.name, locationId = excluded.locationId,
           archived = excluded.archived, deleted = excluded.deleted, json = excluded.json`)
      .run(item.id, item.name, item.locationId ?? null, item.archived ? 1 : 0, item.deletedAt == null ? 0 : 1, JSON.stringify(item));
    sql('DELETE FROM item_labels WHERE itemId = ?').run(item.id);
    for (const label of item.labelIds) sql('INSERT OR IGNORE INTO item_labels VALUES (?, ?)').run(item.id, label);
  }

  function removeUnusedFiles() {
    const active = new Set(activeFiles());
    for (const entry of readdirSync(blobs, { recursive: true, withFileTypes: true })) {
      if (entry.isFile() && !active.has(entry.name)) rmSync(path.join(entry.parentPath, entry.name), { force: true });
    }
  }

  removeUnusedFiles();

  return {
    health: () => ({
      protocol: 1,
      inventoryId: meta('inventoryId'),
      version: meta('version') ?? 0,
      items: count('FROM items WHERE deleted = 0'),
      attachments: count(ACTIVE_FILES),
      blobs: activeFiles().filter((sha) => existsSync(fileOf(sha))).length,
      lastSyncedAt: meta('lastSyncedAt'),
    }),

    /** All or nothing. The phone decides the content; this only refuses what does not follow on from the current state. */
    applyDelta(delta) {
      checkDelta(delta);
      transaction(() => {
        checkOrder(delta);
        for (const table of ['locations', 'labels']) {
          for (const row of delta[table]) {
            sql(`INSERT OR REPLACE INTO ${table} (id, deleted, json) VALUES (?, ?, ?)`).run(row.id, row.deletedAt == null ? 0 : 1, JSON.stringify(row));
          }
        }
        delta.items.forEach(saveItem);
        for (const row of delta.attachments) {
          sql('INSERT OR REPLACE INTO attachments (id, itemId, sha256, deleted, json) VALUES (?, ?, ?, ?, ?)')
            .run(row.id, row.itemId, row.sha256, row.deletedAt == null ? 0 : 1, JSON.stringify(row));
        }
        setMeta('inventoryId', delta.inventoryId);
        setMeta('version', delta.version);
        setMeta('lastSyncedAt', now());
      });
      removeUnusedFiles();
    },

    missingBlobs: () => activeFiles().filter((sha) => !existsSync(fileOf(sha))),

    /** Path of a stored file that is still in use, or null. */
    blobFile(sha) {
      return isUsed(sha) && existsSync(fileOf(sha)) ? fileOf(sha) : null;
    },

    async putBlob(sha, input, maxBytes) {
      if (!isUsed(sha)) throw new HttpError(404, 'No attachment uses this file', 'unknown_file');
      const target = path.join(temporary, randomUUID());
      const hash = createHash('sha256');
      let size = 0;
      const check = new Transform({
        transform(chunk, _encoding, done) {
          size += chunk.length;
          if (size > maxBytes) return done(new HttpError(413, 'The file is too large for this mirror', 'too_large'));
          hash.update(chunk);
          done(null, chunk);
        },
      });
      try {
        await pipeline(input, check, createWriteStream(target, { flush: true }));
        if (hash.digest('hex') !== sha) throw new HttpError(422, 'The file does not match its SHA-256', 'wrong_hash');
        mkdirSync(path.dirname(fileOf(sha)), { recursive: true });
        renameSync(target, fileOf(sha));
      } finally {
        rmSync(target, { force: true });
      }
    },

    exportAll: () => ({
      protocol: 1,
      inventoryId: meta('inventoryId'),
      version: meta('version') ?? 0,
      locations: rows('locations'),
      labels: rows('labels'),
      items: rows('items'),
      attachments: rows('attachments'),
    }),

    close: () => db.close(),
  };
}
