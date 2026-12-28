# Sketch: the ARI application

The Linux half, if the project goes the route of §4.2 in
[`ASTERISK_INTEGRATION.md`](ASTERISK_INTEGRATION.md) — keeping this app's protocol and supplying
Asterisk with a channel from outside. **Read that document first**; it explains why this glue is
needed at all, and why `chan_mobile` might make it unnecessary.

This is a design sketch for a repo that does not exist yet, not a specification. `PROTOCOL.md`
remains canonical for anything on the wire.

---

## 1. What it is

Three processes, which may be one program:

| Part | Job |
|---|---|
| **Control client** | WebSocket *server* for the phones. Speaks `PROTOCOL.md`. Owns call state. |
| **ARI application** | Talks to Asterisk. Originates, bridges and tears down channels. |
| **Audio bridge** | One per phone. Sound card ⇄ Asterisk media. The hard part. |

Note the inversion: the phone is the WebSocket **client**, so this is the **server** side of
`PROTOCOL.md`. `tools/gateway_harness.py` in this repo already implements enough of that side to
develop against, and is the natural starting point.

```
  GSM  ──  Android phone  ──WebSocket──>  control client  ──┐
                │                                           ├─ ARI app ──> Asterisk
            headset lead                                    │
                └──> USB sound card ──> audio bridge ────────┘
```

## 2. Outbound: Asterisk places a GSM call

Dialplan hands the call to the application rather than dialling a channel:

```
exten => _X.,1,Stasis(simlink,${EXTEN})
```

1. **Caller channel enters Stasis.** Answer it, or `ring()` it — do not bridge yet.
2. **Pick a phone.** Free trunk with a registered SIM for this route (§6).
3. **Dial.** Send `{"id":105,"cmd":"dial","number":"+91...","sim":0}`.
4. **Reply is `ok` with no `call_id`** — expected, per `PROTOCOL.md` §4. Record `105` in the
   pending-dial table with a timeout.
5. **First `call_state` carries `request_id: 105`.** That is the correlation, and it arrives
   **once only**. Bind `call_id` to the caller channel now.
6. **On `CONNECTED`:** create the ExternalMedia channel, bridge it with the caller, then send
   `{"cmd":"audio_route","route":"wired_headset","call_id":N}` — **after** connect, never before
   (`PROTOCOL.md` §8).
7. **On `BUSY` / `FAILED` / `DISCONNECTED`:** hang up the caller with a matching cause.

**Ringback:** play it locally until `CONNECTED`. Whether the headset lead carries real GSM ringback
during `CALLING` is untested; do not design around it until someone measures it.

**If no event ever arrives,** the dial produced no call. `PROTOCOL.md` is explicit that nothing is
sent in that case — the timeout in step 4 is the only thing that catches it.

## 3. Inbound: a GSM call arrives at the phone

1. **`incoming_call` event** with `call_id`, `number`, `sim`. The call is ringing on the handset.
2. **Do not answer yet.** Originate toward the destination — an extension, a queue, the dialplan.
3. **Destination answers** → send `{"cmd":"answer","call_id":N}`.
4. **On `call_state: CONNECTED`** → ExternalMedia, bridge, then `audio_route`.
5. **Destination busy, rejected or timed out** → `{"cmd":"reject","call_id":N}`.

The handset will also be ringing and showing its own call screen throughout, and **a person can
answer or hang up there** (UI Phase 3). Those arrive as ordinary `call_state` events with no
`request_id`. The ARI app must treat a call it never asked for as normal, not as an error — see
`PROTOCOL.md` §6, *Changes made at the handset*.

## 4. State mapping

| Protocol state | ARI app does |
|---|---|
| `DIALING` | Bind `request_id` → `call_id`. Caller hears local ringback. |
| `CALLING` | Nothing; ringing at the far end. |
| `RINGING` | Inbound only: originate toward the destination. |
| `CONNECTED` | ExternalMedia + bridge + `audio_route`. **Audio starts here.** |
| `HOLDING` | Keep the mapping; tear the audio bridge down (§5). |
| `DISCONNECTED` | Hang up the peer, cause `NORMAL_CLEARING`. Free the phone. |
| `BUSY` | Hang up the peer, cause `BUSY`. Free the phone. |
| `FAILED` | Hang up the peer, cause `CONGESTION`. Free the phone. |

## 5. The constraint that shapes everything: one audio path per phone

The app handles concurrent calls — call waiting works, and `CallManager` keys calls by a monotonic
counter. **The hardware bridge does not.** One headset lead is one audio path, so a phone can carry
exactly **one audible call** at a time, whatever the protocol permits.

Consequences the ARI app owns, because nothing else can:

- Treat each phone as a trunk with **one speech channel**, regardless of how many calls it reports.
- A second call is only useful **on hold**, where it has no audio by definition.
- Swapping between two calls means `hold` / `resume` plus tearing down and re-establishing the
  audio bridge — the sound card does not move with the call.
