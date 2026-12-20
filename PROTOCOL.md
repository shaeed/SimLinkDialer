# SimLink Gateway Protocol v1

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
| `dial` | `number` (string, required) | Places an outgoing GSM call. Reply is `ok` once Telecom accepts the request — **not** when the call connects. See §4. |
| `answer` | `call_id` (optional) | Answers audio-only. |
| `reject` | `call_id` (optional) | `reject()` while ringing, otherwise `disconnect()`. |
| `hangup` | `call_id` (optional) | `disconnect()`. |
| `dtmf` | `digits` (string, 1+ chars; `digit` accepted as an alias), `call_id` (optional) | Only while the call is `CONNECTED`, else `not_allowed`. Multiple digits are sent in order. Valid: `0-9 * # A-D`. |
| `current_call` | — | Reply carries `calls` (§3). |
| `battery` | — | Reply carries `battery_level` (0-100) and `charging`. |
| `version` | — | Reply carries `protocol_version`, `app_version`, `device_id`, `sdk_int`. |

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
| `call_state` | `call_id`, `number`, `state`, `direction`, `request_id` (first event of a dialed call only), `disconnect_cause` (terminal states only) | Any state transition, and any new outbound call. |

Events are **fire-and-forget** — they carry no `id` and the server must not reply. When the socket
is down they are dropped, not queued; the `connected` snapshot is the recovery mechanism.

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
  state `DIALING` and `needs_phone_account: true`. The app cannot resolve it in Phase 1 — the call
  stalls until the SIM is set as default in Android settings. Multi-SIM is Phase 3.

## 7. Not in v1

Deferred by the roadmap, and rejected with `unknown_command` until implemented:
`hold`, `resume`, `mute`, `speaker` (Phase 2 audio routing), `sim_info`, `recent_calls`,
`lookup_contact`, `config`, and the `network` / `health` / `sms` events.
