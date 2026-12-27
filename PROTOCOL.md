# SimLink Gateway Protocol v2

Canonical contract between the **Android dialer app** (this repo) and the **Asterisk/Linux server**
(separate repo). The Android app is the WebSocket **client**; the server is the WebSocket
**server**. Both sides must be changed together — bump `protocol_version` when the shape changes.

Field layout follows the project spec: **arguments and results live at the top level**, not inside
a nested `params` / `data` object.

## 1. Transport

- One JSON object per WebSocket **text** frame. No batching, no binary frames.
- URL: `ws://host:port/path` or `wss://...` (example: `ws://192.168.1.50:8080/ws`).
- The app reconnects on its own with exponential backoff (1s → 2s → 4s … capped at 60s, reset on a
  successful open). An HTTP **401/403** on the upgrade is treated as a credentials failure and
  backs off to the 60s cap immediately instead of hammering the server.
- OkHttp sends a protocol-level ping every 10s; the app also sends an application-level
  `heartbeat` event every **15s** (see §5).

### Authentication

The app authenticates during the WebSocket upgrade with HTTP headers:

```
Authorization: Bearer <shared-token>
X-Device-Id: <random uuid, generated once per install>
X-Protocol-Version: 1
```

The token is a shared secret configured in the app UI. `X-Device-Id` is a random install-scoped
UUID — not an IMEI or any hardware identifier. The server should reject the upgrade with 401 when
the token is absent or wrong.

### Message kinds

Disambiguate by key, in this order:

| Key present | Kind | Direction |
|---|---|---|
| `cmd` | command | server → app |
| `event` | event | app → server |
| `id` + `status` | reply | app → server |

Anything else is ignored (and logged).

## 2. Commands (server → app)

```json
{ "id": 105, "cmd": "dial", "number": "+919876543210" }
```

- `id` — integer, correlates the reply. **If `id` is absent the app executes the command but sends
  no reply.** Prefer always sending one.
- `cmd` — command name.
- All other arguments are top-level keys.

| `cmd` | Arguments | Notes |
|---|---|---|
| `dial` | `number` (string, required), `sim` (optional slot index) | Places an outgoing GSM call. Reply is `ok` once Telecom accepts the request — **not** when the call connects. See §4 and §9. |
| `answer` | `call_id` (optional) | Answers audio-only. |
| `reject` | `call_id` (optional) | `reject()` while ringing, otherwise `disconnect()`. |
| `hangup` | `call_id` (optional) | `disconnect()`. |
| `dtmf` | `digits` (string, 1+ chars; `digit` accepted as an alias), `call_id` (optional) | Only while the call is `CONNECTED`, else `not_allowed`. Multiple digits are sent in order. Valid: `0-9 * # A-D`. |
| `current_call` | — | Reply carries `calls` (§3). |
| `battery` | — | Reply carries `battery_level` (0-100) and `charging`. |
| `version` | — | Reply carries `protocol_version`, `app_version`, `device_id`, `sdk_int`, `manufacturer`, `model`, `android_release`. |
| `hold` | `call_id` (optional) | Needs `CAPABILITY_HOLD`, else `not_allowed`. |
| `resume` | `call_id` (optional) | Un-holds; targets a holding call. |
| `mute` | `enabled` (bool, required) | Microphone mute. Needs a live call. |
| `audio_route` | `route` (`earpiece` / `speaker` / `wired_headset` / `bluetooth`) | **The hardware audio bridge depends on this** — see §8. |
| `speaker` | `enabled` (bool) | Spec alias for `audio_route`: maps to `speaker` / `earpiece`. |
| `sim_info` | — | Reply carries `sims` (§9). |
| `network` | — | Reply carries the same fields as the `network` event (§9). |
| `health` | — | Reply carries the same fields as the `health` event (§9). |
| `config` | — | Read-only view of the app's configuration. **Never includes the auth token.** |
| `recent_calls` | `limit` (optional, default 20, max 100) | Reply carries `calls` from the device call log. |
| `recent_sms` | `limit` (optional, default 20, max 100) | Reply carries `messages` from the SMS inbox — the recovery path for inbound SMS missed while offline (§5). |
| `lookup_contact` | `number` (required) | Reply carries `name` and `contact_id`, or `found: false`. |
| `sms_send` | `to`, `text` (required), `sim` (optional) | Replies `ok` immediately; outcome arrives as an `sms_status` event (§7). |
| `ussd` | `code` (required), `sim` (optional) | Replies `ok` immediately; the network's answer arrives as a `ussd_result` event (§7). |

