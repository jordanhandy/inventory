# Chat Threads Design

**Issue:** #38
**Status:** Approved 2026-12-23

## Goal

The user keeps several conversations with the AI assistant, returns to them after a restart, and can rename or delete them.

## Decisions

1. **Threads live in their own database file, `chats.db`.** Backups and the web mirror read only `inventory.db`, so chats cannot end up in them by mistake. It also keeps the inventory schema at version 1: a new version there would make backups from this release unreadable for older releases.
2. **Threads stay on the phone.** They are stored like the inventory itself, in the app's private storage, without extra encryption. A restore or a mirror recovery does not touch them.
3. **Only finished answers are saved.** A stopped or failed answer stays on screen until the thread is left.
4. **The prompt is not saved.** It holds copies of private inventory values. "What was sent" therefore works only for answers from the current session.
5. **The LAN page has its own threads, in memory.** They disappear on reload or log out. A paired browser never sees the phone's threads.
6. **Nothing is deleted automatically.** There is no limit on age or number.

## Data

`chat_threads`: `id`, `title`, `createdAt`, `updatedAt`.

`chat_turns`: `id`, `threadId` (deleted with its thread), `question`, `answer`, `providerName`, `onDevice`, `sentQuestion`, `sentAnswer`, `citations`, `createdAt`.

- `sentQuestion` and `sentAnswer` are the redacted versions a cloud provider saw. Follow-up questions to a cloud provider use these and never the plain text. They are empty for on-device answers, which never go to the cloud.
- `citations` is JSON with the number, item ID, item name, location ID and location name. If the item is gone, its name still shows but cannot be tapped.

## Android app

- The Ask tab opens the thread used last. The title bar shows its name.
- A history button opens a list of threads, newest first, with **New chat**, and **Rename** and **Delete** for each. Delete asks first. **Delete all chats** is at the end of the list.
- A thread is created with its first finished answer, so empty threads never appear. Its title is the first question, cut at 60 characters.
- While an answer is being written, threads cannot be switched or deleted.
- "Clear conversation" goes away; **New chat** and **Delete** replace it.

## LAN page

A thread selector next to **New chat**, **Rename** and **Delete**. The server API does not change: the browser already sends its own history.

## Errors

If `chats.db` cannot be read or written, asking still works. The app says that the chat was not saved.

## Tests

- Storage: create, rename, delete with turns, order, reopen after a restart.
- View model: title from the first question, no empty threads, switching restores history, cloud history uses only the redacted versions, blocked while busy, a failed save keeps the answer on screen.
- Backup: an exported archive holds no chat text.
- LAN page in headless Chrome: two threads keep separate histories.
