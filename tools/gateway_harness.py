#!/usr/bin/env python3
"""
SimLink gateway test harness — a stand-in for the Asterisk server.

This is NOT the Asterisk integration. It is a bare WebSocket server that speaks the protocol in
PROTOCOL.md so the Android app can be exercised by hand on a real handset, per
docs/DEVICE_TEST_PLAN.md.

    pip install websockets==17.4
    python tools/gateway_harness.py --token secret123

Point the app's "Asterisk WebSocket URL" at  ws://<this machine's LAN IP>:8080/ws  and its
"Auth token" at whatever --token you pass. Type `help` at the prompt for the command list.

Every frame in and out is printed with a millisecond timestamp and appended to a JSONL log, and a
handful of protocol invariants are checked automatically; violations print as WARN lines.
"""

from __future__ import annotations

import argparse
import asyncio
import http
import json
import sys
import threading
import time
from datetime import datetime, timezone
from typing import Any

try:
    from websockets.asyncio.server import ServerConnection, serve
except ImportError:  # pragma: no cover - guidance for an old library
    sys.exit(
        "This harness needs websockets >= 13 (tested on 17.4).\n"
        "  pip install --upgrade 'websockets>=13'"
    )

# How long the app may go between heartbeats before we complain. PROTOCOL.md §1 says 15 s.
HEARTBEAT_GRACE_S = 20.0
TERMINAL_STATES = {"DISCONNECTED", "BUSY", "FAILED"}


def stamp() -> str:
    return datetime.now().strftime("%H:%M:%S.%f")[:-3]


class Log:
    """Console + JSONL transcript. The file is the evidence attached to a test result."""

    def __init__(self, path: str | None) -> None:
        self.file = open(path, "a", encoding="utf-8") if path else None

    def write(self, kind: str, text: str, payload: Any = None) -> None:
        colour = {"RECV": "\033[36m", "SENT": "\033[32m", "WARN": "\033[33m", "INFO": "\033[90m"}
        reset = "\033[0m" if colour.get(kind) else ""
        print(f"{stamp()} {colour.get(kind, '')}{kind:<4}{reset} {text}", flush=True)
        if self.file:
            self.file.write(
                json.dumps(
                    {
                        "at": datetime.now(timezone.utc).isoformat(),
                        "kind": kind,
                        "text": text,
                        "payload": payload,
                    }
                )
                + "\n"
            )
            self.file.flush()

    def info(self, text: str) -> None:
        self.write("INFO", text)

    def warn(self, text: str) -> None:
        self.write("WARN", text)


class Validator:
    """
    Checks the invariants that are too tedious to eyeball across a long session.

    One instance per connection: the reply cache, the `connected` handshake and `request_id` are
    all per-connection concepts.
    """

    def __init__(self, log: Log) -> None:
        self.log = log
        self.frames_seen = 0
        self.last_heartbeat: float | None = None
        self.terminal_seen: set[int] = set()
        self.events_per_call: dict[int, int] = {}

    def check(self, frame: dict) -> None:
        self.frames_seen += 1

        # PROTOCOL.md §5: `connected` must be the very first frame on a connection.
        if self.frames_seen == 1 and frame.get("event") != "connected":
            self.log.warn(
                f"first frame was {frame.get('event') or frame.get('status')!r}, expected 'connected'"
            )

        # No nested envelope anywhere: arguments and results are top-level (§2, §3).
        for forbidden in ("data", "params"):
            if forbidden in frame:
                self.log.warn(f"frame carries a '{forbidden}' envelope, which v2 removed")

        timestamp = frame.get("timestamp")
        if isinstance(timestamp, int) and timestamp > 10_000_000_000:
            self.log.warn(f"timestamp {timestamp} looks like milliseconds; sec 5 says Unix seconds")

        event = frame.get("event")
        if event == "heartbeat":
            self.last_heartbeat = time.monotonic()

        if event in ("call_state", "incoming_call"):
            self._check_call(frame, event)

    def _check_call(self, frame: dict, event: str) -> None:
        call_id = frame.get("call_id")
        if not isinstance(call_id, int):
            return
        seen = self.events_per_call.get(call_id, 0)
        self.events_per_call[call_id] = seen + 1

        # §4: only the first event of a dialled call carries request_id.
        if "request_id" in frame and seen > 0:
            self.log.warn(
                f"call {call_id} event #{seen + 1} carries request_id; sec 4 says first event only"
            )

        # §6: exactly one terminal event per call.
        if frame.get("state") in TERMINAL_STATES:
            if call_id in self.terminal_seen:
                self.log.warn(f"call {call_id} sent a second terminal event ({frame.get('state')})")
            self.terminal_seen.add(call_id)
        elif call_id in self.terminal_seen:
            self.log.warn(f"call {call_id} sent {frame.get('state')} after a terminal event")

    async def watch_heartbeat(self) -> None:
        """Warns once per missed window rather than every second."""
        self.last_heartbeat = time.monotonic()
        complained = False
        while True:
            await asyncio.sleep(1.0)
            if self.last_heartbeat is None:
                continue
            gap = time.monotonic() - self.last_heartbeat
            if gap > HEARTBEAT_GRACE_S:
                if not complained:
                    self.log.warn(f"no heartbeat for {gap:.0f}s (expected every 15s)")
                    complained = True
            else:
                complained = False


