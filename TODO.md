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

- [x] Streamed sidecar events instead of UI polling (sequence-numbered JSON-RPC notifications for
  status, rooms, open timelines, security, live locations and attachment progress; Java IPC
  demultiplexes notifications from request responses and reconnects on sidecar exit)
- [x] Attachment upload progress and cancel (`event.attachment` phases with bytes/percent,
  `attachment.cancel` via SDK send-queue handle abort, inline Swing progress bar with Cancel)
- [x] Legacy Matrix SSO fallback (`auth.ssoStart`/`ssoFinish`/`ssoCancel` using homeserver
  `m.login.sso`/`loginToken`; OAuth tab automatically falls back when native MAS OAuth is
  unavailable; `authKind: "sso"` session restore)
- [x] Protocol JSON schemas and golden fixtures (`protocol/v1/` + `ProtocolFixturesTest`)
- [ ] Clean-VM release tests on Linux and Windows
- [ ] Live user testing: Settings/OD gating and safety override, OAuth login, legacy SSO fallback,
  room invite/join/DM, HTML/links/auto-pagination, chat-window restore, notifications, attachment
  progress/cancel/Open; OD map interoperability testing waits for OD colleagues.

## Verification (2026-12-30, 0.2.0)

- `cargo fmt --check`, `cargo clippy --locked --all-targets -- -D warnings`, `cargo test --locked`
  pass (30 Rust tests).
- `./gradlew test` passes 79 Java tests; `./gradlew pmdMain pmdTest` reports 0 violations.
- Remaining unchecked items above are live/release-environment tests.

## Completed in 0.2.0

- [x] Message read receipts displayed (`Sent ✓`, `Read by …` with reader tooltip); receipts sent on
  room open and when the workspace/chat window becomes visible or focused
- [x] Unread badges cleared immediately when a room is opened/focused
- [x] Typing notifications sent (debounced) and displayed in the chat header
- [x] Streamed sidecar events, attachment upload progress/cancel, legacy SSO fallback, safe Matrix
  HTML rendering, clickable links, auto-pagination, invite-to-room, chat-window restore, OD
  cross-server safety override, protocol schemas/golden fixtures