### Omitting `call_id`

The spec's `answer()` / `hangup()` take no arguments, so `call_id` is **optional**. When it is
absent the app picks a target by priority:

| `cmd` | Target priority |
|---|---|
| `answer`, `reject` | ringing |
| `hangup` | connected → calling → dialing → holding → ringing |
| `dtmf` | connected |

If nothing matches, the reply is `error` / `no_call`. An explicit `call_id` that is not in the
registry is also `no_call`.

### Retries

`id` exists so the server can retry safely. The app keeps the last **32** replies of the current
connection keyed by `id`; a repeated `id` **replays the stored reply and does not re-execute the
command**, so a retried `dial` cannot dial twice.

The cache is per-connection and is cleared on reconnect. A retry that crosses a reconnect **can**
execute twice — after a reconnect the server should call `current_call` to re-sync rather than
blind-retry.

### Deferred results

Three commands finish later than their reply: `dial`, `sms_send` and `ussd`. All three use the same
pattern — reply `ok` immediately, then emit an event carrying `request_id`. The router stays
synchronous and the reply cache keeps its meaning.

| Command | Reply means | Outcome arrives as |
|---|---|---|
| `dial` | Telecom accepted the request | `call_state` with `request_id` (§4) |
| `sms_send` | The message was handed to the radio | one or more `sms_status` events with `request_id` |
| `ussd` | The request was sent | one `ussd_result` event with `request_id` |

A command without an `id` still executes, but its outcome event carries no `request_id` and cannot
be correlated.

## 3. Replies (app → server)

```json
{ "id": 105, "status": "ok" }
{ "id": 106, "status": "ok", "calls": [ { "call_id": 7, "number": "+919876543210", "state": "CONNECTED", "direction": "incoming" } ] }
{ "id": 107, "status": "error", "error": "no_call" }
```

`status` is `ok` or `error`. Result fields are top-level. On `error`, `error` holds a stable code:

| Code | Meaning |
|---|---|
| `no_call` | No call matched `call_id`, or no call to target |
| `invalid_params` | Missing or malformed argument |
| `unknown_command` | Unrecognised `cmd` |
| `not_allowed` | Call is in the wrong state for this command |
| `permission_denied` | Android permission or default-dialer role missing |
| `not_supported` | The device or this Android version cannot do it (see §10) |
| `sim_required` | Multi-SIM device with no default voice SIM: resend with `sim` |
| `internal_error` | Unexpected failure; details in the app log |

`calls` entries always carry `call_id`, `number` (`"unknown"` when withheld), `state`, and
`direction` (`incoming` / `outgoing`).

## 4. Correlating an outgoing call

`dial` replies before Telecom creates the call, so the reply cannot carry a `call_id`. The app
remembers the dialing request's `id` and stamps `request_id` onto the **first** `call_state` event
for the resulting call:

```json
{ "id": 105, "status": "ok" }
{ "event": "call_state", "timestamp": 1766200000, "call_id": 8, "number": "+919876543210", "state": "DIALING", "direction": "outgoing", "request_id": 105 }
```

Only the first event carries `request_id`. If `dial` never produces a call, no event arrives — time
it out on the server side.

## 5. Events (app → server)

All events carry `event` and `timestamp` (Unix **seconds**).

