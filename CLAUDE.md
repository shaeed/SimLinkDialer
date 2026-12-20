# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

The **Android half** of a GSM-to-Asterisk gateway: a stock, unrooted Android phone acting as a
GSM trunk that Asterisk controls remotely. This repo is the dialer app. **The Asterisk/Linux
server lives in a separate repo** and is not built yet — it will be written against
[`PROTOCOL.md`](PROTOCOL.md), which is the canonical contract.

```
GSM Network → Android Phone (default dialer app) → CallControlService
            → WebSocket client → TCP/WebSocket → Linux/Asterisk → RTP/SIP/VoIP
```

Single Gradle module (`:app`), Kotlin + Jetpack Compose. Package / applicationId:
`com.shaeed.simlinkdialer`. This directory is **not a git repository**.

### Design constraints (honour these in every change)

- **Audio is bridged in hardware, not in software.** The phone behaves like an ordinary phone and
  audio leaves over a 3.5 mm, USB or Bluetooth headset, which Linux captures externally. Do not add
  GSM PCM capture, audio recording, or RTP streaming to this app — only *routing* control
  (speaker/Bluetooth); `MODIFY_AUDIO_SETTINGS` is declared but not yet used.
- **No root, no vendor-specific APIs.** The phone must be swappable for any supported Android
  device, so stay on public Telecom/Telephony APIs.
- **Android always connects outward**: Android is the WebSocket *client*, Asterisk the *server*.
- **Logic lives in the service layer, not the UI.** Open question: the spec calls for modifying an
  existing open-source dialer, but this repo is a standalone from-scratch app — so avoid deep
  coupling to the current Compose screen either way.
- **The spec's single "CallControlService → WebSocket client" box is deliberately two classes
  here.** Android binds an `InCallService` only while calls exist, so the socket lives in the
  always-on `GatewayService` instead. **Do not merge them** to "match the spec" — the connection
  would drop between calls.
- **Every command carries an `id`** so the server can correlate replies and retry safely.
- **`PROTOCOL.md` and the code change together.** Bump `Protocol.VERSION` when the shape changes.

## Commands

Use `./gradlew` from Bash or `gradlew.bat` from PowerShell.

```bash
./gradlew :app:assembleDebug           # debug APK
./gradlew :app:assembleRelease         # release APK
./gradlew :app:installDebug            # build + install on connected device
./gradlew :app:testDebugUnitTest       # JVM unit tests
./gradlew :app:connectedAndroidTest    # instrumented tests (device/emulator required)
./gradlew :app:lintDebug
./gradlew clean

# single unit test class / method
./gradlew :app:testDebugUnitTest --tests "com.shaeed.simlinkdialer.protocol.ProtocolTest"
./gradlew :app:testDebugUnitTest --tests "com.shaeed.simlinkdialer.protocol.ProtocolTest.*dtmf*"
```

A full `assembleDebug` from cold takes ~4 minutes here.

## Toolchain (differs from common defaults — check before changing build files)

- AGP **9.3.2**, Gradle **9.5.0**, Kotlin **2.2.10**, Compose BOM **2026.02.01**.
- Gradle daemon JVM toolchain **25** (`gradle/gradle-daemon-jvm.properties`, managed by
  `updateDaemonJvm` — do not hand-edit); `compileOptions` target **Java 11**.
- `compileSdk` and `targetSdk` **37**, `minSdk` **26**.
- Gradle **configuration cache is enabled** (`gradle.properties`).
- R8 keep rules live in `app/src/main/keepRules/rules.keep` (AGP merges that directory), **not**
  `proguard-rules.pro`. The `release` build type sets `optimization { enable = false }`, so R8 is off.
- Plugins applied: `com.android.application` and `org.jetbrains.kotlin.plugin.compose` only. There
  is no `org.jetbrains.kotlin.android` alias in `gradle/libs.versions.toml`.
- All dependency coordinates go through the version catalog; `settings.gradle.kts` sets
  `FAIL_ON_PROJECT_REPOS`, so repositories cannot be declared per-module.
- `androidx.core` is pinned at **1.10.1**, which predates `ServiceCompat.startForeground` — the
  service calls the platform `startForeground` overloads behind an SDK check instead.
- `org.json` is a **stub** in `android.jar`, so JVM unit tests pull in the real `org.json:json`
  (`testImplementation(libs.json)`). Without it every protocol test throws "Stub!".

## Architecture

`app/src/main/java/com/shaeed/simlinkdialer/`

