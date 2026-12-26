/* Inventory LAN API client — matches ApiDtos.kt & InventoryServerModule.kt verbatim */
(function (global) {
  'use strict';

  class ApiError extends Error {
    constructor(status, message, code, retryAfterSeconds) {
      super(message || 'Request failed (' + status + ')');
      this.name = 'ApiError';
      this.status = status;
      this.code = code || 'error';
      this.retryAfterSeconds = retryAfterSeconds ?? null;
    }
  }

  let onUnauthorizedHandler = null;

  function setUnauthorizedHandler(fn) {
    onUnauthorizedHandler = typeof fn === 'function' ? fn : null;
  }

  async function request(path, options = {}) {
    const {
      method = 'GET',
      body,
      headers = {},
      skipAuthRedirect = false,
    } = options;

    const fetchHeaders = { ...headers };
    let payload = body;
    if (body !== undefined && !(body instanceof FormData)) {
      fetchHeaders['Content-Type'] = 'application/json';
      payload = JSON.stringify(body);
    }

    const res = await fetch('/api/v1' + path, {
      method,
      credentials: 'same-origin',
      headers: fetchHeaders,
      body: payload,
    });

    if (res.status === 204) {
      return null;
    }

    const contentType = (res.headers.get('Content-Type') || '').toLowerCase();
    const isJson = contentType.includes('application/json');
    const data = isJson ? await res.json().catch(() => null) : null;

    if (!res.ok) {
      const retryHeader = res.headers.get('Retry-After');
      const retryFromHeader = retryHeader ? Number.parseInt(retryHeader, 10) : null;
      const retryAfter = data?.retryAfterSeconds ?? (Number.isFinite(retryFromHeader) ? retryFromHeader : null);
      const err = new ApiError(
        res.status,
        data?.error || res.statusText || 'Request failed',
        data?.code || 'error',
        retryAfter,
      );
      if (res.status === 401 && !skipAuthRedirect && onUnauthorizedHandler) {
        onUnauthorizedHandler(err);
      }
      throw err;
    }

    return data;
  }

  function qs(params) {
    const sp = new URLSearchParams();
    Object.entries(params || {}).forEach(([k, v]) => {
      if (v !== undefined && v !== null && v !== '') {
        sp.set(k, String(v));
      }
    });
    const out = sp.toString();
    return out ? '?' + out : '';
  }

  function enc(id) {
    return encodeURIComponent(id);
  }

  global.InventoryApi = {
    ApiError,
    setUnauthorizedHandler,

    health() {
      return request('/health', { skipAuthRedirect: true });
    },

    pair(pin, clientLabel) {
      return request('/auth/pair', {
        method: 'POST',
        body: { pin, clientLabel },
        skipAuthRedirect: true,
      });
    },

    logout() {
      return request('/auth/logout', { method: 'POST', skipAuthRedirect: true });
    },

    listSessions() {
      return request('/auth/sessions');
    },

    revokeSession(id) {
      return request('/auth/sessions/' + enc(id), { method: 'DELETE' });
    },

    revokeAllSessions() {
      return request('/auth/sessions', { method: 'DELETE' });
    },

    getStats({ skipAuthRedirect = false } = {}) {
      return request('/stats', { skipAuthRedirect });
    },

    listItems({ q, fields, locationId, labelId, archived, updatedSince, limit = 200, offset = 0 } = {}) {
      return request('/items' + qs({ q, fields, locationId, labelId, archived, updatedSince, limit, offset }));
    },

    getItem(id) {
      return request('/items/' + enc(id));
    },

    createItem(payload) {
      return request('/items', { method: 'POST', body: payload });
    },

    updateItem(id, patch) {
      return request('/items/' + enc(id), { method: 'PATCH', body: patch });
    },

    deleteItem(id) {
      return request('/items/' + enc(id), { method: 'DELETE' });
    },

    bulkItems(payload) {
      return request('/items/bulk', {
        method: 'POST',
        body: payload,
      });
    },

    ensureAssetIds(prefix = '') {
      return request('/actions/ensure-asset-ids', {
        method: 'POST',
        body: { prefix },
      });
    },

    setPrimaryPhotos() {
      return request('/actions/set-primary-photos', {
        method: 'POST',
      });
    },

    uploadAttachment(itemId, file, { title = '', isPrimary = false } = {}) {
      const fd = new FormData();
      fd.append('title', title);
      fd.append('isPrimary', isPrimary ? 'true' : 'false');
      fd.append('file', file, file.name);
      return request('/items/' + enc(itemId) + '/attachments', {
        method: 'POST',
        body: fd,
      });
    },

    updateAttachment(id, patch) {
      return request('/attachments/' + enc(id), { method: 'PATCH', body: patch });
    },

    deleteAttachment(id) {
      return request('/attachments/' + enc(id), { method: 'DELETE' });
    },

    listLocations({ limit = 500, offset = 0 } = {}) {
      return request('/locations' + qs({ limit, offset }));
    },

    createLocation(payload) {
      return request('/locations', { method: 'POST', body: payload });
    },

    updateLocation(id, patch) {
      return request('/locations/' + enc(id), { method: 'PATCH', body: patch });
    },

    deleteLocation(id) {
      return request('/locations/' + enc(id), { method: 'DELETE' });
    },

    listLabels({ limit = 500, offset = 0 } = {}) {
      return request('/labels' + qs({ limit, offset }));
    },

    createLabel(payload) {
      return request('/labels', { method: 'POST', body: payload });
    },

    updateLabel(id, patch) {
      return request('/labels/' + enc(id), { method: 'PATCH', body: patch });
    },

    deleteLabel(id) {
      return request('/labels/' + enc(id), { method: 'DELETE' });
    },

    getAiProviders() {
      return request('/ai/providers');
    },

    askAi(question, history) {
      return request('/ai/query', { method: 'POST', body: { question, history } });
    },

    sendAiPreview(confirmToken) {
      return request('/ai/query', { method: 'POST', body: { confirmToken } });
    },

    getBackupStatus() {
      return request('/backups/status');
    },

    getSyncStatus() {
      return request('/sync/status');
    },

    syncNow() {
      return request('/sync/now', { method: 'POST' });
    },

    restoreBackup(file, passphrase) {
      const fd = new FormData();
      fd.append('confirm', 'true');
      fd.append('passphrase', passphrase || '');
      fd.append('file', file, file.name);
      return request('/backups/restore', { method: 'POST', body: fd });
    },

    previewHomeboxImport(file) {
      const fd = new FormData();
      fd.append('file', file, file.name);
      return request('/import/homebox/preview', {
        method: 'POST',
        body: fd,
      });
    },

    commitHomeboxImport(importToken, conflictMode) {
      return request('/import/homebox/commit', {
        method: 'POST',
        body: { importToken, conflictMode },
      });
    },

    getCurrencySettings() {
      return request('/settings/currency');
    },

    setCurrencySettings(defaultCurrency) {
      return request('/settings/currency', {
        method: 'PUT',
        body: { defaultCurrency },
      });
    },

    homeboxExportUrl() {
      return '/api/v1/export/homebox.csv';
    },
  };
})(window);
