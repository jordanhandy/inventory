# Catalogic Redesign Design

**Status:** Approved 2026-12-26
**Mockups:** `docs/design/catalogic/*.dc.html` (source of truth for layout, colours, type and spacing). `previews/*.png` show them with partly substituted fonts. `canvas.json` names each screen.

## Goal

Android and the LAN page get the look and layout of the mockups. The app does the same things as before. Nothing changes in data, sync, backup or server behaviour. Figures in the mockups are sample data.

## Decisions

1. **Items filters.** `Location ▾` and `Label ▾` open the filters that exist today. `Archived` stays a toggle. The mockup's `Value` chip is left out. The list gets location headings, sorted by path, with "No location" last. Inside a heading the order stays newest change first. With a search text there are no headings and the best match stays first.
2. **`Select` button** on Items starts the existing selection mode. The long press stays.
3. **Locations tree.** An arrow opens and closes a branch; a location without children has no arrow. A tap on the row shows its items, as today. The ⋮ menu stays.
4. **Home** follows the mockup. The figures it omits come below: units, priced, unpriced and archived counts, price ranges, all top items and the full location list.
5. **Asset ID** is a normal, empty field on New item. No number is generated.
6. **Ask** keeps its three fixed examples, shown only in an empty chat.
7. **LAN Items** gets a read-only panel for the clicked item, with `Edit item`. It uses the row that is already loaded and makes no new request.
8. **LAN Items toolbar.** `All locations ▾` replaces the sidebar. Checkboxes, photo, labels, grid view and `Search in` stay. Bulk actions appear when something is selected.
9. **LAN Home search** is labelled "Search items" and opens Items with the results.
10. **Web mirror** gets the new colours and fonts only. Its layout and words stay.
11. **Logo, launcher icon and favicons** stay teal (`#0F6B6E`).
12. **LAN Home bug.** `Add item` and the top-item links call `openItemModal`, which does not exist. This is fixed first, in its own pull request.

## Words

Core words follow Homebox. Where a mockup differs, Homebox wins. The words were checked against Homebox's English text file (v0.21.0 and the main branch on 2026-12-26).

| Mockup | Used |
|---|---|
| Places, Place, All places, + Place | Locations, Location, All locations, + Location |
| Where things are | Storage locations |
| Recorded value | Total value |
| Lives in | Location |
| Files (3) | Attachments (3) |
| Model, Serial, Price | Model number, Serial number, Purchase price |
| Purchased, Warranty until | Purchase date, Warranty expires |
| Maker, model, serial | Manufacturer, model number, serial number |
| Import and export | Import/Export |
| Search name, serial, place… | Search items |

- The app keeps sentence case ("Serial number"), where Homebox writes "Serial Number".
- The names in `Search in` do not change; three code bases and a test share them.
- **Labels stay "Labels".** Homebox renamed labels to "Tags" in v0.23. The mockups, the app, its API and the `HB.labels` CSV column all say labels.
- API paths, database fields, CSV columns and backup files do not change.

## Theme

### Colours

| Role | Light | Dark | Material role |
|---|---|---|---|
| Page | `#F2F4F7` | `#0D1117` | `background`, `surface` |
| Card, bar, dialog, menu | `#FFFFFF` | `#161D27` | every `surfaceContainer*` |
| Text | `#101828` | `#EEF2F8` | `onBackground`, `onSurface` |
| Muted text | `#4A5568` | `#A9B4C4` | `onSurfaceVariant`, `secondary` |
| Accent | `#1E45C8` | `#8FAAFF` | `primary` |
| Text on accent | `#FFFFFF` | `#0D1117` | `onPrimary` |
| Accent hover (web) | `#16349A` | `#B8C9FF` | none |
| Soft accent | `#E6ECFC` | `#1B2C66` | `primaryContainer`, `secondaryContainer` |
| Text on soft accent | `#16349A` | `#FFFFFF` | `onPrimaryContainer`, `onSecondaryContainer` |
| Tag, add button, location stripe | `#FFCE1F` | `#FFCE1F` | `tertiaryContainer` |
| Text on tag | `#101828` | `#101828` | `onTertiaryContainer` |
| Selected chip, question bubble | `#101828` | `#EEF2F8` | `inverseSurface` |
| Text on selected chip | `#FFFFFF` | `#0D1117` | `inverseOnSurface` |
| Row line, neutral fill | `#E6E9F0` | `#2A3444` | `surfaceVariant` |
| Card and chip border | `#D9DEE7` | `#2A3444` | `outlineVariant` |
| Field border | `#7A8598` | `#6B7A90` | `outline` |
| Error | `#B42318` | `#FF8A80` | `error` |
| Text on error | `#FFFFFF` | `#0D1117` | `onError` |
| Error box, its text | `#FDECEB`, `#B42318` | `#3A1A18`, `#FFB4AB` | `errorContainer`, `onErrorContainer` |

- The blue value card and the Location block use accent with text-on-accent in light mode, and soft accent with white in dark mode, as `Dark.dc.html` shows.
- **Two deviations from the mockups.** The field border is `#7A8598`, not `#8A94A6`, because `#8A94A6` reaches only 2.78:1 on the page. Selected states in dark mode are derived; the mockup shows only Home.
- `Dark.dc.html` has no error, field or selected colours. The values above were measured: all text pairs reach at least 4.5:1, field borders at least 3:1.
- The yellow stripe has little contrast on white (1.49:1), so it never carries meaning alone. An open location also has a turned arrow.
- The LAN sidebar is `#101828` in light mode and `#161D27` in dark mode, with white text. The active entry is yellow with dark text.
- Label colours chosen by the user do not change.

### Type

