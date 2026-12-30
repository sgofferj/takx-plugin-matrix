# TAKX Matrix IPC protocol

The Java plugin and Rust sidecar exchange JSON-RPC 2.0 messages as UTF-8 NDJSON over child-process
stdin/stdout. stdout is reserved for protocol messages; logs go to stderr.

Protocol name: `takx-matrix/1`.

The sidecar is launched with `--data-dir <user-vfs-matrix-directory>`. Requests are currently limited
to 60 KiB in Java and request frames to 64 KiB in Rust. Responses and notifications are capped at
2 MiB per frame by the Java reader (large enough for timeline snapshots with formatted text); the
sidecar returns an error for oversized request frames. Protocol schemas and golden fixtures live
under `protocol/v1/`.

The sidecar streams JSON-RPC 2.0 notifications (messages without `id`) on stdout in addition to
request responses. Every notification carries a monotonically increasing `sequence` integer in
`params`:

- `event.status` → `{status}` when the session/connection status changes.
- `event.rooms` → `{connection, rooms}` when room summaries or connection state change.
- `event.timeline` → `{timeline}` when an open room's timeline snapshot changes.
- `event.typing` → `{roomId, typing: [{userId, name}]}` when other members' typing state
  changes in an open room (own user excluded, capped at 20 names).
- `event.security` → `{security}` when verification/recovery status changes (or `null` when signed out).
- `event.liveLocations` → `{shares}` when active live-location shares change.
- `event.attachment` → `{uploadId, roomId, fileName, phase, current, total, percent, message?}` as an
  attachment upload progresses (`queued`, `uploading`, `sending`, `retrying`, `done`, `failed`,
  `cancelled`).

The sidecar emits events only while a session is authenticated. The Java IPC client demultiplexes
notifications from request responses by `id`; the UI no longer polls read methods periodically.

## Implemented methods

- `system.ping` → protocol name, sidecar version, process ID, and capabilities.
- `system.shutdown` → acknowledgement followed by orderly process exit.

### Authentication and session

- `session.status` → configured/locked/authenticated state, account metadata and connection state.
  OAuth sessions include the registered client ID in the encrypted session vault; old
  password-session vaults restore unchanged.
  The sidecar auto-restores the saved session at startup.
- `auth.loginPassword` `{server, username, password}` → password sign-in.
- `auth.oauthStart` `{server, redirectUri, homeserver?}` → discover the homeserver and MAS metadata,
  register an OAuth client, and return `{flowId, url}`. `server` may be a Matrix server name,
  homeserver URL, or `mas.<domain>` (normalized to `<domain>` for discovery). When the optional
  discovered `homeserver` HTTPS URL is provided, it is used directly for homeserver OAuth metadata
  discovery instead of re-discovering from the server name. `redirectUri` must be an HTTP loopback
  URL.
- `auth.oauthFinish` `{flowId, callbackUrl}` → validate the loopback callback, finish the
  authorization-code/PKCE exchange, persist the OAuth session client ID and tokens, and start sync.
- `auth.oauthCancel` `{flowId}` → abort the pending OAuth flow and remove temporary login data.
- `auth.ssoStart` `{server, redirectUri, homeserver?}` → legacy Matrix SSO fallback for homeservers
  that advertise `m.login.sso` but do not support native OAuth/MAS. Returns `{flowId, url}` after
  verifying the login flows; uses the same loopback redirect validation as OAuth.
- `auth.ssoFinish` `{flowId, callbackUrl}` → validate the loopback callback with `loginToken`,
  complete `m.login.token`-style SSO login, persist the encrypted Matrix session (`authKind: "sso"`),
  and start sync.
- `auth.ssoCancel` `{flowId}` → abort the pending legacy SSO flow and remove temporary login data.
- `session.unlock` `{}` → retry restoring the saved session from its encrypted vault.
- `session.logout` → best-effort server logout, abort background tasks, and delete local account data
  including the session key material and cached avatars.

