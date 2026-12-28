# TODO

## Improvements / Fixes
- [x] HTML-display — safe whitelisted rendering of Matrix `formatted_body` (bold/italic/underline/
  strike/code, block/list line breaks, http/https/mailto links) with plain-text fallback; raw HTML
  is never passed to Swing
- [x] "Functional stuff" like Names, react buttons, reactions, ... weirdly aligned in the bubbles
- [x] Detect and colorize links, make them clickable (OS default browser)
- [x] Remove "load older"/"refresh" buttons; auto-load older messages when scrolling near the top
  and keep the scroll anchor when older pages are prepended; periodic sync refreshes rooms/timelines
- [x] Settings: add "safety override" switch to allow OD features between users not on the same
  server (off by default; gates location metadata/room rule, inbound map-item server check and
  live-location markers, and re-evaluates open-room location rules when changed)
- [x] Add "invite to room" via right-click on a room in the room list and via an Invite button in
  the room/chat header (`room.invite` sidecar RPC)
- [x] Save configuration and position of chat windows and try to restore on start (open room IDs,
  docked/externalized state and last known geometry in `chat-windows.json`; TAKX resize events
  recorded and placement restored)

## PMD cleanup (completed)
- [x] Reduce main-source PMD violations to 0 (real issues fixed: unused field/parameter/assignment,
  empty catch, exception-as-flow-control, literal comparisons, classloader, hard-coded IP,
  try-with-resources, assignment-in-operand, loop-variable reassignment, naming, constants; remaining
  rule categories suppressed per class with justification where architectural/deliberate)
- [x] Prioritize real issues first: `UnusedAssignment`, `EmptyCatchBlock`, `ExceptionAsFlowControl`,
  `UnusedFormalParameter`, `UnusedPrivateField`, `InefficientEmptyStringCheck`, `CloseResource`
  (verified lifecycle management in `stop()`/`close()`), resource handling, and logic warnings
- [x] Reduce test-source PMD violations to 0 (try-with-resources fixed; multi-assert test-style
  rule and fixture duplicates/reflection suppression scoped to test classes)

## Remaining feature/hardening work

- [ ] Streamed sidecar events instead of UI polling
- [ ] Attachment upload progress and cancel
- [ ] Legacy Matrix SSO fallback (native MAS OAuth is implemented)
- [x] Protocol JSON schemas and golden fixtures (`protocol/v1/` + `ProtocolFixturesTest`)
- [ ] Clean-VM release tests on Linux and Windows
- [ ] Live user testing: Settings/OD gating and safety override, OAuth login, room invite/join/DM,
  HTML/links/auto-pagination, chat-window restore, notifications, attachment Open; OD map
  interoperability testing waits for OD colleagues.

## Verification (2026-12-28)

- Committed as `9e37ff9` on `main` (not pushed; no new release; version remains `0.1.0`).
- `cargo fmt --check`, `cargo clippy --locked --all-targets -- -D warnings`, `cargo test --locked`
  pass (24 Rust tests).
- `./gradlew test` passes 72 Java tests; `./gradlew pmdMain pmdTest` reports 0 violations.
- Remaining unchecked items above are the next session's work / live-test items.
