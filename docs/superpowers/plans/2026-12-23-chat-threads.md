# Chat Threads Plan

**Spec:** `docs/superpowers/specs/2026-12-23-chat-threads-design.md` (#38). Test first in each step.

1. **Store** (`ai/ChatStore.kt`, `ChatStoreTest`): `ChatDatabase` in its own file `chats.db` with `ChatThread` and `ChatTurn`. `ChatDao.add` creates the thread with its first turn in one transaction. Links to items are saved as a copy (`ChatLink`).
2. **View model** (`AskViewModel`, `AskViewModelTest`): `Exchange` holds `ChatLink`s instead of live items. A finished answer is saved before `busy` ends, and Stop cannot cut the save off. New, open, rename, delete and delete all do nothing while busy. The latest thread opens at the start, unless a question was asked first.
3. **Screen** (`AskScreen`): thread name in the title, New chat, and a sheet with the list. Links to deleted items cannot be tapped.
4. **LAN page** (`lan-ui`): threads in memory with a selector. No change to the server.
5. **Checks:** full unit tests, lint, emulator (restart keeps threads), LAN page in headless Chrome.