Raw account passwords are accepted only in login request parameters and are never persisted or
returned. Password sessions and OAuth sessions (client ID plus access/refresh tokens) are encrypted
with random local 64-byte key material (32-byte SQLite store key plus 32-byte
XChaCha20-Poly1305 vault key). Key material is stored in the OS credential store when available,
otherwise in a private `0600` key file; raw tokens are never written outside the encrypted vault.
Account metadata is stored separately and is non-secret. Legacy passphrase-vault data is rejected;
users remove local account data and sign in again. A sidecar holds an OS file lock on its account
data directory and refuses to start a second writer for the same account.

### Rooms and text

- `rooms.list` → connection state and joined/invited room summaries (including `avatarUrl`).
- `room.open` `{roomId}` → open the room's live timeline, load the newest page and mark it read.
- `room.join` `{roomIdOrAlias}` → join a room by `!room:server` ID or `#alias:server`.
- `room.invite` `{roomId, userId}` → invite a Matrix user to a joined room.
- `room.acceptInvite` `{roomId}` / `room.declineInvite` `{roomId}` → accept or decline a pending
  invitation.
- `dm.create` `{userId}` → reuse the existing joined direct room or create a new encrypted DM.
- `room.timeline` `{roomId}` → return plain-text timeline entries and send states, optional
  Ruma-sanitized Matrix HTML in `formattedBody` (for text/notice/emote and media captions; capped at
  16,000 chars), plus media metadata (`fileName`, `mimeType`, `mediaSize`, `mediaAvailable`) for
  image/file/audio/video messages, `cotAvailable` for `m.location` messages carrying a size-valid
  `fi.opendefence.cot` extension, optional `locationLat/locationLon/locationAccuracy/locationTs`
  parsed from `fi.opendefence.location` (the trailing `📍` fallback line is stripped from displayed
  body text), `reactions: [{key, count, own}]` aggregated from Matrix reactions, and
  `readReceipts: [{userId, name, timestampMs}]` for explicit read receipts on the entry (the signed-in
  user is excluded; capped at 50 readers). Timeline receipt changes stream as `event.timeline`.
  Membership and
  profile events carry exact change text (for example “Alice … joined the room”, “changed display
  name from … to …”). Raw CoT is deliberately not included in timeline snapshots.
- `room.paginate` `{roomId, count?}` → load an older timeline page.
- `room.sendText` `{roomId, text, location?, allowOtherServers?}` → queue a plain-text message
  through the SDK send queue. Optional `location` is `{latitude, longitude, accuracy?}`; when
  present the sidecar verifies the room is encrypted with all joined members on your homeserver
  (or, when `allowOtherServers` is true from the explicit Settings safety override, at least one
  joined member), adds `fi.opendefence.location` (`geo_uri`, `ts`) and the Element X `📍` fallback
  line on the upstream cadence.
- `room.locationRule` `{roomId, allowOtherServers?}` → `{allowed}`: true only for a joined
  encrypted room whose joined members are all on the signed-in user's homeserver, unless the
  explicit safety override is enabled.
- `liveLocations.list` `{}` → `{shares:[{userId, name, startMs, timeoutMs, geoUri, fixMs}]}` using
  the SDK per-room live-location observers; `geoUri`/`fixMs` may be null/0 before the first fix.
- `room.sendMapItem` `{roomId, body, latitude, longitude, cotXml}` → queue an ODMatrix-compatible
  `m.location` message with `fi.opendefence.cot` additional content through the SDK send queue.
  The sidecar validates position (finite, in range, not `0,0`), title (1–512 printable characters),
  and CoT XML (1–16384 UTF-8 bytes, no `<!DOCTYPE`/`<!ENTITY`), and formats `geo:lat,lon` with six
  decimal places. E2EE rooms encrypt the whole event including the extension.
- `room.toggleReaction` `{roomId, itemId, key}` → add or remove the current user's reaction on an
  item in the open room timeline (key 1–64 printable characters).
