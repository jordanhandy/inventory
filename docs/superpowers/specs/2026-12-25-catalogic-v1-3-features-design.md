# Catalogic v1.3 Features Design (#52–#57)

## Scope
Six GitHub issues implemented together on branch `feat/v1.3-features`:
- **#52** Searchable location combobox for available locations (Android + LAN web UI)
- **#53** Currency dropdown and price field on items (Android + LAN web UI + Web Mirror formatting)
- **#54** Default currency setting in Settings (Android + LAN web UI)
- **#55** Home page and reporting center for assets, pricing, and locations (Android + LAN web UI + Web Mirror)
- **#56** Collapsible licenses on About screen (Android)
- **#57** Homebox-compatible CSV export with full metadata (Android + LAN web UI)

## Architecture
No Room schema migration (database stays v1). All new settings live in `sync_meta` (`CurrencySettingsStore`), and all reporting/formatting/export logic lives in pure, unit-tested Kotlin (`model/`, `importer/`) and JS (`web-mirror/src/`).

### 1. Pure Domain & Data Layer
- **`model/LocationPaths.kt`**: Builds hierarchical path labels (`Home › Office › Desk`) and Homebox slash paths (`Home / Office / Desk`) with cycle protection, plus case/accent-insensitive location filtering using existing `ItemSearch` folding.
- **`model/Currencies.kt`**: Curated list of ~30 common ISO 4217 currencies (code, symbol, display name, minor-unit decimals for zero-decimal currencies like JPY/KRW) + `formatMoney(cents, currency)` and `parsePriceInput(text, currency)`. Fallback handles any valid 3-letter ISO code from imported data.
- **`data/CurrencySettingsStore.kt`**: Persists `settings.default_currency` in `sync_meta` (default `"USD"`), exposes `Flow<String>` and `get()`/`set(code)`.
- **`model/InventoryReport.kt`**: Pure report calculator over active items, locations, and labels:
  - Asset summary: total items, total units (`sum(quantity)`), priced items, unpriced items, archived items, total locations, total labels.
  - Currency totals: grouped by currency code, default currency first, never mixing currencies.
  - Pricing tiers: `Unpriced`, `< 100`, `100–499`, `500–999`, `1,000+` (by item unit price in major units) with item count and totals per currency, plus Top-valued items (top 8 by line value `price * max(quantity, 1)`).
  - Location breakdown: per-location direct + recursive subtree item count, unit count, and currency totals, plus Unassigned bucket.
- **`importer/HomeboxCsvExporter.kt`**: RFC 4180 UTF-8 CSV writer validated against Homebox (`sysadminsmedia/homebox` / `homebox.software`) `HB.*` schema:
  - Columns: `HB.import_ref`, `HB.name`, `HB.location`, `HB.labels`, `HB.quantity`, `HB.description`, `HB.asset_id`, `HB.manufacturer`, `HB.model_number`, `HB.serial_number`, `HB.purchase_price`, `HB.purchase_from`, `HB.purchase_time`, `HB.warranty_expires`, `HB.notes`, `HB.archived`, plus `HB.field.Currency` and sorted `HB.field.<Name>` custom field columns.
  - `HB.import_ref` uses `item.homeboxId ?: item.id` (max 100 chars).
  - `HB.location` uses ` / ` path separator; `HB.labels` uses `;` delimiter.
  - `HomeboxCsvParser` updated to recognize `HB.field.<Name>` (and `HB.field.Currency` → item `currency`) and `HB.import_ref` for lossless round-tripping.

### 2. LAN Server API (`server/InventoryServerModule.kt`, `server/ApiDtos.kt`)
- `GET /api/settings/currency` → `{"defaultCurrency":"USD"}`
- `PUT /api/settings/currency` → validates 3-letter code, saves to `CurrencySettingsStore`, returns updated setting.
- `GET /api/export/homebox.csv` → streams UTF-8 CSV with `Content-Disposition: attachment; filename="catalogic-homebox-export.csv"`.

### 3. Android UI
- **Navigation (`AppNavHost.kt`)**: Bottom bar becomes 5 tabs: `Home`, `Items`, `Locations`, `Ask`, `Tools` (`Home` is start destination). `Server` moves to a route under `Tools` (`Routes.SERVER`).
- **Home (`ui/home/HomeScreen.kt`, `HomeViewModel.kt`)**: KPI summary cards, quick actions (`Add item`, `Browse items`), Valuation by currency, Pricing tiers & Top-valued items (tap → item detail), Location breakdown (tap → Items filtered to location).
- **Location Combobox (`ui/common/LocationCombobox.kt`)**: Editable `ExposedDropdownMenuBox` with live search over name + full path, "None" option, and clear button. Wired into `ItemEditorScreen`, `ItemsScreen` (filter + bulk move dialog), and `LocationsScreen` (parent location picker).
- **Currency Picker (`ui/common/CurrencyDropdown.kt`)**: Dropdown of curated ISO currencies paired with Price field in `ItemEditorScreen`, and Default Currency card in `ToolsScreen` (next to Display). New items and "Save and add another" initialize currency from `CurrencySettingsStore`.
- **Tools (`ToolsScreen.kt`, `ToolsViewModel.kt`)**: Add `LAN Server` card (with live running/stopped status), `Default Currency` selector card, and `Export for Homebox (CSV)` action using SAF `CreateDocument("text/csv")`.
- **About (`ui/about/AboutScreen.kt`)**: Collapsible expandable sections for "Third-party licenses" and "Notices from included libraries", collapsed by default with counts and expand/collapse chevron.

### 4. LAN Web UI & Web Mirror
- **LAN Web UI (`app/src/main/assets/lan-ui/`)**:
  - New default `Home` tab with asset summary, currency valuation, pricing tiers, top items, and location breakdown (click-through to Items/Locations).
  - Searchable location combobox in item modal, items filter bar, and location parent selector.
  - Currency `<select>` paired with price input in item modal; Default Currency selector in Tools tab synced with `/api/settings/currency`; Homebox CSV export download button in Tools tab.
- **Web Mirror (`web-mirror/`)**:
  - Consistent `Intl.NumberFormat` currency formatting using each item's `currency`.
  - Home / Reporting summary view showing asset counts, value by currency, pricing tiers, top items, and location breakdown (read-only, click-through to filtered items).