class Harness:
    def __init__(self, args: argparse.Namespace, log: Log) -> None:
        self.args = args
        self.log = log
        self.token: str = args.token
        self.reject_with: str = args.reject
        self.connection: ServerConnection | None = None
        self.open_count = 0
        self.next_id = 100
        self.last_frame: dict | None = None
        self.loop: asyncio.AbstractEventLoop | None = None

    # ---- HTTP upgrade -------------------------------------------------------------------

    def process_request(self, connection: ServerConnection, request) -> Any:
        """
        Auth is checked here, during the upgrade, so a bad token produces a real 401. Accepting and
        then closing would send the app down the onClosed path instead and never exercise its
        credentials backoff (PROTOCOL.md §1).
        """
        if self.reject_with in ("401", "403"):
            status = (
                http.HTTPStatus.UNAUTHORIZED
                if self.reject_with == "401"
                else http.HTTPStatus.FORBIDDEN
            )
            self.log.info(f"rejecting upgrade with {status.value} (forced by `reject`)")
            return connection.respond(status, "rejected by harness\n")

        if self.args.path and request.path.split("?")[0] != self.args.path:
            self.log.warn(f"upgrade for unexpected path {request.path!r}")
            return connection.respond(http.HTTPStatus.NOT_FOUND, "no such path\n")

        headers = request.headers
        device_id = headers.get("X-Device-Id", "<missing>")
        version = headers.get("X-Protocol-Version", "<missing>")
        auth = headers.get("Authorization", "")
        self.log.info(f"upgrade: device_id={device_id} protocol={version} auth={auth or '<none>'}")

        if self.token:
            if auth != f"Bearer {self.token}":
                self.log.info("rejecting upgrade with 401 (token mismatch)")
                return connection.respond(http.HTTPStatus.UNAUTHORIZED, "bad token\n")
        return None

    # ---- connection ---------------------------------------------------------------------

    async def handler(self, connection: ServerConnection) -> None:
        self.open_count += 1
        if self.open_count > 1:
            self.log.warn(f"{self.open_count} connections are open at once — socket leak?")
        self.connection = connection
        validator = Validator(self.log)
        watchdog = asyncio.create_task(validator.watch_heartbeat())
        self.log.info(f"connected from {connection.remote_address} (open={self.open_count})")
        try:
            async for message in connection:
                text = message if isinstance(message, str) else message.decode("utf-8", "replace")
                self.log.write("RECV", text, _try_json(text))
                frame = _try_json(text)
                if isinstance(frame, dict):
                    validator.check(frame)
        except Exception as error:  # noqa: BLE001 - a closed socket is normal here
            self.log.info(f"connection ended: {type(error).__name__}: {error}")
        finally:
            watchdog.cancel()
            self.open_count -= 1
            if self.connection is connection:
                self.connection = None
            self.log.info(f"disconnected (open={self.open_count})")

    async def send(self, frame: dict) -> None:
        connection = self.connection
        if connection is None:
            self.log.warn("no app connected; frame not sent")
            return
        text = json.dumps(frame, separators=(",", ":"))
        self.last_frame = frame
        self.log.write("SENT", text, frame)
        await connection.send(text)

    async def send_raw(self, text: str) -> None:
        connection = self.connection
        if connection is None:
            self.log.warn("no app connected; frame not sent")
            return
        self.log.write("SENT", text, _try_json(text))
        await connection.send(text)

    def allocate_id(self) -> int:
        self.next_id += 1
        return self.next_id

    # ---- REPL -----------------------------------------------------------------------------

    async def execute(self, line: str) -> None:
        line = line.strip()
        if not line:
            return
        verb, _, rest = line.partition(" ")
        verb = verb.lower()
        rest = rest.strip()

        if verb in ("help", "?"):
            print(HELP, flush=True)
            return
        if verb in ("quit", "exit"):
            raise SystemExit(0)

        # ---- link manipulation
        if verb == "raw":
            await self.send_raw(rest)
            return
        if verb == "dup":
            if self.last_frame is None:
                self.log.warn("nothing sent yet to duplicate")
            else:
                await self.send(dict(self.last_frame))
            return
        if verb == "close":
            if self.connection:
                self.log.info("closing the socket gracefully (1000)")
                await self.connection.close(1000, "harness close")
            return
        if verb == "drop":
            if self.connection:
                self.log.info("aborting the TCP connection without a close frame")
                transport = getattr(self.connection, "transport", None)
                if transport is not None:
                    transport.abort()
                else:  # pragma: no cover - older library layouts
                    await self.connection.close(1006, "")
            return
        if verb == "token":
            self.token = rest
            self.log.info(f"expected token is now {self.token!r} (affects the NEXT upgrade)")
            return
        if verb == "reject":
            self.reject_with = rest or "none"
            self.log.info(f"next upgrade will be {'rejected with ' + self.reject_with if self.reject_with in ('401', '403') else 'accepted'}")
            return
        if verb == "status":
            self.log.info(
                f"connected={self.connection is not None} open={self.open_count} "
                f"token={self.token!r} reject={self.reject_with} next_id={self.next_id + 1}"
            )
            return

        frame = self.build(verb, rest)
        if frame is None:
            self.log.warn(f"unknown harness command {verb!r}; type help")
            return
        await self.send(frame)

    def build(self, verb: str, rest: str) -> dict | None:
        """Turns a REPL shortcut into a protocol command frame."""
        words = rest.split()

        def frame(cmd: str, **fields: Any) -> dict:
            out: dict[str, Any] = {"id": self.allocate_id(), "cmd": cmd}
            out.update({k: v for k, v in fields.items() if v is not None})
            return out

        def call_id() -> int | None:
            return int(words[0]) if words and words[0].lstrip("-").isdigit() else None

        def sim_at(index: int) -> int | None:
            return int(words[index]) if len(words) > index and words[index].isdigit() else None

        if verb == "dial":
            if not words:
                self.log.warn("usage: dial <number> [sim]")
                return None
            return frame("dial", number=words[0], sim=sim_at(1))
        if verb in ("answer", "reject_call", "hangup", "hold", "resume"):
            cmd = "reject" if verb == "reject_call" else verb
            return frame(cmd, call_id=call_id())
        if verb == "dtmf":
            if not words:
                self.log.warn("usage: dtmf <digits> [call_id]")
                return None
            return frame(
                "dtmf",
                digits=words[0],
                call_id=int(words[1]) if len(words) > 1 and words[1].isdigit() else None,
            )
        if verb == "mute":
            return frame("mute", enabled=_as_bool(words[0]) if words else True)
        if verb == "speaker":
            return frame("speaker", enabled=_as_bool(words[0]) if words else True)
        if verb == "route":
            if not words:
                self.log.warn("usage: route earpiece|speaker|wired_headset|bluetooth")
                return None
            return frame("audio_route", route=words[0])
        if verb in ("current", "current_call"):
            return frame("current_call")
        if verb in ("battery", "version", "health", "config"):
            return frame(verb)
        if verb in ("sim", "sim_info"):
            return frame("sim_info")
        if verb == "network":
            return frame("network", sim=sim_at(0))
        if verb in ("recent_calls", "calls"):
            return frame("recent_calls", limit=int(words[0]) if words else None)
        if verb in ("recent_sms", "inbox"):
            return frame("recent_sms", limit=int(words[0]) if words else None)
        if verb in ("contact", "lookup_contact"):
            if not words:
                self.log.warn("usage: contact <number>")
                return None
            return frame("lookup_contact", number=words[0])
        if verb in ("sms", "sms_send"):
            if len(words) < 2:
                self.log.warn("usage: sms <to> <text...>")
                return None
            return frame("sms_send", to=words[0], text=rest.split(" ", 1)[1])
        if verb == "ussd":
            if not words:
                self.log.warn("usage: ussd <code> [sim]")
                return None
            return frame("ussd", code=words[0], sim=sim_at(1))
        return None

    # ---- stdin ------------------------------------------------------------------------------

    def read_stdin(self) -> None:
        """
        Runs on its own thread: asyncio cannot read stdin on Windows' Proactor loop, so lines are
        handed to the event loop instead.
        """
        assert self.loop is not None
        while True:
            try:
                line = input()
            except EOFError:
                # Piped or redirected input: keep serving, just stop reading. Quitting here would
                # kill the harness before the phone ever connects.
                self.log.info("stdin closed; still serving - Ctrl+C to stop")
                return
            except KeyboardInterrupt:
                asyncio.run_coroutine_threadsafe(_stop(), self.loop)
                return
            future = asyncio.run_coroutine_threadsafe(self.execute(line), self.loop)
            try:
                future.result()
            except SystemExit:
                asyncio.run_coroutine_threadsafe(_stop(), self.loop)
                return
            except Exception as error:  # noqa: BLE001
                self.log.warn(f"{type(error).__name__}: {error}")


