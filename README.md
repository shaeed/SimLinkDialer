# SimLink Dialer

An Android app that turns a stock, unrooted phone into a **GSM trunk that Asterisk controls
remotely**. The phone keeps its SIM and its radio; Asterisk gets a WebSocket it can dial, answer
and hang up over.

```
GSM Network  ->  Android phone (default dialer)  ->  CallControlService
             ->  WebSocket client  ->  TCP/WS  ->  Linux/Asterisk  ->  RTP/SIP/VoIP
```

This repository is the **Android half**. The Asterisk/Linux side lives elsewhere and is not built
yet; it will be written against [`PROTOCOL.md`](PROTOCOL.md), which is the canonical contract.

> **Before building that half, read
> [`docs/ASTERISK_INTEGRATION.md`](docs/ASTERISK_INTEGRATION.md).** Asterisk expects a trunk to be
> a *channel* — signalling and media together — and this app's protocol is a control plane with
> the audio on a separate wire. Closing that gap is a real piece of work, and Asterisk already
> ships `chan_mobile`, which does much of this job over Bluetooth. The doc compares the options.

> **Status:** all three protocol phases and three UI phases are implemented, with 165 unit tests.
> **Nothing has been verified on a physical handset** — the app has been driven on an API 37
> emulator against the bundled test server. See [Known limitations](#known-limitations).

## The one design decision to read first

**Audio is bridged in hardware, not in software.** The phone behaves like an ordinary phone and
audio leaves over a 3.5 mm, USB or Bluetooth headset, which the Linux box captures externally.
This app never captures, records or streams the GSM audio — it only *routes* it.

That makes routing load-bearing in a way it is not in an ordinary dialer: **a call that lands on
the earpiece is silence as far as Asterisk is concerned**, and nothing on the wire reports it. The
socket is healthy, the call is up, the audio simply is not there. The app raises that case as an
error on its own screen, because it is the one failure the server cannot see.

## What it does

**Calls** — dial, answer, reject, hangup, DTMF, hold/resume, caller ID, call-state events, call
waiting, and multi-SIM dialing by slot index.

**Device** — SIM info, signal and network generation, battery, operator, roaming, health, and
audio control (mute, `audio_route`).

**Messaging** — send and receive SMS, recent SMS and call log, contact lookup, and one-shot USSD.

**At the handset** — a minimal dialer UI: an incoming-call screen over the lock screen, a call
notification with Answer / Decline / Hang up, and a dial pad. Deliberately nothing more — see
[Scope](#scope-what-this-app-will-not-do).

Full command and event reference: [`PROTOCOL.md`](PROTOCOL.md).

## Build and run

```bash
./gradlew :app:assembleDebug        # debug APK
./gradlew :app:installDebug         # build and install on a connected device
./gradlew :app:testDebugUnitTest    # 165 JVM unit tests
./gradlew :app:lintDebug            # catches NewApi, which the compiler will not
```

Kotlin + Jetpack Compose, single Gradle module. `minSdk` 26, `compileSdk`/`targetSdk` 37.

### On the device

The app needs three things before it works, and the dashboard checks all three:

1. **The default dialer role.** Without it Telecom never binds the InCallService, and no call
   events or call control work at all.
2. **A battery-optimisation exemption**, to keep the socket alive.
3. **Runtime permissions** — phone, SMS, contacts and call log.

Then set the Asterisk WebSocket URL and auth token on the **Settings** tab and start the gateway.

> **SMS and call-log permissions are restricted groups.** A sideloaded build can hold them; a
> Play-distributed build would need a policy declaration.

### Testing without Asterisk

[`tools/gateway_harness.py`](tools/gateway_harness.py) is a stand-in server for driving the app by
hand. It logs every frame to JSONL and prints `WARN` for protocol violations — a missed heartbeat,
a duplicate terminal state, a stray `request_id`. Treat a WARN as a failure even when the test
passed.

```bash
pip install websockets==17.4
python tools/gateway_harness.py --token secret123 --log harness.jsonl
```

[`docs/DEVICE_TEST_PLAN.md`](docs/DEVICE_TEST_PLAN.md) has 265 manual test cases for real hardware,
with a gating section to run first.

## Scope: what this app will not do

These are decisions, not gaps:

- **No audio capture, recording or RTP.** The bridge is hardware. See above.
- **No root, no vendor APIs.** The phone must be swappable for any supported Android device, so
  everything stays on public Telecom/Telephony APIs.
- **Android always connects outward.** Android is the WebSocket client, Asterisk the server.
- **No mute or audio-route control at the handset.** The route *is* the audio bridge, and a second
  controller at the phone is how a server ends up believing a route it no longer holds. The
  dashboard's call list is read-only for the same reason.
- **No contacts, call history, in-call keypad, merge or transfer in the call UI.** The handset is a
  trunk, not a phone someone carries.
- **No event queue.** Events are fire-and-forget and are dropped while the link is down; the
  `connected` snapshot is the recovery mechanism. Inbound SMS is the one event whose loss is
  unrecoverable from that snapshot, so the server re-reads `recent_sms` after a reconnect.

## Known limitations

- **Nothing has been verified on a physical handset.** Everything needing real radio hardware is
  unchecked: dual-SIM dialing, DTMF pacing against a real IVR, SMS send/receive, USSD, and audio
  routing over a real headset. The emulator offers only the speaker route, so the earpiece alert —
  the most important failure case — is covered by unit tests alone.
- **Telecom call operations are fire-and-forget**, so an `ok` reply means the app issued the
  operation, not that it was carried out. Trust `call_state`.
- **Retries are idempotent within a connection only.** The reply cache is cleared on reconnect, so
  a retry that crosses one can dial twice; the server should re-sync with `current_call`.
- **DTMF digits have no pacing** — no tone duration or inter-digit gap.
- **`audio_route` should be sent after the call reaches `CONNECTED`**; Telecom can override a route
  requested earlier.
- **`sms_status: delivered` only means a status report arrived** for every part, not that delivery
  succeeded. Many carriers send none at all, so treat `sent` as the operational signal.
- **Cleartext traffic is permitted app-wide** for LAN `ws://`. Narrow it to a domain config if the
  server is ever reachable off-LAN.
- **The service does not start on boot**; it must be started once from the dashboard.
- **Every incoming call wakes the phone's screen** and shows the caller, over the lock screen. That
  is what the dialer role expects, but it changes how the handset behaves where it sits.

## Security notes

The auth token is stored in SharedPreferences with `allowBackup="false"`, so it does not leave the
device in a backup, and `config` never returns it. The in-app log redacts phone numbers and message
bodies by default; raw frames are behind a switch and are display-only, so a copied log is always
redacted. The call screen is a separate activity from the dashboard precisely so a locked phone
never shows the server URL, the token or the frame log.

## Documentation

| File | What it is |
|---|---|
| [`PROTOCOL.md`](PROTOCOL.md) | The canonical wire contract. Read it before changing anything on the wire. |
| [`CLAUDE.md`](CLAUDE.md) | Architecture, file-by-file roles, and the reasoning behind the design constraints. |
| [`docs/ASTERISK_INTEGRATION.md`](docs/ASTERISK_INTEGRATION.md) | How this reaches Asterisk, what is still missing, and the alternatives — including `chan_mobile`. |
| [`docs/ARI_APPLICATION.md`](docs/ARI_APPLICATION.md) | Design sketch for the Linux half, if it is built as an ARI application over this protocol. |
| [`docs/DEVICE_TEST_PLAN.md`](docs/DEVICE_TEST_PLAN.md) | 265 manual test cases for real hardware. |

## License

[MIT](LICENSE).
