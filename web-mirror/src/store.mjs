import { createHash, randomUUID } from 'node:crypto';
import { createReadStream, createWriteStream, existsSync, mkdirSync, readdirSync, renameSync, rmSync } from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { HttpError } from './http.mjs';
import { FIELDS, rankItems, STANDARD_FIELDS } from './search.mjs';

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
  DROP TABLE IF EXISTS items_fts;
  CREATE INDEX IF NOT EXISTS attachments_item ON attachments (itemId);
  CREATE INDEX IF NOT EXISTS attachments_sha ON attachments (sha256);
`;

/** Deleting an item leaves its attachments untouched on the phone, so both rows decide whether a file is in use. */
const ACTIVE_FILES = 'FROM attachments a JOIN items i ON i.id = a.itemId WHERE a.deleted = 0 AND i.deleted = 0';

const PAGE = 50;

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

  const names = (table) => new Map(sql(`SELECT id, json_extract(json, '$.name') AS name FROM ${table} WHERE deleted = 0`).all().map((row) => [row.id, row.name]));

  /** Attachments of an item: the primary one first, then the oldest. */
  const filesOf = (itemId) => sql('SELECT json FROM attachments WHERE itemId = ? AND deleted = 0 ORDER BY id').all(itemId)
    .map((row) => JSON.parse(row.json))
    .map((file) => ({ ...file, available: existsSync(fileOf(file.sha256)) }))
    .sort((a, b) => Number(b.isPrimary ?? 0) - Number(a.isPrimary ?? 0) || (a.createdAt ?? 0) - (b.createdAt ?? 0));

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

    /** Like blobFile, but reads the file first. A damaged one is removed, so the next sync asks for it again. */
    async soundBlobFile(sha) {
      const file = this.blobFile(sha);
      if (!file) return null;
      const hash = createHash('sha256');
      await pipeline(createReadStream(file), hash);
      if (hash.digest('hex') === sha) return file;
      rmSync(file, { force: true });
      return null;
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

    status: () => ({ lastSyncedAt: meta('lastSyncedAt'), items: count('FROM items WHERE deleted = 0') }),

    searchItems({ q = '', fields = '', location, label, archived, offset = 0 }) {
      const searched = new Set(fields ? fields.split(',') : STANDARD_FIELDS);
      if (!searched.isSubsetOf(FIELDS)) throw invalid('search field');
      const where = ['i.deleted = 0'];
      const values = [];
      if (location) {
        // UNION drops repeats, so a damaged tree that loops still ends.
        where.push(`i.locationId IN (WITH RECURSIVE inside (id) AS (SELECT ? UNION
          SELECT l.id FROM locations l JOIN inside ON json_extract(l.json, '$.parentId') = inside.id) SELECT id FROM inside)`);
        values.push(location);
      }
      if (label) { where.push('i.id IN (SELECT itemId FROM item_labels WHERE labelId = ?)'); values.push(label); }
      if (archived !== 'all') where.push(`i.archived = ${archived === 'only' ? 1 : 0}`);
      const from = `FROM items i WHERE ${where.join(' AND ')} ORDER BY i.name COLLATE NOCASE, i.id`;
      let total;
      let page;
      if (q.trim()) {
        // ponytail: reads every item for each search. Fine for tens of thousands; keep parsed items in memory beyond that.
        const places = names('locations');
        const labels = names('labels');
        const found = rankItems(sql(`SELECT i.json ${from}`).all(...values).map((row) => {
          const item = JSON.parse(row.json);
          return { ...item, location: places.get(item.locationId), labels: item.labelIds.map((id) => labels.get(id)) };
        }), q, searched);
        total = found.length;
        page = found.slice(offset, offset + PAGE);
      } else {
        total = sql(`SELECT count(*) AS n ${from}`).get(...values).n;
        page = sql(`SELECT i.json ${from} LIMIT ${PAGE} OFFSET ?`).all(...values, offset).map((row) => JSON.parse(row.json));
      }
      return {
        total,
        items: page.map(({ id, name, description, quantity, locationId, archived: isArchived }) => {
          const photo = filesOf(id).find((file) => file.kind === 'PHOTO');
          return { id, name, description, quantity, locationId, archived: isArchived, photo: photo?.available ? photo.sha256 : null };
        }),
      };
    },

    item(id) {
      const found = sql('SELECT json FROM items WHERE id = ? AND deleted = 0').get(id);
      if (!found) return null;
      const item = JSON.parse(found.json);
      const names = [];
      const seen = new Set();
      for (let at = item.locationId; at && !seen.has(at);) {
        seen.add(at);
        const place = sql('SELECT json FROM locations WHERE id = ? AND deleted = 0').get(at);
        if (!place) break;
        const { name, parentId } = JSON.parse(place.json);
        names.unshift(name);
        at = parentId;
      }
      return {
        ...item,
        path: names,
        labels: sql('SELECT l.json FROM labels l JOIN item_labels il ON il.labelId = l.id WHERE il.itemId = ? AND l.deleted = 0 ORDER BY l.id')
          .all(id).map((row) => JSON.parse(row.json)),
        attachments: filesOf(id),
      };
    },

    locations: () => sql(`SELECT json, (SELECT count(*) FROM items i WHERE i.locationId = l.id AND i.deleted = 0 AND i.archived = 0) AS items
      FROM locations l WHERE deleted = 0`).all().map((row) => {
      const { id, name, parentId } = JSON.parse(row.json);
      return { id, name, parentId: parentId ?? null, items: row.items };
    }),

    labels: () => sql('SELECT json FROM labels WHERE deleted = 0').all().map((row) => {
      const { id, name, colorHex } = JSON.parse(row.json);
      return { id, name, colorHex };
    }),

    report() {
      const allItems = sql('SELECT json FROM items WHERE deleted = 0').all().map((row) => JSON.parse(row.json));
      const allLocations = sql('SELECT json FROM locations WHERE deleted = 0').all().map((row) => JSON.parse(row.json));
      const totalLabels = count('FROM labels WHERE deleted = 0');
      const locById = new Map(allLocations.map((l) => [l.id, l]));
      const pathOf = (id) => {
        const parts = [];
        const seen = new Set();
        for (let at = id; at && !seen.has(at);) {
          seen.add(at);
          const loc = locById.get(at);
          if (!loc) break;
          parts.unshift(loc.name);
          at = loc.parentId;
        }
        return parts.join(' › ');
      };

      const active = allItems.filter((item) => !item.archived);
      const archivedItems = allItems.length - active.length;
      let totalUnits = 0;
      let pricedItems = 0;
      let unpricedItems = 0;
      const currencyMap = new Map();
      const tiers = [
        { key: 'UNPRICED', label: 'Unpriced', itemCount: 0 },
        { key: 'UNDER_100', label: 'Under 100', itemCount: 0 },
        { key: 'FROM_100_TO_499', label: '100 – 499', itemCount: 0 },
        { key: 'FROM_500_TO_999', label: '500 – 999', itemCount: 0 },
        { key: 'OVER_1000', label: '1,000+', itemCount: 0 },
      ];
      const topCandidates = [];
      const locAcc = new Map();
      const creditLoc = (key, qty, currency, lineValue) => {
        let entry = locAcc.get(key);
        if (!entry) {
          entry = { itemCount: 0, unitCount: 0, totalsByCurrency: {} };
          locAcc.set(key, entry);
        }
        entry.itemCount += 1;
        entry.unitCount += qty;
        if (lineValue != null) {
          entry.totalsByCurrency[currency] = (entry.totalsByCurrency[currency] ?? 0) + lineValue;
        }
      };

      for (const item of active) {
        const qty = Math.max(0, Number(item.quantity ?? 1));
        const mult = Math.max(1, qty);
        totalUnits += qty;
        const price = item.purchasePriceCents;
        const currency = (item.currency || 'USD').toUpperCase();
        const lineValue = price != null ? price * mult : null;

        if (price != null) {
          pricedItems += 1;
          const cur = currencyMap.get(currency) ?? { currency, totalValueCents: 0, itemCount: 0, unitCount: 0 };
          cur.totalValueCents += lineValue;
          cur.itemCount += 1;
          cur.unitCount += qty;
          currencyMap.set(currency, cur);
          if (price < 10_000) tiers[1].itemCount += 1;
          else if (price < 50_000) tiers[2].itemCount += 1;
          else if (price < 100_000) tiers[3].itemCount += 1;
          else tiers[4].itemCount += 1;
          topCandidates.push({
            itemId: item.id,
            name: item.name,
            locationPath: item.locationId && locById.has(item.locationId) ? pathOf(item.locationId) : null,
            quantity: qty,
            lineValueCents: lineValue,
            currency,
          });
        } else {
          unpricedItems += 1;
          tiers[0].itemCount += 1;
        }

        if (!item.locationId || !locById.has(item.locationId)) {
          creditLoc(null, qty, currency, lineValue);
        } else {
          const seen = new Set();
          for (let at = item.locationId; at && !seen.has(at);) {
            seen.add(at);
            const loc = locById.get(at);
            if (!loc) break;
            creditLoc(loc.id, qty, currency, lineValue);
            at = loc.parentId;
          }
        }
      }

      const currencyTotals = [...currencyMap.values()].sort((a, b) => b.totalValueCents - a.totalValueCents);
      const topValuedItems = topCandidates
        .sort((a, b) => b.lineValueCents - a.lineValueCents || a.name.localeCompare(b.name))
        .slice(0, 8);
      const locationSummaries = [];
      for (const loc of allLocations) {
        const acc = locAcc.get(loc.id);
        if (!acc) continue;
        locationSummaries.push({
          locationId: loc.id,
          name: loc.name,
          displayPath: pathOf(loc.id),
          ...acc,
        });
      }
      const unassigned = locAcc.get(null);
      if (unassigned) {
        locationSummaries.push({ locationId: null, name: 'Unassigned', displayPath: 'Unassigned', ...unassigned });
      }
      locationSummaries.sort((a, b) => {
        if ((a.locationId == null) !== (b.locationId == null)) return a.locationId == null ? 1 : -1;
        const valA = Object.values(a.totalsByCurrency).reduce((s, n) => s + n, 0);
        const valB = Object.values(b.totalsByCurrency).reduce((s, n) => s + n, 0);
        return valB - valA || b.itemCount - a.itemCount || a.displayPath.localeCompare(b.displayPath);
      });

      return {
        totalItems: active.length,
        totalUnits,
        pricedItems,
        unpricedItems,
        archivedItems,
        totalLocations: allLocations.length,
        totalLabels,
        currencyTotals,
        priceTiers: tiers,
        topValuedItems,
        locationSummaries,
      };
    },

    /** Type and name of a file, from an attachment that uses it. */
    fileInfo(sha) {
      const found = sql(`SELECT a.json ${ACTIVE_FILES} AND a.sha256 = ? ORDER BY a.id LIMIT 1`).get(sha);
      return found ? JSON.parse(found.json) : null;
    },

    close: () => db.close(),
  };
}
