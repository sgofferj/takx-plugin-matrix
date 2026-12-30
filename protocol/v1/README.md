# takx-matrix/1 protocol schemas and golden fixtures

These files document the JSON-RPC 2.0 contract between the Java plugin and the Rust sidecar.
`schemas/` contains JSON Schema files for the envelope and core payloads; `golden/` contains
representative request and response examples used by `ProtocolFixturesTest` to catch accidental
wire-format changes. They are documentation and regression fixtures, not generated code.

Limits:

- Request frames: 60 KiB in Java, 64 KiB in Rust. Responses and streamed notification frames are
  capped at 2 MiB by the Java reader; timeline payloads still keep text and formatted HTML to
  16,000 characters each.
- Notifications (`event.status`, `event.rooms`, `event.timeline`, `event.security`,
  `event.liveLocations`, `event.attachment`, `event.typing`) have no JSON-RPC `id` and carry a
  monotonic `sequence` in `params`. `notification.schema.json`, `attachment-progress.schema.json`
  and `typing-update.schema.json` document them.
- Raw Matrix HTML is never rendered by Swing. The sidecar returns the Ruma-sanitized
  `formattedBody` and the plugin renders only a whitelisted subset (bold, italic, underline,
  strike-through, code/pre, simple block/list line breaks, and http/https/mailto links).
- Passwords, recovery keys and access tokens never appear in logs or protocol fixtures.