| File | Role |
|---|---|
| `MainActivity.kt` | Compose dashboard: URL + token fields, start/reconnect, dialer-role and doze buttons, live log. Also the `ACTION_DIAL` activity (role eligibility). |
| `GatewayService.kt` | Always-on foreground service. Owns the client, the 15 s heartbeat, the `connected` snapshot, and the static `emit()` the Telecom side sends events through. |
| `net/GatewayClient.kt` | The WebSocket itself: one `OkHttpClient`, bearer auth on the upgrade, exponential backoff, cancels the previous socket before opening a new one. Delivers commands on the **main looper**. |
| `CommandRouter.kt` | Executes commands, builds replies, and holds the 32-entry per-connection reply cache that makes retries idempotent. |
| `CallManager.kt` | Registry of live `Call`s keyed by a **monotonic counter**. All call control, snapshots, event dedupe, and `request_id` hand-off. Synchronized. |
| `CallControlService.kt` | The `InCallService`. Turns Telecom callbacks into `incoming_call` / `call_state` events; suppresses transient and duplicate states. |
| `protocol/Protocol.kt` | Frame parsing and building, constants, error codes. Pure Kotlin + org.json. |
| `protocol/CallStates.kt` | Telecom state → protocol state, including `DisconnectCause` → `BUSY`/`FAILED`. |
| `call/CallTargets.kt` | Which call a command hits when `call_id` is omitted. |
| `GatewaySettings.kt` | SharedPreferences: URL, token, install-scoped device UUID, and the single default-URL constant. |
| `LogBuffer.kt` | 200-line `StateFlow` log, the only logging path (nothing goes to Logcat). |

Flow: UI → `GatewayService` → `GatewayClient` ⇄ Asterisk; inbound commands → `CommandRouter` →
`CallManager` → Telecom; Telecom callbacks → `CallControlService` → `GatewayService.emit`.

**Threading:** `GatewayClient` posts every command and `onOpened` to the main looper, so all
`Call` and `CallManager` access is single-threaded. `CallManager` is still synchronized because the
`connected` snapshot is built from an OkHttp thread. Keep it that way.

**What is unit-testable:** `protocol/` and `call/` are pure and covered (21 tests). `CallManager`,
`CommandRouter` and the services need Robolectric or an instrumented test and have none — put new
decision logic in the pure layer where it can be tested.

## Protocol

[`PROTOCOL.md`](PROTOCOL.md) is canonical — read it before touching anything on the wire. The
decisions most likely to trip you up:

- **Arguments and results are top-level**, per the project spec: `{"id":105,"cmd":"dial",
  "number":"+91..."}` and `{"id":106,"status":"ok","calls":[...]}`. There is no `params` or `data`
  envelope; an earlier draft of this app had one.
- **`call_id` is optional.** The spec's `answer()` / `hangup()` take no arguments, so omitting it
  selects a target by state priority (`call/CallTargets.kt`), and only then falls back to `no_call`.
- **`dial` replies before the call exists**, so the reply has no `call_id`. The first `call_state`
  event for that call carries `request_id` instead.
- **Events are fire-and-forget and are dropped while the link is down.** The `connected` event's
  call snapshot is the recovery mechanism; there is no queue.
- **Retries are idempotent within a connection only.** The reply cache is cleared on reconnect, so
  a retry that crosses a reconnect can dial twice — the server should re-sync with `current_call`.

## Runtime prerequisites on the device

- The app must hold the **default dialer role** or Telecom never binds `CallControlService`, and no
  call events or call control work. `ACTION_CHANGE_DEFAULT_DIALER` is unsupported from Android Q —
  the dashboard requests `RoleManager.ROLE_DIALER` and only falls back to the legacy intent below Q.
  Role eligibility is why `MainActivity` carries `ACTION_DIAL` intent-filters.
- Battery-optimization exemption ("Disable doze") to keep the socket alive.
- `CALL_PHONE`, `READ_PHONE_STATE`, `READ_CALL_LOG` and (API 33+) `POST_NOTIFICATIONS` are
  requested at first launch.
- `CHANGE_NETWORK_STATE` is declared solely to satisfy the API 34+ prerequisite for a
  `connectedDevice` foreground service; without a prerequisite permission `startForeground` throws.
- `allowBackup="false"` — the auth token lives in SharedPreferences and should not leave the device
  in a backup.

## Roadmap

- **Phase 1 — core gateway: implemented.** WebSocket client, bearer auth, heartbeat, dial, answer,
  reject, hangup, DTMF, caller ID, call-state events, `current_call` (plus `battery` and `version`).
  This is the surface the Asterisk server should be built against first.
- **Phase 2 — device status:** signal strength, operator, SIM info, device info, audio routing
  (`hold`, `resume`, `mute`, `speaker`), `network` / `health` events.
- **Phase 3 — extended:** SMS, USSD, contacts, call logs, multi-SIM, call waiting.

Deferred commands are rejected with `unknown_command`, not silently ignored.

## Known limitations

- **Nothing has been verified on a physical device.** Specifically unchecked: that the dialer role
  can actually be granted, that plain `ws://` connects, that `startForeground` succeeds on API 34+,
  and dialing on a dual-SIM handset.
- **No dial pad and no in-call UI.** The manifest qualifies for the role, but Android's guidance for
  `ROLE_DIALER` also expects incoming and ongoing call UIs; an inbound call currently shows nothing
  from this app. This is the strongest argument for the spec's "modify an existing dialer" route.
- Cleartext traffic is permitted **app-wide** (`res/xml/network_security_config.xml`) for LAN
  `ws://`. Narrow it to a domain-config if the server is ever reachable off-LAN.
- `STATE_SELECT_PHONE_ACCOUNT` (dual-SIM with no default) is reported but cannot be resolved — the
  call stalls until a default SIM is set in Android settings. Multi-SIM is Phase 3.
- The service does not start on boot; it must be started once from the dashboard.
- `READ_CALL_LOG` is requested but unused until `recent_calls` lands.
