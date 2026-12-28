# How this app reaches Asterisk — and what is still missing

`PROTOCOL.md` specifies what the Android half says. It does **not** specify how Asterisk hears it,
and those are not the same problem. This document is the honest version of where that leaves the
project, what the alternatives are, and what has to be built either way.

> **The short version.** Asterisk has one abstraction for a trunk: the **channel driver**, which
> carries signalling *and* media together. This app's WebSocket protocol is a control plane only,
> and the audio leaves over a headset lead. Asterisk cannot `Dial()` that. Nothing in the Android
> half is wasted, but **the Linux half has to supply a channel**, and that is a larger job than
> "write a WebSocket server against `PROTOCOL.md`".

---

## 1. The rule Asterisk enforces

A trunk, to Asterisk, is a **channel technology**. The dialplan says `Dial(Tech/destination)` and
Asterisk expects back, through that one channel:

1. **Signalling** — ringing, answered, busy, hung up, caller ID
2. **Media** — a stream it owns, and can bridge, record, transcode and mix

The constraint that bites is that **those two cannot arrive by separate routes**. Asterisk has no
way to express "call 7 is signalled over this WebSocket, and its audio is on sound card 3". A
channel is a bound signalling-and-media pair or it is not a channel.

This is why every GSM gateway you can buy — Yeastar TG, GoIP, Dinstar, OpenVox, 2N, Portech —
looks identical from Asterisk's side: **a plain SIP trunk**. SIMs face the network, SIP and RTP
face the PBX, and the dialplan is nothing more exotic than:

```
exten => _X.,1,Dial(PJSIP/${EXTEN}@gsmtrunk)
```

The gateway hides every piece of GSM work behind an interface Asterisk already speaks. That is the
bar.

## 2. Where this project stands against that bar

| Piece | State |
|---|---|
| Signalling | **Built** — `PROTOCOL.md`, over WebSocket, richer than most gateways expose |
| Media | **Not connected to Asterisk** — leaves over a 3.5 mm / USB / Bluetooth headset |
| Channel driver | **Does not exist** — there is no `chan_simlink` |

The nearest native thing for sound-card audio, `chan_alsa` / `chan_console`, is a single desk
console device. It is not a trunk, it does not scale past one, and it cannot associate itself with
a particular `call_id`. It is not an answer.

So as things stand, **Asterisk cannot place a call through this app** without software that does
not yet exist.

## 3. Why the design is like this

This is a constraint, not an oversight, and it is worth stating so nobody "fixes" it later.

**Android forbids apps from capturing GSM call audio.** The `VOICE_CALL` source requires
`CAPTURE_AUDIO_OUTPUT`, which Google's own reference documents as *"reserved for use by system
components and not available to third-party applications"*. `VOICE_UPLINK` and `VOICE_DOWNLINK` are
protected the same way. Only a privileged, pre-installed app can do it.

That closes off the obvious design — an Android app that registers to Asterisk as a SIP endpoint
and bridges GSM audio to RTP in software. It cannot get the audio. The hardware bridge exists
because of this, and `CLAUDE.md` forbids adding capture for the same reason.

The cost is honest: **the hard problem moved from the phone to the Linux box.** It was not removed.

## 4. The options

### 4.1 `chan_mobile` — this project, already in the Asterisk tree

Worth knowing before writing another line of server code: **Asterisk ships a channel driver that
does this job.** `chan_mobile` pairs a phone over Bluetooth Hands-Free Profile, drives it with AT
commands over RFCOMM for dial, answer, hangup and SMS, and takes the call audio over the Bluetooth
SCO link. Asterisk gets a real channel — `Dial(Mobile/myphone/${EXTEN})` — with no app on
the phone at all, using the HFP stack every phone already has for car kits.

**Against it:** it has long-standing trouble with modern BlueZ stacks — breakage on Ubuntu 24.04
is reported — audio is narrowband CVSD unless mSBC is working, it is one call per phone, and it
exposes almost no device telemetry. Phone-by-phone conformance varies; the Asterisk docs themselves
call out handsets that do not follow the HFP spec.

**For it:** it solves the problem this project has not, with no glue code.

### 4.2 Keep this app, add an ARI application

`PROTOCOL.md` becomes the **southbound API of an ARI application** rather than something Asterisk
talks to directly:

```
Android app   --WebSocket (PROTOCOL.md)-->   ARI app   --ARI-->   Asterisk
headset jack  --> USB sound card --> audio process --RTP/AudioSocket--> Asterisk
```

Asterisk's supported ways to take media from an external process are **ARI External Media** (RTP or
AudioSocket) and, recently, **`chan_websocket`** — added in 20.16.0, 21.11.0, 22.6.0 and 23.0.0.

Two things to know about `chan_websocket` before planning around it: it carries **media, not
control**, so it does not replace this protocol — it sits beside it. And the Asterisk docs state
that persistent WebSocket connections are not supported for media, and that one socket must never
be shared between ARI and media.

