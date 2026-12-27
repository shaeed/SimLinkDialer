# SimLink Dialer — on-device test plan

Manual test plan for a real handset, organised by project phase. Nothing in this app has been
verified on hardware; this plan is what turns "it compiles and the unit tests pass" into "the
gateway works".

- Protocol under test: **v2** (`PROTOCOL.md`)
- Harness: `tools/gateway_harness.py` — a stand-in for the Asterisk server, **not** the Asterisk
  integration
- Expected results are taken from the **code**, not only from `PROTOCOL.md`. Where the two differ,
  §6 records it.

Work the sections in order. §0.9 is a gate: if any of it fails, later sections will fail for
reasons that have nothing to do with what they are testing.

---

## 0. Setup

### 0.1 What you need

| Item | Why |
|---|---|
| **Phone A** — the gateway. Dual-SIM on **API 30+** if possible | Multi-SIM tests need API 30+ for slot→account mapping |
| A second device on **API 26-29**, if you have one | Exercises the legacy `PhoneStateListener` and `setAudioRoute` paths |
| **Phone B** — the far end | Dial, answer, hangup, caller ID |
| **A third line** | Call-waiting tests need a second inbound call |
| **TRRS (3.5 mm) cable** into the Linux capture input | The hardware audio bridge — the whole point |
| **USB-C audio adapter** and a **Bluetooth headset** | The other two bridge routes |
| A number with an **IVR menu** | Multi-digit DTMF |
| Your carrier's **balance USSD code** | USSD tests |
| A number that is **busy** (take Phone B off-hook) and one that is **unreachable** | `BUSY` / `FAILED` states |
| Contacts saved as `+91…`, `0…` and plain local format | `lookup_contact` number matching |
| PC on the **same LAN** as the phone | The harness |

### 0.2 Record this for every run

Fill this in before you start; a carrier or OEM quirk looks exactly like an app bug without it.

| Field | Value |
|---|---|
| Date / tester | |
| App commit | `5d60107` (or later — record it) |
| Protocol version | v2 |
| Phone A model / OEM skin | |
| Android version / API level | |
| Carrier(s), SIM slot(s) | |
| **Install method** (`adb install`, file manager, …) | |
| Harness transcript file | `harness.jsonl` |

### 0.3 Safety — read before granting the dialer role

- **Granting the dialer role replaces the phone's normal call UI** with this app's own, which is
  deliberately minimal: Answer, Decline, Hang up and a dial pad, and nothing else. No contacts, no
  call history, no in-call keypad, no merge or transfer. Treat the handset as a trunk, not a phone
  you would carry.
  - Before you start, enable **Settings → Accessibility → Power button ends call** (wording varies).
  - Write down how to restore your normal dialer: **Settings → Apps → Default apps → Phone app**.
  - Keep `hangup` ready in the harness; it works with no `call_id`.
- **Never dial emergency numbers.** The preloaded dialer always handles those anyway, but do not
  test it.
- **Calls, SMS and USSD cost money.** Multipart SMS tests send several messages.

### 0.4 adb

`adb` ships with the SDK; it is not on PATH here. Use the full path, which from
`local.properties` is `<sdk.dir>\platform-tools\adb.exe`. In this document it is written as `adb`.

```bash
adb devices                      # confirm the phone is attached and authorised
adb logcat -b crash              # the ONLY Logcat the app produces; everything else goes to the
                                 # in-app Log tab, not Logcat
adb logcat -s Telecom:V          # useful when a call state looks wrong
```

> **The in-app log summarises frames.** It shows `cmd`, `event`, `id`, `status` and the like, and
> hides numbers, message text and contact names. When a test asks you to read a frame's contents
> from the phone, turn on **Raw frames** on the **Settings** tab first — or just read
> `harness.jsonl`, which always has the whole frame. The switch only changes what is *displayed*:
> **Copy** on the Log tab always exports the redacted summaries.

### 0.5 Build and install

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 0.6 Permissions

Launch the app once and accept every prompt. Then verify, and fill gaps:

```bash
adb shell dumpsys package com.shaeed.simlinkdialer | grep -A40 "runtime permissions"

adb shell pm grant com.shaeed.simlinkdialer android.permission.CALL_PHONE
adb shell pm grant com.shaeed.simlinkdialer android.permission.READ_PHONE_STATE
adb shell pm grant com.shaeed.simlinkdialer android.permission.READ_PHONE_NUMBERS
adb shell pm grant com.shaeed.simlinkdialer android.permission.READ_CALL_LOG
adb shell pm grant com.shaeed.simlinkdialer android.permission.READ_CONTACTS
adb shell pm grant com.shaeed.simlinkdialer android.permission.SEND_SMS
adb shell pm grant com.shaeed.simlinkdialer android.permission.RECEIVE_SMS
adb shell pm grant com.shaeed.simlinkdialer android.permission.READ_SMS
adb shell pm grant com.shaeed.simlinkdialer android.permission.POST_NOTIFICATIONS
```

> **SMS and call-log permissions are restricted groups.** Whether they can be granted at all
> depends on how the app was installed. If a `pm grant` is refused, that is a finding — record it
> against `X-PERM-04`, do not work around it silently.

**Revoking a runtime permission kills the app process.** Every permission-negative test therefore
runs: revoke → reopen the app → tap the primary button → wait for `connected` → send the command.

### 0.7 Dialer role and Doze

```bash
adb shell cmd role get-role-holders android.app.role.DIALER     # who holds it now
adb shell cmd role add-role-holder android.app.role.DIALER com.shaeed.simlinkdialer
adb shell dumpsys deviceidle whitelist +com.shaeed.simlinkdialer
```

Prefer the in-app route first — that is the path a user takes, and it is what `P1-UI-03` tests:
the **Setup** card's dialer-role row has a **Default dialer** button, and its battery row a
**Disable doze** one. Tap **Show** on that card if it is collapsed. The adb commands are the
fallback if a dialog never appears.

### 0.8 Start the harness

```bash
pip install websockets==17.4
python tools/gateway_harness.py --token secret123 --log harness.jsonl
```

Then on the phone, **on the Settings tab**: set **Asterisk WebSocket URL** to
`ws://<PC LAN IP>:8080/ws`, set **Auth token** to `secret123`, and tap the primary button (**Start gateway**, or **Apply & reconnect** once you
have edited the fields).

> **The primary button is labelled by state** (`P1-UI-19`): **Start gateway** when the service is
> stopped, **Reconnect** when it is up, **Retry now** while it is backing off, and
> **Apply & reconnect** when the URL or token field has been edited. Where a step below says
> "tap **Start / reconnect**", tap that button under whatever label it currently shows. It is on
> **both** the Status and Settings tabs, so a step that edits a field and one that only starts the
> service can each stay where it is.


- Find the PC's LAN IP with `ipconfig` (Windows) or `ip addr` (Linux).
- **Allow the port through the PC firewall**, or the phone's connection will simply time out.
  Windows will usually prompt the first time; if it did not, add an inbound rule for TCP 8080.
- Type `help` at the harness prompt for the command list. Every frame is printed and appended to
  `harness.jsonl`.
- The harness prints `WARN` lines automatically for: a first frame that is not `connected`, a
  heartbeat gap over 20 s, a second terminal state for one `call_id`, a `request_id` on anything but
  a call's first event, a `data`/`params` envelope, a millisecond `timestamp`, and more than one
  open connection. **A WARN is a test failure even if the test you were running passed.**

### 0.9 Gating tests — run first, in order, and stop on failure

| ID | Test | Pass criteria |
|---|---|---|
| **G-01** | App installs and launches | Dashboard appears; permission prompts shown |
| **G-02** | All runtime permissions granted | §0.6 shows no missing permission, or the refusal is recorded |
| **G-03** | App holds the dialer role | `cmd role get-role-holders` returns the package |
| **G-04** | Link comes up | Harness logs `connected` as the first frame |
| **G-05** | One outgoing call connects | `dial` → Phone B rings → answer → `CONNECTED` event |
| **G-06** | **Two-way audio over the wired headset** | Far end heard on the Linux capture, *and* audio injected into the headset mic pin heard at the far end |

G-06 is the project's core assumption. If it fails, the gateway cannot work regardless of how much
of the rest passes — stop and investigate the bridge wiring before continuing.

---

## 1. Phase 1 — core gateway

Each test: **Pre** (preconditions) → **Do** (exact harness line or phone action) → **Expect** →
**Pass**. Mark Pass / Fail / **Record** (carrier- or OEM-dependent, not an app verdict) / N/A.

### 1.1 Link and handshake

**P1-LINK-01 — `connected` is the first frame**
Pre: harness running, service stopped. Do: tap **Start gateway**.
Expect: harness logs `upgrade: device_id=<uuid> protocol=2 auth=Bearer secret123`, then `connected`
carrying `protocol_version: 2`, `app_version`, `device_id`, `sdk_int`, `manufacturer`, `model`,
`android_release`, `calls: []`, `sims: [...]`. Pass: no WARN about the first frame.