| `event` | Extra fields | When |
|---|---|---|
| `connected` | `protocol_version`, `app_version`, `device_id`, `calls` | First frame after the socket opens. `calls` is a full snapshot so the server can recover state after a mid-call link drop. |
| `heartbeat` | `uptime_s`, `call_count` | Every 15s. |
| `incoming_call` | `call_id`, `number`, `state` (`RINGING`), `direction` | A new inbound call appears. |
| `call_state` | `call_id`, `number`, `state`, `direction`, `sim`, `request_id` (first event of a dialed call only), `disconnect_cause` (terminal states only) | Any state transition, and any new outbound call. |
| `audio_state` | `route`, `muted`, `available_routes` | The call audio route or mute state changes. |
| `network` | `operator`, `network_type`, `signal_dbm`, `signal_level` (0-4), `roaming`, `sim` | Signal or service state changes, throttled (§9). |
| `battery` | `battery_level`, `charging` | Level moves by 5 points or charging changes, throttled (§9). |
| `health` | `link`, `uptime_s`, `call_count`, `dialer_role`, `doze_exempt`, `missing_permissions` | A prerequisite changes — role lost, permission revoked — and alongside the heartbeat at most once a minute. |
| `sms` | `from`, `text`, `sim`, `received_at` | An inbound SMS arrives. |
| `sms_status` | `request_id`, `to`, `status` (`sent` / `delivered` / `failed`), `error` (on failure), `parts`, `parts_ok` | An outbound SMS is accepted by the radio, then delivered (§7). |
| `ussd_result` | `request_id`, `code`, `status` (`ok` / `failed`), `response` | The network answers a USSD request. |

The `connected` event also carries `manufacturer`, `model`, `android_release` and `sims`, so the
server learns the handset and its trunks without a follow-up query.

Events are **fire-and-forget** — they carry no `id` and the server must not reply. When the socket
is down they are dropped, not queued; the `connected` snapshot is the recovery mechanism.

**Inbound SMS is the exception that snapshot cannot cover.** A dropped `sms` event is lost data, not
stale state. The protocol still does not queue — instead the server should call `recent_sms` after
every reconnect, exactly as it calls `current_call`.

## 6. Call states

```
IDLE  DIALING  RINGING  CALLING  CONNECTED  DISCONNECTED  BUSY  FAILED  HOLDING
```

Mapping from Android Telecom:

| Android `Call` state | Protocol state |
|---|---|
| `STATE_NEW`, `STATE_CONNECTING` | `DIALING` (request placed, not yet ringing remotely) |
| `STATE_DIALING` | `CALLING` (ringing at the far end) |
| `STATE_RINGING` | `RINGING` (inbound, ringing here) |
| `STATE_ACTIVE` | `CONNECTED` |
| `STATE_HOLDING` | `HOLDING` — **extension**, not in the original spec |
| `STATE_DISCONNECTED` | resolved from `disconnectCause` below |
| anything else | `IDLE` |

Terminal state comes from `DisconnectCause`:

| `DisconnectCause` | Protocol state |
|---|---|
| `BUSY` | `BUSY` |
| `ERROR` | `FAILED` |
| everything else (`LOCAL`, `REMOTE`, `REJECTED`, `MISSED`, `CANCELED`, …) | `DISCONNECTED` |

`disconnect_cause` carries the raw cause name (`LOCAL`, `REMOTE`, `BUSY`, …) alongside the state.

Two notes for the server:

- `STATE_DISCONNECTING` emits **no** event; only the final terminal state is sent, exactly once.
- `STATE_SELECT_PHONE_ACCOUNT` (a dual-SIM device with no default SIM) emits `call_state` with
  state `DIALING` and `needs_phone_account: true`. From v2 the app tries not to get here: `dial`
  either carries a `sim` or is rejected with `sim_required` (§9). A call that still reaches this
  state was placed by something other than the gateway.

### Changes made at the handset

The app holds the dialer role, so a person at the phone can **answer, decline or hang up** a call,
and place one from its dial pad. These are not separate events: they arrive as ordinary
`call_state` events, and a call dialled at the handset carries **no `request_id`** — the app
clears any pending `dial` first, so it cannot be mistaken for the answer to a server command.
There is deliberately **no** handset control over mute or audio route; see §8.

A server that assumes it is the only actor will drift. Two consequences worth designing for:

- A `RINGING` call can become `CONNECTED` or `DISCONNECTED` with no command from the server.
- A call can appear that the server never dialled, outbound and without a `request_id`.

`current_call` and the `connected` snapshot remain the way to re-sync.

## 7. Messaging

### `sms_send`

