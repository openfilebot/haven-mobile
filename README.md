# OpenFileBot — Haven Mobile

Android client for Haven: gated media you can actually open, offline-first.
Connect a wallet, browse the archives your holdings unlock, and play, read or
save them on-device — content keys never leave the phone, and nothing is
backed up off it.

## What it does

- **Wallet + identities** — Reown AppKit / WalletConnect v2 connect, with
  multiple local identities switchable from Profile. Disconnect wipes keys,
  cached content and the per-wallet library mirror (toggleable in Settings).
- **Library** — the catalogue you have access to, computed as
  *gate conditions on Arkiv ∩ assets your wallet holds* (multi-chain, no
  chain picker), presented as an immersive feed pager with search, kind
  filters, publisher follows, favourites, and live cache-residency badges.
- **Watch** — one viewer per media kind: video and audio via Media3 (with a
  media-session service, background audio, picture-in-picture and a
  mini-player), images, paginated PDFs, and generic files via
  Save-to-device (`ACTION_CREATE_DOCUMENT`) + Open-with. Records published
  without a usable type are presented by sniffing the decrypted plaintext's
  magic bytes (metadata first, magic second — see `core-domain/MimeSniffer`).
- **Access** — Haven-AOL canister unlock (v1 and v3 batch, plus sealed
  vetKeys) unwraps AES keys on-device; feed attestations are verified
  offline (Ed25519 + Merkle). Encrypted bytes are decrypted into a
  per-wallet, budget-trimmed staging area and wiped on disconnect.
- **Trade** — gate tokens and launch premieres trade through the Uniswap v4
  Kotlin SDK; a locked item's buy-to-unlock hands the exact cost to the
  Trade tab and returns to the file when the buy lands.
- **Agent** — an XMTP shoutbox with the OpenFileBot agent (feed help,
  ask-about-this-file, launch planning) behind the Agent tab.
- **Local-first storage** — content fetched through `foc-cache` (hedged
  multi-provider fetch, PDP-verified), mirrored to Room per wallet, with
  user-adjustable quota, TTL and plaintext-spool budgets. Library, cached
  content and settings work fully offline.
- **Share links land here** — `haven-dapp` watch links
  (`/watch?v=<entityKey>`) and `haven://watch` links opened on a device with
  Haven installed open in the viewer, not the browser.

## Build

Requirements: JDK 17 and the Android SDK (compileSdk 37; minSdk 36,
targetSdk 36).

```bash
cp mobile-app/local.properties.example mobile-app/local.properties
# every key is optional — set wallet.projectId and the Haven-AOL canister id
# to make connect/unlock live; blank means "not configured", not a crash.

cd mobile-app
./gradlew testDebugUnitTest   # unit tests
./gradlew :app:assembleDebug  # universal APK (debug)
./gradlew :app:assembleRelease -Pabi=arm64-v8a   # single-ABI release APK (R8-minified)
```

Two prerequisites CI handles automatically:

- **Uniswap SDK from mavenLocal** — `feature-watch` depends on
  `studio.zaha.uniswap:*`, published artifacts of
  [Haven-hvn/launch-kotlin-sdk](https://github.com/Haven-hvn/launch-kotlin-sdk).
  Publish it locally first (`:uniswap-sdk:publishToMavenLocal
  :uniswap-sdk-flow:publishToMavenLocal`) or resolve will fail.
- **vetkeys native library** — sealed unlock loads `libhaven_vetkeys.so`,
  built by `mobile-app/tools/build-vetkeys-android.sh` (needs Rust and the
  Android NDK). Without it the app still builds and runs; sealed unlock
  reports the missing library. CI always builds it.

`mobile-app/gradle.properties` ships capped for low-memory hosts
(768m heap, single worker, no daemon). CI overrides the heap to 4g; raise it
locally if your machine allows.

## Layout

```
app                    shell: nav graph, deep links, crash banner, DI entry
core-domain            MediaItem, gates, chains, link parsing, error taxonomy
core-design            tokens + shared Compose components (no hex in screens)
core-wallet            Reown AppKit session, identities, sign plumbing
core-haven-aol         Haven-AOL canister client (v1/v3/sealed), vetkeys JNI
core-arkiv             Arkiv queries + entity parsing (the dapp is the spec)
core-collections       gate roster + batched balanceOf access checks
core-crypto            AES-GCM chunked stream cipher, key caches, CAR
core-cache             foc-cache facade, plaintext spool, playback staging
core-cache-mirror      Room mirror, MediaRepository, settings DataStore
core-attestation       offline Ed25519/Merkle attestation verification
core-xmtp              XMTP shoutbox/agent transport
core-security          disconnect wipe (Room + cache + spool + keys)
feature-library        feed pager library (search, filters, follow)
feature-watch          viewer, queue/premiere/trade surfaces, playback service
feature-community      Agent tab: XMTP shoutbox with the OpenFileBot agent
feature-launches       launch/premiere discovery
feature-settings       Profile: identities, storage, chains, diagnostics
feature-identity       identity switcher + avatar
feature-onboarding     connect gate
```

`MOBILE_V1_REQUIREMENTS.md` is the locked v1 spec this app ported from the
web dApp; `planning/REFACTOR_PLAN.md` records the design-system refactor and
the deviations accepted since. If the two disagree, the code — checked
against `haven-dapp`'s entity parser — wins.

## Releases

Signed tag `v0.1.N-<shortsha>` first, GitHub release immediately after, then
the `android` workflow builds and uploads the release APKs (universal +
arm64 + the debug fallback).
Full ritual, including why the order matters: [`RELEASING.md`](RELEASING.md).
CI stamps `versionCode` (workflow run number) and `versionName` (from the
tag, `0.1.N`) into the APKs; Settings shows the installed build's real
version.

## Tests

- JVM unit tests per module (`testDebugUnitTest`), JUnit 5 + MockK + Turbine;
  crypto/transport edge cases are covered against fixtures, not mocks of the
  code under test.
- Rust host tests for the vetkeys crate (`cargo test` in
  `core-haven-aol/src/main/rust/haven_vetkeys`) run in CI before any Gradle
  work — the crypto gate.
- Maestro flows in `maestro/` (`connect-library-watch-disconnect`,
  `pdf-save-open`) cover the golden paths on a device/emulator.