**P1-LINK-02 — Heartbeat cadence**
Do: leave the link idle 90 s. Expect: `heartbeat` about every 15 s with `uptime_s` increasing and
`call_count: 0`. Pass: no heartbeat WARN; gaps 14-17 s.

**P1-LINK-03 — `health` rides with the heartbeat, throttled**
Do: watch 3 minutes idle. Expect: `health` at most once a minute, and only when something changed.
Pass: no `health` flood.

**P1-LINK-04 — Abrupt link loss and backoff**
Do: `drop`. Expect: in-app log shows `WS ERROR`, then `RECONNECTING in 1s`, `2s`, `4s`, `8s` … if the
harness stays down; capped at 60 s. Pass: delays double; never faster than 1 s.

**P1-LINK-05 — Backoff resets after a good connect**
Pre: after P1-LINK-04 has reached ≥8 s. Do: let it reconnect. Expect: `connected` again; then `drop`
once more and the first retry is **1s**, not 8s. Pass: counter reset.

**P1-LINK-06 — Graceful server close reconnects** *(regression: the `onClosing` fix)*
Do: `close`. Expect: in-app log `WS CLOSED (1000 harness close)` then a reconnect within ~1 s.
Pass: it reconnects without waiting for a ping timeout.

**P1-LINK-07 — Bad token backs off hard**
Do: on the phone change the token to `wrong`, tap Start. Expect: harness logs `rejecting upgrade with
401`; in-app log shows `AUTH REJECTED — check the token` and `RECONNECTING in 60s`. Pass: 60 s, not 1 s.

**P1-LINK-08 — 403 behaves like 401**
Do: harness `reject 403`, then `drop`. Expect: same hard backoff. Pass: 60 s.

**P1-LINK-09 — Recovery after fixing the token**
Pre: P1-LINK-07. Do: harness `reject none`; set the right token on the phone; tap Start.
Expect: immediate `connected`. Pass: no 60 s wait after an explicit Start.

**P1-LINK-10 — Wi-Fi off/on**
Do: turn Wi-Fi off 30 s, then on. Expect: failure logged, reconnect once the network returns.
Pass: link restored without touching the app.

**P1-LINK-11 — Airplane mode**
Do: airplane mode on 30 s, then off. Expect: as above. Pass: link restored.

**P1-LINK-12 — No socket leak on repeated Start** *(regression)*
Do: tap the primary button (**Reconnect** after the first tap) 5 times, ~2 s apart. Expect: harness
shows `open=1` throughout.
Pass: **no** "connections are open at once" WARN; exactly one `connected` per tap.

**P1-LINK-13 — Wrong path is refused**
Do: set the URL to `ws://<ip>:8080/nope`, tap Start. Expect: harness WARNs about the path and
answers 404; app retries. Pass: app does not treat 404 as success.

**P1-LINK-14 — Device id is stable**
Do: note `device_id`; force-stop the app; reconnect. Expect: same uuid. Then clear app data and
reconnect. Expect: a **different** uuid. Pass: stable across restarts, regenerated on data clear.

**P1-LINK-15 — Cleartext `ws://` is permitted**
Covered implicitly by any successful connect. Pass: no `CLEARTEXT communication not permitted`
in the in-app log.

### 1.2 Dashboard, service lifecycle, persistence

**P1-UI-01 — Permission prompts on first launch**
Pre: fresh install. Do: launch. Expect: the runtime permission dialog(s). Pass: every denial is
logged in the in-app panel as `PERMISSION DENIED: <name>`.
Then relaunch. Expect: **no** second round of prompts — the unprompted request is once per install.
Instead the **Setup** card's permissions row lists what is missing and offers **Grant**. Tapping it
re-requests; once the system stops offering a rationale ("don't ask again") that button becomes
**App settings**. Pass: the row names what is missing and turns to `OK / All granted` once
everything is granted (it re-reads when the dashboard resumes).

**P1-UI-02 — Settings persist**
Do: set URL and token, Start, force-stop the app, reopen. Expect: both fields still filled.
Pass: no reversion to `ws://192.168.1.50:8080/ws`.

**P1-UI-03 — Default dialer button**
Do: on the **Setup** card (tap **Show** if collapsed), tap **Default dialer** on the dialer-role
row. Expect: the system role dialog; after accepting, the in-app log says `Default dialer role
granted` and the row turns to `OK / Held`. Pass: dialog appears and the row updates.
*If it never appears, that is a finding; see §6.*

**P1-UI-04 — Doze button**
Do: on the **Setup** card, tap **Disable doze** on the battery row, allow. Verify with
`adb shell dumpsys deviceidle whitelist | grep simlinkdialer`. Pass: listed, and after returning to
the dashboard the row reads `OK / Exempt` (it re-reads on resume).

**P1-UI-05 — Clear log**
Do: on the **Log** tab, tap **Clear**. Pass: panel empties; the link is untouched.

**P1-UI-05b — The log follows the tail, and lets go when you scroll**
Do: leave the gateway running for ~1 h, past the 200-line cap (heartbeats are not logged, so this
needs real traffic — drive a few commands from the harness). Expect: the newest line stays visible
the whole time. Do: scroll up into the history and wait for new lines. Pass: the view stays where
you put it, and resumes following once you scroll back to the bottom.

**P1-UI-06 — Foreground notification**
Do: start the service. Expect: an ongoing "SimLink gateway" notification; its text becomes
`Connected to ws://…` once the link is up. Tapping it opens the dashboard. Pass: all three.

**P1-UI-07 — Notification survives screen off**
Do: lock the phone 2 minutes, unlock. Pass: notification still there, heartbeats uninterrupted.

**P1-UI-08 — START_STICKY restart uses saved settings**
Do: `adb shell am kill com.shaeed.simlinkdialer` (kills the process; it does **not** stop the
service permanently the way `force-stop` does). Expect: the service restarts within ~30 s and
reconnects **to the configured URL**, with a null intent. Pass: it reaches the right server.
Note: `am kill` only works on a backgrounded app — press Home first.

**P1-UI-09 — No autostart after reboot**
Do: reboot the phone, wait 2 minutes, do not open the app. Expect: **no** connection.
Pass: absent (documented limitation, not a bug).

**P1-UI-10 — Service survives app swipe-away**
Do: start the service, swipe the app from Recents. Pass: heartbeats continue.

**P1-UI-11 — Notification tracks a dropped link**
Do: with the link up, stop the harness. Expect: within a few seconds the notification text changes
to `Disconnected, retrying (attempt N)`, and back to `Connected to ws://…` when the harness
returns. Pass: it never says Connected while the link is down. *This is the fix for the old
behaviour, where the text was written only on connect and then never again.*

**P1-UI-12 — A bad URL is refused, not persisted**
Do: on the **Settings** tab, replace the URL with `not a url`, tap the primary button. Expect: the field turns red with a
reason, the in-app log says `NOT STARTED — fix the highlighted field first`, and the service is not
started or restarted. Force-stop and reopen: the previous good URL is still there. Pass: no crash,
nothing saved. Repeat with `http://host/ws`, `ws://`, and an empty field.

**P1-UI-13 — A token OkHttp cannot send is refused**
Do: on the **Settings** tab, paste a token containing an emoji or an accented letter, tap the primary button. Expect: the
token field errors; nothing is saved or started. Pass: no crash. *Like P1-UI-12, this used to throw
inside the service, which `START_STICKY` then restarted onto the same stored value.*
Then: paste a token with **leading or trailing whitespace or a newline** — the usual result of
copying one — and start. Expect: accepted, trimmed, and the field shows the trimmed value. Pass: it
connects; the harness sees the token without the whitespace.

**P1-UI-14 — Stop**
Do: with the link up, tap **Stop**. Expect: heartbeats cease, the harness sees the connection close,
and the ongoing notification goes away. Do: tap **Start gateway**. Pass: the link comes back and
the harness logs `connected` as the first frame of the new connection.

**P1-UI-15 — A `tel:` intent is no longer swallowed**
Pre: the app holds the dialer role. Do: tap a number in Contacts (or
`adb shell am start -a android.intent.action.DIAL -d tel:+<number>`). Expect: the dashboard opens
with a **Dial request from the handset** card showing the number. Pass: the number is shown and
nothing is dialled automatically. Then: tap **Call** → Phone B rings, the card offers **End call**,
and the harness sees `call_state` events for it **with no `request_id`** (it was not asked for by
the server). Tap **End call** → the call ends and a `DISCONNECTED` event follows. Pass: all of it,
and no `request_id` on any frame.
*Also, each its own pass/fail:*
- With a call already up, the card's **Call** is refused in the log rather than placing a second
  call.
- Rotate the phone with an undialled number showing: the number survives.
- Tap **Dismiss**, then rotate: it does **not** come back.
- Rotate **during** a handset call: the card and its **End call** survive, still naming the
  `call_id`. **Dismiss** is absent for as long as that call is up — it is the only hang-up control
  the app has.