**What has to be built:** the ARI app originates and bridges channels and correlates `call_id` with
Asterisk's own; a per-phone process reads that phone's sound card and pumps RTP. The existing
`request_id` / `call_state` design already has the correlation hooks for the first part.

**The part that usually hurts:** clock drift between a cheap USB sound card and Asterisk's RTP
timing. This is writing a channel driver in userspace, and the timing is the hard half, not the
signalling.

[`ARI_APPLICATION.md`](ARI_APPLICATION.md) sketches this route in detail — both call flows, the
state mapping, the id-correlation problem, and a build order that tests the audio before anything
else is written.

### 4.3 A hardware GSM gateway

Dropping the phone entirely. Presents SIP, works out of the box, costs money, and loses everything
in Phase 2 and 3 — SIM telemetry, USSD, contacts, call log, per-slot control.

Worth naming so the comparison is fair: if the goal is only "GSM calls into Asterisk", this is the
cheapest path by engineering time.

### 4.4 USB modem channel drivers

`chan_dongle` and `chan_quectel` give a real channel from a USB cellular modem, with audio over the
modem's USB interface. Different hardware, not a phone — out of scope here, but the same shape of
answer as `chan_mobile`. Both are community forks of varying maintenance; expect to debug them.

## 5. Comparison

| | `chan_mobile` | This app + ARI | Hardware gateway |
|---|---|---|---|
| Asterisk sees a real channel | **Yes** | Only via the ARI app | **Yes** |
| Server code to write | None | **Substantial** | None |
| Audio quality | Narrowband, mSBC if it works | As good as the sound card | Good |
| Concurrent calls per phone | One | Already handled app-side | Many |
| SIM / signal / battery telemetry | Minimal | **Rich** | Vendor-dependent |
| SMS | Basic | **Full, with delivery status** | Vendor-dependent |
| USSD, contacts, call log | No | **Yes** | Rarely |
| Multi-SIM by slot | No | **Yes** | Per-channel SIMs |
| Range / transport | Bluetooth | **IP — Wi-Fi or LAN** | Ethernet |
| Main risk | BlueZ fragility | **RTP clock drift** | Cost, lock-in |

## 6. Recommendation

**Prototype `chan_mobile` with one phone first.** It is roughly a day's work and it measures the
thing this architecture is betting against: whether its audio quality and stability are actually
unacceptable.

- **If `chan_mobile` holds up** — let it carry the calls, and let this app become the **telemetry
  and messaging sidecar** beside it: SIM status, signal, battery, SMS, USSD, contacts, call log.
  That is real value `chan_mobile` does badly, and it skips writing a channel driver entirely.
- **If it does not** — §4.2 is well-founded, and the bet will have been measured rather than
  assumed.

Either way the Android half keeps its worth. What changes is how much of the Linux half has to be
built, and that is worth knowing before the server is started rather than after.

## 7. What this does not change

Nothing here argues for adding audio capture, recording or RTP to the Android app. That path is
closed by the platform (§3), not chosen against. The design constraints in `CLAUDE.md` stand.

---

## Sources

Checked 2026-12-28. Asterisk release contents move; re-check against the version actually deployed.

- [Android `MediaRecorder.AudioSource`](https://developer.android.com/reference/android/media/MediaRecorder.AudioSource)
  — `VOICE_CALL` requires `CAPTURE_AUDIO_OUTPUT`, system components only
- [Sharing audio input](https://developer.android.com/media/platform/sharing-audio-input) — privileged capture rules
- [Asterisk Mobile Channel docs](https://docs.asterisk.org/Configuration/Channel-Drivers/Mobile-Channel/Mobile-Channel-Debugging/)
- [chan_mobile HFP overhaul PR #1665](https://github.com/asterisk/asterisk/pull/1665) — merge state not confirmed
- [Bluetooth GSM ↔ SIP gateway using chan_mobile](https://github.com/k-chatz/bluetooth-gsm-sip-gateway)
- [gsmgate — Android over Bluetooth HFP into Asterisk](https://github.com/alikhalidsherif/gsmgate)
- [External Media and ARI](https://docs.asterisk.org/Development/Reference-Information/Asterisk-Framework-and-API-Examples/External-Media-and-ARI/)
- [Asterisk WebSocket channel driver](https://docs.asterisk.org/Configuration/Channel-Drivers/WebSocket/)
- [Asterisk 22.6.0 release notes](https://www.asterisk.org/asterisk-news/asterisk-22-6-0-now-available/)
- [Exchanging media between Asterisk and apps](https://www.asterisk.org/asterisk-media-over-websockets/)
- [2N — connecting a GSM gateway to an IP PBX](https://wiki.2n.com/faqtel/en/asterisk-s-branou-2n-voiceblue-next-104858110.html)
- [OpenVox wireless gateway with Asterisk](https://help.openvox.cn/?p=10720)
- [asterisk-chan-quectel](https://github.com/IchthysMaranatha/asterisk-chan-quectel)