async def _stop() -> None:
    asyncio.get_running_loop().stop()


def _try_json(text: str) -> Any:
    try:
        return json.loads(text)
    except ValueError:
        return None


def _as_bool(word: str) -> bool:
    return word.lower() in ("1", "on", "true", "yes", "y")


HELP = """
Call control        dial <number> [sim]      answer [call_id]      reject_call [call_id]
                    hangup [call_id]         hold [call_id]        resume [call_id]
                    dtmf <digits> [call_id]
Audio (phase 2)     mute on|off              speaker on|off        route <name>
                    route names: earpiece speaker wired_headset bluetooth
Queries             current                  battery               version
                    sim                      network [sim]         health        config
Phase 3             sms <to> <text...>       inbox [limit]         ussd <code> [sim]
                    contact <number>         calls [limit]
Protocol probing    raw <json>               dup                   status
                    (raw sends any text: malformed JSON, no id, unknown cmd)
Link manipulation   close                    drop                  reject 401|403|none
                    token <value>            (both affect the NEXT upgrade)
Session             help                     quit
"""


async def main_async(args: argparse.Namespace, log: Log) -> None:
    harness = Harness(args, log)
    harness.loop = asyncio.get_running_loop()
    threading.Thread(target=harness.read_stdin, daemon=True).start()

    async with serve(
        harness.handler,
        args.host,
        args.port,
        process_request=harness.process_request,
        # The app pings every 10 s and the library answers automatically. Our own ping is slower so
        # the transcript stays readable.
        ping_interval=30,
        ping_timeout=30,
    ):
        log.info(f"listening on ws://{args.host}:{args.port}{args.path}")
        log.info(f"token: {args.token or '<none — any token accepted>'}")
        log.info("type `help` for commands")
        await asyncio.get_running_loop().create_future()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="0.0.0.0", help="bind address (default: all interfaces)")
    parser.add_argument("--port", type=int, default=8080)
    parser.add_argument("--path", default="/ws", help="expected URL path; '' to accept any")
    parser.add_argument("--token", default="", help="expected bearer token; empty accepts any")
    parser.add_argument(
        "--reject",
        default="none",
        choices=("none", "401", "403"),
        help="reject every upgrade, to test the app's credentials backoff",
    )
    parser.add_argument("--log", default="harness.jsonl", help="JSONL transcript path")
    args = parser.parse_args()

    log = Log(args.log)
    try:
        asyncio.run(main_async(args, log))
    except (KeyboardInterrupt, RuntimeError):
        pass
    log.info("harness stopped")


if __name__ == "__main__":
    main()