- Tap **Call** with the phone in airplane mode (no call can be created). Expect: after ~10 s the log
  says `HANDSET DIAL produced no call` and the card offers **Call** again.

**P1-UI-16 — Raw frames toggle**
Do: with the switch off, exercise an inbound SMS, a `dial`, an `sms_send` and a `ussd`. Expect: the
in-app log shows `event=sms (+N hidden)`, `DIAL ***210`, `SMS QUEUED to ***210` and
`USSD SENT (6 chars, …)` — no number, no message text, and no USSD string (a recharge code carries a
PIN). Turn **Raw frames** on (Settings tab) and repeat. Pass: whole frames appear only with the switch on, the
USSD code stays hidden either way, and the setting survives a restart.

**P1-UI-17 — The link status card**
Do: walk the link through every state and read the card at the top.
Expect, each its own pass/fail:
- Service never started → **Stopped / The gateway is not running**, and **Stop** is greyed out.
- Tap Start with the harness down → **Connecting…** naming the URL.
- Harness up → **Connected** naming the URL, in the calm colour.
- Stop the harness → **Disconnected — retrying**, red, with `Attempt N, next try in Ns` counting
  down once a second and agreeing with the `RECONNECTING in Ns` line in the log.
- Set a wrong token with the harness rejecting → **Auth rejected**, counting down from 60 s.
Pass: every state matches, and the countdown never shows a negative number.
*The card's sixth state, **Not configured**, cannot be reached from the UI — the fields refuse a
bad value before it is saved (`P1-UI-12`). It only appears for a value an older build already
persisted, so it is covered by unit tests rather than here.*

**P1-UI-18 — Connected without the dialer role is not reported as healthy**
Do: `adb shell cmd role remove-role-holder android.app.role.DIALER com.shaeed.simlinkdialer`, then
return to the dashboard and connect. Expect: the card reads **Connected, but call control will not
work** in the warning colour, and the Setup card opens with the dialer-role row failing.
Pass: the dashboard does not show a plain green "Connected". *This is the failure the card exists
for: Asterisk sees a healthy link and loses every call.*

**P1-UI-19 — The primary button follows the state**
Expect: **Start gateway** while stopped (Stop disabled) → **Reconnect** while connecting or
connected → **Retry now** while backing off → **Apply & reconnect** as soon as the URL or token
field differs from what the running service was started with, reverting after you apply it.
Pass: all five, and **Retry now** connects immediately rather than waiting out the backoff.

**P1-UI-20 — Stopping with a call up asks first**
Pre: a call is up (`dial` from the harness and answer it). Do: tap **Stop**.
Expect: a dialog, *Stop with a call up?*, saying Asterisk will no longer be able to end the
call and that you still can on this phone. Tap **Keep running** →
nothing happens. Tap **Stop** again, then **Stop anyway** → the service stops.
Pass: the dialog appears, and only appears when a call is up.

**P1-UI-21 — Every tab scrolls, in both orientations**
Do: rotate to landscape with the Setup card expanded. Expect: Status and Settings scroll to reach
everything; nothing is clipped beyond reach and the app does not crash. Do: tap into the URL field
on Settings in portrait. Expect: the keyboard does not cover the field or the buttons.
Pass: both, in both orientations.

### 1.2b The tabs, the device panel and the audio alert (UI phase 2)

**P1-UI-22 — The tabs keep their state**
Do: type a new URL and token on **Settings** without applying, switch to **Status**, back to
**Settings**, then rotate. Expect: both edits are still there and the tab you were on comes back.
Do: pick **Problems** on the Log tab, switch away and back. Pass: the filter is still Problems.
*Anything remembered inside a tab is lost on switching; this is the test that catches it.*

**P1-UI-23 — Validation from the Status tab is not invisible**
Do: on Settings type `http://x` (a bad scheme), switch to **Status**, tap **Start gateway**.
Pass: the app switches to Settings with the URL field flagged, rather than only logging a line on
a tab where no field is visible.

**P1-UI-24 — The calls panel**
Do: with the gateway up, take an incoming call, answer it, and hang up.
Expect: a row appears at RINGING and tracks `CONNECTED`, then either shows `DISCONNECTED` or
disappears as Telecom removes the call — both are correct, since the row follows the live call
list. The heading counts
("1 call"), the number is **redacted** (`***210`), and the row names the direction, call id and SIM
slot. Do: put a second call through (call waiting). Pass: two rows, heading reads "2 calls".
*Read-only by design: control belongs to Asterisk, and a second controller at the handset is how
the server ends up believing a route it no longer holds.*

**P1-UI-25 — The device panel follows the radio, not the socket**
Do: with the gateway up, read the SIM row. Expect: slot, carrier, generation, bars and dBm, and
`roaming` when roaming. Do: `adb shell dumpsys battery set level 98` (then `unplug`, then
`set level 14`). Expect: the battery row follows **every** change, including ones too small to
emit a `battery` event, and reads as an error at or below 15% unplugged. Run `adb shell dumpsys battery
reset` afterwards. Pass: both, and the panel never sits on a stale value for a minute.

**P1-UI-26 — SIM state says why it is empty**
Do: revoke `READ_PHONE_STATE` (`adb shell pm revoke com.shaeed.simlinkdialer
android.permission.READ_PHONE_STATE`) and reopen the dashboard. Expect: the SIM row reads
*Needs the phone permission — see Setup*, not a blank panel. Do: grant it again and stop the
gateway. Pass: the row reads *Start the gateway to read the radio*.

**P1-UI-27 — The earpiece alert** *(needs real hardware — the emulator offers only the speaker)*
Pre: a call is up and **CONNECTED**. Do: `route earpiece` at the harness prompt.
Expect: a red banner pinned **above the tabs**: *Audio is on the earpiece — Asterisk cannot hear
this call*. Do: route to a wired headset. Expect: the banner goes. Do: `mute on`. Expect
*Call is muted* in the warning colour. Do: route to the speaker, unmuted. Expect
*Audio is on the speaker*, also in the warning colour.
Pass: all four, and nothing at all while the call is merely RINGING.
*This is the one failure the server cannot detect for itself: link healthy, call up, no audio.*

**P1-UI-28 — Stopping the gateway does not erase the call**
Pre: a call is up. Do: tap **Stop**, confirm **Stop anyway**.
Pass: the call row and the audio alert **stay** (Telecom does not care that the gateway stopped),
while the SIM and battery rows fall back to *Start the gateway to read the radio* / *Unknown*.

