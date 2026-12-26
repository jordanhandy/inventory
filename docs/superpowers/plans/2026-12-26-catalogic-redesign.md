# Catalogic Redesign Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans (or superpowers:subagent-driven-development) to implement this plan task by task. As in Phases 3 and 4, the steps give interfaces, rules and tests rather than full code. Read the spec and the named mockup before each task. Use Ponytail (full) for all code.

**Goal:** Android and the LAN page look like the mockups in `docs/design/catalogic/`, and do the same things as before.

**Architecture:** The palette maps onto Material 3 roles, so screens keep reading `MaterialTheme` and wallpaper colours work by swapping the scheme. A few shared composables replace the hard-coded cards and shapes. The LAN page gets new values for its present CSS tokens, a sidebar frame and an item panel. Pure rules go into small tested functions.

**Tech Stack:** Kotlin 2.4.21, Compose BOM 2024.12.01 (Material 3), Room, Ktor 3.2.5, plain HTML/CSS/JS, Node 24 for the mirror.

**Spec:** `docs/superpowers/specs/2026-12-26-catalogic-redesign-design.md`

## Global Constraints

- No new features. No change to `data/`, `sync/`, `backup/`, `ai/`, API routes, DTOs or stored formats.
- No new library, also not for tests.
- Words: use the table in the spec. "Location" and "Label", never "Place".
- Fonts are unmodified publisher files. No subsetting or converting. No font from another host.
- Text contrast 4.5:1, field borders 3:1, targets 44 px or more.
- New palette by default. Wallpaper colours off by default.
- Logo, launcher icon and favicons stay as they are.
- Functions missing from a mockup stay reachable.
- No version bump.
- Test first: write the test, watch it fail for the expected reason, write the minimum, run everything, commit.
- UI scripts always use `-s emulator-5554`. A physical phone may be attached.

## Review Focus

- On an item page, a tap on any tab must open that tab, not return to the item. The present `saveState`/`restoreState` pattern would bring the item back. Pinned in Task 5.
- Amounts in several currencies, or none in the default currency, never add up or show a wrong symbol. Pinned in Task 4.
- Imported dates such as `2025-3-1`, `unknown` or an empty text do not crash and are shown as they are. Pinned in Task 4.
- Locations with a missing parent or in a cycle stay visible in the tree, on Home and in the headings. Pinned in Tasks 4 and 9.
- An error in a closed editor section opens that section, so saving never fails without a visible reason. Pinned in Task 8.

