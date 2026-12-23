# Phase 3 Design: Privacy-First AI

**Issues:** #17, #19, #10, #12 (Milestone 3)
**Status:** Approved 2026-12-22
**Depends on:** Phase 2, for the Keystore helper and the rule that `ai.*` settings stay out of backups

## Goal

The user asks questions such as "Where is my soldering iron?" or "Total value of garage tools?" and gets a grounded answer with links to the items. Processing is on-device by default. Cloud use is opt-in and redacted.

## Decisions

1. **LiteRT-LM runs Qwen, not MediaPipe.** MediaPipe LLM Inference is reported to be maintenance-only. LiteRT-LM reads `.litertlm` files, so GGUF files are not supported.
2. **A toolchain upgrade comes first, as its own commit.** LiteRT-LM 0.21.0 depends on Kotlin 2.4.0 libraries; this project uses Kotlin 2.1.0. Kotlin, KSP, and probably AGP, Gradle and Room must move together. All existing tests must pass before AI code starts.
3. **The app computes numbers; the model only phrases them.**
4. **Strict mode hides every custom field unless the user marks its key shareable.** Issue #17 asks for a list of sensitive keys. An allowlist is safer, because a forgotten key stays private.
5. **No in-app model download.** The user imports a file. Issue #19 lists download as optional.

## Retrieval

- Drop stop words from the question, search each remaining term separately, and rank items by matches. The current search requires all terms to match, which fails on full sentences.
- Match location and label names, including nested locations.
- Compute counts, value totals and expiring warranties over the full inventory, not only the top results. Value is price times quantity, totalled per currency.
- Send at most 12 items, trimmed to the provider's input budget. Items carry short references such as `[#1]`, mapped locally to real IDs.

## Redaction

| Data | On-device | Cloud (Strict) |
|---|---|---|
| Item name, description, manufacturer, model, quantity, labels, dates | Sent | Sent |
| Serial number, asset ID, prices and totals, vendor, location names | Sent | Placeholder, such as `[SERIAL_1]` |
| Custom fields | Sent | Placeholder unless marked shareable |
| Notes | Sent | Removed |
| Media, filenames, EXIF, real IDs | Never sent | Never sent |

- Known sensitive values are also replaced wherever they appear in other text, including the user's question.
- Placeholders in the answer are restored on the device. The streaming decoder holds back text from an open `[` so a split placeholder is never shown half-restored.
- **Limit:** a secret typed into an item name or description that matches no sensitive field is still sent. The settings screen says so, and the preview shows the exact text.

## Providers

`AiModelProvider` has `id`, `displayName`, `isOnDevice`, `availability()` and `generate(prompt): Flow<String>`.

- **Gemini Nano:** ML Kit GenAI Prompt API 1.0.0. Unsupported devices report `Unavailable(reason)`.
- **Local Qwen:** LiteRT-LM on `arm64-v8a` and `x86_64`; other ABIs report unavailable. The model is loaded on first use and released when idle or under memory pressure.
- **OpenRouter:** off by default, using the user's own key. It uses the platform HTTPS client, so no HTTP library is added. Requests ask OpenRouter to exclude providers that retain data. The key is Keystore-encrypted and is never logged, backed up or returned by the API.

The app never falls back from an on-device provider to a cloud one. If the chosen provider is unavailable, it says why.

Redaction happens in one shared query engine. The OpenRouter provider accepts only a redacted-prompt type, so unredacted text cannot be passed to it by mistake.

**Model manager:** imports a file through the system picker, checks free storage, shows its SHA-256 and compares it with one the user supplies, and stores it in `filesDir/models/`. It checks available memory before loading. Models can be deleted and are excluded from backups.

**Open risk, ML Kit diagnostics:** the ML Kit package depends on Google's data transport libraries, which can send usage diagnostics. Issue #19 requires zero network calls during inference. The plan is to disable that transport in the manifest and confirm it with a traffic check on a supported phone. The user accepts Nano on the condition that only diagnostic data can leave the device. If the check shows inventory text or prompts leaving, Nano is dropped. Until confirmed, Gemini Nano is labelled "On-device, Google may collect usage diagnostics" rather than "Offline".

**To confirm on a phone:** whether Gemini Nano works for LAN requests while the app is in the background. If not, the web UI shows a clear error.

## Safety

Inventory text may contain instructions, for example from an imported file. The model has no tools and cannot change data. Citations are accepted only for items that were in the prompt, and answers render as plain text.

## Interfaces

**Android:** a fifth navigation tab, Ask, with streamed answers, item and location links, a provider selector and a privacy badge. "Inspect prompt" shows the exact text. Optional confirm-before-send applies to cloud requests. AI settings live under Tools. Chat history stays in memory, and the last two turns are included for follow-ups after being redacted again.

**LAN API:**

- `GET /api/v1/ai/providers`: availability and privacy mode, with no key.
- `POST /api/v1/ai/query`: answer, citations and redaction summary. With confirm-before-send on, the first call returns the preview and a one-time token; the second call sends exactly that prompt.

The web UI gains an Ask AI panel. Settings and keys are managed only on the phone.

## Tests

- Retrieval on full-sentence questions, nested locations, and exact totals with mixed currencies.
- Redaction: no serial, price, vendor, location, note or private field value appears in the outgoing request body, including when repeated in a description or question.
- Placeholders split across stream chunks.
- Provider selection, no cloud fallback, storage and memory guards, model file cleanup.
- OpenRouter against a local test server: auth header, streaming, 401, 429, timeout, offline.
- ViewModel states and Ktor route tests, including auth and key absence.
- Real Gemini Nano and Qwen output needs a physical phone and is not covered by automated tests.
