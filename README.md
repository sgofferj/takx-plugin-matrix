# TAKX Matrix Plugin

A dedicated Matrix workspace for [TAKX](https://www.tak.gov/), implemented as a Java 17 app plugin
with a Rust sidecar based on the Matrix Rust SDK.

**Status:** early development. The foundation, encrypted chat slice, and verification/recovery
basics are implemented; this is not yet a complete Matrix client.

## Currently implemented

- Dedicated Element-style Swing workspace inside TAKX, separate from native TAKX chat/GeoChat
- Neutral empty startup pane until the sidecar reports account/session status
- Password sign-in and browser OAuth 2.0 through MAS with dynamic client registration, PKCE,
  loopback callback, and refresh-token rotation; the raw password is used only for login and never
  persisted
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
  room list panel plus separate TAKX-dockable chat panels that open as external windows and can be
  docked into the TAKX layout, multiple chats open at once), an
  **OpenDefence Matrix compatibility** selector (Off by default, Receive only, Send only, Send and
  receive), and an optional TAKX notification for new messages in other rooms
- Matrix room and account avatars fetched through the sidecar as bounded, safely re-encoded 96×96
  PNG thumbnails and cached locally; initials avatars are the fallback
- Cached/live room timelines rendered as message bubbles with day separators, sender grouping and
  plain text (Matrix HTML is never rendered); older-message pagination; message reactions shown as
  clickable chips with a React picker/custom entry; membership/profile changes show the exact
  change text
- Text sending through the Matrix SDK send queue; sending/sent/failed states in the timeline
- Attachment handling: send images and arbitrary files (up to 50 MiB) from the composer with an
  optional caption; images are sent as `m.image` with safely generated 320 px thumbnails, other
  files as `m.file`/audio/video events. Received images show bounded 360 px sidecar-generated PNG
  previews inline; image/file/audio/video messages show filename, MIME/size metadata and Save/Open
  actions that download decrypted media through the sidecar; Open requires confirmation and uses
  the system application
- E2EE status, cross-signing/recovery status, SAS device verification with bundled Twemoji
  emoji/decimals graphics, incoming request accept/decline, recovery-key restore, and one-time
  recovery-key setup display; verification is hidden once the device is verified and cross-signing
  is ready
- OpenDefence/ODMatrix features are **off by default** and controlled in the Matrix Settings
  dialog; choosing Receive only, Send only, or Send and receive enables the corresponding map-item,
  location-metadata, and live-location features
- TAKX map-object context/radial menu action **Send via Matrix** with the plugin icon: shares an eligible user-selected
  object to a chosen joined Matrix room as an `m.location` message with the CoT XML in
  `fi.opendefence.cot` (ODMatrix-compatible), enforcing outbound type/size/position/own-marker/
  contact rules and never forwarding to TAK Server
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
  ≤100 markers, 5 s polling) and shows friendly ground markers via the internal CoT receiver only;
  markers are removed when the share ends, rooms are left, or you sign out
- Background sync with reconnect/error status
- Windows x86_64 and Linux x86_64 sidecar build configuration and CI workflow
- Unsigned CIV TAKX plugin jars (signing is not currently required for CIV plugins)

## Planned before v0.1.0

- Attachment hardening (large/malicious media fixtures, transfer progress/cancel)
- Release packaging, dependency/SBOM checks and clean-VM smoke tests
- Streamed sidecar events instead of UI polling, request cancellation, and protocol schema fixtures
- Live end-to-end OAuth and verification/recovery testing against designated test accounts
- Later ODMatrix compatibility: optional KML/KMZ/GPX overlay import, calls and polls (out of the
  current compatibility scope)

## Build and local install

Requirements: JDK 17, the offline TAKX SDK/install at `/opt/TAKX`, and Rust toolchain `1.101.0`
(installed automatically by `rustup` from `rust-toolchain.toml`).

```bash
./gradlew build
./gradlew releaseArchive
./gradlew install
```

`install` copies the plugin jar into `/opt/TAKX/plugins`. `releaseArchive` writes
`build/dist/plugin.matrix-<version>-<target>.zip` containing only
`plugin.matrix-<version>.jar` for the current host platform. The jar embeds only the sidecar
executable built for the current host OS/architecture.

Useful sidecar checks:

```bash
cd sidecar
cargo fmt --check
cargo clippy --locked --all-targets -- -D warnings
cargo test --locked
```

## Documentation

- [IPC protocol](protocol/README.md)
- Local development design notes live alongside the working tree (`../TAKX-plugin-matrix.md` and
  `../TAKX-plugin-matrix-opendefence.md`) and are not part of this repository.

## Development test environment

The development deployment used for live checks is `gofferje.net` (not a code default):

- Discovery: `https://gofferje.net/.well-known/matrix/client`
- Homeserver: `https://matrix.gofferje.net/`
- Authentication issuer: `https://mas.gofferje.net/`

Use designated non-production accounts only. No credentials are stored in this repository.

## Project

- Repository: <https://github.com/sgofferj/takx-plugin-matrix>
- Target platform: TAKX 5.9.0, Java 17
- Licence: [GNU General Public License v3.0](LICENSE)

Matrix Rust SDK and other third-party components retain their own licences. The bundled SAS emoji
PNG graphics are from Twemoji (© Twitter, Inc and other contributors, CC-BY 4.0); see
`src/main/resources/emoji/NOTICE.txt`. Third-party notices will be included with release packages.