Long messages are split with `divideMessage` and sent as a multipart message. `sms_status` reports
`parts` and `parts_ok` so the server can tell a partial failure from a clean one. Two events are
normally emitted per send: `sent` when the radio accepts it, then `delivered` if the network
returns a report (many carriers never do — do not wait for it).

`status: "failed"` carries an `error` string taken from the platform result code: `generic_failure`,
`no_service`, `null_pdu`, `radio_off`, or `unknown`.

**`delivered` means a status report arrived for every part — not that delivery succeeded.** The real
outcome lives in the delivery PDU, which the app deliberately does not parse (that is what keeps its
PendingIntents immutable). Many carriers never send a report at all, so a message with no
`delivered` event is not a failed message. Treat `sent` as the operational signal.

### `ussd`

One request, one `ussd_result`. The public Android API (`sendUssdRequest`) is one-shot: it cannot
reply to a USSD menu, so **interactive, multi-step USSD is not supported** and never will be
without the privileged APIs this project rules out. Use it for balance and plan codes.

## 8. Audio routing and the hardware bridge

Audio never travels over this socket. The phone's call audio leaves through a headset jack, USB or
Bluetooth, and Linux captures it externally — so **the route is what makes the bridge work**. A call
that lands on the earpiece is a call Asterisk cannot hear.

| `route` | Telecom route |
|---|---|
| `earpiece` | `ROUTE_EARPIECE` |
| `speaker` | `ROUTE_SPEAKER` |
| `wired_headset` | `ROUTE_WIRED_HEADSET` |
| `bluetooth` | `ROUTE_BLUETOOTH` |

`audio_state` reports `available_routes`, so the server can pick one the handset actually has.
Routing and mute are `InCallService` operations and only exist while a call does: both reply
`no_call` otherwise. Set the route **after** the call reaches `CONNECTED`; a route requested earlier
can be overridden by Telecom.

## 9. Device and network

### SIM identity

**A SIM is identified on the wire by its slot index** — `"sim": 0` or `"sim": 1` — never by
subscription id, which changes when a SIM is swapped or re-registered. `sim` is accepted on `dial`,
`sms_send` and `ussd`, and reported on `incoming_call`, `call_state` and `sms` so the server knows
which trunk carried them.

`sim_info` returns one entry per active SIM:

```json
{ "id": 1, "status": "ok", "sims": [
  { "sim": 0, "carrier": "Airtel", "display_name": "Airtel", "country_iso": "in",
    "mcc": "404", "mnc": "10", "number": "+919876543210",
    "default_voice": true, "default_data": true, "default_sms": false }
] }
```

`number` is best-effort and often empty — the SIM's own number is frequently not stored on the card.

**Dialing on a multi-SIM handset:** with `sim` present the app passes the matching
`PhoneAccountHandle` to Telecom. Without it, and with no default voice SIM configured, the call
would otherwise stall invisibly in Telecom's account picker — so the app fails fast with
`sim_required` instead. Mapping a slot to a phone account needs API 30+; below that an explicit
`sim` is rejected with `not_supported`.

### Throttling

Signal-strength callbacks fire constantly, so change-driven events are rate-limited:

| Event | Emitted when | Minimum interval |
|---|---|---|
| `network` | operator, network type, roaming or signal **level** changes (not every dBm) | 10 s |
| `battery` | level moves 5 points, or charging changes | 60 s |
| `health` | a prerequisite changes | 60 s |

## 10. Not supported, and why

Ruled out by the no-root / no-vendor-API constraint — the app answers `not_supported` rather than
pretending:

- **IMEI and ICCID.** Privileged since API 29. `sim_info` omits them; `device_id` is the app's own
  random install UUID.
- **Interactive USSD menus.** See §7.
- **Turning call waiting on or off** at the network level is a privileged API. Phase 3 "call
  waiting" therefore means *handling* concurrent calls: answering a second call holds the first,
  and `hold` / `resume` move between them.
- **Cell id / tower location.** Needs a location permission the gateway does not take.
- **SMS and call-log permissions** are restricted groups. A sideloaded build can hold them; a
  Play-distributed build would need a policy declaration.

Still unimplemented, and rejected with `unknown_command`: nothing — v2 covers the full roadmap.
