/** Has the same rules as app/src/main/java/com/inventory/app/model/ItemSearch.kt. test/search-cases.json tests both. */

export const STANDARD_FIELDS = ['name', 'description', 'manufacturer', 'modelNumber', 'serialNumber', 'assetId', 'location', 'labels', 'notes'];
export const FIELDS = new Set([...STANDARD_FIELDS, 'purchaseFrom', 'customFields']);

const MAX_TERMS = 16;
const MAX_TERM_LENGTH = 64;

const words = (text) => (typeof text === 'string' ? text.toLowerCase().normalize('NFD').replace(/\p{Mn}+/gu, '').match(/[\p{L}\p{N}]+/gu) ?? [] : []);

function texts(item, field) {
  if (field === 'customFields') return Object.entries(item.customFields ?? {}).flat();
  return field === 'labels' ? item.labels ?? [] : [item[field]];
}

/** Whether [term] is one or two edits away from [word] or, for 5 letters and more, from its start. A swap is one edit. */
function isTypo(term, word) {
  const allowed = term.length < 4 || /\p{Nd}/u.test(term) ? 0 : term.length < 8 ? 1 : 2;
  if (allowed === 0 || word.length < term.length - allowed) return false;
  const prefix = term.length >= 5;
  if (!prefix && word.length > term.length + allowed) return false;
  const width = Math.min(word.length, term.length + allowed);
  let beforeLast;
  let last = Array.from({ length: width + 1 }, (_, j) => j);
  for (let i = 1; i <= term.length; i++) {
    const row = [i];
    for (let j = 1; j <= width; j++) {
      row[j] = Math.min(last[j] + 1, row[j - 1] + 1, last[j - 1] + (term[i - 1] === word[j - 1] ? 0 : 1));
      if (i > 1 && j > 1 && term[i - 1] === word[j - 2] && term[i - 2] === word[j - 1]) row[j] = Math.min(row[j], beforeLast[j - 2] + 1);
    }
    beforeLast = last;
    last = row;
  }
  return (prefix ? Math.min(...last) : last[width]) <= allowed;
}

/** 4 for the same word, 3 for its start, 2 for a part of it, 1 for a small typo, 0 for no match. */
function score(term, word) {
  if (word === term) return 4;
  if (word.startsWith(term)) return 3;
  if (term.length >= 3 && word.includes(term)) return 2;
  return isTypo(term, word) ? 1 : 0;
}

/** The items that match every word of [query] somewhere in [fields], best first. Equal matches keep their order. */
export function rankItems(items, query, fields) {
  const terms = [...new Set(words(query))].slice(0, MAX_TERMS).map((term) => term.slice(0, MAX_TERM_LENGTH));
  if (terms.length === 0) return [];
  const found = [];
  for (const item of items) {
    const best = terms.map(() => 0);
    for (const field of fields) {
      for (const word of new Set(texts(item, field).flatMap(words))) {
        terms.forEach((term, i) => {
          const points = score(term, word);
          if (points > 0) best[i] = Math.max(best[i], points * 2 + (field === 'name' ? 1 : 0));
        });
      }
    }
    if (best.every((points) => points > 0)) found.push({ item, total: best.reduce((a, b) => a + b) });
  }
  return found.sort((a, b) => b.total - a.total).map(({ item }) => item);
}
