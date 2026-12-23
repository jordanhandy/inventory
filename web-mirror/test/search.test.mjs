import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import { rankItems, STANDARD_FIELDS } from '../src/search.mjs';

const { items, cases } = JSON.parse(readFileSync(new URL('./search-cases.json', import.meta.url), 'utf8'));

for (const { why, q, fields, expected } of cases) {
  test(`search: ${why} (${q})`, () => {
    assert.deepEqual(rankItems(items, q, new Set(fields ?? STANDARD_FIELDS)).map((item) => item.id), expected);
  });
}

test('a very long query and very long notes stay fast', () => {
  const long = Array.from({ length: 300 }, (_, i) => ({ id: String(i), name: 'x', notes: 'abcdefghij '.repeat(500) + 'y'.repeat(100_000) }));
  const started = Date.now();
  rankItems(long, 'abcdefghix '.repeat(10_000) + 'z'.repeat(100_000), new Set(STANDARD_FIELDS));
  assert.ok(Date.now() - started < 3_000, `${Date.now() - started} ms`);
});