| Use | Font | Material style |
|---|---|---|
| Total value | Bricolage Grotesque 700, 38 | `displaySmall` |
| Page title | Bricolage Grotesque 700, 28 | `titleLarge` |
| Item name on its page | Bricolage Grotesque 700, 26 | `headlineMedium` |
| Section heading, dialog title | Bricolage Grotesque 600, 18 | `headlineSmall` |
| Row title | IBM Plex Sans 600, 16 | `titleMedium` |
| Body | IBM Plex Sans 400, 15 and 14 | `bodyLarge`, `bodyMedium` |
| Second line | IBM Plex Sans 400, 13 | `bodySmall` |
| Buttons and chips | IBM Plex Sans 500, 14 | `labelLarge` |
| Tags, location headings, currency code | IBM Plex Mono 600, 12 | `MonoTag` |

Sizes are `sp` on Android and `px` on the web. Text in scripts the fonts lack falls back to the system font.

### Fonts

- Android: unmodified static TTF files in `res/font`. Web: the publishers' own WOFF2 files.
- Plex files come from IBM's repository, Bricolage files from its authors'. "Plex" is a reserved font name, so the files must not be subset or converted.
- Both use the SIL Open Font License 1.1. The licence texts go next to the web fonts and into About.
- No font is loaded from another host.

### Shapes and sizes

Radius: tag 6, fields and buttons 12, cards 14, value card and add button 18. Page margin 20 on phones. Header buttons, chips and all web controls are at least 44 high. The Android minimum stays 48 where Material adds it.

### Wallpaper colours

Tools, Display gets a switch "Use wallpaper colours", off by default, also for people who update. It applies at once. When it is on, Material You supplies every role, including the yellow one. The camera screen always uses the app's dark colours.

## Android screens

**Navigation.** Four text tabs: Home, Items, Locations, Ask. The selected one has a blue bar above its name. Tools opens from the button on Home and has a back arrow. The tab bar also shows on the item page, where Items is selected.

**Home** (`Main`, `Dark`). Search box (clears the filters, opens Items and focuses the search), value card, Storage locations (the four top-level locations with the highest value), Highest value, then the remaining figures from decision 4. The value card shows the default currency large and every other currency as "+ …" below. Currencies are never added together. Totals on Home are rounded to whole units; item prices keep their cents. Yellow add button. Empty, loading and error states stay.

**Items** (`Items`). Title, `Select`, search with the `Search in` button, chips, headings, rows. A row shows photo, name, "label · Qty n" and the asset ID tag. Price, attachment count and an Archived tag stay on the second line. During a search the second line also names the location.

**Item page** (`Item`). Back, `Edit`, and ⋮ with Delete. Primary photo, or the item icon if there is none. Name and asset ID tag. The Location block with the full path; without a location it is left out. Three tabs:
- Details: description, labels, table, custom fields.
- Attachments (n): the existing add buttons and tiles.
- Notes: the text, or "No notes".

Dates are shown in the phone's format ("Mar 14, 2025"). Imported text that is not a date is shown as it is.

**Locations** (`Places`). Title, `+ Location`, count line, tree from decision 3. All branches start closed; open ones survive rotation. A row shows the total count, and "n here · m total" when they differ. The floating button goes away, because `+ Location` replaces it.

**New item and Edit** (`Add`). Four tiles: Photo, Video, Gallery, Files. Video opens the camera in its existing video mode. Name, Location, Quantity and Asset ID are always visible. Four sections open and close: "Description and labels" (with Archived), "Manufacturer, model number, serial number", "Purchase and warranty", "Notes and custom fields". They start closed for a new item and open when editing. An error inside a closed section opens it. `Save and add another` and `Save item` sit at the bottom, above the keyboard. Edit has only `Save item`.

**Ask** (`Ask`). Buttons `History` and `New`, model picker as a full-width button with its privacy line, dark question bubble, answers on a card. Links to items show `#1` as a yellow tag. The send button is a blue square.

**Tools** (`Tools`). Three groups of rows with the current value at the right:
- Your data: Backups, LAN server, Web sync.
- Import/Export: Homebox import, Export for Homebox.
- Set up: Labels, AI assistant, Default currency, Display, Storage, About.

Default currency, Display and Storage open a sheet with their present controls. Values are only shown if the app already knows them: LAN server state, label count, currency, display mode, media size.

**Other screens** (LAN server, Backups, Web Sync, AI settings, Labels, Import, About, camera, viewers, dialogs) keep their layout and take the theme and shared components.

## LAN page

**Frame** (`WebHome`). Sidebar of 220 px with name, eight entries, and at its bottom theme, Refresh and Log out. Below 900 px it becomes the present menu.

**Home.** One card per currency plus Items and Locations. "Value by location" shows top-level locations in the default currency. "Items by price", "Highest value", then the remaining figures.

**Items** (`WebItems`). Search and `Add item` beside the title. Toolbar from decision 8. Table and panel side by side; the clicked row is highlighted. A click on the name fills the panel, `Edit` still opens the editor. Below 900 px a click on the name opens the editor, as today, because there is no room for the panel.

**Other views** keep their layout and take the theme.

## Accessibility

- Text contrast is at least 4.5:1 in both modes, checked by tests on the colour tables.
- Targets are at least 44 px in both directions, measured in a browser and on the emulator.
- Tabs, chips, arrows and tree rows announce their role and state.
- The layout holds at 200% text and on a 360 dp wide phone.
- Motion respects the reduced-motion setting, as today.

## Testing

Pure rules get unit tests: colours, headings, tree visibility, dates, amounts, the wallpaper setting, fonts and licences. The project has no Compose UI test library, and this work adds none. Screens are compared with the mockups on the emulator, and the LAN page in headless Chrome, in light and dark mode.

## Not included

Sorting by value, grouping by label, generated asset IDs, generated questions, search over locations and labels, a new logo, a version bump.