## Commands

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ANDROID_HOME=/Users/jordanhandy/Library/Android/sdk
./gradlew --parallel --configuration-cache :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --console=plain
./gradlew :app:testDebugUnitTest --tests '*ThemeTest'      # one class
node --check app/src/main/assets/lan-ui/app.js
(cd web-mirror && npm test)
```

Before the first task: 382 unit tests and 57 mirror tests pass.

## Branches

| Stage | Branch | Tasks |
|---|---|---|
| 0 LAN bug | `fix/lan-home-links` | 1 |
| 1 Theme and shared components | `feat/redesign-theme` | 2, 3 |
| 2 Android screens | `feat/redesign-android` | 4 to 11 |
| 3 LAN page and mirror colours | `feat/redesign-lan` | 12 to 15 |

Each stage is one pull request, merged before the next begins. The spec, this plan and `docs/design/catalogic/` go into the pull request of stage 1. Stage 1 alone changes colours and fonts on every screen but no layout.

---

# Stage 0

## Task 1: Repair the Home links on the LAN page

**Files:**
- Modify: `app/src/main/assets/lan-ui/app.js:710`, `:2812`
- Test: `app/src/test/java/com/inventory/app/server/LanWebUiAssetTest.kt`

**Rules:** Line 710 becomes `openItemDrawer(item.id)`, line 2812 `openItemDrawer(null)`.

- [ ] Add a test `home links open the item editor`: `/app.js` does not contain `openItemModal(` and contains `openItemDrawer(item.id)`.
- [ ] Run `--tests '*LanWebUiAssetTest'`. Expect a failure on `openItemModal(`.
- [ ] Change both lines, run again, expect a pass.
- [ ] In headless Chrome (start from `.superpowers/check/webnew.mjs`): `Add item` and a top item on Home open the editor, and no script error appears.
- [ ] Commit `fix: open the item editor from the LAN home page`.

---

# Stage 1: Theme and shared components

## Task 2: Fonts, palette and wallpaper setting

**Files:**
- Create: `app/src/main/res/font/` with `bricolage_semibold.ttf`, `bricolage_bold.ttf`, `plex_sans_regular.ttf`, `plex_sans_medium.ttf`, `plex_sans_semibold.ttf`, `plex_mono_medium.ttf`, `plex_mono_semibold.ttf`
- Create: `app/src/main/assets/licenses/bricolage-ofl.txt`, `app/src/main/assets/licenses/plex-ofl.txt`
- Modify: `ui/theme/Theme.kt`, `ui/theme/DisplaySettings.kt`, `MainActivity.kt`, `ui/about/ThirdPartyLicenses.kt`, `ui/tools/ToolsScreen.kt` (`DisplayCard`)
- Test: create `ui/theme/ThemeTest.kt`; extend `ui/theme/DisplaySettingsTest.kt`, `ui/about/ThirdPartyLicensesTest.kt`

**Font sources:** Bricolage from `ateliertriay/bricolage` at `84745e5b96261ae5f8c6c856e262fe78d1d6efdd`, `fonts/ttf/`. Plex from `IBM/plex` at `73100777cf169aeaf7a71a2648dbc936d1defbaf`, `packages/plex-sans/fonts/complete/ttf/` and `packages/plex-mono/fonts/complete/ttf/`. Licences: `OFL.txt` and `LICENSE.txt` of those repositories. Download into a new empty folder outside the repository, check that each file is a TrueType font, then copy.

**Interfaces, produced:**
- `internal val CatalogicLightColors: ColorScheme`, `internal val CatalogicDarkColors: ColorScheme`
- `val DisplayFont: FontFamily`, `val SansFont: FontFamily`, `val MonoFont: FontFamily`
- `val MonoTag: TextStyle` (Plex Mono 600, 12 sp)
- `InventoryTheme(darkTheme: Boolean = isSystemInDarkTheme(), dynamicColor: Boolean = false, content)`
- `DisplaySettings.wallpaperColors: Boolean`, a Compose state saved under `wallpaper_colors` in the present `display` preferences

**Rules:**
- Values come from the two tables in the spec. Set every `surfaceContainer*` role, `surfaceBright` and `surfaceDim`, so no Material default lilac is left. `surfaceTint` equals `surface`.
- `InventoryShapes`: `extraSmall` 12 (fields, menus), `small` 12, `medium` 14, `large` 18, `extraLarge` 18.
- `MainActivity` passes `container.displaySettings.wallpaperColors`. `MediaCaptureActivity` stays on `dynamicColor = false`.
- The check for Android 12 goes away: `minSdk` is 31.
- `FontFamily.Monospace` in Ask, Labels, LAN server and Backups becomes `MonoFont`.
- For now the switch sits in the present Display card, with the text "Use wallpaper colours".

- [ ] Write `ThemeTest`. It computes WCAG contrast from `Color.luminance()` for both schemes. At least 4.5: `onBackground`/`background`, `onSurface` and `onSurfaceVariant` on `background`, `surfaceContainer` and `surfaceVariant`, `primary` on `background` and `surfaceContainer`, `onPrimary`/`primary`, `onPrimaryContainer`/`primaryContainer`, `onTertiaryContainer`/`tertiaryContainer`, `inverseOnSurface`/`inverseSurface`, `error` on `background` and `surfaceContainer`, `onError`/`error`, `onErrorContainer`/`errorContainer`. At least 3.0: `outline` on `background` and `surfaceContainer`. Also: light `primary` is `#1E45C8` and dark `background` is `#0D1117`.
- [ ] Extend `DisplaySettingsTest`: wallpaper colours are off at first, and a choice survives a new `DisplaySettings`.
- [ ] Extend `ThirdPartyLicensesTest`: "Bricolage Grotesque" and "IBM Plex" are listed with "SIL Open Font License 1.1", and both texts contain `SIL OPEN FONT LICENSE`.
- [ ] Run the three classes. Expect compile errors for the missing names, then failures for the missing entries.
- [ ] Add fonts, licences, colours, type and the setting. Run all tests, lint and build.
- [ ] Emulator: every tab in light and dark mode; the switch changes colours at once and survives a restart; the camera screen is unchanged.
- [ ] Commit `feat: add the Catalogic palette, fonts and wallpaper setting`.

## Task 3: Shared components

**Files:**
- Create: `ui/common/Components.kt`
- Modify: `ui/common/LocationCombobox.kt`, `ui/common/CurrencyDropdown.kt`, and every screen that uses a full-round `Button`, `OutlinedButton`, `FilledTonalButton` or `FilterChip`, or a `surfaceVariant.copy(alpha = …)` card

**Interfaces, produced (all `@Composable`, all with `modifier: Modifier = Modifier`):**
- `Button`, `OutlinedButton`, `FilledTonalButton`: same parameters as the Material ones in use, radius 12, minimum height 48. Screens only change their import.
- `Chip(text: String, selected: Boolean, onClick: () -> Unit, menu: Boolean = false, leading: (@Composable () -> Unit)? = null)`: height 44, radius 12, `inverseSurface` when selected, a down arrow when `menu` is true.
- `HeaderButton(text: String, onClick: () -> Unit, enabled: Boolean = true)`: white, border `outlineVariant`, height 44.
- `Panel(content: @Composable ColumnScope.() -> Unit)`: `surfaceContainer`, radius 14, padding 14.
- `SectionHeading(text: String)`: `headlineSmall`, marked as a heading for screen readers.
- `AssetTag(text: String)`: `MonoTag` on `tertiaryContainer`, radius 6, padding 3 by 7.
- `BluePanel(onClick: (() -> Unit)? = null, content)`: `primary`/`onPrimary` in light mode, `primaryContainer`/`onPrimaryContainer` in dark mode, radius 14.
- `LabeledField(label: String, value: String, onValueChange: (String) -> Unit, error: String? = null, …)`: label above a white field with radius 12. The field carries the label for screen readers and passes on keyboard options, line limits, placeholder and trailing icon.

**Rules:**
- `BluePanel` picks its colours by comparing the brightness of `background`, not with `isSystemInDarkTheme()`, because the camera screen forces dark mode.
- `LocationCombobox` and `CurrencyDropdown` use `LabeledField` and keep their parameters.
- Screens without a mockup keep their layout. Only imports, card colours and radii change.
- Delete local copies that a shared component replaces, for example `EditorSectionCard`, `ReportCard`.

- [ ] There is no new logic to test. Run the present tests first as the baseline.
- [ ] Add the components, then change the screens one file at a time and build after each.
- [ ] Run `grep -rnE 'surfaceVariant\.copy|Color\(0x' app/src/main/java/com/inventory/app/ui`. Expected: only `Theme.kt`, `MediaCaptureActivity.kt` and the delete icon on the black photo viewer.
- [ ] Emulator, light and dark: LAN server, Backups with its form, Web Sync, AI settings, Labels, Import, About. Compare with screenshots from before: same content, same order.
- [ ] Commit `feat: add shared components and apply them to all screens`, open the pull request for stage 1.

---

# Stage 2: Android screens

## Task 4: Rules behind the new layouts

**Files:**
- Create: `ui/common/Presentation.kt`, `app/src/test/java/com/inventory/app/ui/common/PresentationTest.kt`
- Modify: `model/InventoryReport.kt`, `model/Currencies.kt`
- Test: extend `model/InventoryReportTest.kt`, `model/CurrenciesTest.kt`

**Interfaces, produced:**
- `data class ItemGroup(val locationId: String?, val path: String, val items: List<ItemDetail>)`
- `fun groupByLocation(items: List<ItemDetail>, locations: List<Location>): List<ItemGroup>`
- `fun formatDate(raw: String, locale: Locale = Locale.getDefault()): String`
- `LocationReportRow.isTopLevel: Boolean = false`
- `formatMoney(cents, currencyCode, locale, wholeUnits: Boolean = false)`

**Rules:**
- Groups are sorted by path without regard to case; items without a known location come last under "No location". Items keep their incoming order. Paths come from `LocationPathIndex`.
- `formatDate` accepts only ISO dates (`LocalDate.parse`) and returns any other text unchanged.
- A location is top level if it has no parent, or if its parent does not exist.
- `wholeUnits` rounds half up and changes nothing for currencies without decimals.

- [ ] Write tests. Groups: two locations and one item without; order kept inside a group; nested path "Garage › Shelf B"; an item whose location is gone; a cycle; empty list. Dates: `2025-03-14` with `Locale.US` gives `Mar 14, 2025`; `2025-3-1`, `unknown` and an empty text come back unchanged. Report: a root, a child and an orphan give true, false, true. Money: 1482050 cents USD gives `$14,821` with whole units and `$14,820.50` without; JPY is the same both ways.
- [ ] Run, expect compile errors, implement, run again until green.
- [ ] Commit `feat: add grouping, date and amount rules for the redesign`.

## Task 5: Tab bar and Tools

**Mockup:** `Tools.dc.html`, and the tab bar in `Main.dc.html`
**Files:** Modify `ui/navigation/AppNavHost.kt`, `ui/tools/ToolsScreen.kt`

**Interfaces, produced:** `AppTab` without `TOOLS`; `Routes.TOOLS = "tools"`; `ToolsScreen` gets `onBack: () -> Unit`.

**Rules:**
- The tab bar is a row of four texts, 72 dp high plus the system inset, `selectableGroup`, each entry with `Role.Tab`. The selected one has a 28 by 4 bar above it.
- It shows on the four tabs and on `Routes.ITEM_DETAIL`, there with Items selected.
- One function `openTab(tab)` serves the bar and every link that leads to a tab. If an item page is on top, it removes that page first, then navigates as today.
- Tools: three `Panel`s with rows of at least 50 dp, name left, value right, a line between rows but not after the last. Storage, Display and Default currency open a `ModalBottomSheet` with their present controls. An export or storage error still shows.

- [ ] Until Task 6 adds the button on Home, give Home's present title bar a settings action, so that Tools stays reachable in every commit.
- [ ] Build both parts, run all tests.
- [ ] Emulator check of the first line in Review Focus: Home, open an item, tap Home: Home shows. Items, scroll, open an item, tap Items: the list shows at the same position. Open an item, tap Locations, then Items: the list shows. Android's back button works in each case.
- [ ] Emulator: every Tools row opens its target; currency, display mode and wallpaper colours still save; CSV export writes a file.
- [ ] Commit `feat: move Tools behind Home and restyle the tab bar`.

## Task 6: Home

**Mockups:** `Main.dc.html`, `Dark.dc.html`
**Files:** Modify `ui/home/HomeScreen.kt`, `ui/navigation/AppNavHost.kt`, `ui/items/ItemsScreen.kt`

**Interfaces, produced:** `HomeScreen` gets `onSearchClick`, `onOpenTools`, `onAllLocationsClick`; `ItemsScreen` gets `focusSearch: Boolean` and `onSearchFocused: () -> Unit`.

**Rules:**
- Order: title with Tools button, search box, value card, Storage locations, Highest value, then a "More figures" section with units, priced, unpriced, archived, price ranges and the full location list.
- The value card shows `currencyTotals` for the default currency, or zero if there is none, with the code as `MonoTag`. Each other currency gets its own "+ …" line. The large amount shrinks to one line instead of wrapping.
- Storage locations: the first four `locationSummaries` with `isTopLevel` and an ID, in the present order. Amounts per currency are joined with " · ".
- Highest value: all of `topValuedItems`, one card each.
- The search box is a button. It calls `clearFilters()`, opens Items and focuses the search field once.

- [ ] Build it, run all tests.
- [ ] Emulator: with sample data; an empty inventory; only EUR prices with USD as default; no prices; no locations; a total of 9,999,999; 200% text; 360 dp width; dark mode against `Dark.dc.html`.
- [ ] Commit `feat: redesign the home screen`.

## Task 7: Items and item page

**Mockups:** `Items.dc.html`, `Item.dc.html`
**Files:** Modify `ui/items/ItemsScreen.kt`, `ui/items/ItemsViewModel.kt`, `ui/items/ItemDetailScreen.kt`
**Test:** `ui/items/ItemsViewModelTest.kt`

**Interfaces, produced:** `ItemsUiState.selecting: Boolean = false`; `ItemsViewModel.startSelection()`; `isSelectionMode` is `selecting || selectedItemIds.isNotEmpty()`.

**Rules:**
- `clearSelection()` and a finished bulk action set `selecting` to false. A selection begun by long press still ends when the last item is deselected; one begun with `Select` stays open. With nothing selected the bulk buttons are disabled.
- Headings come from `groupByLocation` and show only when the trimmed search text is empty. Each is `MonoTag` in capitals with a yellow bar and marked as a heading; screen readers get the normal path.
- `Location ▾` opens the present location picker plus "All locations"; `Label ▾` opens the label picker plus "All labels". An active chip shows the chosen name. The clear button for filters stays.
- Item page: selected tab in `rememberSaveable`. The `FlowRow` of four add buttons and the tiles move to Attachments, and the progress indicator with them. The primary photo opens the present viewer. The choice of photo follows `ItemCard`; move that rule into one shared function.
- Delete moves into ⋮ and still asks first.
- Dates go through `formatDate`.

- [ ] Write view model tests: `startSelection` turns selection on without items; deselecting the last item keeps it on; `clearSelection` ends it; a bulk action ends it; the long press case ends with the last item.
- [ ] Watch them fail, implement, run again.
- [ ] Emulator: filter by location, label and archived, alone and together; search shows no headings; select, move, add and remove a label, archive, delete; an item without photo, location, asset ID or notes; long names; a photo, video and PDF open; adding a file from each of the four sources.
- [ ] Commit `feat: redesign the items list and item page`.

## Task 8: New item and Edit

**Mockup:** `Add.dc.html`
**Files:** Modify `ui/items/ItemEditorScreen.kt`, `ui/items/FilePicker.kt`, `ui/items/ItemsViewModel.kt`
**Test:** `ui/items/ItemsViewModelTest.kt`

**Interfaces, produced:** `enum class EditorSection { DESCRIPTION, MAKER, PURCHASE, NOTES }`; `ItemValidationErrors.sections: Set<EditorSection>`.

**Rules:**
- `priceError` and `currencyError` belong to `PURCHASE`, `customFieldsError` to `NOTES`.
- Open sections are a saveable set: empty for a new item, all four for Edit. `showErrors` adds `errors.sections` and scrolls to the first field with an error. `Save and add another` closes all again.
- Section headers are buttons of at least 48 dp that announce "expanded" or "collapsed".
- `FilePicker` tiles: Photo, Video (`MODE_VIDEO`), Gallery, Files. Dashed border in `primary` on `primaryContainer`, height 76.
- The save buttons sit in the bottom bar with `imePadding`. The top bar keeps the back arrow. While saving, the button reads "Saving…" and is disabled.
- Draft, files and errors survive when Android recreates the screen, as today.

- [ ] Write tests for `sections`: no error gives an empty set; a price error gives `PURCHASE`; a custom field error gives `NOTES`; a name error gives an empty set.
- [ ] Watch them fail, implement, run again.
- [ ] Emulator: save with a bad price in a closed section; `Save and add another` keeps location and labels; rotate with files chosen; record a video; keyboard open on the last field; edit an existing item.
- [ ] Commit `feat: redesign the item editor`.

## Task 9: Locations

**Mockup:** `Places.dc.html`
**Files:** Modify `ui/locations/LocationsScreen.kt`, `ui/locations/LocationsViewModel.kt`
**Test:** `ui/locations/LocationsViewModelTest.kt`

**Interfaces, produced:** `LocationsViewModel.visibleRows(rows: List<LocationTreeRow>, open: Set<String>): List<LocationTreeRow>` in the companion object.

**Rules:**
- The rows are in tree order with a depth. A row is hidden if any ancestor is closed. The function goes through the list once and skips deeper rows after a closed one.
- The arrow is its own 48 dp button named "Open Garage" or "Close Garage". A row without children keeps the space without an arrow.
- A new child location opens its parent. Indent 24 per level, at most 6 levels.
- An open row has the 5 dp yellow stripe. ⋮ and its four actions stay.

- [ ] Write tests: nothing open shows only roots; an open root shows its children but not their children; a grandchild whose parent is open but whose grandparent is closed stays hidden; cycles and orphans, which the tree puts at depth 0, are visible; an unknown ID in `open` does no harm.
- [ ] Watch them fail, implement, run again.
- [ ] Emulator: add, move and delete; rotate with open branches; a deep tree at 360 dp.
- [ ] Commit `feat: redesign the locations screen`.

## Task 10: Ask

**Mockup:** `Ask.dc.html`
**Files:** Modify `ui/ask/AskScreen.kt`, `ui/ask/ThreadsSheet.kt`

**Rules:**
- `History` and `New` keep their present conditions. A long chat title is cut, not the buttons.
- The answer card holds the text, item links (`AssetTag("#1")` and name), location links and "Inspect prompt", each at least 44 high. Links to deleted items stay disabled.
- The model picker keeps icon, privacy line, problem text and `Set up a model`.
- The three examples are full-width buttons in an empty chat. No "Try next".
- Screen reader announcements stay as they are.

- [ ] Build it, run all tests.
- [ ] Emulator: no model ready; an empty chat; a saved chat (`.superpowers/check/chats.db`); a running and a stopped answer; the keyboard open; the cloud confirmation dialog.
- [ ] Commit `feat: redesign the Ask screen`.

## Task 11: Check all of Android

- [ ] Search the visible texts for "Place". Expected: none.
- [ ] Take screenshots of the eight mockup screens at 390 by 844 dp and compare them side by side with the mockups: order, margins, sizes, colours. Fix differences that the spec does not explain.
- [ ] Go through every screen in light, dark and wallpaper colours, at 200% text and at 360 dp. No cut or overlapping text.
- [ ] `uiautomator dump` on each screen: every clickable element is at least 44 dp in both directions. Fix each exception.
- [ ] TalkBack labels: every button without text has a description.
- [ ] Unit tests, lint and build. Review the diff: nothing under `data/`, `sync/`, `backup/`, `ai/` or `server/` changed.
- [ ] Commit fixes, open the pull request for stage 2, update `docs/HANDOFF.md`.

---

# Stage 3: LAN page and mirror colours

## Task 12: Colours, fonts and controls

**Files:**
- Create: `app/src/main/assets/lan-ui/fonts/` with WOFF2 files for Bricolage 600 and 700, Plex Sans 400, 500 and 600, Plex Mono 600, plus `OFL-Bricolage.txt` and `OFL-Plex.txt`
- Modify: `lan-ui/styles.css`
- Test: `server/LanWebUiAssetTest.kt`

**Sources:** the same commits as in Task 2, folders `fonts/webfonts/` and `packages/*/fonts/complete/woff2/`.

**Rules:**
- Change the values of the present `-light` and `-dark` tokens to the spec's colours. Rules that use tokens then need no change. New tokens: `--tag`, `--tag-text`, `--ink`, `--ink-text`, `--nav`, `--panel-blue`, `--panel-blue-text`, `--accent-soft-text`, each with a light and a dark value.
- `@font-face` with `font-display: swap` and paths under `/fonts/`. System fonts follow in the list.
- `.btn`, `.btn-sm`, `.btn-xs`, `.btn-icon`, `.nav-tab`, `.seg-btn`, `.filter-chip`, tree buttons, fields and selects: `min-block-size: 44px`; icon buttons also 44 wide. Checkboxes keep their size inside a 44 px label.
- `.btn-danger` uses the spec's error colours in place of its own.

- [ ] Write tests: each font returns 200 with `font/woff2` and starts with the bytes `wOF2`; the CSS has no `url(` outside `/fonts/`; both licence files are in the folder; the text pairs of the token table reach 4.5:1 in both modes, read from `styles.css`.
- [ ] Watch them fail, implement, run again.
- [ ] Commit `feat: apply the new palette and fonts to the LAN page`.

## Task 13: Frame and Home

**Mockup:** `WebHome.dc.html`
**Files:** Modify `lan-ui/index.html`, `lan-ui/styles.css`, `lan-ui/app.js` (`switchView`, `renderHomeReport`, `bindEvents`)
**Test:** `server/LanWebUiAssetTest.kt`

**Rules:**
- The header becomes a 220 px sidebar. IDs, `data-view` values and `aria-current` stay. Theme, Refresh and Log out go to its bottom. Below 900 px a slim bar with the menu button and the name remains.
- `Import` in the navigation becomes `Import/Export`, `Home & Reporting` becomes `Home`. Other names stay.
- Home header: form `home-search-form` with field `home-search`, and `Add item`. Submitting copies the text into `state.filters.q` and `#items-search`, clears the other filters including their controls, and calls `switchView('items')`.
- Cards: one per currency, then Items and Locations. "Value by location" has bars for top-level locations in the default currency, relative to the largest. A bar is decoration for screen readers; the number beside it is the information.
- `formatMoney(cents, currency, wholeUnits = false)` as on Android.
- All text goes through `h()` and `textContent`. The present report calculation stays.
- The remaining figures and the full location list follow below.

- [ ] Extend the test for required views: `home-search-form` exists and the nav says `Import/Export`. Watch it fail.
- [ ] Implement, run `node --check` and the tests.
- [ ] Headless Chrome at 1280, 900 and 390 px, light and dark: every view opens; search from Home; menu by keyboard; an empty inventory; three currencies; a location named `<img src=x onerror=alert(1)>`; no script errors.
- [ ] Commit `feat: redesign the LAN page frame and home`.

## Task 14: Items on the LAN page

**Mockup:** `WebItems.dc.html`
**Files:** Modify `lan-ui/index.html`, `lan-ui/styles.css`, `lan-ui/app.js` (`renderLocationSidebar`, `renderLabelFilterBar`, `renderItems`, `renderItemsTable`, `renderItemsGrid`, `bindEvents`)
**Test:** `server/LanWebUiAssetTest.kt`

**Rules:**
- `All locations ▾` and `Labels ▾` are `<details>` menus like the present `Search in`, with the present tree and label chips inside. One shared function closes the three menus on an outside click and on Escape. The button shows the chosen name. The sidebar, its two buttons and `state.sidebarCollapsed` go away.
- `state.previewItemId` names the item in the panel. `renderItemPanel()` reads it from `state.items`; if a reload no longer contains it, the panel closes. No request is made.
- Panel: primary photo through `buildThumbNode`, name, asset ID tag, Location block with full path, serial number, purchase date, warranty, `Edit item`, and a close button. Empty values are left out.
- A click on a name fills the panel and marks the row. `Edit`, `Edit item` and, below 900 px, a click on the name open the editor. The grid view behaves the same way.
- The bulk bar appears with the first ticked item, as today. The panel's row and ticked rows look different: the panel's row has a soft blue fill, ticked rows also have their tick.
- The table shows the full path. Dates use `Intl.DateTimeFormat` with `timeZone: 'UTC'`, so no date moves by a day; other text stays as it is.

- [ ] Extend the asset test: `item-panel` exists, `location-sidebar` does not. Watch it fail.
- [ ] Implement, run `node --check` and the tests.
- [ ] Headless Chrome: every filter alone and combined, `Clear filters`, `Search in`, load more, grid, each bulk action, panel after an edit, a delete and a filter that removes the item, a purchase date with the browser in `America/Toronto`, keyboard only, 390 px.
- [ ] Commit `feat: redesign the LAN items view`.

## Task 15: Remaining views, mirror colours, final check

**Files:**
- Modify: `lan-ui/styles.css`; `web-mirror/public/styles.css`; `web-mirror/src/web.mjs`
- Create: `web-mirror/public/fonts/` with the same files as in Task 12
- Test: `web-mirror/test/web.test.mjs`

**Rules:**
- Mirror: only token values, font families and tag colours change. `index.html` and `app.js` stay.
- `web.mjs` lists each font as its own page with `font/woff2` and adds `font-src 'self'` to the policy in `PAGE_HEADERS`. `FILE_POLICY` stays.
- The present test reads every entry of `public/` as a file and would stop at the new folder. Let it skip folders. The licence texts contain web addresses, so they stay outside that check.
- The Dockerfile already copies all of `public/`.

- [ ] Extend the mirror test: a font returns 200 with `font/woff2` and `nosniff`; the policy has `font-src 'self'`; `/fonts/../../src/main.mjs` returns 404. Watch it fail, implement, run `npm test`.
- [ ] Headless Chrome on the mirror: login, list, item, dark mode, no blocked font.
- [ ] LAN page: go through Locations, Labels, Ask, Import/Export, Backups, Storage & Sessions, the editor, all dialogs, the photo viewer and the pairing page, in both modes at 1280 and 390 px.
- [ ] Measure all visible controls in every view with `getBoundingClientRect()`: at least 44 by 44. For a checkbox its label counts. Fix each exception.
- [ ] Check at 200% browser zoom and with reduced motion. The network log shows no request to another host.
- [ ] All Android tests, lint, build and `npm test`. Review the diff: in `server/` only tests changed.
- [ ] Commit `feat: finish the redesign on the LAN page and mirror`, open the pull request for stage 3, update `docs/HANDOFF.md`.
