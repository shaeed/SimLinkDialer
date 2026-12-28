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
`com.shaeed.simlinkdialer`.

### Design constraints (honour these in every change)

- **Audio is bridged in hardware, not in software.** The phone behaves like an ordinary phone and
  audio leaves over a 3.5 mm, USB or Bluetooth headset, which Linux captures externally. Do not add
  GSM PCM capture, audio recording, or RTP streaming to this app — only *routing* control, which is
  what the `audio_route` command does. A call that lands on the earpiece is inaudible to Asterisk,
  so routing is load-bearing here in a way it is not in an ordinary dialer.
- **No root, no vendor-specific APIs.** The phone must be swappable for any supported Android
  device, so stay on public Telecom/Telephony APIs.
- **Android always connects outward**: Android is the WebSocket *client*, Asterisk the *server*.
- **Logic lives in the service layer, not the UI.**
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
./gradlew :app:lintDebug              # catches NewApi — the compiler will not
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
| `MainActivity.kt` | Compose dashboard, in four tabs: **Status** (link, setup, start/stop, calls, device), **Dial** (the pad), **Settings** (URL, token, raw-frames switch) and **Log** (filters, copy, clear). Every piece of state lives in `GatewayDashboard`, never inside a tab, or switching tabs would discard a half-typed URL. The audio alert and the `tel:` card are pinned **above** the tabs — the card's effect resolves the call id, so it has to stay composed. Portrait stacks them uncapped; a short viewport (a landscape phone) drops the title bar and lays them **side by side**, because stacked under any cap that still leaves the tab usable, **End call** falls off the bottom. Only Status and Settings scroll; the log pane takes the rest of the Log tab, so a `LazyColumn` is never measured with infinite height. Also the `ACTION_DIAL` activity (role eligibility); with a number it pins the card, without one it opens the **Dial** tab. `launchMode="singleTask"`, so a second intent reaches `onNewIntent`. |
| `CallActivity.kt` | The handset's own call screen — Answer / Decline / Hang up, over the lock screen. **Deliberately not `MainActivity`**, which carries the URL, the token and the frame log; its own `taskAffinity`, so Back reaches the lock screen and not the dashboard. Stateless: it reads `GatewayState.calls`, so it follows Asterisk as readily as its own buttons, and finishes when the last call goes. |
| `CallActions.kt` | The one path from a handset tap to Telecom, shared by the call screen and the notification, so both log identically. Drops an action whose call has already gone. |
| `call/CallScreen.kt` | Pure: which call the notification and screen are about (**ringing outranks ongoing**, terminal states ignored), its status line, which of Answer/Decline/Hang up to offer, and whether the notification needs reposting. Where the handset's control rule lives, and what the tests cover. |
| `call/CallNotifier.kt` | The call notification, posted by **`CallControlService`** — calls exist whether or not the gateway runs. Its own high-importance but **silent** channel (Telecom owns the ringtone), with a full-screen intent on a ringing call. |
| `call/CallActionReceiver.kt` | The notification's buttons. Not exported; `FLAG_IMMUTABLE` PendingIntents with a request code **unique per call and action**, since extras do not distinguish two PendingIntents. |
| `call/EmergencyNumbers.kt` | Pure, over-inclusive fallback behind `TelephonyManager.isEmergencyNumber`, so `LocalDialer`'s guards are never the reason an emergency call does not go out. |
| `call/HandsetDialPolicy.kt` | Pure: whether to refuse a handset dial (and which guards an emergency number skips), and **which** new Telecom call belongs to it — matched against the ids present before the dial, since an emergency call is placed while Asterisk's own call is still up. |
| `ui/DialPad.kt` | The pad. Places calls through `LocalDialer`, never Telecom directly. |
| `GatewayService.kt` | Always-on foreground service. Owns the client, the 15 s heartbeat, the `connected` snapshot, and the static `emit()` the Telecom side sends events through. |
| `net/GatewayClient.kt` | The WebSocket itself: one `OkHttpClient`, bearer auth on the upgrade, exponential backoff, retires the previous socket by **generation** before opening a new one, so a cancelled socket's late callbacks cannot schedule a reconnect. Refuses an unusable URL or token instead of throwing. Delivers commands on the **main looper**. |
| `net/ServerUrl.kt` | Pure validation of the URL (`ws`/`wss`, via OkHttp's own parser) and the token (printable ASCII). Run in the UI and again in `connect()`. |
| `net/LinkState.kt` | The link as one value, its retry deadline, and its notification text. `GatewayClient` is the only producer; the notification and the dashboard both read it through `GatewayState`. |
| `GatewayState.kt` | Process-level `StateFlow`s of the link, the service, the live calls, the audio route, per-SIM readings and battery — the `LogBuffer` pattern. `GatewayService` writes the link and device readings; **`CallControlService` writes calls and audio**, because Telecom binds it whether or not the gateway is running. Stopping the service clears the readings but deliberately *not* the calls. Compose only reads. |
| `ui/GatewayPresentation.kt` | Pure: link state → card text and severity, prerequisites → checklist rows and their fixes, state → primary-button label. Where the dashboard's decisions live, and what the tests cover. |
| `ui/GatewayCards.kt` | The two cards those decisions render into. |
| `ui/StatusPresentation.kt` | Pure: the **audio alert** (earpiece on a connected call is an error — PROTOCOL.md §8), call rows with redacted numbers, SIM/battery/audio rows, and the log filter, its prefix-first classifier and the export. |
| `ui/StatusCards.kt` | The alert, calls and device cards. |
| `device/DeviceStatus.kt` | `SimStatus`, `BatteryStatus`, `AudioStatus` and their parsers. Value types, not `JSONObject`, so a `StateFlow` drops an unchanged reading instead of recomposing on every signal wobble. |
| `CommandRouter.kt` | Dispatches every command, builds replies, and holds the 32-entry per-connection reply cache that makes retries idempotent. Domain work is delegated, not inlined. |
| `CallManager.kt` | Registry of live `Call`s keyed by a **monotonic counter**. All call control, snapshots, event dedupe, and `request_id` hand-off. Synchronized. |
| `CallControlService.kt` | The `InCallService`. Turns Telecom callbacks into `incoming_call` / `call_state` events, posts the **call notification**, answers `onBringToForeground` with the call screen, and owns **mute and audio routing** (both are InCallService operations, not `Call` ones). Bound only while calls exist, so audio commands answer `no_call` otherwise. Also publishes the call list and audio state to `GatewayState` — separately from `emit`, which suppresses silent states and repeats that the screen still wants. |
| `device/SimInfo.kt` | Active SIMs and the slot ↔ `PhoneAccountHandle` mapping for multi-SIM dialing. |
| `device/NetworkMonitor.kt` | Per-SIM signal and service state → throttled `network` events, and every reading **before** the throttle to `GatewayState` — the throttle spares the socket, not the screen. |
| `device/BatteryMonitor.kt` | `ACTION_BATTERY_CHANGED` → throttled `battery` events, and likewise every reading to `GatewayState`, before the 5-point gate. |
| `device/Permissions.kt` | Every runtime-permission and prerequisite check, including the dialer role and Doze exemption. |
| `device/AudioRoutes.kt`, `NetworkTypes.kt`, `SignalLevels.kt`, `Throttle.kt` | Pure mappers and the event rate limiter. |
| `messaging/SmsGateway.kt` | Outbound SMS and its `sms_status` events. |
| `messaging/SmsReceiver.kt` | Inbound SMS → the `sms` event. Manifest-registered, `BROADCAST_SMS`-protected. |
| `messaging/UssdRunner.kt` | One-shot USSD and its `ussd_result` event. |
| `data/CallLogReader.kt`, `SmsInboxReader.kt`, `ContactsLookup.kt` | `recent_calls`, `recent_sms`, `lookup_contact`. |
| `protocol/Protocol.kt` | Frame parsing and building, constants, error codes. Pure Kotlin + org.json. |
| `protocol/FrameLog.kt` | Allowlisted one-line frame summaries and number redaction for the in-app log. Raw frames only behind the dashboard switch. |
| `protocol/CallStates.kt` | Telecom state → protocol state, including `DisconnectCause` → `BUSY`/`FAILED`. |
| `call/CallTargets.kt` | Which call a command hits when `call_id` is omitted. |
| `call/DialRequest.kt` | Pure `tel:` URI → number, for the intents the activity answers. |
| `call/LocalDialer.kt` | Places and ends a call started by hand at the handset, from the `tel:` card or the dial pad. Separate from `CommandRouter.dial`: it clears the pending dial so a local call cannot inherit a remote `request_id`, and refuses while any call is up — **except for an emergency number**, which skips those guards. |
| `GatewaySettings.kt` | SharedPreferences: URL, token, install-scoped device UUID, the raw-frame and permission-prompt flags, and the single default-URL constant. |
| `LogBuffer.kt` | 200-line `StateFlow` log with monotonic line ids, the only logging path (nothing goes to Logcat). A frame line keeps **both** its redacted summary and the raw frame, so the raw-frames switch is display-only and a copied log is always redacted. Heartbeats are deliberately not logged. |

Flow: UI → `GatewayService` → `GatewayClient` ⇄ Asterisk; inbound commands → `CommandRouter` →
`CallManager` → Telecom; Telecom callbacks → `CallControlService` → `GatewayService.emit`.

**Threading:** `GatewayClient` posts every command and `onOpened` to the main looper, so all
`Call` and `CallManager` access is single-threaded. `CallManager` is still synchronized because the
`connected` snapshot is built from an OkHttp thread. Keep it that way.

**What is unit-testable:** `protocol/`, `call/`, and the mappers in `device/`, `data/` and
`messaging/`, and `ui/GatewayPresentation.kt`, `ui/StatusPresentation.kt`, `call/CallScreen.kt`, `call/EmergencyNumbers.kt` and `call/HandsetDialPolicy.kt`, are pure and covered (165 tests). Framework constants (`Call.STATE_*`,
`CallAudioState.ROUTE_*`, `CallLog.Calls.*_TYPE`, SMS result codes) are compile-time ints, so they
work in JVM tests even though android.jar's *methods* are stubs. `CallManager`, `CommandRouter`, the
monitors and the services need Robolectric or an instrumented test and have none — **put new
decision logic in the pure layer** where it can be tested.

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
- **Three commands finish after their reply**: `dial`, `sms_send` and `ussd` all reply `ok` at once
  and report the real outcome in an event carrying `request_id`. This is what keeps the router
  synchronous and the reply cache meaningful; follow the same pattern for anything new that waits.
- **A SIM is identified by slot index (`"sim": 0`), never subscription id**, which is reassigned
  when a SIM is swapped.
- **Inbound SMS is the one event whose loss is unrecoverable** from the `connected` snapshot, so the
  server re-reads `recent_sms` after a reconnect. Do not add a queue; the protocol does not have one.

## Testing on hardware

- `docs/ASTERISK_INTEGRATION.md` — **read before starting the server repo.** Asterisk takes a
  trunk as a *channel* (signalling and media bound together); this app is a control plane with the
  audio on a separate wire, so there is no `chan_simlink` to `Dial()`. Compares `chan_mobile`
  (which already does much of this over Bluetooth HFP), an ARI application over this protocol, and
  a hardware gateway. Also records *why* the hardware audio bridge exists: Android reserves
  `CAPTURE_AUDIO_OUTPUT` for system apps, so an unprivileged app cannot capture call audio at all.
- `docs/ARI_APPLICATION.md` — design sketch for the Linux half as an ARI application: both call
  flows, the state mapping, `(device_id, call_id)` correlation, and the constraint that shapes it
  — **one headset lead is one speech channel**, so a phone carries one audible call however many
  the protocol allows.
- `docs/DEVICE_TEST_PLAN.md` — 265 manual test cases split by phase, with a gating section to run
  first. Its §6 lists places where the code and `PROTOCOL.md` disagree; expected results follow the
  **code**.
- `tools/gateway_harness.py` — a stand-in Asterisk server for driving the app by hand
  (`pip install websockets==17.4`). It logs every frame to JSONL and prints `WARN` lines for
  protocol violations: a first frame that is not `connected`, a missed heartbeat, a duplicate
  terminal state, a stray `request_id`, a `data`/`params` envelope, a millisecond timestamp, or more
  than one open connection. Treat a WARN as a failure even when the test passed.

## Runtime prerequisites on the device

- The app must hold the **default dialer role** or Telecom never binds `CallControlService`, and no
  call events or call control work. `ACTION_CHANGE_DEFAULT_DIALER` is unsupported from Android Q —
  the dashboard requests `RoleManager.ROLE_DIALER` and only falls back to the legacy intent below Q.
  Role eligibility is why `MainActivity` carries `ACTION_DIAL` intent-filters.
- Battery-optimization exemption ("Disable doze") to keep the socket alive.
- Runtime permissions are requested **once per install** (`GatewaySettings.permissionsRequested`);
  after that the dashboard offers a button, which becomes "Open app settings" once the system stops
  offering a rationale. They are listed in one place in
  `device/Permissions.kt`: `CALL_PHONE`, `READ_PHONE_STATE`, `READ_PHONE_NUMBERS`, `READ_CALL_LOG`,
  `READ_CONTACTS`, `SEND_SMS`, `RECEIVE_SMS`, `READ_SMS`, and `POST_NOTIFICATIONS` on API 33+.
  **SMS and call-log permissions are restricted groups** — a sideloaded build can hold them, but a
  Play-distributed build would need a policy declaration. Every gated call checks first and replies
  `permission_denied`; nothing throws at the remote caller.
- `CHANGE_NETWORK_STATE` is declared solely to satisfy the API 34+ prerequisite for a
  `connectedDevice` foreground service; without a prerequisite permission `startForeground` throws.
- `allowBackup="false"` — the auth token lives in SharedPreferences and should not leave the device
  in a backup.

## Roadmap — all three phases implemented

- **Phase 1 — core gateway.** WebSocket client, bearer auth, heartbeat, dial, answer, reject,
  hangup, DTMF, caller ID, call-state events, `current_call`.
- **Phase 2 — device status.** `sim_info`, `network` (operator, generation, dBm, 0-4 level,
  roaming), `battery` as both command and event, device info on `version` and `connected`,
  `health`, `config`, and audio control: `hold`, `resume`, `mute`, `audio_route` / `speaker`.
- **Phase 3 — extended.** `sms_send` + inbound `sms`, `recent_sms`, `ussd`, `lookup_contact`,
  `recent_calls`, multi-SIM via the `sim` argument, and call waiting as concurrent-call handling.

Unknown commands are rejected with `unknown_command`; things the platform cannot do answer
`not_supported` rather than failing silently — see PROTOCOL.md §10 for what those are and why
(IMEI/ICCID, interactive USSD menus, toggling network call waiting, cell location).

## Known limitations

- **Nothing has been verified on a physical device.** The app has been driven on an API 37 emulator
  against `tools/gateway_harness.py` (reached over `adb reverse`, since the host firewall blocks
  `10.0.2.2`). Confirmed there: it renders in portrait and landscape and scrolls in both; plain
  `ws://` connects and `startForeground` succeeds; the notification and the status card track
  connect, drop, auth rejection and stop; frames log as summaries with numbers hidden; the dialer
  role binds `CallControlService`, so `adb emu gsm call` produced an `incoming_call` event; the
  `tel:` card placed an outgoing call (`DIALING → CALLING → CONNECTED`, **no `request_id`**) and
  **End call** ended it (`DISCONNECTED`, cause `LOCAL`) after surviving a rotation; and Stop with a
  call up asks first. The tabs were driven there too: a URL edit survives a tab switch and a
  rotation, the calls panel tracked a live call with its number redacted, the device panel followed
  a `dumpsys battery set level` the socket never saw, `mute on` raised the muted alert, and Stop
  with a call up left the call row while clearing SIM and battery. The call surfaces were driven
  there as well: an incoming call raised the notification **with the gateway stopped**, Answer and
  Hang up and Decline all worked from it, `USE_FULL_SCREEN_INTENT` was granted (with the dialer
  role held; which of the two granted it was not established) and `CallActivity` woke the locked
  screen and showed the caller, its own Answer and Hang up worked there, **Back from it reached
  the lock screen and not the dashboard**, a second call switched the notification to the ringing
  one with *and 1 other call* and declining it reverted the notification, answering a second call
  put the first on `HOLDING` and Hang up correctly ended the **active** one, the dial pad placed a
  call and logged it redacted, a bare `ACTION_DIAL` and a bare `CALL_BUTTON` both opened the Dial
  tab, and the pad scrolled to Call in landscape with both cards pinned. Everything that needs real radio hardware is still unchecked:
  dual-SIM dialing, multi-digit DTMF pacing, SMS send/receive, USSD, and audio routing over a real
  headset — the emulator offers **only** the speaker route, so the earpiece alert, the one failure
  the server cannot see, is covered by unit tests alone. Dual SIM, pulling a SIM, the
  missing-permission SIM row, and the emergency-number bypass (never dialled, by policy) are
  untested too. Whether the restricted SMS and call-log permissions can be granted for this install
  method is also still unknown.
- **The call UI is deliberately minimal**: Answer, Decline, Hang up and a dial pad, and nothing
  else. No contacts, no call history, no in-call keypad, no merge or transfer. **Mute and audio
  route are absent on purpose** — the route *is* the audio bridge (PROTOCOL.md §8), and a second
  controller at the handset is how the server ends up believing a route it no longer holds. The
  dashboard's call list stays read-only for the same reason. If this phone ever needs to be a
  phone someone carries, that is still the argument for the spec's "modify an existing dialer".
- **`Call.answer()` and `Call.disconnect()` are fire-and-forget**, so an `ok` reply means the app
  issued the operation, not that Telecom carried it out. The server should trust `call_state`.
  This is how a race was found and fixed: `hangup` on a call still `RINGING` — which
  `CallTargets` allows, and which an `answer` immediately followed by a `hangup` produces — called
  `disconnect()`, which Telecom ignores for a ringing call, so the reply was `ok` and the call
  stayed up. It now rejects such a call, the same split `reject` already made.
- **Every incoming call now wakes the gateway phone's screen** and shows the caller, over the lock
  screen. That is what `ROLE_DIALER` expects, but it is a change in how the handset behaves where
  it sits.
- Cleartext traffic is permitted **app-wide** (`res/xml/network_security_config.xml`) for LAN
  `ws://`. Narrow it to a domain-config if the server is ever reachable off-LAN.
- **Slot-to-SIM dialing needs API 30+** (`TelephonyManager.getSubscriptionId(handle)`); below that
  an explicit `sim` is answered with `not_supported`. The handle's `id` string is deliberately not
  parsed — its format is vendor-specific.
- DTMF digits are played with no tone duration or inter-digit gap. If an IVR misses them, pace them
  through the handler rather than looping tighter.
- `audio_route` should be sent **after** the call reaches `CONNECTED`; Telecom can override a route
  requested earlier.
- **`sms_status: delivered` only means a status report arrived for every part**, not that delivery
  succeeded — the real outcome is in the delivery PDU, which is deliberately not parsed (that keeps
  the PendingIntents immutable). Many carriers send no report at all, so treat `sent` as the
  operational signal.
- The service does not start on boot; it must be started once from the dashboard.
