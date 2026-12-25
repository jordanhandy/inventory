'use strict';
// Read-only pages. All text from the inventory goes through textContent.

const $ = (id) => document.getElementById(id);
const FIELDS_KEY = 'mirror_search_fields';
const THEME_KEY = 'mirror_theme';
/** Name in the API, text to show, searched by default. */
const SEARCH_FIELDS = [
  ['name', 'Name', true],
  ['description', 'Description', true],
  ['manufacturer', 'Manufacturer', true],
  ['modelNumber', 'Model', true],
  ['serialNumber', 'Serial number', true],
  ['assetId', 'Asset ID', true],
  ['location', 'Location', true],
  ['labels', 'Labels', true],
  ['notes', 'Notes', true],
  ['purchaseFrom', 'Purchased from', false],
  ['customFields', 'Custom fields', false],
];
const standard = SEARCH_FIELDS.filter(([, , on]) => on).map(([key]) => key).join();
const filters = { q: '', fields: standard, location: '', label: '', archived: '' };
let round = 0; // Answers to older questions are dropped.
let shown = 0;

function make(tag, properties = {}, ...children) {
  const element = Object.assign(document.createElement(tag), properties);
  element.append(...children.filter((child) => child != null));
  return element;
}

async function api(path, options) {
  const response = await fetch(path, options);
  if (response.status === 401 && path !== '/login') {
    showLogin();
    throw new Error('Log in again');
  }
  if (!response.ok) {
    const body = await response.json().catch(() => ({}));
    throw new Error(body.error || 'The mirror did not answer');
  }
  return response.status === 204 ? null : response.json();
}

function showLogin() {
  round++;
  if ($('item').open) $('item').close();
  $('items').replaceChildren();
  $('app').hidden = true;
  $('login').hidden = false;
  $('password').focus();
}

function showError(element, error) {
  element.textContent = error ? error.message : '';
  element.hidden = !error;
}

/** An empty choice follows the system. */
function applyTheme(choice) {
  const theme = ['light', 'dark'].includes(choice) ? choice : '';
  document.documentElement.style.colorScheme = theme;
  $('theme').value = theme;
}
applyTheme(localStorage.getItem(THEME_KEY));
$('theme').addEventListener('change', () => {
  localStorage.setItem(THEME_KEY, $('theme').value);
  applyTheme($('theme').value);
});

const when = (time) => new Date(time).toLocaleString();

async function open() {
  const [status, locations, labels, report] = await Promise.all([
    api('/api/status'), api('/api/locations'), api('/api/labels'), api('/api/report'),
  ]);
  $('banner').textContent = status.lastSyncedAt
    ? `Fallback Mirror — Last synced from Android: ${when(status.lastSyncedAt)}`
    : 'Fallback Mirror — Not synced yet. Set up Web Sync in the Android app.';
  $('login').hidden = true;
  $('app').hidden = false;
  showLocations(locations);
  showLabels(labels);
  showReport(report);
  await search();
  await showItem();
}

function formatMoney(cents, currency) {
  const code = (currency || 'USD').toUpperCase();
  const amount = cents / 100;
  try {
    return new Intl.NumberFormat(undefined, { style: 'currency', currency: code }).format(amount);
  } catch {
    return `${amount.toFixed(2)} ${code}`;
  }
}

function showReport(report) {
  const body = $('report-body');
  if (!body || !report) return;
  const overview = make('section', { className: 'report-card' },
    make('h3', { textContent: 'Asset Overview' }),
    make('p', { textContent: `${report.totalItems} items · ${report.totalUnits} units · ${report.totalLocations} locations` }),
    make('p', { className: 'muted', textContent: `${report.pricedItems} priced · ${report.unpricedItems} unpriced · ${report.archivedItems} archived` }),
  );
  const valuation = make('section', { className: 'report-card' },
    make('h3', { textContent: 'Valuation by Currency' }),
    ...(report.currencyTotals.length
      ? report.currencyTotals.map((row) => make('p', { textContent: `${row.currency}: ${formatMoney(row.totalValueCents, row.currency)} (${row.itemCount} items)` }))
      : [make('p', { className: 'muted', textContent: 'No priced items yet' })]),
  );
  const topList = make('section', { className: 'report-card' },
    make('h3', { textContent: 'Highest Value Assets' }),
    ...(report.topValuedItems.length
      ? report.topValuedItems.slice(0, 5).map((item) => make('p', {},
        make('a', { href: `#item/${encodeURIComponent(item.itemId)}`, textContent: item.name }),
        make('span', { className: 'muted', textContent: ` — ${formatMoney(item.lineValueCents, item.currency)}` }),
      ))
      : [make('p', { className: 'muted', textContent: 'No priced items yet' })]),
  );
  const locCard = make('section', { className: 'report-card' },
    make('h3', { textContent: 'Locations' }),
    ...(report.locationSummaries.length
      ? report.locationSummaries.slice(0, 5).map((row) => {
        const vals = Object.entries(row.totalsByCurrency).map(([c, v]) => formatMoney(v, c)).join(' · ');
        return make('p', { textContent: `${row.displayPath}: ${row.itemCount} items${vals ? ` (${vals})` : ''}` });
      })
      : [make('p', { className: 'muted', textContent: 'No locations assigned' })]),
  );
  body.replaceChildren(overview, valuation, topList, locCard);
}

