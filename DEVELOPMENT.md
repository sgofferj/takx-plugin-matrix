# TAKX Matrix Plugin — Development

Developer, build, release and test-environment notes for the TAKX Matrix plugin. User-facing
features and security guidance live in [README.md](README.md).

## Architecture

- **Java 17 TAKX plugin** (`plugin.matrix`): lifecycle, Swing UI, user-level settings, process
  supervision and IPC with the sidecar.
- **Rust sidecar** (`takx-matrixd`, `takx-matrixd.exe` on Windows): Matrix Rust SDK sync, sessions,
  E2EE, media, encrypted stores and offline send queues.
- **IPC**: versioned JSON-RPC over child-process stdin/stdout; stdout is protocol-only, logs go to
  stderr. No listening TCP socket. Attachments cross as local file paths. See
  [protocol/README.md](protocol/README.md) and [protocol/v1/README.md](protocol/v1/README.md).
- Matrix state is stored in user-level storage, never in a TAKX project archive.

## Requirements

- JDK 17 (`JAVA_HOME=/path/to/jdk-17` recommended)
- Offline TAKX SDK/install at `/opt/TAKX` (override with `-PtakxInstallDir=<path>`)
- Rust toolchain `1.101.0` (installed automatically by `rustup` from `rust-toolchain.toml`)

## Build, test and local install

```bash
./gradlew build
./gradlew test
./gradlew releaseArchive
./gradlew install
```

`install` copies the plugin jar into `/opt/TAKX/plugins`. Restart TAKX after installing.

Useful sidecar checks (run from `sidecar/`):

```bash
cargo fmt --check
cargo clippy --locked --all-targets -- -D warnings
cargo test --locked
```

The CI workflow (`.github/workflows/rust.yml`) runs the sidecar checks on Linux and Windows and
uploads the release sidecar executables as workflow artifacts.

## Release builds

`releaseArchive` writes `build/dist/plugin.matrix-<version>-<target>.zip` containing
`plugin.matrix-<version>.jar` with only the sidecar executable built for the target platform.

Build final release archives with `-Prelease -Pfinal`:

```bash
# Linux x86_64 (or the current Linux host architecture target)
./gradlew -Prelease -Pfinal releaseArchive

# Windows x86_64 archive assembled on Linux from the CI sidecar artifact
./gradlew -Prelease -Pfinal -PreleaseTarget=windows-x86_64 \
  -PsidecarBinary=/path/to/takx-matrixd.exe releaseArchive
```

Without `-PreleaseTarget`, the host target is used and Gradle builds the sidecar locally in release
mode. Cross-target packaging requires `-PsidecarBinary=<path>` pointing to the matching sidecar
executable built by the CI workflow (or on the target OS). `-Prelease` enables the release build
profile and `-Pfinal` removes the `-SNAPSHOT` suffix from the version.

Finished archives are published on
[GitHub Releases](https://github.com/sgofferj/takx-plugin-matrix/releases).

## Development test environment

The development deployment used for live checks is `gofferje.net` (not a code default):

- Discovery: `https://gofferje.net/.well-known/matrix/client`
- Homeserver: `https://matrix.gofferje.net/`
- Authentication issuer: `https://mas.gofferje.net/`

Use designated non-production accounts only. No credentials are stored in this repository.

## Planned next

- Attachment hardening (large/malicious media fixtures, transfer progress/cancel)
- Dependency/SBOM checks, automated CI assembly of full plugin archives, and clean-VM smoke tests
- Streamed sidecar events instead of UI polling and request cancellation
- Legacy Matrix SSO fallback (native MAS OAuth is implemented)
- Live end-to-end OAuth and verification/recovery testing against designated test accounts
- Later ODMatrix compatibility: optional KML/KMZ/GPX overlay import, calls and polls (out of the
  current compatibility scope)

## Additional references

- IPC protocol: [protocol/README.md](protocol/README.md)
- Protocol schemas and golden fixtures: [protocol/v1/README.md](protocol/v1/README.md)
- Implementation notes and architecture details are documented inline in the source tree.
