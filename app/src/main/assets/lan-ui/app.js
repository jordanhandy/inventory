/* Catalogic LAN Web UI — offline desktop client, XSS-safe DOM rendering */
(function () {
  'use strict';

  const api = window.InventoryApi;
  const PAGE_SIZE = 200;
  const SESSION_ID_KEY = 'inv_session_id';
  const VIEW_MODE_KEY = 'inv_view_mode';
  const ITEMS_SORT_KEY = 'inv_items_sort';
  const ITEMS_GROUP_KEY = 'inv_items_group';
  const THEME_KEY = 'inv_theme';
  const SEARCH_FIELDS_KEY = 'inv_search_fields';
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
  const STANDARD_FIELDS = SEARCH_FIELDS.filter(([, , on]) => on).map(([key]) => key);
  const LABEL_SWATCHES = [
    '#0f6b6e', '#2563eb', '#4f46e5', '#7c3aed', '#db2777',
    '#dc2626', '#d97706', '#ca8a04', '#16a34a', '#475569',
  ];
  const COMMON_CURRENCIES = [
    ['USD', '$', 'US Dollar'],
    ['CAD', 'CA$', 'Canadian Dollar'],
    ['EUR', '€', 'Euro'],
    ['GBP', '£', 'British Pound'],
    ['AUD', 'A$', 'Australian Dollar'],
    ['NZD', 'NZ$', 'New Zealand Dollar'],
    ['CHF', 'CHF', 'Swiss Franc'],
    ['JPY', '¥', 'Japanese Yen'],
    ['CNY', '¥', 'Chinese Yuan'],
    ['HKD', 'HK$', 'Hong Kong Dollar'],
    ['SGD', 'S$', 'Singapore Dollar'],
    ['INR', '₹', 'Indian Rupee'],
    ['KRW', '₩', 'South Korean Won'],
    ['MXN', 'MX$', 'Mexican Peso'],
    ['BRL', 'R$', 'Brazilian Real'],
    ['SEK', 'kr', 'Swedish Krona'],
    ['NOK', 'kr', 'Norwegian Krone'],
    ['DKK', 'kr', 'Danish Krone'],
    ['PLN', 'zł', 'Polish Zloty'],
    ['CZK', 'Kč', 'Czech Koruna'],
    ['ZAR', 'R', 'South African Rand'],
    ['AED', 'AED', 'UAE Dirham'],
    ['ILS', '₪', 'Israeli Shekel'],
    ['TRY', '₺', 'Turkish Lira'],
    ['THB', '฿', 'Thai Baht'],
    ['PHP', '₱', 'Philippine Peso'],
    ['MYR', 'RM', 'Malaysian Ringgit'],
    ['IDR', 'Rp', 'Indonesian Rupiah'],
    ['TWD', 'NT$', 'New Taiwan Dollar'],
    ['SAR', 'SAR', 'Saudi Riyal'],
  ];
  const SVG_NS = document.querySelector('svg')?.namespaceURI || '';

  const ICON_PATHS = {
    box: ['M4 7.5 12 3l8 4.5v9L12 21l-8-4.5v-9Z', 'M4 7.5 12 12l8-4.5', 'M12 12v9'],
    folder: ['M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7Z'],
    chevronRight: ['m9 18 6-6-6-6'],
    chevronDown: ['m6 9 6 6 6-6'],
    edit: ['M12 20h9', 'M16.5 3.5a2.12 2.12 0 0 1 3 3L7 19l-4 1 1-4 12.5-12.5Z'],
    trash: ['M3 6h18', 'M8 6V4h8v2', 'M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6'],
    plus: ['M12 5v14', 'M5 12h14'],
    video: ['M23 7l-7 5 7 5V7Z', 'M1 5h15a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H1V5Z'],
    file: ['M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8Z', 'M14 2v6h6'],
    pdf: ['M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8Z', 'M14 2v6h6', 'M9 15h6'],
    download: ['M12 3v12', 'm7 10 5 5 5-5', 'M5 21h14'],
    star: ['m12 2 3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2Z'],
    x: ['M18 6 6 18', 'M6 6l12 12'],
  };

  const state = {
    authenticated: false,
    currentSessionId: readStorage(sessionStorage, SESSION_ID_KEY),
    activeView: 'home',
    defaultCurrency: 'USD',
    viewMode: readStorage(localStorage, VIEW_MODE_KEY) === 'grid' ? 'grid' : 'table',
    itemsSort: readStorage(localStorage, ITEMS_SORT_KEY) || 'name_asc',
    itemsGroup: readStorage(localStorage, ITEMS_GROUP_KEY) || 'none',
    searchFields: savedSearchFields(),
    previewItemId: null,
    expandedLocIds: new Set(),
    expandedManagerLocIds: new Set(),

    locations: [],
    labels: [],
    items: [],
    itemsOffset: 0,
    hasMoreItems: false,
    itemsRequestSeq: 0,
    selectedItemIds: new Set(),

    filters: {
      q: '',
      locationId: '',
      labelId: '',
      includeArchived: false,
    },

    editingItem: null,
    editingItemLabelIds: new Set(),
    queuedFiles: [],
    viewerAttachments: [],
    viewerIndex: 0,

    editingLocationId: null,
    editingLabelId: null,

    importPreview: null,
    importFilename: '',
    lockoutTimer: null,
    lockoutUntil: 0,
    searchTimer: null,
    dragDepth: 0,
  };

  // ==================== SAFE DOM HELPERS ====================

  function $(id) {
    return document.getElementById(id);
  }

  function readStorage(store, key) {
    try { return store.getItem(key) || ''; } catch (_) { return ''; }
  }

  function writeStorage(store, key, value) {
    try {
      if (value) store.setItem(key, value);
      else store.removeItem(key);
    } catch (_) {
      // Ignore storage errors in private browsing.
    }
  }

  function clear(el) {
    while (el.firstChild) el.removeChild(el.firstChild);
  }

  function safeUrl(raw) {
    if (typeof raw !== 'string') return '';
    if (raw.startsWith('/api/')) return raw;
    return '';
  }

  function safeColorHex(raw) {
    if (typeof raw === 'string' && /^#[0-9a-fA-F]{3,8}$/.test(raw.trim())) {
      return raw.trim();
    }
    return '#607D8B';
  }

  function contrastTextForHex(hex) {
    const clean = safeColorHex(hex).slice(1);
    let r, g, b;
    if (clean.length === 3 || clean.length === 4) {
      r = parseInt(clean[0] + clean[0], 16);
      g = parseInt(clean[1] + clean[1], 16);
      b = parseInt(clean[2] + clean[2], 16);
    } else {
      r = parseInt(clean.slice(0, 2), 16);
      g = parseInt(clean.slice(2, 4), 16);
      b = parseInt(clean.slice(4, 6), 16);
    }
    const luminance = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
    return luminance > 0.6 ? '#111827' : '#ffffff';
  }

  function h(tag, attrs, ...children) {
    const el = document.createElement(tag);
    if (attrs) {
      Object.entries(attrs).forEach(([k, v]) => {
        if (v === undefined || v === null || v === false) return;
        if (k === 'className') {
          el.className = v;
        } else if (k === 'textContent') {
          el.textContent = String(v);
        } else if (k === 'dataset' && typeof v === 'object') {
          Object.entries(v).forEach(([dk, dv]) => { el.dataset[dk] = String(dv); });
        } else if (k === 'style' && typeof v === 'object') {
          Object.entries(v).forEach(([sk, sv]) => { el.style[sk] = String(sv); });
        } else if (k.startsWith('on') && typeof v === 'function') {
          el.addEventListener(k.slice(2).toLowerCase(), v);
        } else if (v === true) {
          el.setAttribute(k, '');
        } else {
          el.setAttribute(k, String(v));
        }
      });
    }
    appendChildren(el, children);
    return el;
  }

  function appendChildren(parent, children) {
    for (const child of children) {
      if (child === null || child === undefined || child === false) continue;
      if (Array.isArray(child)) {
        appendChildren(parent, child);
      } else if (child instanceof Node) {
        parent.appendChild(child);
      } else {
        parent.appendChild(document.createTextNode(String(child)));
      }
    }
  }

  function icon(name, extraClass = '') {
    const paths = ICON_PATHS[name] || ICON_PATHS.box;
    if (!SVG_NS) return document.createTextNode('');
    const svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('viewBox', '0 0 24 24');
    svg.setAttribute('aria-hidden', 'true');
    svg.setAttribute('class', extraClass ? 'icon ' + extraClass : 'icon');
    for (const d of paths) {
      const p = document.createElementNS(SVG_NS, 'path');
      p.setAttribute('d', d);
      svg.appendChild(p);
    }
    return svg;
  }

  function showAlert(el, message) {
    if (!message) {
      el.hidden = true;
      clear(el);
      return;
    }
    el.hidden = false;
    el.textContent = message;
  }

  function announce(message) {
    const region = $('live-status');
    region.textContent = '';
    window.setTimeout(() => { region.textContent = message; }, 20);
  }

  function toast(message, kind = 'info') {
    const region = $('toast-region');
    const cls = kind === 'success' ? 'toast toast-success' : kind === 'error' ? 'toast toast-error' : 'toast';
    const node = h('div', { className: cls, role: kind === 'error' ? 'alert' : 'status' }, message);
    region.appendChild(node);
    window.setTimeout(() => {
      node.remove();
    }, kind === 'error' ? 5000 : 3000);
  }

  function formatBytes(bytes) {
    const n = Number(bytes) || 0;
    if (n < 1024) return n + ' B';
    const units = ['KB', 'MB', 'GB', 'TB'];
    let val = n / 1024;
    let idx = 0;
    while (val >= 1024 && idx < units.length - 1) {
      val /= 1024;
      idx += 1;
    }
    return (val >= 10 ? val.toFixed(1) : val.toFixed(2)) + ' ' + units[idx];
  }

  function formatPrice(cents, currency) {
    if (cents === null || cents === undefined) return '—';
    const amount = Number(cents) / 100;
    const code = (currency || 'USD').toUpperCase();
    try {
      return new Intl.NumberFormat(undefined, { style: 'currency', currency: code }).format(amount);
    } catch (_) {
      return amount.toFixed(2) + ' ' + code;
    }
  }

  function formatTimestamp(ms) {
    if (!ms) return '—';
    try {
      return new Intl.DateTimeFormat(undefined, {
        dateStyle: 'medium',
        timeStyle: 'short',
      }).format(new Date(ms));
    } catch (_) {
      return new Date(ms).toLocaleString();
    }
  }

  function makeLabelBadge(label) {
    const bg = safeColorHex(label.colorHex);
    const fg = contrastTextForHex(bg);
    return h('span', {
      className: 'label-badge',
      style: { backgroundColor: bg, color: fg },
    }, label.name);
  }

  function confirmAction({ title, message, confirmLabel = 'Confirm' }) {
    const dialog = $('confirm-dialog');
    $('confirm-title').textContent = title;
    $('confirm-message').textContent = message;
    $('confirm-accept-btn').textContent = confirmLabel;
    return new Promise((resolve) => {
      const onClose = () => {
        dialog.removeEventListener('close', onClose);
        const accepted = dialog.returnValue === 'confirm';
        dialog.returnValue = '';
        resolve(accepted);
      };
      dialog.addEventListener('close', onClose);
      dialog.showModal();
    });
  }

  function closeAllDialogs() {
    for (const d of document.querySelectorAll('dialog[open]')) {
      d.close();
    }
  }

  // ==================== LOCATION TREE HELPERS ====================

  function buildLocationTree(locations) {
    const byId = new Map();
    const children = new Map();
    for (const loc of locations) {
      byId.set(loc.id, loc);
      children.set(loc.id, []);
    }
    const roots = [];
    for (const loc of locations) {
      if (loc.parentId && byId.has(loc.parentId)) {
        children.get(loc.parentId).push(loc);
      } else {
        roots.push(loc);
      }
    }
    const byName = (a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
    roots.sort(byName);
    for (const list of children.values()) list.sort(byName);
    return { roots, children, byId };
  }

  function flattenLocationsWithDepth(locations, excludeIds = new Set()) {
    const { roots, children } = buildLocationTree(locations);
    const out = [];
    function walk(node, depth, path) {
      if (excludeIds.has(node.id)) return;
      const fullPath = path ? path + ' / ' + node.name : node.name;
      out.push({ loc: node, depth, fullPath });
      for (const child of children.get(node.id) || []) {
        walk(child, depth + 1, fullPath);
      }
    }
    for (const r of roots) walk(r, 0, '');
    return out;
  }

  function collectDescendantIds(locationId) {
    const { children } = buildLocationTree(state.locations);
    const excluded = new Set([locationId]);
    const stack = [locationId];
    while (stack.length > 0) {
      const id = stack.pop();
      for (const child of children.get(id) || []) {
        if (!excluded.has(child.id)) {
          excluded.add(child.id);
          stack.push(child.id);
        }
      }
    }
    return excluded;
  }

  function populateCurrencySelect(selectEl, selectedCode) {
    if (!selectEl) return;
    const code = (selectedCode || state.defaultCurrency || 'USD').toUpperCase();
    clear(selectEl);
    const known = new Set(COMMON_CURRENCIES.map(([c]) => c));
    if (/^[A-Z]{3}$/.test(code) && !known.has(code)) {
      selectEl.appendChild(h('option', { value: code }, code));
    }
    for (const [c, sym, name] of COMMON_CURRENCIES) {
      selectEl.appendChild(h('option', { value: c }, `${c} (${sym}) — ${name}`));
    }
    selectEl.value = code;
  }

  function formatMoney(cents, currency, wholeUnits = false) {
    const code = (currency || state.defaultCurrency || 'USD').toUpperCase();
    const amount = cents / 100;
    const digits = wholeUnits ? { minimumFractionDigits: 0, maximumFractionDigits: 0 } : {};
    try {
      return new Intl.NumberFormat(undefined, { style: 'currency', currency: code, ...digits }).format(amount);
    } catch {
      return amount.toFixed(wholeUnits ? 0 : 2) + ' ' + code;
    }
  }

  function populateLocationSelect(selectEl, { includeNone = true, noneLabel = 'No location', excludeIds = new Set(), selectedId = '' } = {}) {
    const flat = flattenLocationsWithDepth(state.locations, excludeIds);

    const renderOptions = (query) => {
      const currentVal = selectEl.value || selectedId || '';
      const q = (query || '').trim().toLowerCase();
      const terms = q ? q.split(/\s+/).filter(Boolean) : [];
      clear(selectEl);
      if (includeNone) {
        selectEl.appendChild(h('option', { value: '' }, noneLabel));
      }
      let matched = 0;
      for (const { loc, fullPath } of flat) {
        const hay = fullPath.toLowerCase();
        if (terms.length > 0 && !terms.every((t) => hay.includes(t)) && loc.id !== currentVal) continue;
        const opt = h('option', { value: loc.id, title: fullPath }, fullPath);
        if (loc.id === currentVal) opt.selected = true;
        selectEl.appendChild(opt);
        matched++;
      }
      if (terms.length > 0 && matched === 0) {
        const emptyOpt = h('option', { value: '', disabled: true }, 'No matching locations');
        selectEl.appendChild(emptyOpt);
      }
      if (!currentVal && includeNone) selectEl.value = '';
    };

    // Attach a reusable searchable combobox filter input directly before the select once.
    if (!selectEl._locFilterInput && selectEl.parentElement) {
      const searchInput = h('input', {
        type: 'search',
        className: 'loc-combo-search',
        placeholder: 'Search locations…',
        'aria-label': 'Filter locations',
      });
      selectEl.parentElement.insertBefore(searchInput, selectEl);
      selectEl._locFilterInput = searchInput;
      searchInput.addEventListener('input', () => {
        if (selectEl._renderLocOptions) selectEl._renderLocOptions(searchInput.value);
      });
    }
    selectEl._renderLocOptions = renderOptions;
    if (selectEl._locFilterInput) selectEl._locFilterInput.value = '';
    renderOptions('');
    selectEl.value = selectedId || '';
  }

  // ==================== AUTH & NAVIGATION ====================

  function showPairScreen(message = '') {
    closeAllDialogs();
    clearAsk();
    state.authenticated = false;
    state.currentSessionId = '';
    writeStorage(sessionStorage, SESSION_ID_KEY, '');
    $('view-loading').hidden = true;
    $('app-shell').hidden = true;
    $('view-pair').hidden = false;
    document.title = 'Pair Device — Catalogic LAN';
    showAlert($('pair-error'), message);
    $('pair-pin').focus();
  }

  function showAppShell() {
    $('view-loading').hidden = true;
    $('view-pair').hidden = true;
    $('app-shell').hidden = false;
    state.authenticated = true;
    switchView(state.activeView || 'home', { loadData: false });
  }

  function stopLockoutTimer() {
    if (state.lockoutTimer) {
      window.clearInterval(state.lockoutTimer);
      state.lockoutTimer = null;
    }
  }

  function startLockoutCountdown(seconds) {
    stopLockoutTimer();
    const secs = Math.max(1, Number(seconds) || 60);
    state.lockoutUntil = Date.now() + secs * 1000;
    const box = $('pair-lockout');
    const text = $('pair-lockout-text');
    const submitBtn = $('pair-submit');
    box.hidden = false;
    submitBtn.disabled = true;

    const tick = () => {
      const remaining = Math.ceil((state.lockoutUntil - Date.now()) / 1000);
      if (remaining <= 0) {
        stopLockoutTimer();
        box.hidden = true;
        submitBtn.disabled = false;
        return;
      }
      const mins = Math.floor(remaining / 60);
      const remSecs = String(remaining % 60).padStart(2, '0');
      text.textContent = 'Too many failed attempts. Try again in ' + mins + ':' + remSecs + '.';
    };
    tick();
    state.lockoutTimer = window.setInterval(tick, 1000);
  }

  /** An empty choice follows the system. */
  function applyTheme(choice) {
    const theme = ['light', 'dark'].includes(choice) ? choice : '';
    document.documentElement.style.colorScheme = theme;
    $('theme-select').value = theme;
  }
  applyTheme(readStorage(localStorage, THEME_KEY));
  $('theme-select').addEventListener('change', (event) => {
    writeStorage(localStorage, THEME_KEY, event.target.value);
    applyTheme(event.target.value);
  });

  function switchView(viewName, { loadData = true } = {}) {
    const valid = ['home', 'items', 'locations', 'labels', 'ask', 'import', 'backups', 'sessions'];
    const next = valid.includes(viewName) ? viewName : 'home';
    state.activeView = next;

    const titleMap = {
      home: 'Home',
      items: 'Items',
      locations: 'Locations',
      labels: 'Labels',
      ask: 'Ask AI',
      import: 'Homebox Import & Export',
      backups: 'Backups',
      sessions: 'Storage & Sessions',
    };
    document.title = titleMap[next] + ' — Catalogic LAN';

    for (const name of valid) {
      $('view-' + name).hidden = name !== next;
    }
    for (const btn of document.querySelectorAll('#primary-nav .nav-tab')) {
      const active = btn.dataset.view === next;
      btn.classList.toggle('is-active', active);
      if (active) btn.setAttribute('aria-current', 'page');
      else btn.removeAttribute('aria-current');
    }

    $('nav-menu').classList.remove('is-open');
    $('mobile-nav-btn').setAttribute('aria-expanded', 'false');

    if (loadData) {
      if (next === 'home') refreshHomeReport();
      else if (next === 'items') refreshItems();
      else if (next === 'locations') refreshLocations();
      else if (next === 'labels') refreshLabels();
      else if (next === 'ask') refreshAsk();
      else if (next === 'backups') refreshBackups();
      else if (next === 'sessions') refreshSessionsAndStats();
    }
  }

  async function refreshHomeReport() {
    showAlert($('home-error'), '');
    try {
      const all = [];
      let offset = 0;
      while (offset < 5000) {
        const res = await api.listItems({ limit: 500, offset });
        const page = res?.items || [];
        all.push(...page);
        if (page.length < 500) break;
        offset += page.length;
      }
      renderHomeReport(all);
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('home-error'), err?.message || 'Failed to load inventory report.');
    }
  }

  function renderHomeReport(allItems) {
    const root = $('home-report-root');
    if (!root) return;
    clear(root);

    const locById = new Map(state.locations.map((l) => [l.id, l]));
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

    const active = allItems.filter((it) => !it.archived);
    const archivedCount = allItems.length - active.length;
    let totalUnits = 0;
    let pricedCount = 0;
    let unpricedCount = 0;
    const currencyMap = new Map();
    const tiers = [
      { label: 'Unpriced', count: 0 },
      { label: 'Under 100', count: 0 },
      { label: '100 – 499', count: 0 },
      { label: '500 – 999', count: 0 },
      { label: '1,000+', count: 0 },
    ];
    const topCandidates = [];
    const locAcc = new Map();
    const creditLoc = (key, qty, currency, lineValue) => {
      let entry = locAcc.get(key);
      if (!entry) {
        entry = { itemCount: 0, unitCount: 0, totals: {} };
        locAcc.set(key, entry);
      }
      entry.itemCount++;
      entry.unitCount += qty;
      if (lineValue != null) entry.totals[currency] = (entry.totals[currency] || 0) + lineValue;
    };

    for (const item of active) {
      const qty = Math.max(0, Number(item.quantity ?? 1));
      const mult = Math.max(1, qty);
      totalUnits += qty;
      const price = item.purchasePriceCents;
      const currency = (item.currency || state.defaultCurrency || 'USD').toUpperCase();
      const lineValue = price != null ? price * mult : null;

      if (price != null) {
        pricedCount++;
        const cur = currencyMap.get(currency) || { currency, total: 0, items: 0, units: 0 };
        cur.total += lineValue;
        cur.items++;
        cur.units += qty;
        currencyMap.set(currency, cur);
        if (price < 10000) tiers[1].count++;
        else if (price < 50000) tiers[2].count++;
        else if (price < 100000) tiers[3].count++;
        else tiers[4].count++;
        topCandidates.push({
          item,
          lineValue,
          currency,
          locationPath: item.locationId && locById.has(item.locationId) ? pathOf(item.locationId) : '',
        });
      } else {
        unpricedCount++;
        tiers[0].count++;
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

    const byValue = (a, b) => b.lineValue - a.lineValue;
    const card = (title, ...content) => h('section', { className: 'card-surface section-card' }, h('h2', {}, title), ...content);
    const bars = (rows) => {
      const most = Math.max(1, ...rows.map((row) => row.size));
      return h('ul', { className: 'home-list' }, rows.map((row) => h('li', {},
        h('div', { className: 'home-row' }, h('span', {}, row.label), h('strong', { className: 'tabular' }, row.text)),
        h('div', { className: 'bar', 'aria-hidden': 'true' }, h('div', { style: { width: (row.size / most) * 100 + '%' } })),
      )));
    };

    // 1. Value per currency, items, locations. Amounts in different currencies are never added.
    const currencies = [...currencyMap.values()].sort((a, b) => {
      if (a.currency === state.defaultCurrency) return -1;
      if (b.currency === state.defaultCurrency) return 1;
      return b.total - a.total;
    });
    if (!currencies.length) currencies.push({ currency: state.defaultCurrency, total: 0, items: 0, units: 0 });
    const figure = (value, label, detail) => h('div', { className: 'figure-card' },
      h('dt', {}, label, detail ? h('span', {}, detail) : null),
      h('dd', { className: 'tabular' }, value),
    );
    root.appendChild(h('dl', { className: 'figure-cards' },
      currencies.map((c) => figure(formatMoney(c.total, c.currency, true), 'Value, ' + c.currency, `${c.items} items · ${c.units} units`)),
      figure(String(active.length), 'Items'),
      figure(String(state.locations.length), 'Locations'),
    ));

    // 2. Bars and highest value
    const topLevel = state.locations
      .filter((loc) => !locById.has(loc.parentId))
      .map((loc) => ({ label: loc.name, size: locAcc.get(loc.id)?.totals[state.defaultCurrency] || 0 }))
      .filter((row) => row.size > 0)
      .sort((a, b) => b.size - a.size)
      .map((row) => ({ ...row, text: formatMoney(row.size, state.defaultCurrency, true) }));
    const topItems = topCandidates.sort(byValue).slice(0, 8);
    root.appendChild(h('div', { className: 'home-grid' },
      card(`Value by location (${state.defaultCurrency})`, topLevel.length
        ? bars(topLevel)
        : h('p', { className: 'meta-text' }, `No priced items in ${state.defaultCurrency}.`)),
      card('Items by price', bars(tiers.map((t) => ({ label: t.label, size: t.count, text: String(t.count) })))),
      card('Highest value', topItems.length
        ? h('ul', { className: 'home-list is-lined' }, topItems.map(({ item, lineValue, currency, locationPath }) => {
          const btn = h('button', { type: 'button', className: 'link-btn' },
            h('strong', {}, item.name),
            locationPath ? h('span', { className: 'meta-text' }, locationPath) : null,
          );
          btn.addEventListener('click', () => openItemDrawer(item.id));
          return h('li', { className: 'home-row' }, btn, h('strong', { className: 'tabular' }, formatMoney(lineValue, currency)));
        }))
        : h('p', { className: 'meta-text' }, 'No priced items yet.')),
    ));

    // 3. The remaining figures and every location
    const tile = (label, value) => h('div', { className: 'stat-tile' }, h('dt', {}, label), h('dd', { className: 'tabular' }, String(value)));
    root.appendChild(card('More figures', h('dl', { className: 'stat-grid' },
      tile('Units', totalUnits), tile('Priced', pricedCount), tile('Unpriced', unpricedCount), tile('Archived', archivedCount),
    )));

    const locRows = [];
    for (const loc of state.locations) {
      const acc = locAcc.get(loc.id);
      if (!acc) continue;
      locRows.push({ id: loc.id, path: pathOf(loc.id), ...acc });
    }
    if (locAcc.has(null)) locRows.push({ id: null, path: 'Unassigned', ...locAcc.get(null) });
    locRows.sort((a, b) => {
      if ((a.id == null) !== (b.id == null)) return a.id == null ? 1 : -1;
      const sumA = Object.values(a.totals).reduce((s, n) => s + n, 0);
      const sumB = Object.values(b.totals).reduce((s, n) => s + n, 0);
      return sumB - sumA || b.itemCount - a.itemCount || a.path.localeCompare(b.path);
    });
    root.appendChild(card('Items and value by location', locRows.length
      ? h('ul', { className: 'home-list is-lined' }, locRows.map((row) => {
        const vals = Object.entries(row.totals).map(([c, v]) => formatMoney(v, c, true)).join(' · ');
        const text = [h('strong', {}, row.path), h('span', { className: 'meta-text' }, `${row.itemCount} items · ${row.unitCount} units`)];
        return h('li', { className: 'home-row' },
          row.id
            ? h('button', {
              type: 'button',
              className: 'link-btn',
              onClick: () => {
                setFilters({ locationId: row.id });
                switchView('items');
              },
            }, text)
            : h('span', { className: 'link-btn' }, text),
          vals ? h('strong', { className: 'tabular' }, vals) : h('span', { className: 'meta-text' }, '—'),
        );
      }))
      : h('p', { className: 'meta-text' }, 'No locations assigned yet.')));
  }

  async function bootstrap() {
    try {
      await api.getStats({ skipAuthRedirect: true });
      showAppShell();
      await loadReferenceData();
      await refreshItems();
    } catch (err) {
      if (err && err.status === 401) {
        showPairScreen('');
      } else {
        showPairScreen(err?.message || 'Unable to reach server');
      }
    }
  }

  async function loadReferenceData() {
    const [locRes, lblRes, currRes] = await Promise.all([
      api.listLocations(),
      api.listLabels(),
      api.getCurrencySettings().catch(() => ({ defaultCurrency: 'USD' })),
    ]);
    state.locations = locRes?.locations || [];
    state.labels = lblRes?.labels || [];
    state.defaultCurrency = (currRes?.defaultCurrency || 'USD').toUpperCase();
    populateCurrencySelect($('settings-default-currency'), state.defaultCurrency);
    renderLocationSidebar();
    renderLabelFilterBar();
    renderBulkSelects();
    renderLocationsManager();
    renderLabelsManager();
  }

  // ==================== ITEMS WORKSPACE ====================

  /** Loads the list again. On Home it loads the report, which shows the same items. */
  async function refreshItems({ append = false } = {}) {
    if (state.activeView === 'home') return refreshHomeReport();
    const reqSeq = ++state.itemsRequestSeq;
    const offset = append ? state.itemsOffset : 0;
    showAlert($('items-error'), '');

    try {
      const res = await api.listItems({
        q: state.filters.q.trim() || undefined,
        fields: state.filters.q.trim() ? state.searchFields.join() : undefined,
        locationId: state.filters.locationId || undefined,
        labelId: state.filters.labelId || undefined,
        archived: state.filters.includeArchived ? undefined : 'false',
        limit: PAGE_SIZE,
        offset,
      });
      if (reqSeq !== state.itemsRequestSeq) return;
      const incoming = res?.items || [];
      if (append) {
        state.items = state.items.concat(incoming);
      } else {
        state.items = incoming;
        const visibleIds = new Set(incoming.map((it) => it.id));
        for (const id of Array.from(state.selectedItemIds)) {
          if (!visibleIds.has(id)) state.selectedItemIds.delete(id);
        }
      }
      state.itemsOffset = offset + incoming.length;
      state.hasMoreItems = incoming.length === PAGE_SIZE;
      renderItems();
    } catch (err) {
      if (reqSeq !== state.itemsRequestSeq || err?.status === 401) return;
      showAlert($('items-error'), err?.message || 'Failed to load items.');
    }
  }

  function savedSearchFields() {
    const saved = (readStorage(localStorage, SEARCH_FIELDS_KEY) || '').split(',');
    const known = SEARCH_FIELDS.map(([key]) => key).filter((key) => saved.includes(key));
    return known.length ? known : STANDARD_FIELDS;
  }

  /** Keeps the last field on, because a search in no fields finds nothing. */
  function renderSearchFields() {
    const box = $('search-fields-list');
    clear(box);
    for (const [key, label] of SEARCH_FIELDS) {
      const checked = state.searchFields.includes(key);
      const input = h('input', { type: 'checkbox', value: key, checked, disabled: checked && state.searchFields.length === 1 });
      box.appendChild(h('label', { className: 'search-field-option' }, input, label));
    }
    const isStandard = state.searchFields.join() === STANDARD_FIELDS.join();
    $('search-fields').classList.toggle('is-custom', !isStandard);
    $('search-fields-reset').disabled = isStandard;
  }

  function chooseSearchFields(fields) {
    state.searchFields = fields;
    writeStorage(localStorage, SEARCH_FIELDS_KEY, fields.join());
    renderSearchFields();
    if (state.filters.q.trim()) refreshItems();
  }

  function hasActiveFilters() {
    return Boolean(
      state.filters.q.trim() ||
      state.filters.locationId ||
      state.filters.labelId ||
      state.filters.includeArchived,
    );
  }

  /** Sets the given filters, clears the others and updates every control. */
  function setFilters(filters = {}) {
    state.filters = { q: '', locationId: '', labelId: '', includeArchived: false, ...filters };
    $('items-search').value = state.filters.q;
    $('items-archived-toggle').checked = state.filters.includeArchived;
    renderLocationSidebar();
    renderLabelFilterBar();
  }

  function isPhoto(att) {
    return att?.kind === 'PHOTO';
  }

  function isPdf(att) {
    return att?.kind === 'DOCUMENT' && (
      (att.mimeType || '').split(';')[0].trim().toLowerCase() === 'application/pdf' ||
      (att.originalFilename || '').toLowerCase().endsWith('.pdf')
    );
  }

  function primaryImageOf(item) {
    const atts = item.attachments || [];
    return atts.find((a) => a.isPrimary && isPhoto(a))
      || atts.find((a) => isPhoto(a))
      || null;
  }

  function formatIsoDate(value) {
    if (!value) return '';
    const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(String(value).trim());
    if (!m) return String(value);
    const y = Number(m[1]), mo = Number(m[2]), d = Number(m[3]);
    const dt = new Date(Date.UTC(y, mo - 1, d));
    if (dt.getUTCFullYear() !== y || dt.getUTCMonth() !== mo - 1 || dt.getUTCDate() !== d) {
      return String(value);
    }
    try {
      return new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeZone: 'UTC' }).format(dt);
    } catch (_) {
      return String(value);
    }
  }

  function locationFullPath(locationId) {
    if (!locationId) return '';
    const byId = new Map(state.locations.map((l) => [l.id, l]));
    const parts = [];
    const seen = new Set();
    let cur = byId.get(locationId);
    while (cur && !seen.has(cur.id)) {
      seen.add(cur.id);
      parts.push(cur.name);
      cur = cur.parentId ? byId.get(cur.parentId) : null;
    }
    return parts.reverse().join(' › ');
  }

  function renderLocationSidebar() {
    const container = $('location-filter-tree');
    const menu = $('location-filter-menu');
    const summary = $('location-filter-summary');
    const activeLoc = state.locations.find((l) => l.id === state.filters.locationId);
    summary.textContent = (activeLoc ? activeLoc.name : 'All locations') + ' ▾';
    menu.classList.toggle('is-active', Boolean(activeLoc));
    clear(container);

    const allBtn = h('button', {
      type: 'button',
      className: 'tree-filter-btn' + (state.filters.locationId === '' ? ' is-active' : ''),
      onClick: () => {
        state.filters.locationId = '';
        menu.open = false;
        renderLocationSidebar();
        refreshItems();
      },
    },
      icon('box'),
      h('span', { className: 'tree-filter-name' }, 'All locations'),
    );
    container.appendChild(allBtn);

    const { roots, children } = buildLocationTree(state.locations);

    function renderNode(loc, depth) {
      const kids = children.get(loc.id) || [];
      const hasKids = kids.length > 0;
      const expanded = state.expandedLocIds.has(loc.id);

      const row = h('div', {
        className: 'tree-node-row',
        style: { paddingLeft: (depth * 14) + 'px' },
      });

      if (hasKids) {
        row.appendChild(h('button', {
          type: 'button',
          className: 'tree-disclosure',
          'aria-label': (expanded ? 'Collapse ' : 'Expand ') + loc.name,
          'aria-expanded': expanded ? 'true' : 'false',
          onClick: () => {
            if (expanded) state.expandedLocIds.delete(loc.id);
            else state.expandedLocIds.add(loc.id);
            renderLocationSidebar();
          },
        }, icon(expanded ? 'chevronDown' : 'chevronRight')));
      } else {
        row.appendChild(h('span', { className: 'tree-disclosure-spacer', 'aria-hidden': 'true' }));
      }

      row.appendChild(h('button', {
        type: 'button',
        className: 'tree-filter-btn' + (state.filters.locationId === loc.id ? ' is-active' : ''),
        onClick: () => {
          state.filters.locationId = loc.id;
          menu.open = false;
          renderLocationSidebar();
          refreshItems();
        },
      },
        icon('folder'),
        h('span', { className: 'tree-filter-name' }, loc.name),
        h('span', { className: 'tree-filter-count' }, String(loc.itemCount || 0)),
      ));
      container.appendChild(row);

      if (hasKids && expanded) {
        for (const kid of kids) renderNode(kid, depth + 1);
      }
    }

    for (const r of roots) renderNode(r, 0);
  }

  function renderLabelFilterBar() {
    const bar = $('label-filter-bar');
    const menu = $('label-filter-menu');
    const summary = $('label-filter-summary');
    const activeLabel = state.labels.find((l) => l.id === state.filters.labelId);
    summary.textContent = (activeLabel ? activeLabel.name : 'Labels') + ' ▾';
    menu.classList.toggle('is-active', Boolean(activeLabel));
    clear(bar);
    if (state.labels.length === 0) {
      menu.hidden = true;
      return;
    }
    menu.hidden = false;
    for (const label of state.labels) {
      const active = state.filters.labelId === label.id;
      bar.appendChild(h('button', {
        type: 'button',
        className: 'filter-chip' + (active ? ' is-active' : ''),
        'aria-pressed': active ? 'true' : 'false',
        onClick: () => {
          state.filters.labelId = active ? '' : label.id;
          menu.open = false;
          renderLabelFilterBar();
          refreshItems();
        },
      },
        h('span', { className: 'color-dot', style: { backgroundColor: safeColorHex(label.colorHex) } }),
        label.name,
      ));
    }
  }

  function renderBulkSelects() {
    populateLocationSelect($('bulk-location-select'), { includeNone: true, noneLabel: 'No location' });
    const lblSelect = $('bulk-label-select');
    clear(lblSelect);
    if (state.labels.length === 0) {
      lblSelect.appendChild(h('option', { value: '' }, 'No labels'));
    } else {
      for (const lbl of state.labels) {
        lblSelect.appendChild(h('option', { value: lbl.id }, lbl.name));
      }
    }
  }

  function updateBulkBar() {
    const count = state.selectedItemIds.size;
    const bar = $('bulk-action-bar');
    bar.hidden = count === 0;
    $('bulk-selected-count').textContent = count + ' selected';

    const selectAll = $('select-all-items');
    if (state.items.length === 0) {
      selectAll.checked = false;
      selectAll.indeterminate = false;
    } else if (count === state.items.length) {
      selectAll.checked = true;
      selectAll.indeterminate = false;
    } else if (count > 0) {
      selectAll.checked = false;
      selectAll.indeterminate = true;
    } else {
      selectAll.checked = false;
      selectAll.indeterminate = false;
    }
  }

  function buildThumbNode(item, className) {
    const imgAtt = primaryImageOf(item);
    if (!imgAtt) {
      return h('div', { className: className === 'item-thumb' ? 'thumb-placeholder' : '' }, icon('box'));
    }
    const thumbSrc = safeUrl(imgAtt.thumbUrl);
    const contentSrc = safeUrl(imgAtt.contentUrl);
    const img = h('img', {
      className: className || undefined,
      src: thumbSrc || contentSrc,
      alt: imgAtt.title || item.name,
      loading: 'lazy',
    });
    if (thumbSrc && contentSrc && thumbSrc !== contentSrc) {
      img.addEventListener('error', () => {
        if (img.dataset.fallbackApplied) return;
        img.dataset.fallbackApplied = '1';
        img.src = contentSrc;
      });
    }
    return img;
  }

  function openItemFromList(itemId) {
    if (window.matchMedia('(max-width: 899px)').matches) {
      openItemDrawer(itemId);
      return;
    }
    state.previewItemId = itemId;
    renderItems();
  }

  function renderItemPanel() {
    const panel = $('item-panel');
    const item = state.previewItemId
      ? state.items.find((i) => i.id === state.previewItemId) || null
      : null;
    if (!item) {
      state.previewItemId = null;
      clear(panel);
      panel.hidden = true;
      return;
    }
    panel.hidden = false;
    clear(panel);

    const locPath = locationFullPath(item.locationId) || item.location?.name || '';
    const purchased = formatIsoDate(item.purchaseDate);
    const warranty = formatIsoDate(item.warrantyExpiresAt);

    panel.appendChild(h('div', { className: 'item-panel-header' },
      h('h2', { className: 'item-panel-title' }, item.name),
      h('button', {
        type: 'button',
        className: 'btn btn-icon btn-xs',
        'aria-label': 'Close item details',
        onClick: () => {
          state.previewItemId = null;
          renderItems();
        },
      }, icon('x')),
    ));

    if (primaryImageOf(item)) {
      panel.appendChild(h('div', { className: 'item-panel-media' }, buildThumbNode(item, 'item-panel-photo')));
    }

    if (item.assetId) {
      panel.appendChild(h('div', {}, h('span', { className: 'asset-tag' }, item.assetId)));
    }

    if (locPath) {
      panel.appendChild(h('div', { className: 'item-panel-location' },
        h('div', { className: 'item-panel-location-label' }, 'Location'),
        h('div', { className: 'item-panel-location-path' }, locPath),
      ));
    }

    const rows = [
      ['Serial', item.serialNumber],
      ['Purchased', purchased],
      ['Warranty until', warranty],
    ].filter(([, val]) => Boolean(val));
    for (const [label, value] of rows) {
      panel.appendChild(h('div', { className: 'item-panel-row' },
        h('span', { className: 'item-panel-key' }, label),
        h('span', { className: 'item-panel-val' }, value),
      ));
    }

    panel.appendChild(h('button', {
      type: 'button',
      className: 'btn btn-secondary item-panel-edit',
      onClick: () => openItemDrawer(item.id),
    }, 'Edit item'));
  }

  function renderItems() {
    const count = state.items.length;
    $('items-count-badge').textContent = state.hasMoreItems ? count + '+' : String(count);
    $('clear-filters-btn').hidden = !hasActiveFilters();
    $('items-pagination').hidden = !state.hasMoreItems;

    const isTable = state.viewMode === 'table';
    $('view-mode-table').classList.toggle('is-active', isTable);
    $('view-mode-table').setAttribute('aria-pressed', isTable ? 'true' : 'false');
    $('view-mode-grid').classList.toggle('is-active', !isTable);
    $('view-mode-grid').setAttribute('aria-pressed', !isTable ? 'true' : 'false');

    updateBulkBar();

    const empty = $('items-empty');
    if (count === 0) {
      $('items-table-wrapper').hidden = true;
      $('items-grid').hidden = true;
      empty.hidden = false;
      if (hasActiveFilters()) {
        $('items-empty-title').textContent = 'No matching items';
        $('items-empty-text').textContent = 'Try adjusting your search query, location, or label filters.';
      } else {
        $('items-empty-title').textContent = 'No items yet';
        $('items-empty-text').textContent = 'Add your first item or import a Homebox CSV or ZIP backup.';
      }
      renderItemPanel();
      return;
    }

    empty.hidden = true;
    $('items-table-wrapper').hidden = !isTable;
    $('items-grid').hidden = isTable;

    renderItemPanel();
    if (isTable) renderItemsTable();
    else renderItemsGrid();
  }

  function sortItemsList(items, sort) {
    const byNameAsc = (a, b) => (a.name || '').localeCompare(b.name || '', undefined, { sensitivity: 'base' }) || String(a.id).localeCompare(String(b.id));
    const list = items.slice();
    list.sort((a, b) => {
      switch (sort) {
        case 'name_desc':
          return (b.name || '').localeCompare(a.name || '', undefined, { sensitivity: 'base' }) || String(a.id).localeCompare(String(b.id));
        case 'price_desc': {
          const ap = a.purchasePriceCents, bp = b.purchasePriceCents;
          if (ap == null && bp == null) return byNameAsc(a, b);
          if (ap == null) return 1;
          if (bp == null) return -1;
          return (bp - ap) || byNameAsc(a, b);
        }
        case 'price_asc': {
          const ap = a.purchasePriceCents, bp = b.purchasePriceCents;
          if (ap == null && bp == null) return byNameAsc(a, b);
          if (ap == null) return 1;
          if (bp == null) return -1;
          return (ap - bp) || byNameAsc(a, b);
        }
        case 'updated_desc':
          return ((b.updatedAt || 0) - (a.updatedAt || 0)) || byNameAsc(a, b);
        case 'created_desc':
          return ((b.createdAt || 0) - (a.createdAt || 0)) || byNameAsc(a, b);
        case 'quantity_desc':
          return ((b.quantity || 0) - (a.quantity || 0)) || byNameAsc(a, b);
        default:
          return byNameAsc(a, b);
      }
    });
    return list;
  }

  function groupItemsList(items, groupMode) {
    if (groupMode === 'none') return [{ key: 'all', title: '', items }];
    const buckets = new Map();
    for (const item of items) {
      let key = null;
      let title = '';
      if (groupMode === 'location') {
        const path = locationFullPath(item.locationId) || item.location?.name || '';
        key = path ? (item.locationId || path) : null;
        title = path || 'No location';
      } else if (groupMode === 'label') {
        const sortedLabels = (item.labels || []).slice().sort((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }));
        const first = sortedLabels[0];
        key = first ? first.id : null;
        title = first ? first.name : 'No label';
      } else if (groupMode === 'manufacturer') {
        const m = (item.manufacturer || '').trim();
        key = m ? m.toLowerCase() : null;
        title = m || 'No manufacturer';
      }
      const bucketKey = key == null ? '\uffff' : key;
      if (!buckets.has(bucketKey)) buckets.set(bucketKey, { key, title, items: [] });
      buckets.get(bucketKey).items.push(item);
    }
    return Array.from(buckets.values()).sort((a, b) => {
      if ((a.key == null) !== (b.key == null)) return a.key == null ? 1 : -1;
      return a.title.localeCompare(b.title, undefined, { sensitivity: 'base' });
    });
  }

  function renderItemsTable() {
    const tbody = $('items-table-body');
    clear(tbody);
    const ordered = state.filters.q.trim() && state.itemsSort === 'name_asc'
      ? state.items
      : sortItemsList(state.items, state.itemsSort);
    const groups = groupItemsList(ordered, state.itemsGroup);
    for (const group of groups) {
      if (state.itemsGroup !== 'none') {
        tbody.appendChild(h('tr', { className: 'group-row' },
          h('td', { colspan: '9' }, group.title + ' (' + group.items.length + ')'),
        ));
      }
      for (const item of group.items) {
        const selected = state.selectedItemIds.has(item.id);
        const previewed = state.previewItemId === item.id;
        const subParts = [item.manufacturer, item.modelNumber].filter(Boolean);
        const locPath = locationFullPath(item.locationId) || item.location?.name || '—';
        const rowClass = [selected ? 'is-selected' : '', previewed ? 'is-preview' : ''].filter(Boolean).join(' ');
        const tr = h('tr', { className: rowClass },
          h('td', { className: 'col-check' },
            h('label', { className: 'check-hit' },
              h('input', {
                type: 'checkbox',
                checked: selected,
                'aria-label': 'Select ' + item.name,
                onChange: (e) => toggleSelectItem(item.id, e.target.checked),
              }),
            ),
          ),
          h('td', { className: 'col-thumb' }, buildThumbNode(item, 'item-thumb')),
          h('th', { scope: 'row' },
            h('button', {
              type: 'button',
              className: 'item-name-btn',
              onClick: () => openItemFromList(item.id),
            }, item.name),
            item.archived ? h('span', { className: 'archived-badge' }, 'Archived') : null,
            subParts.length ? h('div', { className: 'item-subline' }, subParts.join(' · ')) : null,
          ),
          h('td', { dataset: { label: 'Location' } }, locPath),
          h('td', { dataset: { label: 'Labels' } },
            (item.labels || []).length
              ? h('div', { className: 'badge-list' }, item.labels.map(makeLabelBadge))
              : '—',
          ),
          h('td', { dataset: { label: 'Asset ID' } },
            item.assetId ? h('span', { className: 'asset-tag' }, item.assetId) : '—',
          ),
          h('td', { className: 'col-num', dataset: { label: 'Qty' } }, String(item.quantity)),
          h('td', { className: 'col-num', dataset: { label: 'Price' } }, formatPrice(item.purchasePriceCents, item.currency)),
          h('td', { className: 'col-actions' },
            h('button', {
              type: 'button',
              className: 'btn btn-secondary btn-xs',
              'aria-label': 'Edit ' + item.name,
              onClick: () => openItemDrawer(item.id),
            }, 'Edit'),
          ),
        );
        tbody.appendChild(tr);
      }
    }
  }

  function renderItemsGrid() {
    const grid = $('items-grid');
    clear(grid);
    const ordered = state.filters.q.trim() && state.itemsSort === 'name_asc'
      ? state.items
      : sortItemsList(state.items, state.itemsSort);
    const groups = groupItemsList(ordered, state.itemsGroup);
    for (const group of groups) {
      if (state.itemsGroup !== 'none') {
        grid.appendChild(h('h3', { className: 'grid-group-heading' }, group.title + ' (' + group.items.length + ')'));
      }
      for (const item of group.items) {
        const selected = state.selectedItemIds.has(item.id);
        const previewed = state.previewItemId === item.id;
        const locPath = locationFullPath(item.locationId) || item.location?.name || 'No location';
        const cardClass = ['item-card', selected ? 'is-selected' : '', previewed ? 'is-preview' : ''].filter(Boolean).join(' ');
        const card = h('article', { className: cardClass },
          h('div', {
            className: 'item-card-media',
            onClick: (e) => {
              if (e.target.closest('input, label')) return;
              openItemFromList(item.id);
            },
          },
            buildThumbNode(item, ''),
            h('label', { className: 'item-card-check' },
              h('input', {
                type: 'checkbox',
                checked: selected,
                'aria-label': 'Select ' + item.name,
                onChange: (e) => toggleSelectItem(item.id, e.target.checked),
              }),
            ),
          ),
          h('div', { className: 'item-card-body' },
            h('div', {},
              h('button', {
                type: 'button',
                className: 'item-name-btn',
                onClick: () => openItemFromList(item.id),
              }, item.name),
              item.archived ? h('span', { className: 'archived-badge' }, 'Archived') : null,
            ),
            h('div', { className: 'meta-text' }, locPath),
            (item.labels || []).length
              ? h('div', { className: 'badge-list' }, item.labels.map(makeLabelBadge))
              : null,
            h('div', { className: 'item-card-footer tabular' },
              h('span', {}, 'Qty ' + item.quantity),
              h('span', {}, formatPrice(item.purchasePriceCents, item.currency)),
            ),
          ),
        );
        grid.appendChild(card);
      }
    }
  }

  function toggleSelectItem(id, checked) {
    if (checked) state.selectedItemIds.add(id);
    else state.selectedItemIds.delete(id);
    renderItems();
  }

  async function runBulkAction(action, extra = {}) {
    const ids = Array.from(state.selectedItemIds);
    if (ids.length === 0) return;

    if (action === 'DELETE') {
      const ok = await confirmAction({
        title: 'Delete selected items?',
        message: 'This will remove ' + ids.length + ' item(s) from your inventory.',
        confirmLabel: 'Delete',
      });
      if (!ok) return;
    }

    try {
      const res = await api.bulkItems({ itemIds: ids, action, ...extra });
      state.selectedItemIds.clear();
      toast('Updated ' + (res?.affectedCount ?? ids.length) + ' item(s).', 'success');
      await Promise.all([loadReferenceData(), refreshItems()]);
    } catch (err) {
      if (err?.status === 401) return;
      toast(err?.message || 'Bulk action failed.', 'error');
    }
  }

  // ==================== ITEM CREATE/EDIT DRAWER ====================

  async function openItemDrawer(itemId = null) {
    showAlert($('item-form-error'), '');
    showAlert($('media-error'), '');
    clear($('media-upload-progress'));
    $('media-upload-progress').hidden = true;
    state.queuedFiles = [];

    if (itemId) {
      try {
        const detail = await api.getItem(itemId);
        state.editingItem = detail;
      } catch (err) {
        if (err?.status === 401) return;
        toast(err?.message || 'Failed to load item.', 'error');
        return;
      }
    } else {
      state.editingItem = null;
    }

    fillItemDrawerForm();
    const drawer = $('item-drawer');
    if (!drawer.open) drawer.showModal();
    $('item-name').focus();
  }

  function fillItemDrawerForm() {
    const item = state.editingItem;
    const isEdit = Boolean(item);
    $('item-drawer-title').textContent = isEdit ? 'Edit item' : 'New item';
    $('item-drawer-subtitle').textContent = isEdit ? (item.assetId || item.id.slice(0, 8)) : '';
    $('item-delete-btn').hidden = !isEdit;
    $('item-save-btn').textContent = isEdit ? 'Save changes' : 'Create item';
    $('item-save-another-btn').hidden = isEdit;
    $('item-more').open = isEdit;

    $('item-name').value = item?.name || '';
    $('item-description').value = item?.description || '';
    populateLocationSelect($('item-location'), {
      includeNone: true,
      noneLabel: 'No location',
      selectedId: item?.locationId || (!isEdit ? state.filters.locationId : ''),
    });
    $('item-quantity').value = item ? String(item.quantity) : '1';
    $('item-asset-id').value = item?.assetId || '';
    $('item-archived').checked = Boolean(item?.archived);
    $('item-manufacturer').value = item?.manufacturer || '';
    $('item-model').value = item?.modelNumber || '';
    $('item-serial').value = item?.serialNumber || '';
    $('item-price').value = (item && item.purchasePriceCents !== null && item.purchasePriceCents !== undefined)
      ? (item.purchasePriceCents / 100).toFixed(2)
      : '';
    populateCurrencySelect($('item-currency'), item?.currency || state.defaultCurrency || 'USD');
    $('item-purchase-from').value = item?.purchaseFrom || '';
    $('item-purchase-date').value = item?.purchaseDate ? item.purchaseDate.slice(0, 10) : '';
    $('item-warranty-date').value = item?.warrantyExpiresAt ? item.warrantyExpiresAt.slice(0, 10) : '';
    $('item-notes').value = item?.notes || '';

    state.editingItemLabelIds = new Set((item?.labels || []).map((l) => l.id));
    renderItemLabelPicker();
    renderCustomFieldsEditor(item?.customFields || {});
    renderMediaPanel();
  }

  function renderItemLabelPicker() {
    const picker = $('item-label-picker');
    clear(picker);
    if (state.labels.length === 0) {
      picker.appendChild(h('span', { className: 'meta-text' }, 'No labels yet. Create labels in the Labels tab.'));
      return;
    }
    for (const label of state.labels) {
      const active = state.editingItemLabelIds.has(label.id);
      picker.appendChild(h('button', {
        type: 'button',
        className: 'filter-chip' + (active ? ' is-active' : ''),
        'aria-pressed': active ? 'true' : 'false',
        onClick: () => {
          if (active) state.editingItemLabelIds.delete(label.id);
          else state.editingItemLabelIds.add(label.id);
          renderItemLabelPicker();
        },
      },
        h('span', { className: 'color-dot', style: { backgroundColor: safeColorHex(label.colorHex) } }),
        label.name,
      ));
    }
  }

  function renderCustomFieldsEditor(map) {
    const list = $('custom-fields-list');
    clear(list);
    const entries = Object.entries(map || {});
    if (entries.length === 0) {
      list.appendChild(h('p', { className: 'meta-text', dataset: { emptyHint: '1' } }, 'No custom fields.'));
      return;
    }
    for (const [k, v] of entries) {
      list.appendChild(createCustomFieldRow(k, v));
    }
  }

  function createCustomFieldRow(key = '', value = '') {
    const row = h('div', { className: 'custom-field-row' },
      h('input', { type: 'text', value: key, placeholder: 'Field name', 'aria-label': 'Custom field name', dataset: { cfKey: '1' } }),
      h('input', { type: 'text', value: value, placeholder: 'Value', 'aria-label': 'Custom field value', dataset: { cfVal: '1' } }),
      h('button', {
        type: 'button',
        className: 'btn btn-icon btn-xs',
        'aria-label': 'Remove custom field',
        onClick: () => {
          row.remove();
          const list = $('custom-fields-list');
          if (!list.querySelector('.custom-field-row')) {
            renderCustomFieldsEditor({});
          }
        },
      }, icon('x')),
    );
    return row;
  }

  function collectCustomFields() {
    const result = {};
    for (const row of $('custom-fields-list').querySelectorAll('.custom-field-row')) {
      const k = row.querySelector('[data-cf-key]')?.value.trim() || '';
      const v = row.querySelector('[data-cf-val]')?.value ?? '';
      if (k) result[k] = v;
    }
    return result;
  }

  function parsePriceToCents(raw) {
    const trimmed = raw.trim();
    if (!trimmed) return null;
    const num = Number(trimmed);
    if (!Number.isFinite(num) || num < 0) return NaN;
    return Math.round(num * 100);
  }

  async function submitItemForm(e) {
    e.preventDefault();
    showAlert($('item-form-error'), '');

    const name = $('item-name').value.trim();
    if (!name) {
      showAlert($('item-form-error'), 'Item name is required.');
      $('item-name').focus();
      return;
    }
    const quantity = Number.parseInt($('item-quantity').value || '0', 10);
    if (!Number.isFinite(quantity) || quantity < 0) {
      showAlert($('item-form-error'), 'Quantity must be a non-negative integer.');
      $('item-quantity').focus();
      return;
    }
    const priceCents = parsePriceToCents($('item-price').value);
    if (Number.isNaN(priceCents)) {
      showAlert($('item-form-error'), 'Purchase price must be a non-negative number.');
      $('item-more').open = true;
      $('item-price').focus();
      return;
    }

    const payload = {
      name,
      description: $('item-description').value,
      locationId: $('item-location').value || null,
      assetId: $('item-asset-id').value.trim() || null,
      quantity,
      manufacturer: $('item-manufacturer').value.trim(),
      modelNumber: $('item-model').value.trim(),
      serialNumber: $('item-serial').value.trim(),
      purchasePriceCents: priceCents,
      currency: ($('item-currency').value.trim() || 'USD').toUpperCase(),
      purchaseFrom: $('item-purchase-from').value.trim(),
      purchaseDate: $('item-purchase-date').value || null,
      warrantyExpiresAt: $('item-warranty-date').value || null,
      notes: $('item-notes').value,
      customFields: collectCustomFields(),
      archived: $('item-archived').checked,
      labelIds: Array.from(state.editingItemLabelIds),
    };

    const saveBtns = [$('item-save-btn'), $('item-save-another-btn')];
    for (const btn of saveBtns) btn.disabled = true;
    const addAnother = e.submitter === $('item-save-another-btn');
    const isCreate = !state.editingItem;
    try {
      const saved = isCreate
        ? await api.createItem(payload)
        : await api.updateItem(state.editingItem.id, payload);
      state.editingItem = saved;

      let uploadFailed = false;
      if (state.queuedFiles.length > 0) {
        const queued = state.queuedFiles.slice();
        state.queuedFiles = [];
        uploadFailed = !(await uploadFilesToCurrentItem(queued));
      }

      await Promise.all([loadReferenceData(), refreshItems()]);
      if (uploadFailed) {
        fillItemDrawerForm();
        toast('Item saved, but one or more uploads failed.', 'error');
      } else if (addAnother) {
        await openItemDrawer();
        // Several things from one place usually share these.
        $('item-location').value = payload.locationId || '';
        state.editingItemLabelIds = new Set(payload.labelIds);
        renderItemLabelPicker();
        toast('Added ' + payload.name + '.', 'success');
      } else {
        $('item-drawer').close();
        toast(isCreate ? 'Item created.' : 'Item updated.', 'success');
      }
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('item-form-error'), err?.message || 'Failed to save item.');
    } finally {
      for (const btn of saveBtns) btn.disabled = false;
    }
  }

  async function deleteEditingItem() {
    if (!state.editingItem) return;
    const ok = await confirmAction({
      title: 'Delete item?',
      message: 'Delete "' + state.editingItem.name + '" and detach its media?',
      confirmLabel: 'Delete',
    });
    if (!ok) return;
    try {
      await api.deleteItem(state.editingItem.id);
      state.selectedItemIds.delete(state.editingItem.id);
      $('item-drawer').close();
      toast('Item deleted.', 'success');
      await Promise.all([loadReferenceData(), refreshItems()]);
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('item-form-error'), err?.message || 'Failed to delete item.');
    }
  }

  // ==================== RICH MEDIA PANEL & VIEWER ====================

  function renderMediaPanel() {
    const atts = state.editingItem?.attachments || [];
    $('attachments-count').textContent = String(atts.length + state.queuedFiles.length);
    const queueHint = $('media-queue-hint');
    if (!state.editingItem && state.queuedFiles.length > 0) {
      queueHint.hidden = false;
      queueHint.textContent = state.queuedFiles.length + ' file(s) queued — will upload when you save.';
    } else {
      queueHint.hidden = true;
      queueHint.textContent = '';
    }

    const grid = $('attachments-grid');
    clear(grid);
    for (const att of atts) {
      grid.appendChild(buildAttachmentCard(att, atts));
    }
  }

  function buildAttachmentCard(att, allAtts) {
    const contentSrc = safeUrl(att.contentUrl);
    const thumbSrc = safeUrl(att.thumbUrl);
    const preview = h('button', {
      type: 'button',
      className: 'att-preview',
      'aria-label': 'Open ' + (att.title || att.originalFilename),
      onClick: () => openMediaViewer(allAtts, allAtts.findIndex((a) => a.id === att.id)),
    });

    if (isPhoto(att)) {
      const img = h('img', { src: thumbSrc || contentSrc, alt: att.title || att.originalFilename, loading: 'lazy' });
      if (thumbSrc && contentSrc && thumbSrc !== contentSrc) {
        img.addEventListener('error', () => {
          if (img.dataset.fallbackApplied) return;
          img.dataset.fallbackApplied = '1';
          img.src = contentSrc;
        });
      }
      preview.appendChild(img);
    } else if (att.kind === 'VIDEO') {
      if (thumbSrc) {
        const img = h('img', { src: thumbSrc, alt: att.title || att.originalFilename, loading: 'lazy' });
        img.addEventListener('error', () => {
          clear(preview);
          preview.appendChild(icon('video', 'icon-xl'));
          preview.appendChild(h('span', { className: 'att-kind-badge' }, 'VIDEO'));
        });
        preview.appendChild(img);
      } else {
        preview.appendChild(icon('video', 'icon-xl'));
      }
      preview.appendChild(h('span', { className: 'att-kind-badge' }, 'VIDEO'));
    } else if (isPdf(att)) {
      preview.appendChild(icon('pdf', 'icon-xl'));
      preview.appendChild(h('span', { className: 'att-kind-badge' }, 'PDF'));
    } else {
      preview.appendChild(icon('file', 'icon-xl'));
      preview.appendChild(h('span', { className: 'att-kind-badge' }, 'FILE'));
    }

    if (att.isPrimary) {
      preview.appendChild(h('span', { className: 'att-primary-badge' }, 'Primary'));
    }

    const titleInput = h('input', {
      type: 'text',
      className: 'att-title-input',
      value: att.title || '',
      placeholder: 'Title',
      'aria-label': 'Title for ' + att.originalFilename,
    });
    titleInput.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') {
        e.preventDefault();
        saveTitleBtn.click();
      }
    });

    const saveTitleBtn = h('button', {
      type: 'button',
      className: 'btn btn-secondary btn-xs',
      onClick: async () => {
        try {
          await api.updateAttachment(att.id, { title: titleInput.value.trim() });
          await reloadEditingItem();
          toast('Attachment updated.', 'success');
        } catch (err) {
          if (err?.status === 401) return;
          showAlert($('media-error'), err?.message || 'Failed to update title.');
        }
      },
    }, 'Save');

    const primaryBtn = (!isPhoto(att) || att.isPrimary) ? null : h('button', {
      type: 'button',
      className: 'btn btn-secondary btn-xs',
      onClick: async () => {
        try {
          await api.updateAttachment(att.id, { isPrimary: true });
          await reloadEditingItem();
          await refreshItems();
          toast('Primary photo set.', 'success');
        } catch (err) {
          if (err?.status === 401) return;
          showAlert($('media-error'), err?.message || 'Failed to set primary photo.');
        }
      },
    }, 'Set primary');

    const downloadLink = h('a', {
      className: 'btn btn-secondary btn-xs',
      href: contentSrc || '#',
      download: att.originalFilename,
    }, 'Download');

    const deleteBtn = h('button', {
      type: 'button',
      className: 'btn btn-danger-ghost btn-xs',
      onClick: async () => {
        const ok = await confirmAction({
          title: 'Delete attachment?',
          message: 'Remove "' + (att.title || att.originalFilename) + '"?',
          confirmLabel: 'Delete',
        });
        if (!ok) return;
        try {
          await api.deleteAttachment(att.id);
          await reloadEditingItem();
          await refreshItems();
          toast('Attachment deleted.', 'success');
        } catch (err) {
          if (err?.status === 401) return;
          showAlert($('media-error'), err?.message || 'Failed to delete attachment.');
        }
      },
    }, 'Delete');

    return h('div', { className: 'att-card' + (att.isPrimary ? ' is-primary' : '') },
      preview,
      h('div', { className: 'att-body' },
        h('div', { className: 'att-meta', title: att.originalFilename },
          att.originalFilename + ' · ' + formatBytes(att.sizeBytes),
        ),
        titleInput,
        h('div', { className: 'att-actions' }, saveTitleBtn, primaryBtn, downloadLink, deleteBtn),
      ),
    );
  }

  async function reloadEditingItem() {
    if (!state.editingItem) return;
    const fresh = await api.getItem(state.editingItem.id);
    state.editingItem = fresh;
    renderMediaPanel();
  }

  async function handleMediaFilesSelected(fileList) {
    const files = Array.from(fileList || []);
    if (files.length === 0) return;
    showAlert($('media-error'), '');

    if (!state.editingItem) {
      state.queuedFiles = state.queuedFiles.concat(files);
      renderMediaPanel();
      return;
    }
    await uploadFilesToCurrentItem(files);
    await refreshItems();
  }

  async function uploadFilesToCurrentItem(files) {
    if (!state.editingItem || files.length === 0) return false;
    const progressEl = $('media-upload-progress');
    clear(progressEl);
    progressEl.hidden = false;

    const statusRows = files.map((file) => {
      const badge = h('span', { className: 'meta-text' }, 'Queued');
      const row = h('div', { className: 'upload-row' },
        h('span', {}, file.name + ' (' + formatBytes(file.size) + ')'),
        badge,
      );
      progressEl.appendChild(row);
      return { file, badge };
    });

    let allOk = true;
    for (const entry of statusRows) {
      entry.badge.textContent = 'Uploading…';
      try {
        await api.uploadAttachment(state.editingItem.id, entry.file);
        entry.badge.textContent = 'Uploaded';
      } catch (err) {
        allOk = false;
        entry.badge.textContent = 'Failed: ' + (err?.message || 'error');
        showAlert($('media-error'), err?.message || 'One or more uploads failed.');
        if (err?.status === 401) return false;
      }
    }

    await reloadEditingItem();
    if (allOk) {
      window.setTimeout(() => {
        progressEl.hidden = true;
        clear(progressEl);
      }, 1500);
      toast('Uploaded ' + files.length + ' file(s).', 'success');
    }
    return allOk;
  }

  function openMediaViewer(attachments, index) {
    if (!attachments.length) return;
    state.viewerAttachments = attachments;
    state.viewerIndex = Math.max(0, Math.min(index, attachments.length - 1));
    renderMediaViewer();
    const dlg = $('media-viewer-dialog');
    if (!dlg.open) dlg.showModal();
  }

  function renderMediaViewer() {
    const atts = state.viewerAttachments;
    const att = atts[state.viewerIndex];
    if (!att) return;

    const contentSrc = safeUrl(att.contentUrl);
    $('media-viewer-title').textContent = att.title || att.originalFilename;
    const dims = (att.width && att.height) ? ' · ' + att.width + '×' + att.height : '';
    $('media-viewer-meta').textContent = att.originalFilename + ' · ' + formatBytes(att.sizeBytes) + dims;
    const dl = $('media-viewer-download');
    dl.href = contentSrc || '#';
    dl.setAttribute('download', att.originalFilename);

    const stage = $('media-viewer-stage');
    clear(stage);
    if (isPhoto(att)) {
      const img = h('img', { src: contentSrc, alt: att.title || att.originalFilename });
      // Most browsers cannot decode HEIC. The thumbnail is always a JPEG.
      img.addEventListener('error', () => { img.src = safeUrl(att.thumbUrl); }, { once: true });
      stage.appendChild(img);
    } else if (att.kind === 'VIDEO') {
      const video = h('video', { controls: true, preload: 'metadata', src: contentSrc });
      stage.appendChild(video);
    } else if (isPdf(att)) {
      stage.appendChild(h('iframe', {
        title: att.title || att.originalFilename,
        src: contentSrc,
      }));
    } else {
      stage.appendChild(h('div', { className: 'empty-state' },
        icon('file', 'icon-xl'),
        h('p', {}, 'Preview unavailable for this file type.'),
        h('a', { className: 'btn btn-primary', href: contentSrc || '#', download: att.originalFilename }, 'Download file'),
      ));
    }

    $('media-counter').textContent = (state.viewerIndex + 1) + ' / ' + atts.length;
    $('media-prev-btn').disabled = atts.length <= 1;
    $('media-next-btn').disabled = atts.length <= 1;
  }

  function stepMediaViewer(delta) {
    const len = state.viewerAttachments.length;
    if (len <= 1) return;
    state.viewerIndex = (state.viewerIndex + delta + len) % len;
    renderMediaViewer();
  }

  // ==================== LOCATIONS MANAGER ====================

  async function refreshLocations() {
    showAlert($('locations-error'), '');
    try {
      const res = await api.listLocations();
      state.locations = res?.locations || [];
      renderLocationSidebar();
      renderBulkSelects();
      renderLocationsManager();
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('locations-error'), err?.message || 'Failed to load locations.');
    }
  }

  function renderLocationsManager() {
    $('locations-count-badge').textContent = String(state.locations.length);
    const container = $('locations-tree-container');
    const empty = $('locations-empty');
    clear(container);

    if (state.locations.length === 0) {
      container.hidden = true;
      empty.hidden = false;
      return;
    }
    container.hidden = false;
    empty.hidden = true;

    const { roots, children } = buildLocationTree(state.locations);

    function renderNode(loc, depth) {
      const kids = children.get(loc.id) || [];
      const hasKids = kids.length > 0;
      const expanded = !state.expandedManagerLocIds.has('collapsed:' + loc.id);

      const row = h('div', {
        className: 'loc-row',
        style: { paddingLeft: (12 + depth * 22) + 'px' },
      },
        h('div', { className: 'loc-info' },
          hasKids
            ? h('button', {
                type: 'button',
                className: 'tree-disclosure',
                'aria-label': (expanded ? 'Collapse ' : 'Expand ') + loc.name,
                'aria-expanded': expanded ? 'true' : 'false',
                onClick: () => {
                  const key = 'collapsed:' + loc.id;
                  if (expanded) state.expandedManagerLocIds.add(key);
                  else state.expandedManagerLocIds.delete(key);
                  renderLocationsManager();
                },
              }, icon(expanded ? 'chevronDown' : 'chevronRight'))
            : h('span', { className: 'tree-disclosure-spacer', 'aria-hidden': 'true' }),
          icon('folder'),
          h('span', { className: 'loc-name' }, loc.name),
          h('span', { className: 'count-pill tabular' }, (loc.itemCount || 0) + ' items'),
          loc.description ? h('span', { className: 'loc-desc' }, loc.description) : null,
        ),
        h('div', { className: 'loc-actions' },
          h('button', {
            type: 'button',
            className: 'btn btn-ghost btn-xs',
            onClick: () => openLocationDialog({ parentId: loc.id }),
          }, icon('plus'), 'Sub-location'),
          h('button', {
            type: 'button',
            className: 'btn btn-secondary btn-xs',
            'aria-label': 'Edit ' + loc.name,
            onClick: () => openLocationDialog({ loc }),
          }, 'Edit'),
          h('button', {
            type: 'button',
            className: 'btn btn-danger-ghost btn-xs',
            'aria-label': 'Delete ' + loc.name,
            onClick: () => deleteLocation(loc),
          }, 'Delete'),
        ),
      );
      container.appendChild(row);

      if (hasKids && expanded) {
        for (const kid of kids) renderNode(kid, depth + 1);
      }
    }

    for (const r of roots) renderNode(r, 0);
  }

  function openLocationDialog({ loc = null, parentId = '' } = {}) {
    state.editingLocationId = loc?.id || null;
    showAlert($('location-form-error'), '');
    $('location-dialog-title').textContent = loc ? 'Edit location' : 'New location';
    $('location-name').value = loc?.name || '';
    $('location-description').value = loc?.description || '';
    const exclude = loc ? collectDescendantIds(loc.id) : new Set();
    populateLocationSelect($('location-parent'), {
      includeNone: true,
      noneLabel: 'Root (no parent)',
      excludeIds: exclude,
      selectedId: loc ? (loc.parentId || '') : (parentId || ''),
    });
    $('location-dialog').showModal();
    $('location-name').focus();
  }

  async function submitLocationForm(e) {
    e.preventDefault();
    showAlert($('location-form-error'), '');
    const name = $('location-name').value.trim();
    if (!name) {
      showAlert($('location-form-error'), 'Location name is required.');
      return;
    }
    const payload = {
      name,
      parentId: $('location-parent').value || null,
      description: $('location-description').value.trim(),
    };
    const btn = $('location-save-btn');
    btn.disabled = true;
    try {
      if (state.editingLocationId) {
        await api.updateLocation(state.editingLocationId, payload);
        toast('Location updated.', 'success');
      } else {
        await api.createLocation(payload);
        toast('Location created.', 'success');
      }
      $('location-dialog').close();
      await Promise.all([refreshLocations(), refreshItems()]);
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('location-form-error'), err?.message || 'Failed to save location.');
    } finally {
      btn.disabled = false;
    }
  }

  async function deleteLocation(loc) {
    const ok = await confirmAction({
      title: 'Delete location?',
      message: 'Delete "' + loc.name + '"? Locations with active child locations or items cannot be deleted.',
      confirmLabel: 'Delete',
    });
    if (!ok) return;
    showAlert($('locations-error'), '');
    try {
      await api.deleteLocation(loc.id);
      if (state.filters.locationId === loc.id) state.filters.locationId = '';
      toast('Location deleted.', 'success');
      await refreshLocations();
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('locations-error'), err?.message || 'Could not delete location.');
    }
  }

  // ==================== LABELS MANAGER ====================

  async function refreshLabels() {
    showAlert($('labels-error'), '');
    try {
      const res = await api.listLabels();
      state.labels = res?.labels || [];
      renderLabelFilterBar();
      renderBulkSelects();
      renderLabelsManager();
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('labels-error'), err?.message || 'Failed to load labels.');
    }
  }

  function renderLabelsManager() {
    $('labels-count-badge').textContent = String(state.labels.length);
    const grid = $('labels-grid');
    const empty = $('labels-empty');
    clear(grid);

    if (state.labels.length === 0) {
      grid.hidden = true;
      empty.hidden = false;
      return;
    }
    grid.hidden = false;
    empty.hidden = true;

    for (const label of state.labels) {
      const card = h('article', { className: 'label-card' },
        h('div', { className: 'label-card-top' },
          makeLabelBadge(label),
          h('div', { className: 'label-card-actions' },
            h('button', {
              type: 'button',
              className: 'btn btn-secondary btn-xs',
              'aria-label': 'Edit ' + label.name,
              onClick: () => openLabelDialog(label),
            }, 'Edit'),
            h('button', {
              type: 'button',
              className: 'btn btn-danger-ghost btn-xs',
              'aria-label': 'Delete ' + label.name,
              onClick: () => deleteLabel(label),
            }, 'Delete'),
          ),
        ),
        h('div', { className: 'meta-text mono' }, safeColorHex(label.colorHex)),
        label.description ? h('p', { className: 'meta-text' }, label.description) : null,
      );
      grid.appendChild(card);
    }
  }

  function syncLabelPreview() {
    const name = $('label-name').value.trim() || 'Preview';
    const hex = safeColorHex($('label-color-hex').value);
    const badge = $('label-preview-badge');
    badge.textContent = name;
    badge.style.backgroundColor = hex;
    badge.style.color = contrastTextForHex(hex);
    for (const btn of $('label-swatches').querySelectorAll('.swatch-btn')) {
      btn.classList.toggle('is-active', btn.dataset.hex.toLowerCase() === hex.toLowerCase());
    }
  }

  function initLabelSwatches() {
    const row = $('label-swatches');
    clear(row);
    for (const hex of LABEL_SWATCHES) {
      row.appendChild(h('button', {
        type: 'button',
        className: 'swatch-btn',
        dataset: { hex },
        style: { backgroundColor: hex },
        'aria-label': 'Select color ' + hex,
        onClick: () => {
          $('label-color-picker').value = hex;
          $('label-color-hex').value = hex;
          syncLabelPreview();
        },
      }));
    }
  }

  function openLabelDialog(label = null) {
    state.editingLabelId = label?.id || null;
    showAlert($('label-form-error'), '');
    $('label-dialog-title').textContent = label ? 'Edit label' : 'New label';
    $('label-name').value = label?.name || '';
    const hex = safeColorHex(label?.colorHex || '#0f6b6e');
    $('label-color-picker').value = hex.length === 7 ? hex : '#0f6b6e';
    $('label-color-hex').value = hex;
    $('label-description').value = label?.description || '';
    syncLabelPreview();
    $('label-dialog').showModal();
    $('label-name').focus();
  }

  async function submitLabelForm(e) {
    e.preventDefault();
    showAlert($('label-form-error'), '');
    const name = $('label-name').value.trim();
    if (!name) {
      showAlert($('label-form-error'), 'Label name is required.');
      return;
    }
    const rawHex = $('label-color-hex').value.trim();
    if (!/^#[0-9a-fA-F]{3,8}$/.test(rawHex)) {
      showAlert($('label-form-error'), 'Enter a valid hex color such as #0f6b6e.');
      return;
    }
    const payload = {
      name,
      colorHex: rawHex,
      description: $('label-description').value.trim(),
    };
    const btn = $('label-save-btn');
    btn.disabled = true;
    try {
      if (state.editingLabelId) {
        await api.updateLabel(state.editingLabelId, payload);
        toast('Label updated.', 'success');
      } else {
        await api.createLabel(payload);
        toast('Label created.', 'success');
      }
      $('label-dialog').close();
      await Promise.all([refreshLabels(), refreshItems()]);
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('label-form-error'), err?.message || 'Failed to save label.');
    } finally {
      btn.disabled = false;
    }
  }

  async function deleteLabel(label) {
    const ok = await confirmAction({
      title: 'Delete label?',
      message: 'Remove "' + label.name + '" from all items?',
      confirmLabel: 'Delete',
    });
    if (!ok) return;
    showAlert($('labels-error'), '');
    try {
      await api.deleteLabel(label.id);
      if (state.filters.labelId === label.id) state.filters.labelId = '';
      toast('Label deleted.', 'success');
      await Promise.all([refreshLabels(), refreshItems()]);
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('labels-error'), err?.message || 'Failed to delete label.');
    }
  }

  // ==================== HOMEBOX IMPORT WIZARD ====================

  function resetImportWizard() {
    state.importPreview = null;
    state.importFilename = '';
    showAlert($('import-error'), '');
    $('import-file-input').value = '';
    $('import-upload-status').hidden = true;
    $('import-upload-status').textContent = '';
    $('import-dropzone').classList.remove('is-dragover', 'is-invalid');
    $('import-step-upload').hidden = false;
    $('import-step-preview').hidden = true;
    $('import-step-report').hidden = true;
    $('import-reset-btn').hidden = true;
  }

  async function handleImportFile(file) {
    if (!file) return;
    showAlert($('import-error'), '');
    const lower = file.name.toLowerCase();
    if (!lower.endsWith('.csv') && !lower.endsWith('.zip')) {
      $('import-dropzone').classList.add('is-invalid');
      showAlert($('import-error'), 'Unsupported file type. Choose a .csv or .zip Homebox export.');
      return;
    }
    $('import-dropzone').classList.remove('is-invalid');
    const status = $('import-upload-status');
    status.hidden = false;
    status.textContent = 'Analyzing ' + file.name + '…';
    $('import-choose-btn').disabled = true;

    try {
      const preview = await api.previewHomeboxImport(file);
      state.importPreview = preview;
      state.importFilename = file.name;
      renderImportPreview(preview, file.name);
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('import-error'), err?.message || 'Failed to preview backup file.');
      status.hidden = true;
    } finally {
      $('import-choose-btn').disabled = false;
    }
  }

  function renderImportWarningRows(tbody, rows) {
    clear(tbody);
    for (const w of rows) {
      tbody.appendChild(h('tr', {},
        h('td', { className: 'tabular' }, String(w.rowNumber)),
        h('td', { className: 'mono' }, w.field || '—'),
        h('td', {}, w.message),
      ));
    }
  }

  function renderImportPreview(preview, filename) {
    $('import-step-upload').hidden = true;
    $('import-step-report').hidden = true;
    $('import-step-preview').hidden = false;
    $('import-reset-btn').hidden = false;

    $('import-format').textContent = preview.format;
    $('import-filename').textContent = filename;
    $('prev-locations').textContent = String(preview.locationsToCreate);
    $('prev-labels').textContent = String(preview.labelsToCreate);
    $('prev-items-create').textContent = String(preview.itemsToCreate);
    $('prev-items-existing').textContent = String(preview.itemsExisting);
    $('prev-attachments').textContent = String(preview.attachmentsToImport);

    const warnings = preview.warnings || [];
    $('import-warnings-wrap').hidden = warnings.length === 0;
    $('import-warnings-count').textContent = String(warnings.length);
    renderImportWarningRows($('import-warnings-body'), warnings);
  }

  async function commitHomeboxImport() {
    if (!state.importPreview) return;
    showAlert($('import-error'), '');
    const selectedMode = document.querySelector('input[name="conflictMode"]:checked')?.value || 'SKIP';
    const btn = $('import-commit-btn');
    btn.disabled = true;
    try {
      const report = await api.commitHomeboxImport(state.importPreview.importToken, selectedMode);
      state.importPreview = null;
      $('import-step-preview').hidden = true;
      $('import-step-report').hidden = false;
      $('report-mode').textContent = report.conflictMode;
      $('report-format').textContent = report.format;
      $('rep-locations').textContent = String(report.locationsCreated);
      $('rep-labels').textContent = String(report.labelsCreated);
      $('rep-items-created').textContent = String(report.itemsCreated);
      $('rep-items-updated').textContent = String(report.itemsUpdated);
      $('rep-items-skipped').textContent = String(report.itemsSkipped);
      $('rep-attachments').textContent = String(report.attachmentsImported);

      const errors = report.errors || [];
      $('import-errors-wrap').hidden = errors.length === 0;
      $('import-errors-count').textContent = String(errors.length);
      renderImportWarningRows($('import-errors-body'), errors);

      await Promise.all([loadReferenceData(), refreshItems()]);
      toast('Import complete.', 'success');
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('import-error'), err?.message || 'Import commit failed.');
    } finally {
      btn.disabled = false;
    }
  }

  // ==================== STORAGE & SESSIONS ====================

  async function refreshSessionsAndStats() {
    showAlert($('sessions-error'), '');
    try {
      const [stats, sessRes] = await Promise.all([api.getStats(), api.listSessions()]);
      $('stat-items').textContent = String(stats.itemCount);
      $('stat-locations').textContent = String(stats.locationCount);
      $('stat-labels').textContent = String(stats.labelCount);
      $('stat-attachments').textContent = String(stats.attachmentCount);
      $('stat-media-bytes').textContent = formatBytes(stats.mediaBytes);
      $('stat-free-bytes').textContent = formatBytes(stats.availableStorageBytes);
      $('stat-sync-version').textContent = String(stats.syncVersion);

      const total = (Number(stats.mediaBytes) || 0) + (Number(stats.availableStorageBytes) || 0);
      const pct = total > 0 ? Math.min(100, Math.round(((Number(stats.mediaBytes) || 0) / total) * 100)) : 0;
      $('storage-progress').value = pct;
      $('storage-meter-pct').textContent = pct + '%';
      $('storage-meter-summary').textContent = formatBytes(stats.mediaBytes) + ' used of ' + formatBytes(total);

      renderSessionsTable(sessRes?.sessions || []);
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('sessions-error'), err?.message || 'Failed to load storage and session info.');
    }
  }

  function renderSessionsTable(sessions) {
    const tbody = $('sessions-table-body');
    clear(tbody);
    if (sessions.length === 0) {
      tbody.appendChild(h('tr', {},
        h('td', { colspan: 4, className: 'meta-text' }, 'No active paired devices.'),
      ));
      return;
    }
    for (const sess of sessions) {
      const isSelf = state.currentSessionId && sess.id === state.currentSessionId;
      tbody.appendChild(h('tr', {},
        h('th', { scope: 'row' },
          sess.label,
          isSelf ? h('span', { className: 'session-self-badge' }, 'This device') : null,
        ),
        h('td', { className: 'tabular' }, formatTimestamp(sess.createdAt)),
        h('td', { className: 'tabular' }, formatTimestamp(sess.lastUsedAt)),
        h('td', { className: 'col-actions' },
          h('button', {
            type: 'button',
            className: 'btn btn-danger-ghost btn-xs',
            'aria-label': 'Revoke session ' + sess.label,
            onClick: () => revokeOneSession(sess, isSelf),
          }, 'Revoke'),
        ),
      ));
    }
  }

  async function revokeOneSession(sess, isSelf) {
    const ok = await confirmAction({
      title: 'Revoke device?',
      message: isSelf
        ? 'This will sign out this browser immediately.'
        : 'Revoke access for "' + sess.label + '"?',
      confirmLabel: 'Revoke',
    });
    if (!ok) return;
    try {
      await api.revokeSession(sess.id);
      if (isSelf) {
        showPairScreen('Session revoked.');
        return;
      }
      toast('Session revoked.', 'success');
      await refreshSessionsAndStats();
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('sessions-error'), err?.message || 'Failed to revoke session.');
    }
  }

  async function revokeAllSessions() {
    const ok = await confirmAction({
      title: 'Revoke all sessions?',
      message: 'Every paired browser including this one will be signed out immediately.',
      confirmLabel: 'Revoke all',
    });
    if (!ok) return;
    try {
      await api.revokeAllSessions();
      showPairScreen('All sessions revoked.');
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('sessions-error'), err?.message || 'Failed to revoke sessions.');
    }
  }

  // ==================== ASK AI ====================

  // Kept in memory only. A new session starts empty. A chat joins the list with its first answer.
  const ask = { threads: [], thread: { title: '', turns: [] }, pending: null, busy: false, ready: false, round: 0 };

  function updateAskForm() {
    const locked = ask.busy || !!ask.pending || !ask.ready;
    $('ask-question').disabled = locked;
    $('ask-submit').disabled = locked;
    $('ask-submit').textContent = ask.busy ? 'Thinking…' : 'Ask';
    const current = ask.threads.indexOf(ask.thread);
    $('ask-threads').hidden = ask.threads.length === 0;
    $('ask-thread').replaceChildren(
      ...(current < 0 ? [h('option', { value: '-1' }, 'New chat')] : []),
      ...ask.threads.map((thread, index) => h('option', { value: String(index) }, thread.title)),
    );
    $('ask-thread').value = String(current);
    for (const id of ['ask-thread', 'ask-new-btn']) $(id).disabled = ask.busy || !!ask.pending;
    for (const id of ['ask-rename-btn', 'ask-delete-btn']) $(id).disabled = ask.busy || !!ask.pending || current < 0;
  }

  async function refreshAsk() {
    try {
      const { providers } = await api.getAiProviders();
      const current = providers.find((p) => p.selected);
      ask.ready = !!current?.available;
      $('ask-provider').textContent = !current ? 'No on-device model is ready. Set one up in the app under Tools, AI assistant.'
        : current.name + ': ' + (current.reason || current.privacy) + '.';
    } catch (err) {
      showAlert($('ask-error'), err?.message || 'Failed to load AI status.');
    }
    updateAskForm();
  }

  function clearAsk() {
    ask.threads = [];
    openAskThread({ title: '', turns: [] });
  }

  function openAskThread(thread) {
    ask.round += 1;
    ask.thread = thread;
    ask.busy = false;
    $('ask-log').replaceChildren(...thread.turns.map((turn) => renderAnswer(turn.question, turn.result)));
    showAlert($('ask-error'), '');
    closeAskPreview();
  }

  function renameAskThread() {
    const title = (window.prompt('Name of this chat', ask.thread.title) || '').trim().slice(0, 60);
    if (!title) return;
    ask.thread.title = title;
    updateAskForm();
  }

  async function deleteAskThread() {
    const thread = ask.thread;
    if (!await confirmAction({ title: 'Delete this chat?', message: '"' + thread.title + '" cannot be brought back.', confirmLabel: 'Delete' })) return;
    ask.threads = ask.threads.filter((other) => other !== thread);
    openAskThread(ask.threads[0] || { title: '', turns: [] });
  }

  function closeAskPreview() {
    ask.pending = null;
    $('ask-preview').hidden = true;
    $('ask-preview-text').textContent = '';
    updateAskForm();
  }

  function submitQuestion(event) {
    event.preventDefault();
    const question = $('ask-question').value.trim();
    if (!question || ask.busy || ask.pending) return;
    runAsk(question, () => api.askAi(question, ask.thread.turns.slice(-2).map(({ question: q, result }) => ({ question: q, answer: result.answer, sent: result.sent }))));
  }

  async function runAsk(question, send) {
    const round = ask.round;
    ask.busy = true;
    showAlert($('ask-error'), '');
    updateAskForm();
    try {
      const result = await send();
      if (round !== ask.round) return;
      $('ask-question').value = '';
      if (result.confirmToken) {
        ask.pending = { question, token: result.confirmToken };
        showAskPreview(result);
      } else {
        ask.thread.turns.push({ question, result });
        ask.thread.title ||= question.slice(0, 60);
        ask.threads = [ask.thread, ...ask.threads.filter((other) => other !== ask.thread)];
        $('ask-log').appendChild(renderAnswer(question, result));
      }
    } catch (err) {
      if (err?.status === 401 || round !== ask.round) return;
      $('ask-question').value = question;
      showAlert($('ask-error'), err?.message || 'No answer. Try again.');
    } finally {
      if (round === ask.round) {
        ask.busy = false;
        updateAskForm();
        if (!ask.pending && state.activeView === 'ask') $('ask-question').focus();
      }
    }
  }

  function hiddenText(redactions) {
    const parts = Object.entries(redactions || {}).map(([kind, count]) => kind + ' (' + count + ')');
    return parts.length ? 'Hidden: ' + parts.join(', ') : '';
  }

  function showAskPreview(result) {
    $('ask-preview-heading').textContent = 'Send this to ' + result.provider + '?';
    $('ask-preview-hidden').textContent = hiddenText(result.redactions);
    $('ask-preview-text').textContent = result.preview;
    $('ask-preview').hidden = false;
    $('ask-preview-heading').focus();
  }

  function renderAnswer(question, result) {
    const places = new Map();
    for (const c of result.citations) if (c.locationId && c.location) places.set(c.locationId, c.location);
    return h('article', { className: 'card-surface ask-turn' },
      h('h2', { textContent: question }),
      h('p', { className: 'ask-answer', textContent: result.answer }),
      h('div', { className: 'chip-bar' },
        result.citations.map((c) => h('button', {
          type: 'button', className: 'filter-chip', onClick: () => openItemDrawer(c.itemId),
        }, icon('box'), '#' + c.ref + ' ' + c.name)),
        [...places].map(([id, name]) => h('button', {
          type: 'button', className: 'filter-chip', onClick: () => { state.filters.locationId = id; switchView('items'); },
        }, icon('folder'), name)),
      ),
      h('p', { className: 'meta-text', textContent: [result.provider, hiddenText(result.redactions)].filter(Boolean).join('. ') }),
    );
  }

  // ==================== BACKUPS ====================

  function missingFilesText(count) {
    return count ? ', but ' + count + ' media files were missing or damaged and are not in the backup' : '';
  }

  function checkExportPassphrase(event) {
    showAlert($('backups-error'), '');
    if ($('backup-export-pass').value === $('backup-export-pass-repeat').value) return;
    event.preventDefault();
    showAlert($('backups-error'), 'The passphrases do not match.');
  }

  async function refreshBackups() {
    showAlert($('backups-error'), '');
    refreshSync();
    try {
      const s = await api.getBackupStatus();
      $('backup-schedule').textContent = s.enabled
        ? (s.frequency === 'WEEKLY' ? 'Weekly' : 'Daily') + ', keeping the last ' + s.retentionCount + (s.encrypted ? ', encrypted' : ', not encrypted')
          + (s.destinations > 1 ? ', in each of ' + s.destinations + ' places.' : '.')
        : 'Off.';
      const last = s.last;
      $('backup-last').textContent = !last ? 'No backup has run yet.'
        : new Date(last.at).toLocaleString() + (last.success ? ': succeeded, ' + formatBytes(last.sizeBytes || 0) + missingFilesText(last.missingFiles) : ': failed. ' + (last.error || ''))
        + (s.destinations > 1 && s.failed ? ' The last backup failed in ' + s.failed + ' of ' + s.destinations + ' places.' : '');
    } catch (err) {
      showAlert($('backups-error'), err?.message || 'Failed to load backup status.');
    }
  }

  let syncTimer = 0;

  function showSync(s) {
    const last = s.last;
    $('sync-host').textContent = s.configured ? 'Copies to ' + s.host + ' every 6 hours.' : 'Not set up.';
    $('sync-last').textContent = s.running ? 'Syncing…'
      : !last ? (s.configured ? 'No sync has run yet.' : '')
      : new Date(last.at).toLocaleString() + (last.success
        ? ': succeeded' + (last.skippedFiles ? ', but ' + last.skippedFiles + ' media files were left out.' : '.')
        : ': failed. ' + (last.error || ''));
    $('sync-now-btn').hidden = !s.configured;
    $('sync-now-btn').disabled = s.running;
    clearTimeout(syncTimer);
    if (s.running) syncTimer = setTimeout(() => { if (state.authenticated && state.activeView === 'backups') refreshSync(); }, 2000);
  }

  async function refreshSync() {
    try {
      showSync(await api.getSyncStatus());
    } catch (err) {
      $('sync-now-btn').disabled = false;
      showAlert($('backups-error'), err?.message || 'Failed to load the mirror status.');
    }
  }

  async function syncNow() {
    showAlert($('backups-error'), '');
    $('sync-now-btn').disabled = true;
    try {
      showSync(await api.syncNow());
    } catch (err) {
      await refreshSync();
      showAlert($('backups-error'), err?.message || 'The sync could not start.');
    }
  }

  async function restoreBackup(event) {
    event.preventDefault();
    const file = $('backup-restore-file').files[0];
    if (!file) return;
    const ok = await confirmAction({
      title: 'Replace the whole inventory?',
      message: 'Everything on the phone is replaced with this backup. This cannot be undone.',
      confirmLabel: 'Restore and replace',
    });
    if (!ok) return;
    const btn = $('backup-restore-btn');
    btn.disabled = true;
    showAlert($('backups-error'), '');
    try {
      const result = await api.restoreBackup(file, $('backup-restore-pass').value);
      $('backup-restore-form').reset();
      showPairScreen('Backup restored' + missingFilesText(result?.missingFiles) + '. Pair again with a new PIN from the app.');
    } catch (err) {
      if (err?.status === 401) return;
      showAlert($('backups-error'), err?.message || 'Restore failed. Nothing was changed.');
    } finally {
      btn.disabled = false;
    }
  }

  // A successful download does not load the frame; only an error response does.
  function showExportError() {
    const text = $('backup-export-frame').contentDocument?.body?.textContent?.trim();
    if (!text) return;
    let message = 'Backup download failed.';
    try { message = JSON.parse(text).error || message; } catch { /* Not JSON. */ }
    showAlert($('backups-error'), message);
  }

  // ==================== DROP ZONE WIRING ====================

  function wireDropzone(zoneEl, onFiles) {
    let counter = 0;
    zoneEl.addEventListener('dragenter', (e) => {
      e.preventDefault();
      counter += 1;
      zoneEl.classList.add('is-dragover');
    });
    zoneEl.addEventListener('dragover', (e) => {
      e.preventDefault();
      if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy';
    });
    zoneEl.addEventListener('dragleave', (e) => {
      e.preventDefault();
      counter = Math.max(0, counter - 1);
      if (counter === 0) zoneEl.classList.remove('is-dragover');
    });
    zoneEl.addEventListener('drop', (e) => {
      e.preventDefault();
      counter = 0;
      zoneEl.classList.remove('is-dragover');
      state.dragDepth = 0;
      $('drag-overlay').hidden = true;
      const files = e.dataTransfer?.files;
      if (files && files.length > 0) onFiles(files);
    });
  }

  function installGlobalDragGuards() {
    window.addEventListener('dragenter', (e) => {
      if (!e.dataTransfer || !Array.from(e.dataTransfer.types || []).includes('Files')) return;
      e.preventDefault();
      state.dragDepth += 1;
      if (state.authenticated && ($('item-drawer').open || state.activeView === 'import')) {
        $('drag-overlay').hidden = false;
      }
    });
    window.addEventListener('dragover', (e) => {
      if (!e.dataTransfer || !Array.from(e.dataTransfer.types || []).includes('Files')) return;
      e.preventDefault();
    });
    window.addEventListener('dragleave', () => {
      state.dragDepth = Math.max(0, state.dragDepth - 1);
      if (state.dragDepth === 0) $('drag-overlay').hidden = true;
    });
    window.addEventListener('drop', (e) => {
      e.preventDefault();
      state.dragDepth = 0;
      $('drag-overlay').hidden = true;
    });
  }

  function installDialogLightDismissFallback() {
    if ('closedBy' in HTMLDialogElement.prototype) return;
    const isOutside = (e, dialog) => {
      const r = dialog.getBoundingClientRect();
      return e.clientX < r.left || e.clientX > r.right || e.clientY < r.top || e.clientY > r.bottom;
    };
    for (const dialog of document.querySelectorAll('dialog[closedby="any"]')) {
      let pressedOutside = false;
      dialog.addEventListener('pointerdown', (e) => { pressedOutside = isOutside(e, dialog); });
      dialog.addEventListener('pointerup', (e) => {
        if (pressedOutside && isOutside(e, dialog)) dialog.close();
      });
    }
  }

  // ==================== EVENT BINDING ====================

  function bindEvents() {
    api.setUnauthorizedHandler(() => {
      showPairScreen('Your session expired or was revoked. Enter the PIN to pair again.');
    });

    // Pairing form
    $('pair-pin').addEventListener('input', (e) => {
      const digits = e.target.value.replace(/\D/g, '').slice(0, 6);
      if (e.target.value !== digits) e.target.value = digits;
    });
    $('pair-form').addEventListener('submit', async (e) => {
      e.preventDefault();
      showAlert($('pair-error'), '');
      const pin = $('pair-pin').value.trim();
      const clientLabel = $('pair-label').value.trim() || 'LAN Browser';
      if (!/^\d{6}$/.test(pin)) {
        showAlert($('pair-error'), 'Enter the 6-digit numeric PIN.');
        $('pair-pin').focus();
        return;
      }
      const btn = $('pair-submit');
      btn.disabled = true;
      try {
        const res = await api.pair(pin, clientLabel);
        stopLockoutTimer();
        $('pair-lockout').hidden = true;
        $('pair-pin').value = '';
        state.currentSessionId = res?.sessionId || '';
        writeStorage(sessionStorage, SESSION_ID_KEY, state.currentSessionId);
        showAppShell();
        await loadReferenceData();
        await refreshItems();
        announce('Paired successfully');
      } catch (err) {
        if (err?.status === 429) {
          startLockoutCountdown(err.retryAfterSeconds || 60);
        } else {
          showAlert($('pair-error'), err?.message || 'Pairing failed.');
        }
      } finally {
        if (!state.lockoutTimer) btn.disabled = false;
      }
    });

    // Navigation & top bar
    for (const btn of document.querySelectorAll('#primary-nav .nav-tab')) {
      btn.addEventListener('click', () => switchView(btn.dataset.view));
    }
    $('mobile-nav-btn').addEventListener('click', () => {
      const open = $('nav-menu').classList.toggle('is-open');
      $('mobile-nav-btn').setAttribute('aria-expanded', open ? 'true' : 'false');
    });
    $('refresh-all-btn').addEventListener('click', async () => {
      await loadReferenceData();
      if (['home', 'items'].includes(state.activeView)) await refreshItems();
      else if (state.activeView === 'ask') await refreshAsk();
      else if (state.activeView === 'backups') await refreshBackups();
      else if (state.activeView === 'sessions') await refreshSessionsAndStats();
      toast('Refreshed.', 'success');
    });
    $('logout-btn').addEventListener('click', async () => {
      try { await api.logout(); } catch (_) { /* Clear UI state regardless */ }
      showPairScreen('');
    });

    // Shared close behavior for the three toolbar <details> menus
    function bindFilterMenus(menuIds) {
      const menus = menuIds.map((id) => $(id)).filter(Boolean);
      document.addEventListener('click', (e) => {
        const path = e.composedPath();
        for (const menu of menus) {
          if (menu.open && !path.includes(menu)) menu.open = false;
        }
      });
      for (const menu of menus) {
        menu.addEventListener('keydown', (e) => {
          if (e.key !== 'Escape') return;
          menu.open = false;
          menu.querySelector('summary')?.focus();
        });
        menu.addEventListener('toggle', () => {
          if (!menu.open) return;
          for (const other of menus) {
            if (other !== menu && other.open) other.open = false;
          }
        });
      }
    }

    // View mode toggle
    $('view-mode-table').addEventListener('click', () => {
      state.viewMode = 'table';
      writeStorage(localStorage, VIEW_MODE_KEY, 'table');
      renderItems();
    });
    $('view-mode-grid').addEventListener('click', () => {
      state.viewMode = 'grid';
      writeStorage(localStorage, VIEW_MODE_KEY, 'grid');
      renderItems();
    });

    // Items toolbar
    $('items-search').addEventListener('input', (e) => {
      state.filters.q = e.target.value;
      window.clearTimeout(state.searchTimer);
      state.searchTimer = window.setTimeout(() => refreshItems(), 180);
    });
    renderSearchFields();
    $('search-fields-list').addEventListener('change', (e) => {
      const key = e.target.value;
      chooseSearchFields(SEARCH_FIELDS.map(([k]) => k).filter((k) => $('search-fields-list').querySelector(`input[value="${k}"]`).checked));
      $('search-fields-list').querySelector(`input[value="${key}"]`).focus();
    });
    $('search-fields-reset').addEventListener('click', () => {
      chooseSearchFields(STANDARD_FIELDS);
      $('search-fields').querySelector('summary').focus();
    });
    bindFilterMenus(['location-filter-menu', 'label-filter-menu', 'search-fields']);
    $('items-archived-toggle').addEventListener('change', (e) => {
      state.filters.includeArchived = e.target.checked;
      refreshItems();
    });
    const sortSelect = $('items-sort');
    const groupSelect = $('items-group');
    sortSelect.value = state.itemsSort;
    groupSelect.value = state.itemsGroup;
    sortSelect.addEventListener('change', (e) => {
      state.itemsSort = e.target.value;
      writeStorage(localStorage, ITEMS_SORT_KEY, state.itemsSort);
      renderItems();
    });
    groupSelect.addEventListener('change', (e) => {
      state.itemsGroup = e.target.value;
      writeStorage(localStorage, ITEMS_GROUP_KEY, state.itemsGroup);
      renderItems();
    });
    $('clear-filters-btn').addEventListener('click', () => {
      setFilters();
      refreshItems();
    });

    // Item create triggers
    $('new-item-btn').addEventListener('click', () => openItemDrawer(null));
    $('empty-new-item-btn').addEventListener('click', () => openItemDrawer(null));
    $('empty-import-btn').addEventListener('click', () => switchView('import'));
    $('load-more-items-btn').addEventListener('click', () => refreshItems({ append: true }));

    // Bulk bar
    $('select-all-items').addEventListener('change', (e) => {
      state.selectedItemIds.clear();
      if (e.target.checked) {
        for (const it of state.items) state.selectedItemIds.add(it.id);
      }
      renderItems();
    });
    $('bulk-clear-btn').addEventListener('click', () => {
      state.selectedItemIds.clear();
      renderItems();
    });
    $('bulk-move-btn').addEventListener('click', () => {
      runBulkAction('MOVE_LOCATION', { locationId: $('bulk-location-select').value || null });
    });
    $('bulk-add-label-btn').addEventListener('click', () => {
      const labelId = $('bulk-label-select').value;
      if (!labelId) return toast('Create a label first.', 'error');
      runBulkAction('ADD_LABEL', { labelId });
    });
    $('bulk-remove-label-btn').addEventListener('click', () => {
      const labelId = $('bulk-label-select').value;
      if (!labelId) return toast('Select a label first.', 'error');
      runBulkAction('REMOVE_LABEL', { labelId });
    });
    $('bulk-archive-btn').addEventListener('click', () => runBulkAction('SET_ARCHIVED', { archived: true }));
    $('bulk-unarchive-btn').addEventListener('click', () => runBulkAction('SET_ARCHIVED', { archived: false }));
    $('bulk-delete-btn').addEventListener('click', () => runBulkAction('DELETE'));

    // Bulk edit fields dialog
    $('bulk-edit-btn').addEventListener('click', () => {
      if (state.selectedItemIds.size === 0) return;
      $('bulk-edit-title').textContent = 'Edit ' + state.selectedItemIds.size + ' selected item(s)';
      $('bulk-edit-form').reset();
      $('bulk-edit-dialog').showModal();
    });
    $('bulk-edit-cancel').addEventListener('click', () => $('bulk-edit-dialog').close());
    $('bulk-edit-form').addEventListener('submit', async (e) => {
      e.preventDefault();
      const extra = {};
      const m = $('bulk-edit-manufacturer').value.trim();
      const pf = $('bulk-edit-purchase-from').value.trim();
      const cur = $('bulk-edit-currency').value.trim().toUpperCase();
      const pd = $('bulk-edit-purchase-date').value;
      const wd = $('bulk-edit-warranty-date').value;
      if (m) extra.manufacturer = m;
      if (pf) extra.purchaseFrom = pf;
      if (cur.length === 3) extra.currency = cur;
      if (pd) extra.purchaseDate = pd;
      if (wd) extra.warrantyExpiresAt = wd;
      if (Object.keys(extra).length === 0) {
        toast('Fill at least one field to update.', 'error');
        return;
      }
      $('bulk-edit-dialog').close();
      await runBulkAction('UPDATE_FIELDS', extra);
    });

    // Bulk Asset IDs dialog
    $('bulk-asset-id-btn').addEventListener('click', () => {
      if (state.selectedItemIds.size === 0) return;
      $('bulk-asset-id-title').textContent = 'Asset IDs (' + state.selectedItemIds.size + ' selected)';
      $('bulk-asset-id-form').reset();
      $('bulk-asset-id-dialog').showModal();
    });
    $('bulk-asset-cancel').addEventListener('click', () => $('bulk-asset-id-dialog').close());
    $('bulk-asset-id-form').addEventListener('submit', async (e) => {
      e.preventDefault();
      const prefix = $('bulk-asset-prefix').value.trim();
      const overwrite = $('bulk-asset-overwrite').checked;
      $('bulk-asset-id-dialog').close();
      await runBulkAction('ASSIGN_ASSET_IDS', { prefix, overwrite });
    });
    $('bulk-asset-clear-btn').addEventListener('click', async () => {
      $('bulk-asset-id-dialog').close();
      await runBulkAction('CLEAR_ASSET_IDS');
    });

    // Inventory-wide Homebox actions (Storage & Sessions)
    $('action-ensure-asset-ids-btn').addEventListener('click', async () => {
      try {
        const prefix = $('action-asset-prefix').value.trim();
        const res = await api.ensureAssetIds(prefix);
        const n = res?.affectedCount ?? 0;
        toast(n === 0 ? 'All items already have Asset IDs.' : 'Assigned Asset IDs to ' + n + ' item(s).', 'success');
        await refreshItems();
      } catch (err) {
        if (err?.status === 401) return;
        toast(err?.message || 'Failed to generate Asset IDs.', 'error');
      }
    });
    $('action-set-primary-photos-btn').addEventListener('click', async () => {
      try {
        const res = await api.setPrimaryPhotos();
        const n = res?.affectedCount ?? 0;
        toast(n === 0 ? 'All items with photos already have a primary photo.' : 'Set primary photo on ' + n + ' item(s).', 'success');
        await refreshItems();
      } catch (err) {
        if (err?.status === 401) return;
        toast(err?.message || 'Failed to set primary photos.', 'error');
      }
    });

    // Item drawer
    $('item-form').addEventListener('submit', submitItemForm);
    $('item-drawer-close').addEventListener('click', () => $('item-drawer').close());
    $('item-cancel-btn').addEventListener('click', () => $('item-drawer').close());
    $('item-delete-btn').addEventListener('click', deleteEditingItem);
    $('add-custom-field-btn').addEventListener('click', () => {
      const list = $('custom-fields-list');
      const hint = list.querySelector('[data-empty-hint]');
      if (hint) hint.remove();
      const row = createCustomFieldRow('', '');
      list.appendChild(row);
      row.querySelector('[data-cf-key]')?.focus();
    });

    // Rich media upload
    $('media-choose-btn').addEventListener('click', () => $('media-file-input').click());
    $('media-camera-btn').addEventListener('click', () => $('media-camera-input').click());
    for (const id of ['media-file-input', 'media-camera-input']) {
      $(id).addEventListener('change', (e) => {
        handleMediaFilesSelected(e.target.files);
        e.target.value = '';
      });
    }
    wireDropzone($('media-dropzone'), handleMediaFilesSelected);

    // Media viewer
    $('media-prev-btn').addEventListener('click', () => stepMediaViewer(-1));
    $('media-next-btn').addEventListener('click', () => stepMediaViewer(1));
    $('media-viewer-dialog').addEventListener('close', () => {
      clear($('media-viewer-stage'));
    });
    $('media-viewer-dialog').addEventListener('keydown', (e) => {
      if (e.key === 'ArrowLeft') stepMediaViewer(-1);
      else if (e.key === 'ArrowRight') stepMediaViewer(1);
    });

    // Generic dialog close buttons
    for (const btn of document.querySelectorAll('[data-close-dialog]')) {
      btn.addEventListener('click', () => {
        const target = $(btn.dataset.closeDialog);
        if (target?.open) target.close();
      });
    }

    // Locations
    $('new-location-btn').addEventListener('click', () => openLocationDialog());
    $('empty-new-location-btn').addEventListener('click', () => openLocationDialog());
    $('location-form').addEventListener('submit', submitLocationForm);

    // Labels
    initLabelSwatches();
    $('new-label-btn').addEventListener('click', () => openLabelDialog());
    $('empty-new-label-btn').addEventListener('click', () => openLabelDialog());
    $('label-form').addEventListener('submit', submitLabelForm);
    $('label-name').addEventListener('input', syncLabelPreview);
    $('label-color-picker').addEventListener('input', (e) => {
      $('label-color-hex').value = e.target.value;
      syncLabelPreview();
    });
    $('label-color-hex').addEventListener('input', (e) => {
      if (/^#[0-9a-fA-F]{6}$/.test(e.target.value.trim())) {
        $('label-color-picker').value = e.target.value.trim();
      }
      syncLabelPreview();
    });

    // Homebox import
    $('import-choose-btn').addEventListener('click', () => $('import-file-input').click());
    $('import-file-input').addEventListener('change', (e) => {
      const file = e.target.files?.[0];
      if (file) handleImportFile(file);
    });
    wireDropzone($('import-dropzone'), (files) => handleImportFile(files[0]));
    $('import-reset-btn').addEventListener('click', resetImportWizard);
    $('import-cancel-preview-btn').addEventListener('click', resetImportWizard);
    $('import-another-btn').addEventListener('click', resetImportWizard);
    $('import-commit-btn').addEventListener('click', commitHomeboxImport);
    $('import-view-items-btn').addEventListener('click', () => switchView('items'));

    // Backups
    $('ask-form').addEventListener('submit', submitQuestion);
    $('ask-send-btn').addEventListener('click', () => {
      const pending = ask.pending;
      closeAskPreview();
      if (pending) runAsk(pending.question, () => api.sendAiPreview(pending.token));
    });
    $('ask-cancel-btn').addEventListener('click', () => {
      $('ask-question').value = ask.pending?.question || '';
      closeAskPreview();
      $('ask-question').focus();
    });
    $('ask-thread').addEventListener('change', (e) => openAskThread(ask.threads[Number(e.target.value)] || ask.thread));
    $('ask-new-btn').addEventListener('click', () => {
      openAskThread({ title: '', turns: [] });
      $('ask-question').focus();
    });
    $('ask-rename-btn').addEventListener('click', renameAskThread);
    $('ask-delete-btn').addEventListener('click', deleteAskThread);
    $('backup-export-form').addEventListener('submit', checkExportPassphrase);
    $('backup-restore-form').addEventListener('submit', restoreBackup);
    $('sync-now-btn').addEventListener('click', syncNow);
    $('backup-export-frame').addEventListener('load', showExportError);

    // Home & currency settings
    $('home-add-item-btn')?.addEventListener('click', () => openItemDrawer(null));
    $('home-search-form').addEventListener('submit', (e) => {
      e.preventDefault();
      setFilters({ q: $('home-search').value });
      $('home-search').value = '';
      switchView('items');
      $('items-search').focus();
    });
    $('settings-default-currency')?.addEventListener('change', async (e) => {
      try {
        const res = await api.setCurrencySettings(e.target.value);
        state.defaultCurrency = res?.defaultCurrency || e.target.value;
        toast('Default currency updated to ' + state.defaultCurrency);
      } catch (err) {
        showAlert($('sessions-error'), err?.message || 'Could not update default currency');
      }
    });

    // Storage & sessions
    $('sessions-refresh-btn').addEventListener('click', refreshSessionsAndStats);
    $('revoke-all-sessions-btn').addEventListener('click', revokeAllSessions);

    installGlobalDragGuards();
    installDialogLightDismissFallback();
  }

  // ==================== INIT ====================

  bindEvents();
  bootstrap();
})();