function choice(name, id, text, count) {
  const button = make('button', { type: 'button', textContent: text });
  if (count) button.append(make('span', { className: 'muted', textContent: ` ${count}` }));
  button.setAttribute('aria-pressed', String(filters[name] === id));
  button.dataset.id = id;
  button.addEventListener('click', () => {
    filters[name] = id;
    for (const other of $(`${name}s`).querySelectorAll('button')) other.setAttribute('aria-pressed', String(other.dataset.id === id));
    search();
  });
  return button;
}

function showLocations(locations) {
  const known = new Set(locations.map((place) => place.id));
  const children = Map.groupBy(locations, (place) => (known.has(place.parentId) ? place.parentId : null));
  const placed = new Set();
  const level = (parent) => (children.get(parent) ?? []).filter((place) => !placed.has(place.id))
    .sort((a, b) => a.name.localeCompare(b.name)).map((place) => {
      placed.add(place.id);
      const inside = level(place.id);
      return make('li', {}, choice('location', place.id, place.name, place.items), inside.length ? make('ul', {}, ...inside) : null);
    });
  $('locations').replaceChildren(make('li', {}, choice('location', '', 'Anywhere')), ...level(null));
}

function showLabels(labels) {
  const entries = labels.sort((a, b) => a.name.localeCompare(b.name)).map((label) => {
    const button = choice('label', label.id, label.name);
    button.prepend(dot(label.colorHex));
    return make('li', {}, button);
  });
  $('labels').replaceChildren(make('li', {}, choice('label', '', 'Any label')), ...entries);
}

function dot(color) {
  const mark = make('span', { className: 'dot' });
  mark.style.backgroundColor = color; // An invalid color is ignored by the browser.
  return mark;
}

async function search(more = false) {
  const mine = ++round;
  if (!more) shown = 0;
  const query = new URLSearchParams({ ...filters, offset: String(shown) });
  try {
    const { total, items } = await api(`/api/items?${query}`);
    if (mine !== round) return;
    showError($('list-error'), null);
    const entries = items.map((item) => {
      // ponytail: loads the original photo, because the phone does not send thumbnails. Lazy loading limits it to what is seen.
      const photo = make(item.photo ? 'img' : 'span', { className: 'photo', ...(item.photo && { loading: 'lazy', alt: '', src: `/files/${item.photo}` }) });
      photo.addEventListener('error', () => photo.replaceWith(make('span', { className: 'photo' })));
      const link = make('a', { href: `#item/${encodeURIComponent(item.id)}` }, photo,
        make('span', { className: 'name', textContent: item.name }),
        item.quantity === 1 ? null : make('span', { className: 'muted number', textContent: `× ${item.quantity}` }),
        item.archived ? make('span', { className: 'muted', textContent: 'Archived' }) : null,
        item.description ? make('span', { className: 'muted text', textContent: item.description }) : null);
      return make('li', {}, link);
    });
    if (more) $('items').append(...entries); else $('items').replaceChildren(...entries);
    shown += items.length;
    $('count').textContent = total === 0 ? 'No items found' : `${total} ${total === 1 ? 'item' : 'items'}`;
    $('more').hidden = shown >= total;
  } catch (error) {
    if (mine === round) showError($('list-error'), error);
  }
}

function price(item) {
  if (item.purchasePriceCents == null) return null;
  return formatMoney(item.purchasePriceCents, item.currency || 'USD');
}