**P1-UI-29 — The log filters classify by prefix, not by words**
Do: receive an SMS whose text contains the word "FAILED". Pick **Problems**.
Pass: that line is **not** listed (it is somebody's message, not a gateway fault) but appears under
**Frames**. Do: stop the harness and let the app retry. Pass: `WS ERROR` and `RECONNECTING` appear
under Problems, and `EVENT DROPPED` does not.

**P1-UI-30 — Copy never exports raw frames**
Do: turn **Raw frames** on, let some frames land, turn it off, tap **Copy** on the Log tab and
paste somewhere. Pass: the pasted text has the redacted summaries only — no whole numbers and no
message text — even for the lines captured while the switch was on.

**P1-UI-31 — Landscape with *both* cards pinned**
Do: send a `tel:` intent, tap **Call**, and once the call is `CONNECTED` on the earpiece or speaker
(so the audio alert is showing too) rotate to landscape and open the **Log** tab.
Expect: the title bar is dropped, the two cards sit **side by side**, **End call** is fully visible
and tappable, and the log pane still has usable height. Pass: all four. Then rotate back: portrait
keeps the title bar and stacks the two cards, and both — **End call** included — must still be
fully visible.
*Stacked and capped, End call fell outside the cap. The call screen and the notification can now
hang up too, but this card is still the control a tester reaches for.*

### 1.2c Call UI and dial pad (UI Phase 3)

*The app now holds the surfaces `ROLE_DIALER` expects. **This is the part a real handset will
exercise hardest**, because the emulator has no lock-screen ringtone, no Bluetooth headset and only
the speaker route.*

**P1-UI-32 — An incoming call raises a notification**
Pre: the app installed and holding the dialer role; **gateway stopped**, to prove the notification
is the InCallService's and not the gateway's. Do: call the handset. Expect: a heads-up with the
caller's number, *Incoming call*, and **Answer** / **Decline**; no second ringtone over Telecom's.
Pass: both buttons present and only one ringtone.

**P1-UI-33 — Answer and Hang up from the notification**
Do: tap **Answer**. Expect: the call connects, and the notification becomes *In call* with a single
**Hang up**. Do: tap **Hang up**. Expect: the call ends and the notification goes.
Pass: both, and the in-app log shows `HANDSET ANSWER (call_id=…)` and `HANDSET HANG UP (call_id=…)`.

**P1-UI-34 — Decline**
Do: call, tap **Decline**. Expect: the caller hears busy or the operator's rejection message, and
the notification goes. Pass: the call never connects.

**P1-UI-35 — The call screen over the lock screen**
Pre: a screen lock set (PIN or pattern) and the screen **off**. Do: call the handset.
Expect: the screen turns on by itself and the full call screen appears over the lock, showing the
number **in full** with Answer and Decline. Pass: no unlocking needed to answer.
*On API 34+ this needs `USE_FULL_SCREEN_INTENT`, which the dialer role grants. If the screen stays
dark and only a heads-up arrives, record it — the fallback is acceptable but worth knowing.*

**P1-UI-36 — Back from the locked call screen does not expose the dashboard**
Pre: as P1-UI-35, call screen showing over the lock. Do: press **Back**.
Expect: the **lock screen**, never the dashboard. Pass: the URL, token and log stay hidden.
*This is why the call screen is its own activity with its own `taskAffinity`.*

**P1-UI-37 — The call screen follows the server**
Pre: the gateway connected and a call ringing with the call screen up. Do: `answer` from the
harness. Expect: the screen updates to *In call* with **Hang up** — it is driven by the call list,
not by its own buttons. Do: `hangup`. Expect: the screen closes itself. Pass: both.

**P1-UI-38 — Two calls**
Pre: one call connected. Do: call the handset again. Expect: the notification switches to the
**ringing** call and reads *Incoming call · and 1 other call*; the Calls card lists both.
Do: **Decline**. Expect: the notification reverts to the first call, *In call*.
Pass: the ringing call always wins, and declining never touches the other one.

**P1-UI-39 — The dial pad places a call**
Do: open **Dial**, type a number, tap **Call**. Expect: the call is placed, the app switches to
**Status**, the handset card shows it with **End call**, and the digits are cleared.
Pass: the log shows `HANDSET DIAL …(dial pad)` with the number **redacted**.

**P1-UI-40 — The dial pad refuses a second call**
Pre: a call already up. Do: type a number on **Dial** and tap **Call**. Expect: a red note under
the pad — *A call is already up…* — and no call placed. Pass: refused, with the reason on screen.
*The guard that protects Asterisk's call from a second one placed by hand.*

**P1-UI-41 — A dial-pad call does not steal a remote `request_id`**
Do: send `dial` from the harness, **hang up that call** (the pad refuses while one is up), then
**within 15 s of the original `dial`** place a different call from the dial pad. Expect: the
dial-pad call's `call_state` events carry **no** `request_id`. Pass: no stray `request_id`; the
harness logs no WARN.
*`LocalDialer` clears the pending dial. The dial pad is what made this reachable.*

**P1-UI-42 — `ACTION_DIAL` with no number opens the pad**
Do: `adb shell am start -a android.intent.action.DIAL`. Expect: the app opens on the **Dial** tab.
Pass: the pad, not the Status tab.

**P1-UI-43 — The dial pad in landscape**
Do: with both cards pinned, rotate to landscape and open **Dial**. Expect: the pad scrolls, and
every key plus **Call** and **Delete** can be reached. Pass: nothing unreachable.

**P1-UI-44 — `CALL_BUTTON` opens the pad**
Do: `adb shell am start -a android.intent.action.CALL_BUTTON`. Expect: the **Dial** tab, possibly
after a chooser if another dialer is installed. Pass: the pad.
*It needs its own filter with no `<data>`; sharing the `tel:` one made it unreachable.*

**P1-UI-45 — Hang up targets the call being spoken on, not the held one**
Pre: one call up, then a second one answered, so the first goes to `HOLDING`.
Expect: the notification and the call screen name the **active** call. Do: **Hang up**.
Expect: the active call ends and the held one resumes; the other call is untouched.
Pass: the right call ended.
*The registry keeps the held call first, so taking the first live call hung up the wrong one.*

**P1-UI-46 — A hangup racing an answer still ends the call**
Pre: a call ringing, gateway connected. Do: send `answer` and `hangup` back to back from the
harness. Expect: both reply `ok` and the call ends. Pass: no call left up.
*`hangup` used to call `disconnect()`, which Telecom ignores on a call still `RINGING`; it now
rejects such a call, as `reject` already did.*

### 1.3 Malformed and hostile input

**P1-BAD-01** — `raw not json at all` → in-app `IGNORED frame (malformed JSON…)`; no crash, link stays up.
**P1-BAD-02** — `raw {"id":1}` (no `cmd`) → `IGNORED frame (no 'cmd' field)`; **no reply**.
**P1-BAD-03** — `raw {"id":1,"cmd":"teleport"}` → `{"id":1,"status":"error","error":"unknown_command"}`.
**P1-BAD-04** — `raw {"cmd":"current_call"}` (no `id`) → executes, **no reply frame**. Pass: nothing sent back.
**P1-BAD-05** — `raw {"id":2,"cmd":"dial"}` (no number) → `error / invalid_params`.
**P1-BAD-06** — `raw {"id":3,"cmd":"dial","number":"   "}` → `error / invalid_params`.
**P1-BAD-07** — `raw {"id":4,"cmd":"hangup","call_id":"abc"}` → `error / no_call` (a non-numeric
`call_id` parses as 0, which matches nothing). Pass: an error, not a crash.
**P1-BAD-08** — `raw {"id":5,"cmd":"hangup","call_id":99999}` → `error / no_call`.
**P1-BAD-09** — `raw {"id":6,"cmd":"dtmf","digits":"12x"}` → `error / invalid_params`.
**P1-BAD-10** — `raw {"id":7,"cmd":"dtmf"}` → `error / invalid_params`.
**P1-BAD-11** — `raw {"id":8,"cmd":"mute"}` (no `enabled`) → `error / invalid_params`.
**P1-BAD-12** — Flood: send 50 `current` commands as fast as you can paste them. Expect: 50 replies,
ids intact, no crash, link stays up. Pass: no dropped or duplicated ids.
**P1-BAD-13** — `raw {"id":9,"cmd":"current_call","extra":{"deeply":{"nested":true}}}` → normal `ok`
reply; unknown fields ignored.
**P1-BAD-14** — Very long frame: `raw` with a 10 kB `text` field on an unknown command → clean
`unknown_command`, no crash.

### 1.4 Retries and idempotency

**P1-RETRY-01 — A duplicated `dial` places one call**
Do: `dial <Phone B>`, then immediately `dup`. Expect: the second reply is identical and the in-app
log says `DUPLICATE id=<n>, replaying cached reply`. **Phone B rings once.** Pass: exactly one call.

**P1-RETRY-02 — A duplicated query replays**
Do: `current`, then `dup`. Expect: byte-identical reply, `DUPLICATE` in the log.

**P1-RETRY-03 — Ids are per-connection**
Do: `dial`, then `drop`, wait for reconnect, then `dup`. Expect: it **executes again** and Phone B
rings. Pass: documented behaviour (PROTOCOL.md §2) — re-sync with `current_call` instead.

**P1-RETRY-04 — Cache eviction after 32 commands**
Do: note the id of a `current`; send 32 further commands; `raw` the original id again.
Expect: it executes rather than replaying. Pass: matches the documented 32-entry cache.

**P1-RETRY-05 — `internal_error` is not cached**
Hard to force deliberately; if any command ever returns `internal_error`, re-send the same id and
confirm it executes again rather than replaying. Record if encountered.

### 1.5 Outgoing calls

**P1-OUT-01 — Dial and connect**
Do: `dial <Phone B>`. Expect: reply `ok` **immediately** (before ringing), then `call_state` with
`state: "DIALING"`, `direction: "outgoing"`, `request_id` equal to the command id, then `CALLING`
when Phone B rings, then `CONNECTED` when answered. Pass: that order, and `request_id` on the
**first event only** (no WARN).

**P1-OUT-02 — `call_id` is stable and monotonic**
Do: three consecutive calls. Expect: ids increase (1, 2, 3 …) and never repeat. Pass: no reuse.

**P1-OUT-03 — Hang up from the gateway**
Do: during a connected call, `hangup`. Expect: call ends on both phones; exactly one terminal
`call_state` with `DISCONNECTED` and `disconnect_cause: "LOCAL"`. Pass: one terminal event only.

**P1-OUT-04 — Far end hangs up**
Do: Phone B hangs up. Expect: one terminal event, `disconnect_cause` `REMOTE`. **Record** the exact
cause; it is carrier-dependent.

**P1-OUT-05 — Cancel before answer**
Do: `dial`, then `hangup` while Phone B is still ringing. Expect: terminal event, cause `LOCAL` or
`CANCELED`. **Record.**

**P1-OUT-06 — Far end rejects**
Do: `dial`, Phone B declines. Expect: `DISCONNECTED` with cause `REJECTED` or `REMOTE`, or `BUSY` on
some carriers. **Record** — carrier-dependent.

**P1-OUT-07 — Busy line → `BUSY`**
Do: take Phone B off-hook on another call, then `dial` it. Expect: state `BUSY`.
**Record** — many carriers divert to voicemail instead, which gives `DISCONNECTED`.

**P1-OUT-08 — Unreachable number → `FAILED`**
Do: `dial` an invalid/unassigned number. Expect: `FAILED` (cause `ERROR`) or `DISCONNECTED`.
**Record.**

**P1-OUT-09 — Dial with no SIM / no service**
Do: airplane mode on, `dial`. Expect: `ok` then a quick `FAILED`, **or** an error reply.
**Record** what actually happens.

**P1-OUT-10 — `current_call` during a call**
Do: while connected, `current`. Expect: `calls` has one entry with the live `call_id`, the number,
`state: "CONNECTED"`, `direction: "outgoing"`, and `sim` when known. Pass: matches the events.

**P1-OUT-11 — `current_call` with no calls**
Expect: `{"id":n,"status":"ok","calls":[]}`. Pass: empty array, not an error.

**P1-OUT-12 — No `data`/`params` envelope anywhere**
Review `harness.jsonl` after the section. Pass: no envelope WARN all run.

### 1.6 Incoming calls

**P1-IN-01 — Incoming with caller ID**
Do: call Phone A from Phone B. Expect: `incoming_call` with `number` = Phone B, `state: "RINGING"`,
`direction: "incoming"`. Pass: event arrives before you answer.

**P1-IN-02 — Answer remotely**
Do: `answer` (no `call_id`). Expect: `ok`, then `call_state` `CONNECTED`; audio flows.
Pass: answered without touching the phone.

**P1-IN-03 — Reject remotely**
Do: on a new inbound call, `reject_call`. Expect: `ok`, ringing stops, terminal event.
Pass: caller hears rejection/voicemail.

**P1-IN-04 — Hang up an answered inbound call**
Do: `answer`, then `hangup`. Pass: one terminal event.

**P1-IN-05 — Withheld number**
Do: call from a number with caller ID blocked (`#31#` prefix on many carriers). Expect: `number:
"unknown"`. **Record** — carrier-dependent.

**P1-IN-06 — Caller hangs up while ringing (missed call)**
Expect: terminal event with cause `MISSED` or `CANCELED`. **Record.**

**P1-IN-07 — Answer with an explicit `call_id`**
Do: read the id from `incoming_call`, then `answer <id>`. Pass: same result as P1-IN-02.

**P1-IN-08 — Answer a stale id**
Do: after a call ends, `answer <old id>`. Expect: `error / no_call`.

**P1-IN-09 — Commands with no call at all**
Do: with no calls, run `answer`, `reject_call`, `hangup`, `hold`, `resume`, `dtmf 1`.
Expect: every one returns `error / no_call`. Pass: six errors, no crash.

### 1.7 DTMF

**P1-DTMF-01 — Single digit** — connect to the IVR, `dtmf 1` → `ok`, IVR responds.
**P1-DTMF-02 — Multi-digit** — `dtmf 1234` → `ok`. **Record** whether the IVR catches every digit;
the app plays them back to back with no gap (see §6).
**P1-DTMF-03 — Symbols** — `dtmf *#` → `ok`.
**P1-DTMF-04 — Lower-case letters** — `raw {"id":1,"cmd":"dtmf","digits":"abcd"}` → `ok` (upper-cased
internally; A-D are valid DTMF tones).
**P1-DTMF-05 — `digit` alias** — `raw {"id":2,"cmd":"dtmf","digit":"5"}` → `ok`.
**P1-DTMF-06 — Wrong state** — `dtmf 1` while the call is still `CALLING` → `error / not_allowed`.
**P1-DTMF-07 — Explicit `call_id`** — `dtmf 1 <id>` → `ok`.

### 1.8 Link loss during a call

**P1-MID-01 — Reconnect mid-call restores state**
Do: during a connected call, `drop`; wait for reconnect. Expect: the new `connected` event's `calls`
array contains the live call with `state: "CONNECTED"`. Pass: the server can recover (PROTOCOL.md §5).

**P1-MID-02 — Call ends while the link is down**
Do: `drop`, hang up during the outage, wait for reconnect. Expect: `connected.calls` is **empty**
and **no** terminal event arrives for it. Pass: documented behaviour — events are not queued.

**P1-MID-03 — Control still works after reconnect**
Do: after P1-MID-01, `hangup`. Pass: the call ends.

**P1-MID-04 — Events while the link is down are logged as dropped**
Do: `drop`, then make an inbound call. Expect: in-app log shows `EVENT DROPPED (link down)`.
Pass: logged, not crashed.

### 1.9 Doze and endurance

**P1-DOZE-01 — Forced Doze, with exemption**
Pre: Doze exemption granted. Do: screen off, then
`adb shell dumpsys deviceidle force-idle`; wait 15 minutes; `adb shell dumpsys deviceidle unforce`.
Expect: heartbeats continue throughout. Pass: no link loss. **Record** — OEM-dependent.
**P1-DOZE-02 — Forced Doze, without exemption** — revoke the exemption and repeat. **Record** when
the link dies; this quantifies why the exemption matters.
**P1-DOZE-03 — Screen off, 30 minutes idle** — Pass: no gaps over 20 s.
**P1-DOZE-04 — OEM battery saver** — enable the aggressive OEM saver, screen off 30 minutes.
**Record.**

---

## 2. Phase 2 — device status and audio routing

### 2.1 The hardware audio bridge — the most important section

Audio never travels over the WebSocket. Call audio leaves the phone through a headset and Linux
captures it externally, so **the route decides whether the gateway works at all**. Run §2.1 before
anything else in this phase.

**P2-AUDIO-01 — Wired headset is chosen automatically**
Pre: TRRS cable plugged into Phone A and the Linux capture. Do: `dial <Phone B>`, answer.
Expect: an `audio_state` event with `route: "wired_headset"`, `muted: false`, and
`available_routes` listing at least `earpiece`, `speaker`, `wired_headset`.
Pass: route is `wired_headset` without being asked.

**P2-AUDIO-02 — Two-way audio (the gate, repeated here in full)**
Do: with the call connected — (a) speak into Phone B and record on Linux; (b) play a tone from Linux
into the headset **mic** pin and listen on Phone B.
Pass: **both** directions audible. Fail here means the bridge wiring or the TRRS pinout is wrong,
not the app. A 4-pole TRRS cable is required; a 3-pole cable carries no mic.

**P2-AUDIO-03 — Explicit route to wired headset**
Do: `route wired_headset` during a connected call. Expect: `ok` plus an `audio_state` event.
Pass: audio moves to the cable.

**P2-AUDIO-04 — Route to speaker** — `route speaker` → `ok`, `audio_state` with `route: "speaker"`,
audio audibly on the loudspeaker.
**P2-AUDIO-05 — Route to earpiece** — `route earpiece` → `ok`; audio at the earpiece, i.e. the Linux
capture goes **silent**. This is the failure mode the bridge must avoid.
**P2-AUDIO-06 — Route to Bluetooth** — pair a BT headset, `route bluetooth` → `ok`, route changes.
**Record** — BT routing is OEM-dependent.
**P2-AUDIO-07 — USB-C audio adapter** — plug a USB-C adapter instead of TRRS and repeat
P2-AUDIO-01/02. **Record** which `route` value Android reports for it.

**P2-AUDIO-08 — Route the phone does not have**
Do: with no BT device paired, `route bluetooth`.
Expect: **API ≤ 33** → `ok` (the pre-34 `setAudioRoute` is fire-and-forget and cannot report
failure). **API 34+** → `error / not_supported`. Pass: matches the API level of the device — see §6.

**P2-AUDIO-09 — Invalid route name** — `raw {"id":1,"cmd":"audio_route","route":"headphones"}` →
`error / invalid_params`.
**P2-AUDIO-10 — Missing route field** — `raw {"id":2,"cmd":"audio_route"}` → `error / invalid_params`.
**P2-AUDIO-11 — Route with no call** — `route speaker` with no call → `error / no_call`.

**P2-AUDIO-12 — Route requested before CONNECTED**
Do: `dial`, and while still `CALLING` send `route wired_headset`. Expect: `ok`, but Telecom may
override it on connect. **Record** the route reported after `CONNECTED`. Documented guidance: set
the route **after** `CONNECTED`.

**P2-AUDIO-13 — Unplugging the headset mid-call**
Do: with the call on the wired headset, unplug the cable. Expect: an `audio_state` event with a
different route. Pass: the server is told, rather than losing audio silently.

**P2-AUDIO-14 — Replug mid-call** — plug it back in. Expect: another `audio_state`. **Record**
whether Android returns to `wired_headset` automatically.

**P2-AUDIO-15 — `speaker` alias on** — `speaker on` → `ok`, route becomes `speaker`.
**P2-AUDIO-16 — `speaker` alias off** — `speaker off` → `ok`, route becomes `earpiece`.
**P2-AUDIO-17 — `speaker` with no `enabled`** — `raw {"id":3,"cmd":"speaker"}` → `error / invalid_params`.
**P2-AUDIO-18 — `enabled` as a string** — `raw {"id":4,"cmd":"speaker","enabled":"true"}` → `ok`
(string spellings are accepted deliberately).
**P2-AUDIO-19 — `enabled` as nonsense** — `raw {"id":5,"cmd":"speaker","enabled":"yes"}` →
`error / invalid_params` (only `true`/`false` are accepted).

**P2-MUTE-01 — Mute silences the uplink**
Do: during a connected call, `mute on`. Expect: `ok` plus `audio_state` with `muted: true`, and
Phone B stops hearing you. Pass: **verify by ear at the far end**, not just by the event.
**P2-MUTE-02 — Unmute** — `mute off` → `ok`, `muted: false`, audio returns.
**P2-MUTE-03 — Mute with no call** — `mute on` with no call → `error / no_call`.
**P2-MUTE-04 — Mute state in `audio_state` on API 34+** — on a 34+ device confirm every
`audio_state` frame still carries `route` and `available_routes`, not just `muted`.
Pass: full payload every time *(regression: this was once partial)*.

### 2.2 Hold and resume

**P2-HOLD-01 — Hold a connected call** — `hold` → `ok`, `call_state` with `HOLDING`; the far end
hears silence/hold.
**P2-HOLD-02 — Resume** — `resume` → `ok`, `call_state` back to `CONNECTED`; audio returns.
**P2-HOLD-03 — Hold with explicit id** — `hold <id>` → `ok`.
**P2-HOLD-04 — Resume a call that is not held** — with the call `CONNECTED`, `resume` →
`error / no_call` (no holding call to target).
**P2-HOLD-05 — Hold a call that is already held** — `hold` twice → the second gives
`error / no_call`.
**P2-HOLD-06 — Hold when the carrier does not support it** — on a carrier/call without
`CAPABILITY_HOLD`, `hold` → `error / not_allowed`. **Record** — carrier-dependent.
**P2-HOLD-07 — Hold while ringing** — `hold` on a ringing inbound call → `error / no_call`.
**P2-HOLD-08 — Hangup a held call** — `hold`, then `hangup` → the call ends (hangup's priority list
includes `HOLDING`).

### 2.3 SIM information

**P2-SIM-01 — `sim_info` on a single-SIM phone** — `sim` → `ok` with one entry: `sim: 0`, `carrier`,
`display_name`, `country_iso`, `mcc`, `mnc`, `default_voice: true`.
**P2-SIM-02 — `sim_info` on a dual-SIM phone** — two entries, `sim: 0` and `sim: 1`, sorted by slot.
Pass: slots match the phone's own Settings → SIM cards screen.
**P2-SIM-03 — SIM phone number** — check `number`. **Record** — usually empty; the SIM rarely stores
its own number. An empty string is **not** a failure.
**P2-SIM-04 — No IMEI or ICCID anywhere** — Pass: neither appears in any frame (privileged since
API 29; deliberately omitted).
**P2-SIM-05 — Defaults flagged correctly** — compare `default_voice` / `default_sms` / `default_data`
with the phone's SIM settings. Pass: they agree.
**P2-SIM-06 — `sim_info` without READ_PHONE_STATE** — revoke it, restart the service, `sim` →
`error / permission_denied`. Re-grant afterwards.
**P2-SIM-07 — After a SIM swap** — power off, swap SIM slots, power on, reconnect, `sim`.
Pass: carriers follow the slots. This is why the wire uses slot index, not subscription id.

### 2.4 Network status

**P2-NET-01 — `network` query** — `network` → `ok` with `operator`, `network_type` (2G/3G/4G/5G),
`signal_dbm`, `signal_level` 0-4, `roaming`, `sim`. Pass: operator and generation match the status bar.
**P2-NET-02 — Signal level sanity** — compare `signal_level` with the status-bar bars.
Pass: within one bar. *(The app uses the platform's carrier-configured level, not a dBm formula.)*
**P2-NET-03 — Per-SIM query** — `network 0` and `network 1` on a dual-SIM phone. Pass: different
operators where the SIMs differ.
**P2-NET-04 — Unknown slot** — `network 7` → `ok` with the **default SIM's** data and `sim: null`,
not an error. See §6.
**P2-NET-05 — Events on signal change** — walk somewhere with worse signal. Expect: `network` events
as the **level** changes. Pass: frames at least 10 s apart, and **no** frame for a dBm-only change.
**P2-NET-06 — No flood while stationary** — sit still 5 minutes. Pass: few or no `network` events
despite constant dBm jitter.
**P2-NET-07 — Airplane mode** — enable it. **Record** `operator`, `network_type` and `signal_level`.
**P2-NET-08 — Roaming** — if you can roam, check `roaming: true`. Otherwise N/A.
**P2-NET-09 — First reading after connect** — `drop`, reconnect, then `network`. Pass: real values,
not nulls — the throttles are reset on connect *(regression: an overflow once suppressed the first
reading)*.
**P2-NET-10 — Without READ_PHONE_STATE** — revoke, restart service, `network` →
`error / permission_denied`.

### 2.5 Battery

**P2-BAT-01 — `battery` query** — `battery` → `ok` with `battery_level` 0-100 and `charging`.
Pass: matches the phone.
**P2-BAT-02 — Charger plugged** — plug the charger. Expect: a `battery` event with
`charging: true` within ~a minute.
**P2-BAT-03 — Charger unplugged** — expect `charging: false`.
**P2-BAT-04 — Level change** — discharge/charge through a 5-point step. Expect: one event.
Pass: events at least 60 s apart.
**P2-BAT-05 — First battery event after connect** — `drop`, reconnect, then plug/unplug the charger.
Pass: an event arrives — it is not swallowed by a stale throttle *(regression)*.
**P2-BAT-06 — No flood** — 10 minutes on charge. Pass: no more than ~10 battery events.

### 2.6 Device info, health and config

**P2-DEV-01 — `version`** — `version` → `ok` with `protocol_version: 2`, `app_version: "1.0"`,
`device_id`, `sdk_int`, `manufacturer`, `model`, `android_release`. Pass: they match the handset.
**P2-DEV-02 — `connected` carries the same device info** — compare with P1-LINK-01. Pass: identical.

**P2-HEALTH-01 — `health` query** — `health` → `ok` with `link: "up"`, `uptime_s`, `call_count`,
`dialer_role: true`, `doze_exempt: true`, `missing_permissions: []`.
**P2-HEALTH-02 — Reflects a revoked permission** — revoke `READ_CONTACTS`, restart the service,
`health`. Pass: `missing_permissions` contains `READ_CONTACTS`.
**P2-HEALTH-03 — Reflects a lost dialer role** — set another app as the default phone app, restart
the service, `health`. Pass: `dialer_role: false`. Restore the role afterwards.
**P2-HEALTH-04 — Reflects no Doze exemption** — `adb shell dumpsys deviceidle whitelist
-com.shaeed.simlinkdialer`, restart, `health`. Pass: `doze_exempt: false`.
**P2-HEALTH-05 — `call_count` during a call** — `health` with one call up. Pass: `call_count: 1`.
**P2-HEALTH-06 — `health` event on a prerequisite change** — with the link up, revoke the role from
Settings. Pass: a `health` event arrives within ~60 s. **Record** — a revoke may kill the process.

**P2-CONF-01 — `config`** — `config` → `ok` with `server_url`, `protocol_version`,
`heartbeat_interval_s: 15`, `device_id`, `auth_token_set: true`.
**P2-CONF-02 — The token is never exposed** — Pass: **no** `auth_token` value in the reply, only the
boolean. Grep the whole transcript: `grep -i secret123 harness.jsonl` must return **nothing** from
an app frame.
**P2-CONF-03 — `config` is read-only** — `raw {"id":1,"cmd":"config","server_url":"ws://evil/"}` →
`ok`, and the URL is unchanged on the dashboard. Pass: no write path.

---

## 3. Phase 3 — SMS, USSD, contacts, call logs, multi-SIM

### 3.1 Sending SMS

**P3-SMS-01 — Single-part message**
Do: `sms <Phone B> hello from the gateway`. Expect: reply `ok` immediately, then an `sms_status`
event with `status: "sent"`, `parts: 1`, `parts_ok: 1`, and `request_id` = the command id.
Pass: Phone B receives it; exactly **one** `sms_status: sent`.

**P3-SMS-02 — Multipart GSM message (>160 chars)**
Do: `sms <Phone B> <paste 300 plain ASCII characters>`. Expect: one `sms_status: sent` with
`parts: 2` or `3` and `parts_ok` equal to `parts`.
Pass: **one** event, not one per part *(regression: it used to fire per PDU)*; Phone B receives one
joined message.

**P3-SMS-03 — Multipart Unicode (>70 chars)**
Do: send 100 characters including an emoji or non-Latin script. Expect: `parts` ≥ 2 (the Unicode
limit is 70 per part). Pass: one event; text arrives intact.

**P3-SMS-04 — Delivery report**
Do: after P3-SMS-01, wait 2 minutes. Expect: possibly a second `sms_status` with
`status: "delivered"`. **Record** whether your carrier sends one at all — **absence is not a
failure**, and `delivered` only means a report arrived, not that delivery succeeded.

**P3-SMS-05 — Send from SIM 0 / SIM 1**
Do: `raw {"id":1,"cmd":"sms_send","to":"<B>","text":"from sim 0","sim":0}` and the same with
`"sim":1`. Pass: Phone B shows the right sender number for each.

**P3-SMS-06 — Concurrent sends stay separate** *(regression: the per-part requestCode fix)*
Do: fire three `sms` commands back to back to three different numbers. Expect: three `sms_status`
events with three **distinct** `request_id`s and correct `to` values.
Pass: no collapsed or missing events.

**P3-SMS-07 — Send in airplane mode**
Do: airplane mode on, `sms <Phone B> offline test`. Expect: reply `ok`, then `sms_status` with
`status: "failed"` and `error` of `no_service` or `radio_off`. **Record** which.

**P3-SMS-08 — Empty text** — `raw {"id":2,"cmd":"sms_send","to":"<B>","text":""}` → `error / invalid_params`.
**P3-SMS-09 — Missing `to`** — `raw {"id":3,"cmd":"sms_send","text":"hi"}` → `error / invalid_params`.
**P3-SMS-10 — Blank `to`** — `raw {"id":4,"cmd":"sms_send","to":"   ","text":"hi"}` → `error / invalid_params`.
**P3-SMS-11 — Without SEND_SMS** — revoke `SEND_SMS`, restart the service, `sms <B> test` →
`error / permission_denied`. Re-grant afterwards.
**P3-SMS-12 — Invalid destination** — `sms 12 test`. **Record** — usually `ok` then
`status: "failed"` with `generic_failure`.
**P3-SMS-13 — Very long message (>1000 chars)** — expect several parts, one event.
**Record** `parts`.
**P3-SMS-14 — Send during an active call** — place a call, then send an SMS. Pass: both work;
no interference.

### 3.2 Receiving SMS

**P3-RX-01 — Inbound single-part**
Do: text Phone A from Phone B. Expect: an `sms` event with `from`, `text`, `received_at` (Unix
**seconds**), and `sim`. Pass: text matches exactly.

**P3-RX-02 — Inbound multipart**
Do: send Phone A a 300-character message. Expect: **one** `sms` event with the whole text joined.
Pass: not one event per PDU.

**P3-RX-03 — Inbound Unicode** — send emoji/non-Latin. Pass: text intact in the event.

**P3-RX-04 — Which SIM received it** — on a dual-SIM phone, text each SIM's number in turn.
Pass: `sim` matches the receiving slot.

**P3-RX-05 — Arrives while the app is closed**
Do: force-stop the app, text Phone A, reopen and reconnect. Expect: in-app log shows
`EVENT DROPPED (service not running)` or no event at all. Pass: documented behaviour — recover with
`inbox`.

**P3-RX-06 — Arrives while the link is down, recovered via `recent_sms`**
Do: `drop`, text Phone A, wait for reconnect, then `inbox 5`. Expect: the message appears in
`messages`. Pass: this is the documented recovery path (PROTOCOL.md §5).

**P3-RX-07 — Spoofed broadcast is ignored** *(security)*
Do: `adb shell am broadcast -a android.provider.Telephony.SMS_RECEIVED -n com.shaeed.simlinkdialer/.messaging.SmsReceiver`
Expect: **no `sms` event**, and the shell reports a permission failure or no delivery.
Pass: nothing reaches the harness — the receiver requires `BROADCAST_SMS`, which only the system
holds. **A forwarded fake message here is a serious finding.**

**P3-RX-08 — Without RECEIVE_SMS** — revoke it, restart the service, text Phone A.
Expect: no `sms` event. Pass: silent, no crash. Re-grant afterwards.

### 3.3 SMS inbox and call log

**P3-INBOX-01 — `recent_sms` default limit** — `inbox` → `ok` with up to 20 `messages`, newest
first, each with `from`, `text`, `received_at`.
**P3-INBOX-02 — Explicit limit** — `inbox 5` → at most 5.
**P3-INBOX-03 — Limit clamping** — `inbox 0` → **1** message; `inbox 1000` → at most **100**.
Pass: clamped to 1-100, no error.
**P3-INBOX-04 — Without READ_SMS** — revoke, restart, `inbox` → `error / permission_denied`.
**P3-INBOX-05 — Empty inbox** — on a phone with no SMS: `{"messages":[]}`, not an error.

**P3-LOG-01 — `recent_calls` default** — after several test calls, `calls` → up to 20 entries with
`number`, `type`, `date` (Unix seconds), `duration`.
**P3-LOG-02 — Types are correct** — make one outgoing, one answered incoming, one missed, one
rejected call, then `calls 10`. Pass: `outgoing`, `incoming`, `missed`, `rejected` all appear.
**P3-LOG-03 — Limit clamping** — `calls 0` → 1 entry; `calls 1000` → at most 100.
**P3-LOG-04 — Without READ_CALL_LOG** — revoke, restart, `calls` → `error / permission_denied`.
**P3-LOG-05 — Ordering** — Pass: newest first; `date` descending.

### 3.4 Contact lookup

**P3-CON-01 — International format** — save a contact as `+91XXXXXXXXXX`, then
`contact +91XXXXXXXXXX` → `ok` with `found: true`, `name`, `contact_id`.
**P3-CON-02 — National format** — `contact 0XXXXXXXXXX` for the same contact.
Pass: `found: true` — `PhoneLookup` does carrier-correct matching, which a plain string compare
would not.
**P3-CON-03 — Local format** — `contact XXXXXXXXXX`. Pass: `found: true`.
**P3-CON-04 — Unknown number** — `contact +19999999999` → `ok` with `found: false` and the number
echoed. Pass: not an error.
**P3-CON-05 — Missing number** — `raw {"id":1,"cmd":"lookup_contact"}` → `error / invalid_params`.
**P3-CON-06 — Without READ_CONTACTS** — revoke, restart, `contact +91…` → `error / permission_denied`.
**P3-CON-07 — Caller ID cross-check** — call Phone A from a saved contact, then look the number up.
Pass: the `incoming_call` number resolves to the contact.

### 3.5 USSD

**P3-USSD-01 — Balance code** — `ussd *123#` (use your carrier's code) → reply `ok`, then a
`ussd_result` event with `status: "ok"`, `code`, `response` text, and `request_id`.
Pass: the response matches what the phone's own dialer shows. **Record** the code used.
**P3-USSD-02 — Invalid code** — `ussd *99999#` → `ussd_result` with `status: "failed"` and
`response` of `returned_failure` or `service_unavailable`. **Record.**
**P3-USSD-03 — Per-SIM** — `ussd *123# 0` and `ussd *123# 1`. Pass: each SIM answers for itself.
**P3-USSD-04 — Interactive menu code** — try a code that normally opens a menu. Expect: the first
response only; there is no way to reply. Pass: **documented limitation** — `sendUssdRequest` is
one-shot (PROTOCOL.md §10). Record what arrives.
**P3-USSD-05 — Missing code** — `raw {"id":1,"cmd":"ussd"}` → `error / invalid_params`.
**P3-USSD-06 — Without CALL_PHONE** — revoke, restart, `ussd *123#` → `error / permission_denied`.
**P3-USSD-07 — In airplane mode** — expect `ussd_result` with `status: "failed"`. **Record.**

### 3.6 Multi-SIM dialing

Needs a dual-SIM phone on **API 30+**.

**P3-MSIM-01 — Dial on SIM 0** — `dial <Phone B> 0` → `ok`; Phone B shows SIM 0's number.
Pass: the right SIM was used, and `call_state` carries `sim: 0`.
**P3-MSIM-02 — Dial on SIM 1** — `dial <Phone B> 1`. Pass: `sim: 1`, correct caller ID.
**P3-MSIM-03 — Invalid slot** — `dial <Phone B> 5` → `error / invalid_params` (the slot maps to no
phone account). See §6 — the protocol doc does not state this.
**P3-MSIM-04 — `sim` on API < 30** — on an API 26-29 device, `dial <B> 0` → `error / not_supported`.
N/A without such a device.
**P3-MSIM-05 — `sim_required` when no default voice SIM**
Do: set **Settings → SIM cards → Calls → Ask every time**, then `dial <Phone B>` with no `sim`.
Expect: `error / sim_required` — the app refuses rather than stalling in Telecom's account picker.
Pass: an immediate error, **no silent hang**. *(This is the Phase 1 dual-SIM stall, fixed.)*
**P3-MSIM-06 — Default voice SIM set** — set a default SIM, then `dial <B>` with no `sim`.
Pass: `ok` and the call goes out on the default.
**P3-MSIM-07 — Single-SIM phone, no `sim`** — Pass: `ok`; `sim_required` never fires with one SIM.
**P3-MSIM-08 — `sim` on an incoming call** — call each SIM in turn. Pass: `incoming_call` carries
the right slot.

### 3.7 Call waiting and concurrent calls

**P3-WAIT-01 — Second inbound call while connected**
Pre: a connected call with Phone B. Do: call Phone A from the third line.
Expect: an `incoming_call` event for the new call with a **new `call_id`**; the in-app log notes
`CALL WAITING: call <id> is still active`. Pass: both calls visible via `current`.

**P3-WAIT-02 — Answer the waiting call**
Do: `answer` (no `call_id` — it targets the ringing call). Expect: the new call becomes `CONNECTED`
and the first goes to `HOLDING`. Pass: two `call_state` events, correct states.
**Record** — carrier-dependent.

**P3-WAIT-03 — `current_call` lists both** — `current`. Pass: two entries, one `CONNECTED` and one
`HOLDING`, with distinct ids.

**P3-WAIT-04 — Swap back** — `resume <first id>`. **Record** whether the carrier swaps cleanly.

**P3-WAIT-05 — Hang up one, keep the other**
Do: `hangup <active id>`. Pass: one terminal event for that id only; the held call survives.

**P3-WAIT-06 — Hangup priority with two calls**
Pre: one `CONNECTED`, one `HOLDING`. Do: `hangup` with **no** `call_id`.
Pass: the **connected** call ends (priority: connected → calling → dialing → holding → ringing).

**P3-WAIT-07 — Answer priority with two calls**
Pre: one `CONNECTED`, one `RINGING`. Do: `answer` with no `call_id`.
Pass: the **ringing** call is answered, not the connected one.

**P3-WAIT-08 — Reject the waiting call** — `reject_call` with no `call_id` → the ringing call is
rejected; the connected call is untouched.

**P3-WAIT-09 — DTMF targets the connected call**
Pre: one `CONNECTED` (an IVR) and one `HOLDING`. Do: `dtmf 1` with no `call_id`.
Pass: the tone reaches the IVR, i.e. the connected call.

**P3-WAIT-10 — Outgoing call while one is held** — `hold`, then `dial` a third number.
**Record** — carrier-dependent.

---

## 4. Cross-cutting

**X-PERM-01 — All permissions revoked** — revoke everything, restart the service.
Pass: the link still comes up; each command returns `permission_denied` rather than crashing.
Check `adb logcat -b crash` is empty.

**X-PERM-02 — Dialer role lost mid-session**
Do: with the link up, set another default phone app. Expect: Telecom unbinds `CallControlService`.
Then `dial` → **Record**: the call may still place via `placeCall`, but no call events arrive and
call control is dead. `health` should report `dialer_role: false`.

**X-PERM-03 — Role regained** — restore the role, restart the service. Pass: events resume.

**X-PERM-04 — Restricted permission grant, per install method**
Do: record whether SMS and call-log permissions can be granted after (a) `adb install -r`, and
(b) installing the APK from a file manager. Pass criteria: **record both**; a refusal under (b) is
expected behaviour of the restricted-permission policy, not an app bug.

**X-CRASH-01 — No crashes all run** — after each phase, `adb logcat -b crash | grep simlinkdialer`.
Pass: empty.

**X-CRASH-02 — Command never kills the process** *(regression: the router exception barrier)*
Do: after the malformed-input section and the permission-negative tests, confirm the service is
still running: `adb shell dumpsys activity services com.shaeed.simlinkdialer | grep -i gateway`.
Pass: still alive; the link never silently died.

**X-LOG-01 — In-app log cap** — generate over 200 log lines. Pass: the panel holds the newest lines
and keeps scrolling; no slowdown.

**X-TIME-01 — Timestamps** — Pass: no millisecond-timestamp WARN in the whole transcript.

**X-MEM-01 — No socket leak across a long run** — Pass: `open=1` in every harness line after the
final reconnect; no multi-connection WARN.

---

## 5. Endurance and regression

**S-01 — 24-hour soak**
Pre: Doze exemption on, charger **unplugged**, screen off. Do: leave the link up 24 hours with no
calls. Record: battery % per hour, number of reconnects, any heartbeat gaps over 20 s, final
`health`. Pass: link alive after 24 h; **record** the drain rate.

**S-02 — Soak with periodic calls** — as above but place one 30-second call an hour (a script
driving the harness via piped stdin works). Pass: no leaked calls in `current_call`, ids still
monotonic.

**S-03 — Phase 1 regression after Phases 2 and 3**
Re-run §1.5, §1.6 and §1.7 at the end. Pass: unchanged — Phase 2/3 wiring has not broken call
control.

**S-04 — Reboot recovery** — reboot, open the app, tap Start. Pass: settings persisted, link comes
back, everything still works.

---

## 6. Discrepancies between PROTOCOL.md and the code

Found while writing this plan by reading the code rather than the doc. **Nothing was changed** — the
expected results above follow the **code**, which is what the device will actually do. Each needs a
decision: fix the code, or amend the doc.

| # | Behaviour in the code | What PROTOCOL.md says | Affects |
|---|---|---|---|
| D-1 | `dial` with a `sim` that maps to no phone account returns **`invalid_params`** (`CommandRouter.kt:134`) | §9 documents `sim_required` and `not_supported` for SIM problems, but not this case | `P3-MSIM-03` |
| D-2 | `audio_route` to a route the handset lacks returns **`ok` below API 34** (the deprecated `setAudioRoute` cannot report failure) and **`not_supported` on API 34+** (`CallControlService.kt:220-228`) | §8 implies `available_routes` is authoritative and does not mention the per-API split | `P2-AUDIO-08` |
| D-3 | `network` with an unknown `sim` returns the **default SIM's** data with `sim: null`, not an error (`NetworkMonitor.kt:179-182`) | §9 does not describe an unknown slot | `P2-NET-04` |
| D-4 | `lookup_contact` **always** returns `found` and `number`, including on a hit | §2 describes `name`/`contact_id` "or `found: false`" | `P3-CON-01` |
| D-5 | `version` and `connected` include **`sdk_int`** (`DeviceInfo.kt:19`) | §5 lists the `connected` fields without `sdk_int` | `P2-DEV-01` |
| D-6 | `recent_calls` / `recent_sms` clamp `limit` to **1-100**, so `limit: 0` returns one row | §2 gives the default and max but not the clamp for 0 or negatives | `P3-INBOX-03`, `P3-LOG-03` |
| D-7 | `hold` without `CAPABILITY_HOLD` returns **`not_allowed`**; `resume` on a call that is not held returns **`no_call`** (target selection finds nothing) | §2 says `hold` gives `not_allowed`, and is silent on `resume` | `P2-HOLD-04`, `P2-HOLD-06` |

Also worth knowing while testing, and already documented:

- **DTMF has no pacing.** Digits are played back to back with no tone duration or inter-digit gap
  (`CallManager.sendDtmf`). If an IVR misses digits in `P1-DTMF-02`, that is this, not the carrier.
- **The call UI is minimal by design** — Answer, Decline, Hang up, and a dial pad. Mute and audio
  route are deliberately absent from it: the route *is* the audio bridge, and a second controller
  at the handset is how the server ends up believing a route it no longer holds.
- **A `hangup` issued in the same millisecond as `answer` can be swallowed by Telecom.** Both reply
  `ok` — the app only reports that it issued them — and the call stays up. A second `hangup` ends
  it. Trust `call_state`, not the reply.
- **`sms_status: delivered`** means a report arrived for every part — not that delivery succeeded.

---

## 7. Recording results

### Summary

| Phase | Tests | Pass | Fail | Record | N/A |
|---|---|---|---|---|---|
| Gating (§0.9) | 6 | | | | |
| Phase 1 — core gateway (§1) | 117 | | | | |
| Phase 2 — device & audio (§2) | 65 | | | | |
| Phase 3 — SMS, USSD, SIM (§3) | 64 | | | | |
| Cross-cutting (§4) | 9 | | | | |
| Endurance & regression (§5) | 4 | | | | |
| **Total** | **265** | | | | |

### Per-test log

| Test ID | Result | Notes / observed frames |
|---|---|---|
| G-01 | | |
| … | | |

### Bug report template

```
Test ID:        P2-AUDIO-08
Severity:       blocker / major / minor / doc
Device:         <model>, Android <version> (API <level>), <carrier>
Install method: adb install -r
Commit:         5d60107

Expected:  <what this plan says, quoting the frame>
Actual:    <what happened, quoting the frame from harness.jsonl>

Harness transcript (trimmed):
  12:03:44.201 SENT {"id":101,"cmd":"audio_route","route":"bluetooth"}
  12:03:44.233 RECV {"id":101,"status":"ok"}

In-app log (trimmed):
  [12:03:44] RECV: {...}

adb logcat -b crash:
  <empty / stack trace>

Reproducible: always / sometimes (n of m) / once
```

### Triage guide

- A **WARN** from the harness is a protocol violation — report it even when the test passed.
- A **Record** result is data, not a verdict: carrier and OEM behaviour varies and is not an app bug.
- A crash in `adb logcat -b crash` is always a blocker.
- Before filing, re-read §6: the behaviour may be a known doc/code mismatch rather than a new bug.