- `room.sendAttachment` `{roomId, path, caption?, location?}` → queue an image or file attachment
  from a local regular file path (max 50 MiB; caption max 16,000 characters; optional `location`
  uses the same room rule and `fi.opendefence.location` extra content as `room.sendText`). Returns
  `{queued: true, uploadId, fileName, totalBytes}` immediately after queueing; progress and terminal
  states are streamed via `event.attachment`. Images (decodable PNG/JPEG/GIF) are sent as `m.image`
  with generated 320 px PNG thumbnails; other files use `m.file`/audio/video based on extension.
  Uploads go through the SDK persistent send queue and are encrypted in E2EE rooms.
- `attachment.cancel` `{uploadId}` → abort a queued attachment upload in the SDK send queue; returns
  `{cancelled: true|false}` (`false` if the upload already finished or is unknown). A successful
  cancel emits a terminal `event.attachment` with phase `cancelled`.
- `room.mapItemCot` `{roomId, itemId}` → return `{cot}` with the raw `fi.opendefence.cot` XML
  (≤16 KiB) for an open room's map-item message. Used only when the user explicitly taps
  “On map”; the XML is untrusted and validated/sanitized by the Java policy before internal import.
- `media.thumbnail` `{roomId, itemId}` → download/decrypt an image message's thumbnail (falling back
  to the full image), validate it, and return `{path}` to a bounded 360 px PNG preview in the
  sidecar private cache.
- `media.download` `{roomId, itemId}` → download/decrypt the message's original media into the
  sidecar private `downloads/` cache and return `{path}`; capped at 50 MiB. Java copies it to the
  user-chosen destination.
- `room.markRead` `{roomId}` → send a read receipt for the latest event and clear the room's
  unread counts locally (until a newer message arrives).
- `room.setTyping` `{roomId, typing}` → send or clear the current user's typing notice for a joined
  room; client SDK deduplication/rate limiting applies.
- `avatars.fetch` `{mxcUrl}` → download a Matrix room/user avatar, safely decode and re-encode it as
  a bounded 96×96 PNG under the sidecar's private `avatars/` cache, and return `{path}`.

Matrix event identifiers are capped by the SDK/Rust model. Timeline bodies are returned as plain text
plus optional sanitized `formattedBody` HTML; the Java UI renders only a small whitelisted subset
with clickable http/https/mailto links and never hands HTML to Swing. The read methods remain
available for initial snapshots and explicit refreshes; ongoing changes arrive as the streamed
notifications listed above.

### Security and verification

- `security.status` `{}` → verification/recovery/cross-signing state, device ID, account avatar MXC
  URI, and any active verification flow (flow ID, state, incoming flag, emoji list, formatted emoji
  text, three decimals, message, other device ID, `canAccept`, `canConfirm`).
- `security.verificationStart` `{}` → start an outgoing SAS verification request.
- `security.verificationAccept` `{flowId?}` → accept an incoming request and start SAS.
- `security.verificationConfirm` `{flowId?, approve}` → confirm or reject the SAS comparison.
- `security.verificationCancel` `{}` → cancel the active verification.
- `security.verificationReset` `{}` → clear the completed/cancelled flow state.
- `security.recover` `{recoveryKey}` → restore encryption secrets from a recovery key and download
  the key backup.
- `security.enableRecovery` `{}` → enable key backup and return the one-time `recoveryKey` plus the
  updated `SecurityStatus`. The recovery key is not logged or persisted by the plugin UI.

## Error codes

- `-32700` invalid frame/JSON.
- `-32600` invalid JSON-RPC request.
- `-32601` unknown method.
- `-32602` invalid parameters.
- `-32010` account/session state error (not configured, locked, already configured).
- `-32011` authentication failure.
- `-32012` vault/account metadata error.
- `-32013` room/timeline state error.
- `-32014` Matrix SDK/network/store error.
- `-32015` local I/O error.

Schemas and golden messages under `protocol/v1/` document the envelope and core payloads; contract
tests exercise the live sidecar process, Java DTO parsing, and the golden fixtures.