function media(file) {
  const name = file.title || file.originalFilename;
  if (!file.available) return make('p', { className: 'muted', textContent: `${name}: not uploaded yet` });
  const url = `/files/${file.sha256}`;
  if (file.kind === 'VIDEO') return make('video', { src: url, controls: true, preload: 'metadata', ariaLabel: name });
  const link = make('a', { href: url, target: '_blank', rel: 'noopener' });
  if (file.kind === 'PHOTO') {
    const image = make('img', { src: url, alt: name, loading: 'lazy' });
    // Most browsers cannot decode HEIC. The link still opens or downloads the file.
    image.addEventListener('error', () => { link.textContent = `${name} (this browser cannot show it)`; });
    link.append(image);
  } else link.textContent = name;
  return link;
}

async function showItem() {
  const id = /^#item\/(.+)$/.exec(location.hash)?.[1];
  const dialog = $('item');
  if (!id) return dialog.open && dialog.close();
  $('item-title').textContent = 'Loading…';
  $('item-body').replaceChildren();
  if (!dialog.open) dialog.showModal();
  try {
    const item = await api(`/api/items/${id}`);
    if (location.hash !== `#item/${id}`) return;
    $('item-title').textContent = item.name;
    const facts = [
      ['Location', item.path.join(' › ')], ['Quantity', item.quantity], ['Labels', item.labels.map((label) => label.name).join(', ')],
      ['Description', item.description], ['Manufacturer', item.manufacturer], ['Model', item.modelNumber], ['Serial number', item.serialNumber],
      ['Asset ID', item.assetId], ['Price', price(item)], ['Bought from', item.purchaseFrom], ['Purchased', item.purchaseDate],
      ['Warranty ends', item.warrantyExpiresAt], ...Object.entries(item.customFields ?? {}), ['Notes', item.notes], ['Archived', item.archived ? 'Yes' : ''],
    ].filter(([, value]) => value != null && value !== '');
    const list = make('dl', {}, ...facts.flatMap(([name, value]) => [make('dt', { textContent: name }), make('dd', { textContent: String(value) })]));
    $('item-body').replaceChildren(make('div', { className: 'media' }, ...item.attachments.map(media)), list);
  } catch (error) {
    $('item-title').textContent = 'Item not available';
    $('item-body').replaceChildren(make('p', { className: 'error', textContent: error.message }));
  }
}

$('login-form').addEventListener('submit', async (event) => {
  event.preventDefault();
  const button = event.submitter ?? event.target.querySelector('button');
  button.disabled = true;
  try {
    await api('/login', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ password: $('password').value }) });
    $('password').value = '';
    showError($('login-error'), null);
    await open();
  } catch (error) {
    showError($('login-error'), error);
  } finally {
    button.disabled = false;
  }
});
$('logout').addEventListener('click', async () => {
  await fetch('/logout', { method: 'POST' }).catch(() => null);
  showLogin();
});
let typing;
$('search').addEventListener('input', () => {
  clearTimeout(typing);
  typing = setTimeout(() => { filters.q = $('search').value; search(); }, 200);
});

/** Shows the choice, and keeps the last field on, because a search in no fields finds nothing. */
function showFields() {
  const chosen = filters.fields.split(',');
  for (const box of $('fields').querySelectorAll('input')) {
    box.checked = chosen.includes(box.value);
    box.disabled = box.checked && chosen.length === 1;
  }
  $('fields-reset').hidden = filters.fields === standard;
}
function chooseFields(fields) {
  filters.fields = fields;
  localStorage.setItem(FIELDS_KEY, fields);
  showFields();
  if (filters.q.trim()) search();
}
$('fields').append(...SEARCH_FIELDS.map(([value, text]) => make('label', {}, make('input', { type: 'checkbox', value }), text)));
$('fields').addEventListener('change', () => chooseFields([...$('fields').querySelectorAll('input:checked')].map((box) => box.value).join()));
$('fields-reset').addEventListener('click', () => chooseFields(standard));
const saved = SEARCH_FIELDS.map(([key]) => key).filter((key) => (localStorage.getItem(FIELDS_KEY) ?? '').split(',').includes(key));
if (saved.length) filters.fields = saved.join();
showFields();
$('archived').addEventListener('change', () => { filters.archived = $('archived').value; search(); });
$('more').addEventListener('click', () => search(true));
$('item-close').addEventListener('click', () => $('item').close());
$('item').addEventListener('close', () => {
  $('item-body').replaceChildren(); // Stops a playing video.
  if (location.hash) history.replaceState(null, '', location.pathname);
});
window.addEventListener('hashchange', showItem);
$('filters').open = matchMedia('(min-width: 800px)').matches;
open().catch((error) => { if ($('login').hidden) { showLogin(); showError($('login-error'), error); } });