- A busy phone must not be selected for an outbound dial, even though `dial` would succeed.

This is not in `PROTOCOL.md` because it is not a property of the protocol. It is a property of the
wire coming out of the phone.

## 6. Correlation and routing

**Two id spaces.** The protocol's `call_id` is a monotonic integer **scoped to one connection** —
it resets when the phone reconnects. Asterisk's channel ids are UUIDs. Key the map on
`(device_id, call_id)`, never `call_id` alone, or two phones will collide on `call_id: 1`.

**Trunk selection** needs, per phone: is it registered, is its speech channel free, which SIM slots
are present, and their `carrier` / `mcc` / `mnc` from `sim_info`. Slot index is the only stable SIM
identity on the wire (`PROTOCOL.md` §9).

## 7. Audio

### Wiring, per phone

A 4-pole TRRS headset lead is stereo out plus mic in, so one USB sound card gives both directions:

| Direction | Path |
|---|---|
| GSM → Asterisk | Phone headphone out → sound card **capture** |
| Asterisk → GSM | Sound card **playback** → phone mic in |

A passive TRRS splitter is usually needed. Levels vary by handset and will need calibrating; expect
to set capture gain per phone model.

### Transport into Asterisk

| Option | Notes |
|---|---|
| **AudioSocket** | Simplest: TCP, 20 ms frames, 8 kHz signed linear. Good first target. |
| **ARI ExternalMedia (RTP)** | Standard, but you implement RTP and its timing. |
| **`chan_websocket`** | Asterisk **frames and re-times** the media it receives — directly relevant to §8. Newest, so least field-proven. Asterisk 20.16 / 21.11 / 22.6 / 23.0. |

`chan_websocket` carries **media only**. It does not replace `PROTOCOL.md`; it sits beside it, on a
separate connection. The Asterisk docs are explicit that one socket must never be shared between
ARI and media, and that persistent connections are not supported for media.

## 8. The hard parts

**Clock drift — the one that decides the project.** A cheap USB sound card's clock and Asterisk's
RTP clock are independent. Over a long call they diverge, and the buffer between them either
empties or overflows: clicks, then growing latency, then a dropped stream. Options are adaptive
resampling, dropping or inserting samples at silence, or letting `chan_websocket` re-time. **Test
with a 30-minute call before believing any of it.** This is the part that makes writing a channel
driver in userspace genuinely hard, and it is not visible in a two-minute demo.

**Echo.** The phone's echo canceller is tuned for a headset, not a line-level loop into a PC.
Expect to need cancellation on the Asterisk side, and to measure it rather than assume it.

**The route is load-bearing.** If the route is not on the headset, Asterisk hears nothing while
everything else looks healthy. The app raises this on its own screen; the ARI app should treat an
`audio_state` showing `earpiece` on a connected call as an **alarm**, not a log line.

## 9. Link loss

Events are fire-and-forget and dropped while the socket is down (`PROTOCOL.md` §5). On reconnect:

1. The `connected` event carries a full `calls` snapshot — reconcile it against the map and tear
   down anything Asterisk still holds that the phone no longer has.
2. **`call_id` may have been reused.** Treat every id as new; do not match against pre-drop state.
3. Call `recent_sms` — inbound SMS is the one loss the snapshot cannot cover.
4. The reply cache is cleared on reconnect, so **a retried `dial` that crosses a reconnect can
   dial twice.** Re-sync with `current_call` rather than retrying blind.

## 10. Build order

Smallest thing that proves the risky part first:

1. **Audio only, no Asterisk.** Record the sound card during a manual call. Confirm both directions
   are audible and check the levels. Half a day, and it fails fast if the wiring is wrong.
2. **Audio into Asterisk**, one phone, call placed by hand from the dial pad, AudioSocket into a
   bridge with a SIP phone. **Run it for 30 minutes and listen for drift.**
3. **Control plane:** extend `tools/gateway_harness.py` into the control client, with the
   pending-dial table and the `(device_id, call_id)` map.
4. **Outbound** (§2), one phone, one SIM.
5. **Inbound** (§3).
6. Multiple phones, trunk selection, hold and swap.

Steps 1 and 2 answer whether this approach works at all. Everything after is ordinary work.

## 11. Open questions

- Does the headset lead carry GSM ringback during `CALLING`? Decides §2's ringback.
- How bad is the drift in practice, and does `chan_websocket` re-timing remove the need to handle
  it? Decides §8.
- Does the phone's echo canceller behave on a line-level loop?
- Can one Linux box drive several USB sound cards without xruns under load?
- Is the per-phone speech-channel limit (§5) acceptable, or does the deployment need more
  concurrency than one call per handset?

None of these are answerable from the Android side. They are the reason
[`ASTERISK_INTEGRATION.md`](ASTERISK_INTEGRATION.md) recommends measuring `chan_mobile` first.
