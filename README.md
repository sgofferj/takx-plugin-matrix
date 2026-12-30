# TAKX Matrix Plugin

Matrix secure chat inside [TAKX](https://www.tak.gov/), implemented as a Java 17 app plugin with a
Rust sidecar based on the Matrix Rust SDK.

**Status:** early development (0.2.0). Encrypted chat, attachments, E2EE
verification/recovery, interface modes and optional OpenDefence compatibility are implemented;
this is not yet a complete Matrix client.

## Features at a glance

- **Secure Matrix chat inside TAKX** — a dedicated Matrix workspace, separate from TAKX
  chat/GeoChat, with encrypted rooms, direct messages, invites, reactions and attachments.
- **Sign in with your existing Matrix account** — password or browser sign-in (native OAuth/MAS,
  automatically falling back to legacy Matrix SSO); the session is restored on launch and protected
  by the OS credential store. Raw passwords are never saved.
- **End-to-end encryption by default** — device verification (SAS emoji), recovery-key restore and
  one-time recovery-key setup are built in.
- **Two ways to work** — Element-style combined room list and chat, or TAKX-style dockable chat
  panels alongside the map, with open rooms and window positions restored.
- **Attachments and shared content** — send images and files (up to 50 MiB) with live upload
  progress/cancel, previews, captions and Save/Open actions; safely render formatted Matrix messages
  and clickable links.
- **Notifications** — optional TAKX notification for new messages in other rooms.
- **Optional OpenDefence map sharing (off by default)** — compatible with the OpenDefence Matrix
  ATAK plugin for exchanging map items (CoT) and locations with users on the same homeserver.
- **No server-side component** — works with any standard Matrix homeserver; no server plugin,
  bridge, bot or TAK Server change is required.
- **Linux and Windows** x86_64 desktop builds.

> **Security note:** Matrix is an external communication channel. OpenDefence map/position sharing
> and ordinary chat can carry tactical or sensitive data out of the TAK ecosystem. Read
> [OpenDefence compatibility and data-egress risk](#opendefence-compatibility-and-data-egress-risk)
> before enabling these features.

## OpenDefence compatibility and data-egress risk

The plugin can interoperate with the
[OpenDefence Matrix ATAK plugin](https://github.com/pvarki/atak-kotlin-opendefence-matrix-plugin)
(ODMatrix). Compatibility is **off by default** and controlled in the Matrix Settings dialog
(Off, Receive only, Send only, Send and receive), with a separate **safety override** switch (off
by default) that allows OpenDefence features with members on other Matrix servers.

### Matrix extensions used

All extensions travel as extra fields in ordinary Matrix message content (inside the encrypted
payload in encrypted rooms) and can be ignored by other Matrix clients:

- **`fi.opendefence.cot`** — CoT XML attached to an `m.location` message to share a map item
  (points, routes, drawings) from TAKX to another ODMatrix-compatible client and back.
- **`fi.opendefence.location`** — `{geo_uri, ts}` object attached to ordinary text/attachment
  messages to carry the sender's position; TAKX also displays a coordinate chip for incoming
  located messages.
- **Matrix live locations (MSC3489)** — standard Matrix live-location shares observed through the
  Rust SDK and shown as temporary map markers under the OpenDefence policy (not a custom OD
  extension, but part of the same compatibility feature set).

### Nothing is needed server-side

No homeserver module, application service, bot, bridge, custom endpoint, or TAK Server
configuration is required. The extension data is ordinary Matrix event content; any standard
Matrix homeserver (Synapse, etc.) relays and stores it opaquely, and normal Matrix E2EE protects
it in encrypted rooms. Peers simply need an OpenDefence-aware client, such as the OpenDefence
Matrix ATAK plugin listed above.

### Potential unauthorized data egress and mitigations

Matrix is designed for communication beyond a single TAK deployment. Once chat or OpenDefence
compatibility is enabled, users can intentionally or accidentally move TAKX map items, positions,
tactical text, attachments and metadata off the TAK Server boundary — for example into rooms with
external members, federated servers, or copied/exported media. E2EE protects message content in
transit but does not prevent an authorized room member from sharing or screenshotting it, and
homeserver metadata (room membership, senders, timestamps, sizes) is still visible to the server
operator. Treat this as a **potential unauthorized data-egress vector** and apply controls such as:

- **Keep OpenDefence compatibility Off** unless it is explicitly needed; if needed, grant the
  minimum mode (Receive only or Send only) and keep the cross-server **safety override** off so
  map items, location metadata and live locations are only accepted/sent within your own
  homeserver.
- **Disable Matrix federation on the server** (or restrict it to a tight allow-list of trusted
  internal domains). A non-federated, private homeserver keeps messages, rooms and extension data
  inside your infrastructure; block outbound federation at the homeserver or network firewall if
  federation is not required.
- **Control membership and discovery**: restrict registration/invites to vetted accounts, avoid
  public rooms and the public room directory, audit room membership, and remove external or
  unnecessary participants.
- **Apply network egress controls** on endpoints and the homeserver (allow only approved Matrix
  endpoints, monitor or block unexpected egress) and use endpoint DLP/monitoring where tactical
  data must not leave the enclave.
- **Use a dedicated operational homeserver** rather than a public/shared Matrix service, and
  define retention, logging and acceptable-use policies for Matrix rooms.
- **Rely on the built-in guard rails**: outbound map sharing is user-initiated and only for
  eligible selected objects; inbound and live-location items are never imported automatically and
  only reach TAKX's internal map display, never TAK Server.

## Detailed features

- Dedicated Swing Matrix workspace inside TAKX, separate from native TAKX chat/GeoChat, with
  Element-style combined and TAKX-style room-list/dockable-chat interface modes
- Neutral empty startup pane until the sidecar reports account/session status
- Password sign-in and browser OAuth 2.0 through MAS with dynamic client registration, PKCE,
  loopback callback, and refresh-token rotation; homeservers without native OAuth automatically
  fall back to legacy Matrix SSO (`m.login.sso`/`loginToken`); the raw password is used only for
  login and never persisted
- Login defaults and a selectable TAK-server list are discovered from all configured TAK servers:
  service labels (`tak.`, `mtls.`, etc.) are stripped, deployment parent domains are walked, and
  parallel probes check `.well-known/matrix/client`, direct `/_matrix/client/versions` homeserver
  endpoints, common homeserver/MAS subdomains, homeserver `/_matrix/client/v1/auth_metadata`, and
  OIDC metadata; no deployment server is hard-coded, and discovered homeserver/MAS URLs can still
  be edited manually
- Device/OAuth session encrypted with a random local key protected by the OS credential store
  (Windows Credential Manager / Linux Secret Service), with a private `0600` key-file fallback
- Single-writer account lock per sidecar data directory
- Automatic session restore on launch; encrypted SDK/crypto state persists across restarts
- Sign-out with best-effort server logout and local data wipe (including cached avatars/media)
- Joined/invited room listing with encryption, direct-room, invite, unread, activity-time and
  sidebar search indicators; join by room ID/alias, accept or decline invitations, and create/reuse
  encrypted direct messages
- Settings dialog with **Interface mode** (Element: combined room list + chat workspace; TAKX:
  room-list-only Matrix panel plus separate TAKX-dockable chat panels docked into the TAKX frame by
  default, multiple chats open at once), an **OpenDefence Matrix compatibility** selector (Off by
  default, Receive only, Send only, Send and receive), a separate **safety override** switch (off by
  default) that allows OpenDefence location/map-item/live-location features with members on other
  Matrix servers, and an optional TAKX notification for new messages in other rooms
- Matrix room and account avatars fetched through the sidecar as bounded, safely re-encoded 96×96
  PNG thumbnails and cached locally; initials avatars are the fallback
- Cached/live room timelines rendered as message bubbles with day separators, sender grouping,
  safely rendered Matrix HTML (`formatted_body`: bold/italic/underline/strike/code, block/list line
  breaks and clickable links) with plain-text fallback, automatic link detection/colouring for
  plain messages (opens in the OS default browser), and older-message auto-pagination when scrolling
  near the top; message reactions shown as left-aligned clickable chips with a React picker/custom
  entry; membership/profile changes show the exact change text
- Invite users to joined rooms from the room header button or the room-list right-click menu
- TAKX-mode chat windows remember which rooms were open, their docked/externalized state and last
  known geometry, and try to restore them after sign-in/restart
- Text sending through the Matrix SDK send queue; sending/sent/failed states in the timeline,
  per-message read receipts (`Sent ✓` / `Read by …` with reader tooltip), and typing indicators
  (debounced outbound `m.typing` notices plus an inline “X is typing…” header status)
- Opening or focusing the Matrix workspace/chat window sends the read receipt and clears the
  room's unread badge in the room list
- Attachment handling: send images and arbitrary files (up to 50 MiB) from the composer with an
  optional caption, live upload progress and Cancel; images are sent as `m.image` with safely
  generated 320 px thumbnails, other files as `m.file`/audio/video events. Received images show
  bounded 360 px sidecar-generated PNG previews inline; image/file/audio/video messages show
  filename, MIME/size metadata and Save/Open actions that download decrypted media through the
  sidecar; Open requires confirmation and uses the system application
- E2EE status, cross-signing/recovery status, SAS device verification with bundled Twemoji
  emoji/decimals graphics, incoming request accept/decline, recovery-key restore, and one-time
  recovery-key setup display; verification is hidden once the device is verified and cross-signing
  is ready
- TAKX map-object context/radial menu action **Send via Matrix** with the plugin icon: shares an
  eligible user-selected object to a chosen joined Matrix room as an `m.location` message with the
  CoT XML in `fi.opendefence.cot` (ODMatrix-compatible), enforcing outbound
  type/size/position/own-marker/contact rules and never forwarding to TAK Server
- Inbound ODMatrix map items: `m.location` messages carrying `fi.opendefence.cot` show a
  “Matrix map item” card with an explicit **On map** button (or **Show on map** for your own
  shared item). Import is never automatic; on tap it validates the same homeserver, CoT
  type/how allow-list, UID, own marker/TAK contact/other-source conflicts and 20 items/minute/
  sender rate limit, prunes unapproved details/attributes, adds “Shared by … over Matrix”
  remarks attribution, and dispatches only to TAKX’s internal CoT receiver — never TAK Server
- ODMatrix location on messages: per-room **Location** toggle (explicit opt-in, default off,
  persisted in user-level `location-prefs.json`) available only in encrypted rooms whose joined
  members are all on your homeserver; outgoing text/attachments carry
  `fi.opendefence.location: {geo_uri, ts}` (optional `📍` fallback line on the upstream cadence);
  incoming messages show a clickable coordinate chip that centers the TAKX globe
- Element X live locations: sidecar observes MSC3489 shares through the Rust SDK; TAKX applies the
  ODMatrix policy (same homeserver, not you/TAK contact, live, fix ≤10 minutes, valid geo URI,
  ≤100 markers, streamed from the sidecar) and shows friendly ground markers via the internal CoT
  receiver only; markers are removed when the share ends, rooms are left, or you sign out
- Background sync with reconnect/error status; streamed sidecar events push status, room list,
  open timelines, security status, live locations and attachment progress to the UI without polling
- Linux x86_64 and Windows x86_64 sidecar builds and CI checks (fmt, clippy, tests, release
  executable artifacts); Gradle assembles platform-specific plugin release archives
- Unsigned CIV TAKX plugin jars (signing is not currently required for CIV plugins)

## Releases and installation

Platform-specific release archives are published on
[GitHub Releases](https://github.com/sgofferj/takx-plugin-matrix/releases):

- `plugin.matrix-<version>-linux-x86_64.zip`
- `plugin.matrix-<version>-windows-x86_64.zip`

Each archive contains the stable jar filename `plugin.matrix-<version>.jar` with only the matching
native sidecar (`native/linux-x86_64/takx-matrixd` or
`native/windows-x86_64/takx-matrixd.exe`). Extract the jar into the TAKX `plugins` directory and
restart TAKX. Linux and Windows release jars are unsigned CIV builds.

## Development

Build, test, release packaging and test-environment instructions are in
[DEVELOPMENT.md](DEVELOPMENT.md). IPC documentation is in [protocol/README.md](protocol/README.md)
and [protocol/v1/README.md](protocol/v1/README.md).

## Project

- Repository: <https://github.com/sgofferj/takx-plugin-matrix>
- Target platform: TAKX 5.9.0, Java 17
- Licence: [GNU General Public License v3.0](LICENSE)

Matrix Rust SDK and other third-party components retain their own licences. The bundled SAS emoji
PNG graphics are from Twemoji (© Twitter, Inc and other contributors, CC-BY 4.0); see
`src/main/resources/emoji/NOTICE.txt` (included in the plugin jar). Release archives are built from
the source in this repository under GPLv3; review third-party dependency licences before
redistribution.
