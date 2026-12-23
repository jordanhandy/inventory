# Phase 3 Privacy-First AI Implementation Plan

> **For agentic workers:** Use superpowers:executing-plans. The user chose Native execution: one agent implements inline, one fresh reviewer checks the whole branch at the end. The steps below give interfaces, rules and tests rather than full code, because the plan's author is also its executor.

**Goal:** Answer questions about the inventory with links to items, on-device by default, with opt-in redacted cloud use.

**Architecture:** A new `ai/` package. `InventoryRetriever` picks items and computes exact numbers. `PlainPrompt` and `RedactedPrompt` are different types, so a cloud provider cannot receive unredacted text. `AiQueryEngine` is shared by the Android Ask tab and the LAN API.

**Tech Stack:** Kotlin 2.4.21, LiteRT-LM 0.21.0, ML Kit GenAI Prompt 1.0.0, platform `HttpsURLConnection`, Compose, Ktor.

**Spec:** `docs/superpowers/specs/2026-12-22-phase3-privacy-first-ai-design.md`

## Global Constraints

- No fallback from an on-device provider to a cloud provider.
- Never sent: media, filenames, EXIF, real IDs.
- The OpenRouter key is never logged, backed up, or returned by the API or the settings screen.
- At most 12 items per prompt, trimmed to the provider's token budget. Redact before truncating, so a cut value cannot slip past a match.
- The app computes counts, totals and warranty dates. The model only phrases them.
- Citations are accepted only for items in the prompt. Answers render as plain text.
- New dependencies: `litertlm-android` and `genai-prompt` only.
- Each task: failing test, watch it fail, minimum code, all green, commit.

## Review Focus

- A sensitive value written differently in free text ("sn abc 123" for "ABC-123", "$1,299.00" for 129900 cents, "Garages" for "Garage") is still replaced.
- A sensitive value that sits on a truncation boundary does not leak its first half.
- A question with no matching item sends no unrelated items.
- Settings change between preview and confirmation (cloud turned off): the confirmed request does not go out.
- Cancelling an answer stops the network request or the local generation, and the next question works.

## Decisions made while planning

- Retrieval matches in memory rather than through FTS. Exact totals already need the full inventory, so a second query path adds nothing. Matching is word-prefix, like the FTS search.
- One local model at a time. Importing another replaces it.
- When no provider has been chosen, the first ready on-device provider is used; never a cloud one.
- Confirm-before-send starts on.
- The browser uses the provider selected on the phone. It cannot choose another.

## Task 1: Retrieval and exact facts (#17)

**Files:** `ai/InventoryRetriever.kt`, `ai/InventoryRetrieverTest.kt`

**Produces:** `ItemContext(detail, path: List<String>)`, `Facts(name: String?, locationPath, items, units, totals: Map<String, BigDecimal>, unpriced)`, `Retrieval(items, matchCount, facts, warranties, inventory)`, `InventoryRetriever(repository, today).retrieve(question, previousQuestion)`.

**Tests:** full-sentence question; plural finds singular; nested location includes children; label match; totals per currency are price times quantity; archived items are findable but not counted; no match sends no items; follow-up uses the previous question; expiring warranties; highest priced; at most 12 items while `matchCount` is exact.

## Task 2: Prompts and redaction (#17)

**Files:** `ai/Redactor.kt`, `ai/Prompts.kt`, tests for both.

**Produces:** `Redactor(inventory, shareableFields)`, `PlainPrompt.build(...)`, `RedactedPrompt.build(...)`, `AiPrompt { system, user, items, summary, restore }`, `StreamRestorer`, `citationsIn(answer, prompt)`.

**Tests:** the spec's redaction list; every line of Review Focus items 1 and 2; shareable fields; notes; history is redacted again; split placeholders; an unclosed `[` is flushed at the end; budget trimming; citations outside the prompt are dropped.

## Task 3: Settings, engine and providers' contract (#19)

**Files:** `ai/AiSettings.kt`, `ai/AiProviders.kt`, `ai/AiQueryEngine.kt`, tests.

**Produces:** `AiSettings`, `AiSettingsStore`, `OnDeviceProvider`, `CloudProvider`, `Availability`, `AiException(reason, message)`, `AiQueryEngine.prepare(question, history)` and `run(prepared): Flow<AiAnswer>`.

**Tests:** no cloud fallback; default is the first ready on-device provider; disabled cloud after preview is refused; exact prompt is sent; empty answers are an error.

## Task 4: OpenRouter (#10)

**Files:** `ai/OpenRouterProvider.kt`, `ai/OpenRouterProviderTest.kt` (real CIO server).

**Tests:** auth header, body with `data_collection: deny` and `zdr: true`, comment lines, streaming, errors inside the stream, 401, 402, 404, 429, 5xx, timeout, offline, cancellation closes the connection, no redirect, error text never contains the key.

## Task 5: Local model and Gemini Nano (#19)

**Files:** `ai/LocalModelStore.kt`, `ai/LocalQwenProvider.kt`, `ai/LiteRtRuntime.kt`, `ai/GeminiNanoProvider.kt`, manifest, Gradle, tests.

**Tests:** import, wrong file type, SHA-256 mismatch, low storage, failed copy leaves no file and keeps the old model; ABI and memory guards; load once; idle and memory-pressure release never happens during generation; the merged manifest has no ML Kit transport backend. The two native wrappers stay thin because they need a real phone.

## Task 6: Android UI (#12)

**Files:** `ui/ask/AskViewModel.kt`, `ui/ask/AskScreen.kt`, `ui/tools/AiSettingsViewModel.kt`, `ui/tools/AiSettingsScreen.kt`, navigation, Tools card, `AppContainer`, `InventoryApplication`, tests.

## Task 7: LAN API and web panel (#12)

**Files:** `server/AiRoutes.kt`, server wiring, `lan-ui/*`, `server/AiRoutesTest.kt`, `LanWebUiAssetTest`.

**Tests:** session required; key absent from every response; preview then token; token is single-use, expires, and belongs to one session; provider errors never return 401, which would sign the browser out.

## Task 8: Verification

Full unit tests, lint, assemble; emulator and headless Chromium checks; one whole-branch review; fixes; `docs/HANDOFF.md`.
