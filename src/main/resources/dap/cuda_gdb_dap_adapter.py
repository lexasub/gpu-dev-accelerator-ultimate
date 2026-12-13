#!/usr/bin/env python3
# Copyright (c) 2026 Alex (github.com/lexasub).
# Licensed under the Apache License, Version 2.0. See LICENSE for details.
"""Minimal stdio DAP adapter that drives cuda-gdb via GDB/MI (mi2).

Supported: launch/attach, line/function breakpoints (conditions, hit counts, log
points), threads, stack, scopes, expandable variables via MI var objects,
setVariable, step/continue, pause, evaluate, readMemory, disassemble, exception
breakpoints for CUDA/host faults, disconnect/terminate. No CUDA lane/warp UI.
"""
from __future__ import annotations

import argparse
import base64
import json
import os
import queue
import re
import shlex
import subprocess
import sys
import threading
from typing import Any, Dict, List, Optional, Tuple

DAP_SEP = b"\r\n\r\n"

# Exception filters advertised through DAP `initialize` and accepted by
# `setExceptionBreakpoints` (mapped to cuda-gdb catchpoints/CUDA settings).
EXCEPTION_FILTERS: List[Dict[str, Any]] = [
    {
        "filter": "cuda",
        "label": "CUDA exceptions",
        "description": "Stop on device-side CUDA faults (illegal address, misaligned access, assert, ...)",
        "default": False,
    },
    {
        "filter": "cuda-memory",
        "label": "CUDA memcheck",
        "description": "Enable cuda-gdb memcheck (out-of-bounds and race detection)",
        "default": False,
    },
    {
        "filter": "cuda-api",
        "label": "CUDA API failures",
        "description": "Stop when a CUDA runtime/driver API call returns an error",
        "default": False,
    },
    {
        "filter": "host-signals",
        "label": "Host fatal signals",
        "description": "Stop on SIGSEGV, SIGABRT, SIGFPE, SIGILL and SIGBUS",
        "default": False,
    },
    {
        "filter": "cpp-throw",
        "label": "C++ throw",
        "description": "Stop whenever a C++ exception is thrown",
        "default": False,
    },
]

_HOST_FATAL_SIGNALS = ("SIGSEGV", "SIGABRT", "SIGFPE", "SIGILL", "SIGBUS")
_FILTER_ALIASES = {
    "all": "cuda",
    "cuda-exception": "cuda",
    "cuda-exceptions": "cuda",
    "cuda-fault": "cuda",
    "cuda-faults": "cuda",
    "memcheck": "cuda-memory",
    "cuda-memcheck": "cuda-memory",
    "api": "cuda-api",
    "api-failures": "cuda-api",
    "cuda-api-failures": "cuda-api",
    "signals": "host-signals",
    "host": "host-signals",
    "host-signal": "host-signals",
    "throw": "cpp-throw",
    "cpp": "cpp-throw",
    "cpp-exceptions": "cpp-throw",
}
_CUDA_EXCEPTION_RE = re.compile(r"CUDA_EXCEPTION_\d+_([A-Z0-9_]+)")
# cuda-gdb 12.9 stops with signal-name="CUDA_EXCEPTION_14" and a human signal-meaning
# ("Warp Illegal Address") instead of the older CUDA_EXCEPTION_14_WARP_ILLEGAL_ADDRESS form.
_CUDA_SIGNAL_RE = re.compile(r"CUDA_EXCEPTION_(\d+)")
_ACCESS_SPECIFIERS = ("public", "private", "protected")


def _log(msg: str) -> None:
    sys.stderr.write(msg + "\n")
    sys.stderr.flush()


class DapIO:
    def __init__(self, inp: Any, out: Any) -> None:
        self._inp = inp
        self._out = out
        self._lock = threading.Lock()

    def read(self) -> Optional[Dict[str, Any]]:
        headers: Dict[str, str] = {}
        while True:
            line = self._inp.readline()
            if not line:
                return None
            if line in (b"\r\n", b"\n"):
                break
            if b":" not in line:
                continue
            k, v = line.decode("utf-8", errors="replace").split(":", 1)
            headers[k.strip().lower()] = v.strip()
        try:
            length = int(headers.get("content-length", "0"))
        except (TypeError, ValueError):
            _log("dap: invalid Content-Length header")
            return {}
        if length <= 0:
            # Not EOF: a malformed/empty frame must not kill the request loop.
            return {}
        body = b""
        while len(body) < length:
            chunk = self._inp.read(length - len(body))
            if not chunk:
                return None
            body += chunk
        try:
            msg = json.loads(body.decode("utf-8", errors="replace"))
        except Exception as e:
            _log(f"dap decode error: {e}")
            return {}
        return msg if isinstance(msg, dict) else {}

    def send(self, msg: Dict[str, Any]) -> None:
        body = json.dumps(msg, separators=(",", ":")).encode("utf-8")
        header = f"Content-Length: {len(body)}\r\n\r\n".encode("ascii")
        with self._lock:
            try:
                self._out.write(header)
                self._out.write(body)
                self._out.flush()
            except BrokenPipeError:
                # The client closed the DAP pipe; there is nobody left to answer.
                pass


# -------- MI parsing (minimal) --------

def _parse_c_string(s: str, i: int) -> Tuple[str, int]:
    # s[i] == '"'
    i += 1
    out: List[str] = []
    while i < len(s):
        c = s[i]
        if c == '"':
            return "".join(out), i + 1
        if c == "\\" and i + 1 < len(s):
            n = s[i + 1]
            if n == "n":
                out.append("\n")
            elif n == "t":
                out.append("\t")
            elif n == "r":
                out.append("\r")
            elif n == '"':
                out.append('"')
            elif n == "\\":
                out.append("\\")
            else:
                out.append(n)
            i += 2
        else:
            out.append(c)
            i += 1
    return "".join(out), i


def _parse_value(s: str, i: int) -> Tuple[Any, int]:
    if i >= len(s):
        return None, i
    c = s[i]
    if c == '"':
        return _parse_c_string(s, i)
    if c == "{":
        return _parse_tuple(s, i)
    if c == "[":
        return _parse_list(s, i)
    # bare word/number
    j = i
    while j < len(s) and s[j] not in ',}]':
        j += 1
    return s[i:j], j


def _parse_tuple(s: str, i: int) -> Tuple[Dict[str, Any], int]:
    # {name=value,...}
    res: Dict[str, Any] = {}
    i += 1  # {
    while i < len(s):
        while i < len(s) and s[i] in " \t":
            i += 1
        if i >= len(s) or s[i] == "}":
            return res, i + 1
        j = i
        while j < len(s) and s[j] not in '=,}]"[{' + "'":
            j += 1
        if j < len(s) and s[j] == "=" and j > i:
            name = s[i:j]
            val, i = _parse_value(s, j + 1)
            res[name] = val
        else:
            val, i = _parse_value(s, i)
            res.setdefault("_values", []).append(val)
        if i < len(s) and s[i] == ",":
            i += 1
    return res, i


def _parse_list(s: str, i: int) -> Tuple[List[Any], int]:
    res: List[Any] = []
    i += 1  # [
    while i < len(s):
        while i < len(s) and s[i] in " \t":
            i += 1
        if i >= len(s) or s[i] == "]":
            return res, i + 1
        # name=value entry only when name is a plain ident before '=' and before delimiters
        j = i
        while j < len(s) and s[j] not in '=,][]"{}':
            j += 1
        if j < len(s) and s[j] == "=" and j > i:
            name = s[i:j]
            val, i = _parse_value(s, j + 1)
            res.append({name: val})
        else:
            val, i = _parse_value(s, i)
            res.append(val)
        if i < len(s) and s[i] == ",":
            i += 1
    return res, i


def parse_mi_results(s: str) -> Dict[str, Any]:
    i = 0
    res: Dict[str, Any] = {}
    while i < len(s):
        while i < len(s) and s[i] in " \t,":
            i += 1
        if i >= len(s):
            break
        j = i
        while j < len(s) and s[j] not in '=,':
            j += 1
        if j >= len(s) or s[j] != "=":
            i = j + 1
            continue
        name = s[i:j]
        val, i = _parse_value(s, j + 1)
        res[name] = val
        if i < len(s) and s[i] == ",":
            i += 1
    return res


def parse_mi_line(line: str) -> Optional[Dict[str, Any]]:
    if not line:
        return None
    if line == "(gdb)":
        return {"type": "prompt"}
    if line[0] in ("~", "@", "&") and len(line) > 1:
        text = ""
        if line[1] == '"':
            text, _ = _parse_c_string(line, 1)
        else:
            text = line[1:]
        kind = {"~": "console", "@": "target", "&": "log"}[line[0]]
        return {"type": "stream", "stream": kind, "text": text}
    i = 0
    while i < len(line) and line[i].isdigit():
        i += 1
    token = line[:i] if i > 0 else None
    rest = line[i:]
    if not rest:
        return None
    prefix = rest[0]
    if prefix in ("^", "*", "="):
        cls_end = 1
        while cls_end < len(rest) and (rest[cls_end].isalnum() or rest[cls_end] in "-_"):
            cls_end += 1
        cls = rest[1:cls_end]
        payload = rest[cls_end + 1:] if cls_end < len(rest) and rest[cls_end] == "," else ""
        results = parse_mi_results(payload) if payload else {}
        kind = {"^": "result", "*": "exec", "=": "notify"}[prefix]
        return {"type": kind, "token": token, "class": cls, "results": results}
    return {"type": "unknown", "line": line}

# -------- Adapter --------

def _int(v: Any, default: int = 0) -> int:
    try:
        return int(v)
    except Exception:
        return default


def _as_str_list(v: Any) -> List[str]:
    if v is None:
        return []
    if isinstance(v, list):
        return [str(x) for x in v]
    if isinstance(v, tuple):
        return [str(x) for x in v]
    if isinstance(v, str):
        return shlex.split(v)
    return [str(v)]


def _as_env_pairs(v: Any) -> List[Tuple[str, str]]:
    if not isinstance(v, dict):
        return []
    pairs: List[Tuple[str, str]] = []
    for k, val in v.items():
        if k is None:
            continue
        name = str(k)
        if not name:
            continue
        # DAP may pass null to unset; best-effort stringify.
        pairs.append((name, "" if val is None else str(val)))
    return pairs


class CudaGdbDapAdapter:
    def __init__(self, cuda_gdb: str, extra_gdb_args: List[str]) -> None:
        self.cuda_gdb = cuda_gdb
        self.extra_gdb_args = extra_gdb_args
        self.dap = DapIO(sys.stdin.buffer, sys.stdout.buffer)
        self.proc: Optional[subprocess.Popen] = None
        self._seq = 1
        self._tok = 1
        self._pending: Dict[str, Dict[str, Any]] = {}
        self._lock = threading.Lock()
        self._breakpoints: Dict[str, List[str]] = {}  # source path -> [gdb bp ids]
        # Requested line breakpoints by source. Kept across launches so a client that sends
        # setBreakpoints before launch/attach still gets them inserted once gdb exists.
        self._pending_bps: Dict[str, List[Dict[str, Any]]] = {}
        self._func_breakpoints: List[str] = []
        self._launch_args: Dict[str, Any] = {}
        self._attach_args: Dict[str, Any] = {}
        self._mode: Optional[str] = None  # launch|attach
        self._configured = False
        self._running = False
        self._exit_sent = False
        self._sent_responses = 0
        self._bp_meta: Dict[str, Dict[str, Any]] = {}  # gdb bp id -> {source,line}
        self._bp_verified: Dict[str, int] = {}
        # DAP variablesReference handle table: handle -> descriptor dict.
        self._handles: Dict[int, Dict[str, Any]] = {}
        self._next_handle = 1
        self._varobj_refs: Dict[str, int] = {}  # MI varobj name -> handle
        self._live_varobjs: List[str] = []  # varobj names to -var-delete on resume
        self._exception_filters: List[str] = []
        self._catchpoints: List[str] = []
        self._last_exception: Optional[Dict[str, Any]] = None
        self._cuda_exception_text: Optional[str] = None
        # cuda-gdb drops the CUDA focus when the host thread is explicitly selected, even when it
        # is already current, so remember it and only send -thread-select for a real change.
        self._current_thread_id = 0

    # -- DAP helpers --
    def _next_seq(self) -> int:
        with self._lock:
            s = self._seq
            self._seq += 1
            return s

    def send_event(self, event: str, body: Optional[Dict[str, Any]] = None) -> None:
        msg: Dict[str, Any] = {"seq": self._next_seq(), "type": "event", "event": event}
        if body is not None:
            msg["body"] = body
        self.dap.send(msg)

    def send_response(self, req: Dict[str, Any], success: bool = True, body: Optional[Dict[str, Any]] = None,
                      message: Optional[str] = None, command: Optional[str] = None) -> None:
        self._sent_responses += 1
        msg: Dict[str, Any] = {
            "seq": self._next_seq(),
            "type": "response",
            "request_seq": req.get("seq", 0),
            "success": success,
            "command": command or req.get("command", ""),
        }
        if success:
            msg["body"] = body if body is not None else {}
        else:
            msg["message"] = message or "request failed"
            msg["body"] = body if body is not None else {}
        self.dap.send(msg)

    # -- MI helpers --
    def _next_tok(self) -> str:
        with self._lock:
            t = str(self._tok)
            self._tok += 1
            return t

    def mi(self, command: str, on_done: Any = None, meta: Optional[Dict[str, Any]] = None) -> str:
        if not self.proc or not self.proc.stdin:
            raise RuntimeError("cuda-gdb process not started")
        tok = self._next_tok()
        if on_done is not None or meta is not None:
            self._pending[tok] = {"on_done": on_done, "meta": meta or {}}
        line = f"{tok}{command}\n"
        self.proc.stdin.write(line.encode("utf-8"))
        self.proc.stdin.flush()
        return tok

    def mi_waitable(self, command: str) -> "queue.Queue[Dict[str, Any]]":
        q: "queue.Queue[Dict[str, Any]]" = queue.Queue(maxsize=1)
        def _done(rec: Dict[str, Any]) -> None:
            q.put(rec)
        self.mi(command, on_done=_done)
        return q

    def mi_sync(self, command: str, timeout: float = 10.0) -> Dict[str, Any]:
        q = self.mi_waitable(command)
        try:
            return q.get(timeout=timeout)
        except queue.Empty:
            return {"type": "result", "class": "error", "results": {"msg": f"timeout: {command}"}}

    # -- process --
    def start_gdb(self) -> None:
        if self.proc:
            return
        cmd = [self.cuda_gdb, "--interpreter=mi2"] + list(self.extra_gdb_args)
        self.proc = subprocess.Popen(
            cmd,
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        t = threading.Thread(target=self._read_mi_stdout, daemon=True)
        t.start()
        te = threading.Thread(target=self._read_mi_stderr, daemon=True)
        te.start()
        # initial setup
        self.mi("-gdb-set confirm off")
        self.mi("-gdb-set pagination off")
        self.mi("-gdb-set mi-async on")
        self.mi("-enable-pretty-printing")

    def _read_mi_stderr(self) -> None:
        assert self.proc and self.proc.stderr
        for raw in iter(self.proc.stderr.readline, b""):
            text = raw.decode("utf-8", errors="replace")
            self.send_event("output", {"category": "console", "output": text})

    def _read_mi_stdout(self) -> None:
        assert self.proc and self.proc.stdout
        for raw in iter(self.proc.stdout.readline, b""):
            line = raw.decode("utf-8", errors="replace").rstrip("\r\n")
            if not line:
                continue
            rec = parse_mi_line(line)
            if not rec:
                continue
            self._handle_mi(rec)
        # process ended
        code = self.proc.poll() if self.proc else 0
        self._on_gdb_exit(code if code is not None else 0)

    def _on_gdb_exit(self, code: int) -> None:
        if self._exit_sent:
            return
        self._exit_sent = True
        # gdb ids die with the process; the requested breakpoints survive so a relaunch replays them.
        self._breakpoints.clear()
        self._bp_meta.clear()
        self._bp_verified.clear()
        self._func_breakpoints.clear()
        self._catchpoints.clear()
        self.send_event("exited", {"exitCode": code})
        self.send_event("terminated", {})

    # -- MI dispatch --
    def _handle_mi(self, rec: Dict[str, Any]) -> None:
        rtype = rec.get("type")
        if rtype == "result":
            tok = rec.get("token")
            pending = self._pending.pop(tok, None) if tok else None
            if pending and pending.get("on_done"):
                try:
                    pending["on_done"](rec)
                except Exception as e:
                    _log(f"on_done error: {e}")
            if rec.get("class") == "error":
                msg = (rec.get("results") or {}).get("msg", "gdb error")
                # if this was an exec command with no explicit handler, surface as output
                if not pending:
                    self.send_event("output", {"category": "stderr", "output": f"[mi error] {msg}\n"})
        elif rtype == "exec":
            self._handle_exec(rec)
        elif rtype == "notify":
            self._handle_notify(rec)
        elif rtype == "stream":
            cat = "stdout" if rec.get("stream") == "target" else "console"
            text = rec.get("text", "")
            self._note_console_text(text)
            self.send_event("output", {"category": cat, "output": text})
        elif rtype == "console":
            text = rec.get("text", "")
            self._note_console_text(text)
            self.send_event("output", {"category": "console", "output": text})

    def _handle_notify(self, rec: Dict[str, Any]) -> None:
        cls = rec.get("class")
        res = rec.get("results") or {}
        if cls == "thread-created":
            tid = _int(res.get("id"), 0)
            if tid:
                self.send_event("thread", {"reason": "started", "threadId": tid})
        elif cls == "thread-exited":
            tid = _int(res.get("id"), 0)
            if tid:
                self.send_event("thread", {"reason": "exited", "threadId": tid})
        elif cls == "thread-group-started":
            pid = _int(res.get("pid"), 0)
            if pid:
                self.send_event("process", {"name": self._launch_args.get("program") or "cuda-gdb", "systemProcessId": pid, "isLocalProcess": True, "startMethod": self._mode or "launch"})
        elif cls == "thread-group-exited":
            code = _int(res.get("exit-code"), 0)
            self.send_event("exited", {"exitCode": code})

    def _handle_exec(self, rec: Dict[str, Any]) -> None:
        cls = rec.get("class")
        res = rec.get("results") or {}
        if not isinstance(res, dict):
            res = {}
        if cls == "running":
            tid = _int(res.get("thread-id"), 0)
            self._running = True
            # gdb rejects -var-delete while the target runs; stale varobjs are dropped
            # by gdb itself, so just forget the handles.
            self._release_varobjs(delete=False)
            body: Dict[str, Any] = {"allThreadsContinued": tid == 0}
            if tid:
                body["threadId"] = tid
            self.send_event("continued", body)
        elif cls == "stopped":
            self._running = False
            reason = res.get("reason", "breakpoint-hit")
            tid = _int(res.get("thread-id"), 1)
            self._current_thread_id = tid
            body = {"reason": self._map_stop_reason(reason), "threadId": tid, "allThreadsStopped": True}
            if "stopped-threads" in res:
                body["allThreadsStopped"] = res.get("stopped-threads") == "all"
            # breakpoint id hint
            if "bkptno" in res:
                try:
                    body["hitBreakpointIds"] = [int(res["bkptno"])]
                except Exception:
                    pass
            desc = str(reason).replace("-", " ")
            exc = self._classify_exception(reason, res)
            if exc is not None:
                self._last_exception = exc
                body["reason"] = "exception"
                body["description"] = exc.get("description", desc)
                body["text"] = exc.get("exceptionId", desc)
            else:
                body["description"] = f"Stopped: {desc}"
                body["text"] = desc
            self.send_event("stopped", body)

    def _map_stop_reason(self, reason: Any) -> str:
        m = {
            "breakpoint-hit": "breakpoint",
            "end-stepping-range": "step",
            "function-finished": "step",
            "location-reached": "step",
            "signal-received": "signal",
            "exited-normally": "exited",
            "exited-signalled": "signal",
            "exited": "exited",
        }
        return m.get(str(reason), "pause")

    # -- exceptions --
    def _classify_exception(self, reason: Any, res: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        """Map a cuda-gdb/gdb stop to DAP exception details when it is a fault."""
        signal_name = str(res.get("signal-name") or "")
        signal_meaning = str(res.get("signal-meaning") or "")
        pending = self._cuda_exception_text
        text = pending or ""
        is_signal_stop = str(reason) == "signal-received"
        cuda_match = _CUDA_EXCEPTION_RE.search(signal_name) or _CUDA_EXCEPTION_RE.search(signal_meaning) \
            or _CUDA_EXCEPTION_RE.search(text)
        cuda_signal = _CUDA_SIGNAL_RE.search(signal_name) or _CUDA_SIGNAL_RE.search(signal_meaning) \
            or _CUDA_SIGNAL_RE.search(text)
        filters = self._exception_filters
        if cuda_match or cuda_signal or ("CUDA Exception" in text and (is_signal_stop or "cuda" in filters)):
            if cuda_match:
                slug = cuda_match.group(1).lower().replace("_", " ")
                kind = cuda_match.group(0)
                description = f"CUDA exception: {slug} ({kind})"
            elif cuda_signal:
                kind = cuda_signal.group(0)
                slug = signal_meaning.strip().lower()
                description = f"CUDA exception: {slug} ({kind})" if slug else f"CUDA exception ({kind})"
            else:
                description = text.strip() or "CUDA exception"
                kind = signal_name or "CUDA_EXCEPTION"
            self._cuda_exception_text = None
            return {"exceptionId": kind, "description": description, "breakMode": "always"}
        if is_signal_stop and signal_name in _HOST_FATAL_SIGNALS and "host-signals" in filters:
            description = f"Signal {signal_name}"
            if signal_meaning:
                description += f": {signal_meaning}"
            self._cuda_exception_text = None
            return {"exceptionId": signal_name, "description": description, "breakMode": "always"}
        if self._cuda_exception_text:
            # Consume stale text so it does not leak into a later unrelated stop.
            self._cuda_exception_text = None
        return None

    def _note_console_text(self, text: str) -> None:
        if not isinstance(text, str) or not text.strip():
            return
        for line in text.splitlines():
            line = line.strip()
            if not line:
                continue
            if "CUDA Exception" in line or "CUDA exception" in line or "CUDA_EXCEPTION_" in line:
                self._cuda_exception_text = line
            elif "CUDA_ERROR_" in line or "cudaError" in line:
                self._cuda_exception_text = line

    # -- DAP request handlers --
    def handle(self, req: Dict[str, Any]) -> None:
        cmd = req.get("command")
        if not isinstance(cmd, str) or not cmd.strip():
            self.send_response(req, False, message="request is missing 'command'")
            return
        handler = getattr(self, f"req_{cmd}", None)
        if handler is None or not callable(handler):
            self.send_response(req, False, message=f"unsupported command: {cmd}")
            return
        before = self._sent_responses
        try:
            handler(req)
        except Exception as e:
            _log(f"handler error for {cmd}: {e}")
            # Only answer if the handler did not already send a response.
            if self._sent_responses == before:
                self.send_response(req, False, message=str(e))

    def req_initialize(self, req: Dict[str, Any]) -> None:
        # Advertise only capabilities this adapter actually implements.
        caps = {
            "supportsConfigurationDoneRequest": True,
            "supportsFunctionBreakpoints": True,
            "supportsConditionalBreakpoints": True,
            "supportsHitConditionalBreakpoints": True,
            "supportsLogPoints": True,
            "supportsTerminateRequest": True,
            "supportsEvaluateForHovers": True,
            "supportsSetVariable": True,
            "supportsReadMemoryRequest": True,
            "supportsDisassembleRequest": True,
            "supportsExceptionFilterOptions": True,
            "supportsExceptionInfoRequest": True,
            "exceptionBreakpointFilters": EXCEPTION_FILTERS,
        }
        self.send_response(req, True, caps)
        self.send_event("initialized")

    def req_launch(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        program = args.get("program")
        if not isinstance(program, str) or not program.strip():
            self.send_response(req, False, message="launch requires 'program' (path to executable)")
            return
        gdb = args.get("miDebuggerPath") or args.get("cudaGdbPath") or self.cuda_gdb
        if not isinstance(gdb, str) or not gdb.strip():
            self.send_response(req, False, message="launch requires 'miDebuggerPath' or 'cudaGdbPath'")
            return
        self._mode = "launch"
        self._launch_args = args
        self.cuda_gdb = gdb
        self.start_gdb()
        self.send_response(req, True)

    def req_attach(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        pid = args.get("processId") if args.get("processId") is not None else args.get("pid")
        if pid is None or str(pid).strip() == "":
            self.send_response(req, False, message="attach requires 'processId' or 'pid'")
            return
        try:
            pid_int = int(pid)
        except Exception:
            self.send_response(req, False, message=f"attach requires numeric processId/pid, got: {pid!r}")
            return
        if pid_int <= 0:
            self.send_response(req, False, message=f"attach requires processId/pid > 0, got: {pid_int}")
            return
        gdb = args.get("miDebuggerPath") or args.get("cudaGdbPath") or self.cuda_gdb
        if not isinstance(gdb, str) or not gdb.strip():
            self.send_response(req, False, message="attach requires 'miDebuggerPath' or 'cudaGdbPath'")
            return
        self._mode = "attach"
        # normalize so downstream code has a single key
        args = dict(args)
        args["processId"] = pid_int
        self._attach_args = args
        self.cuda_gdb = gdb
        self.start_gdb()
        self.send_response(req, True)

    # -- breakpoints --
    def req_setBreakpoints(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        source_obj = args.get("source") or {}
        source = ""
        if isinstance(source_obj, dict):
            source = source_obj.get("path") or source_obj.get("name") or ""
        bps = args.get("breakpoints")
        if not isinstance(bps, list):
            bps = []
        # delete previous breakpoints for this source
        old = self._breakpoints.pop(source, []) if source else []
        for bp_id in old:
            self.mi(f"-break-delete {bp_id}")
            self._bp_meta.pop(bp_id, None)
            self._bp_verified.pop(bp_id, None)
        new_ids: List[str] = []
        dap_bps: List[Dict[str, Any]] = []
        for bp in bps:
            if not isinstance(bp, dict):
                dap_bps.append({"verified": False, "line": 0, "message": "invalid breakpoint entry"})
                continue
            line = _int(bp.get("line"), 0)
            if not line or not source:
                dap_bps.append({"verified": False, "line": line, "message": "missing source/line"})
                continue
            if self.proc:
                body, bp_id = self._insert_line_breakpoint(source, bp)
                dap_bps.append(body)
                if bp_id:
                    new_ids.append(bp_id)
            else:
                # no gdb yet; store requested, will apply at configurationDone
                dap_bps.append({"verified": False, "line": line, "source": {"path": source}})
        if source:
            self._breakpoints[source] = new_ids
            # Remember the request itself: with no gdb yet there are no ids to replay, and a
            # later launch/attach inserts these before the inferior starts.
            self._pending_bps[source] = bps
        self.send_response(req, True, {"breakpoints": dap_bps})

    def _insert_line_breakpoint(self, source: str, bp: Dict[str, Any]) -> Tuple[Dict[str, Any], str]:
        line = _int(bp.get("line"), 0)
        spec = _mi_escape_path(source) + f":{line}"
        rec = self.mi_sync(f"-break-insert -f {spec}", timeout=15.0)
        if rec.get("class") != "done":
            msg = (rec.get("results") or {}).get("msg", "breakpoint insert failed")
            return {"verified": False, "line": line, "message": str(msg), "source": {"path": source}}, ""
        bkpt = (rec.get("results") or {}).get("bkpt") or {}
        if not isinstance(bkpt, dict):
            bkpt = {}
        bp_id = str(bkpt.get("number", "")).strip()
        actual_line = _int(bkpt.get("line"), line) or line
        body: Dict[str, Any] = {
            "verified": bool(bp_id) and bkpt.get("pending") is None,
            "line": actual_line,
            "source": {"path": source},
        }
        if bp_id:
            body["id"] = _int(bp_id, 0)
            err = self._apply_breakpoint_options(bp_id, bp)
            if err:
                body["verified"] = False
                body["message"] = err
            self._bp_meta[bp_id] = {"source": source, "line": actual_line}
            self._bp_verified[bp_id] = 1 if body["verified"] else 0
        return body, bp_id

    def _notify_breakpoint_updates(self) -> None:
        """Emit DAP `breakpoint` events when pending breakpoints resolve after symbol load."""
        if not self.proc or not self._bp_meta:
            return
        rec = self.mi_sync("-break-list", timeout=15.0)
        if rec.get("class") != "done":
            return
        table = (rec.get("results") or {}).get("BreakpointTable")
        body = table.get("body") if isinstance(table, dict) else None
        if not isinstance(body, list):
            return
        for entry in body:
            bkpt = entry.get("bkpt") if isinstance(entry, dict) else None
            if not isinstance(bkpt, dict):
                continue
            bp_id = str(bkpt.get("number", "")).strip()
            meta = self._bp_meta.get(bp_id)
            if not meta:
                continue
            verified = bkpt.get("pending") is None
            line = _int(bkpt.get("line"), meta.get("line", 0)) or meta.get("line", 0)
            state = 1 if verified else 0
            if self._bp_verified.get(bp_id) == state:
                continue
            self._bp_verified[bp_id] = state
            dap_bp: Dict[str, Any] = {"id": _int(bp_id, 0), "verified": verified, "line": line}
            if meta.get("source"):
                dap_bp["source"] = {"path": meta["source"]}
            self.send_event("breakpoint", {"reason": "changed", "breakpoint": dap_bp})

    def _apply_breakpoint_options(self, bp_id: str, bp: Dict[str, Any]) -> Optional[str]:
        """Apply DAP condition/hitCondition/logMessage to a gdb breakpoint.

        Returns an error message when any MI command was rejected, else None.
        """
        errors: List[str] = []
        condition = _opt_str(bp.get("condition"))
        hit = _opt_str(bp.get("hitCondition"))
        log_message = bp.get("logMessage") if isinstance(bp.get("logMessage"), str) else None

        exprs: List[str] = []
        if condition:
            exprs.append(f"({_single_line(condition)})")
        ignore_count: Optional[int] = None
        if hit:
            hit = _single_line(hit)
            if re.fullmatch(r"\d+", hit):
                # DAP: stop on the Nth hit. gdb: ignore the first N-1 crossings.
                ignore_count = max(int(hit) - 1, 0)
            else:
                errors.append(f"hitCondition: unsupported expression {hit!r} (expected a number)")
        if exprs:
            expr = " && ".join(exprs)
            rec = self.mi_sync(f"-break-condition {bp_id} {expr}")
            if rec.get("class") != "done":
                msg = (rec.get("results") or {}).get("msg", "condition rejected")
                errors.append(f"condition: {msg}")
        if ignore_count is not None:
            rec = self.mi_sync(f"-break-after {bp_id} {ignore_count}")
            if rec.get("class") != "done":
                msg = (rec.get("results") or {}).get("msg", "hit count rejected")
                errors.append(f"hitCondition: {msg}")
        if log_message is not None:
            commands = _log_breakpoint_commands(log_message)
            quoted = " ".join(_mi_quote(c) for c in commands)
            rec = self.mi_sync(f"-break-commands {bp_id} {quoted}")
            if rec.get("class") != "done":
                msg = (rec.get("results") or {}).get("msg", "log point commands rejected")
                errors.append(f"logMessage: {msg}")
        return "; ".join(errors) if errors else None

    def req_setFunctionBreakpoints(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        bps = args.get("breakpoints")
        if not isinstance(bps, list):
            bps = []
        for bp_id in self._func_breakpoints:
            self.mi(f"-break-delete {bp_id}")
            self._bp_meta.pop(bp_id, None)
            self._bp_verified.pop(bp_id, None)
        self._func_breakpoints = []
        out: List[Dict[str, Any]] = []
        for bp in bps:
            if not isinstance(bp, dict):
                out.append({"verified": False, "message": "invalid breakpoint entry"})
                continue
            raw_name = bp.get("name", "")
            name = _single_line(raw_name) if isinstance(raw_name, str) else ""
            if not name:
                out.append({"verified": False, "message": "missing name"})
                continue
            if not self.proc:
                out.append({"verified": False, "message": "debugger not started"})
                continue
            rec = self.mi_sync(f"-break-insert -f {name}", timeout=15.0)
            if rec.get("class") == "done":
                bkpt = (rec.get("results") or {}).get("bkpt") or {}
                if not isinstance(bkpt, dict):
                    bkpt = {}
                bp_id = str(bkpt.get("number", "")).strip()
                if bp_id:
                    self._func_breakpoints.append(bp_id)
                body: Dict[str, Any] = {"verified": bool(bp_id) and bkpt.get("pending") is None}
                if bp_id:
                    body["id"] = _int(bp_id, 0)
                    err = self._apply_breakpoint_options(bp_id, bp)
                    if err:
                        body["verified"] = False
                        body["message"] = err
                    self._bp_meta[bp_id] = {"source": "", "line": 0}
                    self._bp_verified[bp_id] = 1 if body["verified"] else 0
                out.append(body)
            else:
                out.append({"verified": False, "message": (rec.get("results") or {}).get("msg", "failed")})
        self.send_response(req, True, {"breakpoints": out})

    def req_configurationDone(self, req: Dict[str, Any]) -> None:
        self._configured = True
        self._exception_filters = self._requested_exception_filters()
        if self._mode == "launch":
            self._do_launch()
        elif self._mode == "attach":
            self._do_attach()
        self.send_response(req, True)

    def _do_launch(self) -> None:
        args = self._launch_args or {}
        program = args.get("program")
        if not isinstance(program, str) or not program.strip():
            self.send_event("output", {"category": "stderr", "output": "launch failed: missing 'program'\n"})
            self.send_event("terminated", {})
            return
        cwd = args.get("cwd") or args.get("workingDirectory") or ""
        argv = _as_str_list(args.get("args"))
        stop_on_entry_raw = args.get("stopOnEntry", False)
        if isinstance(stop_on_entry_raw, str):
            stop_on_entry = stop_on_entry_raw.strip().lower() in ("1", "true", "yes", "on")
        else:
            stop_on_entry = bool(stop_on_entry_raw)
        setup = args.get("setupCommands") or []
        env_pairs = _as_env_pairs(args.get("env"))

        if isinstance(cwd, str) and cwd.strip():
            self.mi_sync(f"-environment-cd {_mi_quote(cwd)}")

        self.mi_sync(f"-file-exec-and-symbols {_mi_quote(program)}")

        # Apply environment for the inferior before run.
        for name, value in env_pairs:
            # Use console command; it handles quoting in a predictable way for gdb.
            self.mi_sync(f"-interpreter-exec console {_mi_quote(f'set environment {name}={value}')}")

        # setup commands (list of {text/description} or plain strings)
        if isinstance(setup, list):
            for sc in setup:
                if isinstance(sc, dict):
                    text = sc.get("text")
                else:
                    text = str(sc)
                if isinstance(text, str) and text.strip():
                    self.mi_sync(f"-interpreter-exec console {_mi_quote(text)}")

        self._apply_exception_filters()

        # re-apply breakpoints (in case setBreakpoints happened before gdb ready / or to be safe)
        self._reapply_breakpoints()
        # pending breakpoints can resolve once symbols are loaded
        self._notify_breakpoint_updates()

        if argv:
            arg_str = " ".join(_mi_quote_plain(a) for a in argv)
            self.mi_sync(f"-exec-arguments {arg_str}")

        if stop_on_entry:
            # insert temp breakpoint at main and run
            self.mi_sync("-break-insert -t main")
        self.mi("-exec-run")

    def _do_attach(self) -> None:
        args = self._attach_args or {}
        pid = args.get("processId") if args.get("processId") is not None else args.get("pid")
        self._apply_exception_filters()
        self._reapply_breakpoints()
        if pid is None or str(pid).strip() == "":
            # Should have been rejected at request time; keep defensive.
            self.send_event("output", {"category": "stderr", "output": "attach failed: missing processId/pid\n"})
            self.send_event("terminated", {})
            return
        try:
            pid_int = int(pid)
        except Exception:
            self.send_event("output", {"category": "stderr", "output": f"attach failed: invalid processId/pid: {pid!r}\n"})
            self.send_event("terminated", {})
            return
        if pid_int <= 0:
            self.send_event("output", {"category": "stderr", "output": f"attach failed: processId/pid must be > 0: {pid_int}\n"})
            self.send_event("terminated", {})
            return
        self.mi(f"-target-attach {pid_int}")

    def _reapply_breakpoints(self) -> None:
        """Insert breakpoints requested before gdb existed (ids are per-session)."""
        for source, bps in self._pending_bps.items():
            if self._breakpoints.get(source):
                continue  # already inserted
            if not isinstance(bps, list):
                continue
            new_ids: List[str] = []
            for bp in bps:
                if not isinstance(bp, dict):
                    continue
                if not _int(bp.get("line"), 0) or not source:
                    continue
                _, bp_id = self._insert_line_breakpoint(source, bp)
                if bp_id:
                    new_ids.append(bp_id)
            if new_ids:
                self._breakpoints[source] = new_ids

    def req_threads(self, req: Dict[str, Any]) -> None:
        rec = self.mi_sync("-thread-info")
        threads: List[Dict[str, Any]] = []
        if rec.get("class") == "done":
            for t in (rec.get("results") or {}).get("threads") or []:
                if not isinstance(t, dict):
                    continue
                tid = _int(t.get("id"), 0)
                name = t.get("name") or t.get("target-id") or f"Thread {tid}"
                threads.append({"id": tid, "name": name})
        self.send_response(req, True, {"threads": threads})

    def req_stackTrace(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        thread_id = _int(args.get("threadId"), 1)
        levels = _int(args.get("levels"), 0)
        start = _int(args.get("startFrame"), 0)
        # select thread first (best effort), but never re-select the current host thread on a
        # CUDA stop: that would drop the device focus.
        self._ensure_thread(thread_id)
        if levels > 0:
            cmd = f"-stack-list-frames {start} {start + levels - 1}"
        else:
            cmd = "-stack-list-frames"
        rec = self.mi_sync(cmd)
        frames: List[Dict[str, Any]] = []
        if rec.get("class") == "done":
            stack = (rec.get("results") or {}).get("stack") or []
            for entry in stack:
                # entry is like {"frame": {...}} or directly dict depending on parsing
                frame = entry.get("frame") if isinstance(entry, dict) and "frame" in entry else entry
                if not isinstance(frame, dict):
                    continue
                level = _int(frame.get("level"), len(frames))
                name = frame.get("func") or frame.get("addr") or "?"
                src: Dict[str, Any] = {}
                fullname = frame.get("fullname") or frame.get("file")
                if fullname:
                    src["path"] = fullname
                    src["name"] = os.path.basename(fullname)
                line = _int(frame.get("line"), 0)
                frames.append({
                    "id": (thread_id << 16) | (level & 0xFFFF),
                    "name": name,
                    "source": src if src else None,
                    "line": line if line > 0 else 0,
                    "column": 0,
                })
        # normalize missing source
        for f in frames:
            if f.get("source") is None:
                f.pop("source", None)
        self.send_response(req, True, {"stackFrames": frames, "totalFrames": len(frames)})

    # -- variables handle table --
    def _alloc_handle(self, desc: Dict[str, Any]) -> int:
        if self._next_handle >= 0x7FFFFFF0:
            self._next_handle = 1
        ref = self._next_handle
        self._next_handle += 1
        desc.setdefault("children", {})
        self._handles[ref] = desc
        return ref

    def _frame_handle(self, thread_id: int, level: int) -> int:
        for ref, desc in list(self._handles.items()):
            if desc.get("kind") == "frame" and desc.get("thread") == thread_id and desc.get("level") == level:
                return ref
        return self._alloc_handle({"kind": "frame", "thread": thread_id, "level": level, "varobj": None})

    def _register_handle(self, thread_id: int, level: int) -> int:
        for ref, desc in list(self._handles.items()):
            if desc.get("kind") == "registers" and desc.get("thread") == thread_id and desc.get("level") == level:
                return ref
        return self._alloc_handle({"kind": "registers", "thread": thread_id, "level": level})

    def _varobj_handle(self, name: str) -> int:
        ref = self._varobj_refs.get(name)
        if ref is not None and ref in self._handles:
            return ref
        ref = self._alloc_handle({"kind": "varobj", "name": name})
        self._varobj_refs[name] = ref
        return ref

    def _expr_handle(self, expr: str, thread_id: int, level: int) -> int:
        for ref, desc in list(self._handles.items()):
            if desc.get("kind") == "expr" and desc.get("expr") == expr \
                    and desc.get("thread") == thread_id and desc.get("level") == level:
                return ref
        return self._alloc_handle({
            "kind": "expr", "expr": expr, "thread": thread_id, "level": level, "varobj": None,
        })

    def _ensure_expr_varobj(self, desc: Dict[str, Any]) -> Optional[Dict[str, Any]]:
        """Create the MI var object backing an `expr` handle (once).

        Returns the `-var-create` result dict when it was just created, else None.
        """
        if not self.proc:
            return None
        if isinstance(desc.get("varobj"), str) and desc.get("varobj"):
            return None
        expr = str(desc.get("expr") or "")
        if not expr:
            return None
        self._select_frame(desc)
        rec = self.mi_sync(f"-var-create - @ {_mi_quote(expr)}", timeout=15.0)
        if rec.get("class") != "done":
            return None
        res = rec.get("results") or {}
        name = str(res.get("name") or "")
        if not name:
            return None
        desc["varobj"] = name
        self._track_varobj(name)
        return res

    def _track_varobj(self, name: str) -> None:
        if name and name not in self._live_varobjs:
            self._live_varobjs.append(name)

    def _release_varobjs(self, delete: bool = True) -> None:
        """Drop every varobj and handle: MI var objects go stale when the target resumes."""
        names = list(self._live_varobjs)
        self._live_varobjs = []
        self._handles.clear()
        self._varobj_refs.clear()
        if delete and self.proc:
            for name in names:
                try:
                    self.mi(f"-var-delete {name}")
                except Exception:
                    pass

    @staticmethod
    def _has_children(numchild: int, type_str: str) -> bool:
        if numchild > 0:
            return True
        t = _strip_type_qualifiers(type_str)
        if not t:
            return False
        if t.endswith("*") or t.endswith("&"):
            return True
        if t.startswith(("struct ", "class ", "union ", "enum ", "std::")):
            return True
        if "[" in t and "]" in t:
            return True
        return _is_user_defined_type(t)

    def _ensure_thread(self, thread_id: int) -> None:
        """Select [thread_id] only when it is not already current.

        cuda-gdb keeps the CUDA focus in the absence of a host thread selection; sending
        `-thread-select <current host thread>` moves the view to the libcuda frames and hides the
        device locals. On a CUDA stop `*stopped` reports `thread-id="1"`, so a naive select breaks
        the stack/variables/evaluate right after the first breakpoint hit.
        """
        if not thread_id or thread_id == self._current_thread_id:
            return
        rec = self.mi_sync(f"-thread-select {thread_id}")
        new_id = _int((rec.get("results") or {}).get("new-thread-id"), 0)
        self._current_thread_id = new_id or thread_id

    def _select_frame(self, desc: Dict[str, Any]) -> None:
        thread_id = _int(desc.get("thread"), 0)
        level = _int(desc.get("level"), 0)
        self._ensure_thread(thread_id)
        self.mi_sync(f"-stack-select-frame {level}")

    def _list_children(self, varobj: str, desc: Dict[str, Any], start: int = 0,
                       count: int = 0, depth: int = 0) -> List[Dict[str, Any]]:
        if not self.proc or not varobj:
            return []
        cmd = f"-var-list-children --all-values {varobj}"
        if count > 0:
            cmd += f" {start} {start + count - 1}"
        rec = self.mi_sync(cmd, timeout=15.0)
        if rec.get("class") != "done":
            # varobj is stale (target resumed or frame gone); do not crash the loop.
            return []
        children = (rec.get("results") or {}).get("children") or []
        raw: List[Dict[str, Any]] = []
        for child in children:
            if isinstance(child, dict) and isinstance(child.get("child"), dict):
                child = child["child"]
            if not isinstance(child, dict):
                continue
            cname = str(child.get("name") or "")
            raw.append({
                "name": str(child.get("exp") or cname or "?"),
                "cname": cname,
                "type": str(child.get("type") or ""),
                "numchild": _int(child.get("numchild"), 0),
                "value": child.get("value"),
            })
        if depth == 0 and len(raw) == 1:
            # gdb inserts a synthetic access-specifier node for C++ aggregates; flatten it so a
            # struct/pointer expands straight to its fields (cuda-gdb prints `public` with no type).
            if raw[0]["name"] in _ACCESS_SPECIFIERS and raw[0]["numchild"] > 0 and raw[0]["cname"]:
                return self._list_children(raw[0]["cname"], desc, start, count, depth + 1)
        out: List[Dict[str, Any]] = []
        for child in raw:
            cname = child["cname"]
            type_str = child["type"]
            numchild = child["numchild"]
            has_children = self._has_children(numchild, type_str)
            value = child["value"]
            if value is None or (value == "" and has_children):
                value = "{...}" if has_children else (type_str or "<unavailable>")
            child_ref = self._varobj_handle(cname) if (has_children and cname) else 0
            if has_children and cname:
                self._track_varobj(cname)
            if cname:
                desc.setdefault("children", {})[child["name"]] = cname
            entry: Dict[str, Any] = {
                "name": child["name"],
                "value": str(value),
                "type": type_str,
                "variablesReference": child_ref,
            }
            if has_children and numchild > 0:
                entry["namedVariables"] = numchild
            out.append(entry)
        return out

    def _frame_variables(self, desc: Dict[str, Any], start: int, count: int) -> List[Dict[str, Any]]:
        if not self.proc:
            return []
        self._select_frame(desc)
        rec = self.mi_sync("-stack-list-variables --simple-values", timeout=15.0)
        if rec.get("class") != "done":
            return []
        thread_id = _int(desc.get("thread"), 0)
        level = _int(desc.get("level"), 0)
        out: List[Dict[str, Any]] = []
        for v in (rec.get("results") or {}).get("variables") or []:
            if not isinstance(v, dict):
                continue
            name = str(v.get("name") or "?")
            type_str = str(v.get("type") or "")
            value = v.get("value")
            child_ref = 0
            if self._has_children(0, type_str):
                child_ref = self._expr_handle(name, thread_id, level)
                if value is None:
                    child_desc = self._handles.get(child_ref)
                    created = self._ensure_expr_varobj(child_desc) if child_desc else None
                    if created is not None and created.get("value") is not None:
                        value = created.get("value")
            if value is None:
                value = type_str or "<unavailable>"
            out.append({
                "name": name,
                "value": str(value),
                "type": type_str,
                "variablesReference": child_ref,
            })
        if count > 0:
            return out[start:start + count]
        return out[start:]

    def _expr_variables(self, desc: Dict[str, Any], start: int, count: int) -> List[Dict[str, Any]]:
        if not self.proc:
            return []
        self._ensure_expr_varobj(desc)
        varobj = desc.get("varobj")
        if not isinstance(varobj, str) or not varobj:
            return []
        return self._list_children(varobj, desc, start, count)

    def _register_variables(self, desc: Dict[str, Any]) -> List[Dict[str, Any]]:
        if not self.proc:
            return []
        self._select_frame(desc)
        rec = self.mi_sync("-data-list-register-values x")
        variables: List[Dict[str, Any]] = []
        if rec.get("class") == "done":
            for r in (rec.get("results") or {}).get("register-values") or []:
                if not isinstance(r, dict):
                    continue
                variables.append({
                    "name": f"r{r.get('number', '?')}",
                    "value": str(r.get("value", "")),
                    "variablesReference": 0,
                })
        return variables

    def req_scopes(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        frame_id = _int(args.get("frameId"), 0)
        # encode frame_id back: (thread<<16)|level
        thread_id = frame_id >> 16
        level = frame_id & 0xFFFF
        scopes = [
            {"name": "Locals", "variablesReference": self._frame_handle(thread_id, level), "expensive": False},
            {"name": "Registers", "variablesReference": self._register_handle(thread_id, level), "expensive": True},
        ]
        self.send_response(req, True, {"scopes": scopes})

    def req_variables(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        ref = _int(args.get("variablesReference"), 0)
        start = max(_int(args.get("start"), 0), 0)
        count = max(_int(args.get("count"), 0), 0)
        variables: List[Dict[str, Any]] = []
        desc = self._handles.get(ref)
        if desc is not None:
            kind = desc.get("kind")
            if kind == "frame":
                variables = self._frame_variables(desc, start, count)
            elif kind == "expr":
                variables = self._expr_variables(desc, start, count)
            elif kind == "varobj":
                variables = self._list_children(str(desc.get("name") or ""), desc, start, count)
            elif kind == "registers":
                variables = self._register_variables(desc)
        self.send_response(req, True, {"variables": variables})

    def req_setVariable(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        ref = _int(args.get("variablesReference"), 0)
        name = args.get("name")
        if not isinstance(name, str) or not name:
            self.send_response(req, False, message="setVariable requires 'name'")
            return
        raw_value = args.get("value")
        if isinstance(raw_value, str):
            value = raw_value
        elif raw_value is None:
            self.send_response(req, False, message="setVariable requires 'value'")
            return
        else:
            value = json.dumps(raw_value)
        desc = self._handles.get(ref)
        if desc is None:
            self.send_response(req, False, message=f"unknown variablesReference: {ref}")
            return
        target = (desc.get("children") or {}).get(name)
        if not target and name in self._varobj_refs:
            target = name
        if not target:
            self.send_response(req, False, message=f"unknown variable: {name}")
            return
        rec = self.mi_sync(f"-var-assign {target} {_mi_quote(value)}", timeout=15.0)
        if rec.get("class") != "done":
            msg = (rec.get("results") or {}).get("msg", "assignment failed")
            self.send_response(req, False, message=str(msg))
            return
        res = rec.get("results") or {}
        body: Dict[str, Any] = {"value": str(res.get("value", value))}
        if "type" in res:
            body["type"] = str(res.get("type"))
        existing = self._varobj_refs.get(target, 0)
        if existing:
            body["variablesReference"] = existing
        self.send_response(req, True, body)

    def req_continue(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        tid = _int(args.get("threadId"), 0)
        cmd = f"-exec-continue --thread {tid}" if tid else "-exec-continue"
        self.mi(cmd)
        self.send_response(req, True, {"allThreadsContinued": tid == 0})

    def req_next(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        tid = _int(args.get("threadId"), 0)
        cmd = f"-exec-next --thread {tid}" if tid else "-exec-next"
        self.mi(cmd)
        self.send_response(req, True)

    def req_stepIn(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        tid = _int(args.get("threadId"), 0)
        cmd = f"-exec-step --thread {tid}" if tid else "-exec-step"
        self.mi(cmd)
        self.send_response(req, True)

    def req_stepOut(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        tid = _int(args.get("threadId"), 0)
        cmd = f"-exec-finish --thread {tid}" if tid else "-exec-finish"
        self.mi(cmd)
        self.send_response(req, True)

    def req_pause(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        tid = _int(args.get("threadId"), 0)
        cmd = f"-exec-interrupt --thread {tid}" if tid else "-exec-interrupt"
        self.mi(cmd)
        self.send_response(req, True)

    def req_evaluate(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        raw_expr = args.get("expression", "")
        if not isinstance(raw_expr, str) or not raw_expr.strip():
            self.send_response(req, False, message="evaluate requires 'expression'")
            return
        expr = raw_expr
        frame_id = args.get("frameId")
        if frame_id is not None:
            fid = _int(frame_id, 0)
            thread_id = fid >> 16
            level = fid & 0xFFFF
            self._ensure_thread(thread_id)
            self.mi_sync(f"-stack-select-frame {level}")
        if self.proc:
            # var objects give us `type` and let the client expand structs/pointers
            rec = self.mi_sync(f"-var-create - @ {_mi_quote(expr)}", timeout=15.0)
            if rec.get("class") == "done":
                res = rec.get("results") or {}
                name = str(res.get("name") or "")
                type_str = str(res.get("type") or "")
                value = res.get("value", "")
                numchild = _int(res.get("numchild"), 0)
                body: Dict[str, Any] = {
                    "result": str(value),
                    "type": type_str,
                    "variablesReference": 0,
                }
                if self._has_children(numchild, type_str) and name:
                    body["variablesReference"] = self._varobj_handle(name)
                    self._track_varobj(name)
                elif name:
                    self.mi(f"-var-delete {name}")
                self.send_response(req, True, body)
                return
        rec = self.mi_sync(f"-data-evaluate-expression {_mi_quote(expr)}")
        if rec.get("class") == "done":
            value = (rec.get("results") or {}).get("value", "")
            self.send_response(req, True, {"result": str(value), "variablesReference": 0})
        else:
            msg = (rec.get("results") or {}).get("msg", "evaluate failed")
            self.send_response(req, False, message=str(msg))

    def req_disconnect(self, req: Dict[str, Any]) -> None:
        self._release_varobjs()
        self._terminate_gdb()
        self.send_response(req, True)

    def req_terminate(self, req: Dict[str, Any]) -> None:
        self._release_varobjs()
        self._terminate_gdb()
        self.send_response(req, True)

    # -- exception breakpoints --
    def _requested_exception_filters(self) -> List[str]:
        if self._exception_filters:
            return list(self._exception_filters)
        extra = _normalize_filters(self._launch_args.get("exceptionFilters"))
        extra += _normalize_filters(self._attach_args.get("exceptionFilters"))
        return _dedupe(extra)

    def _apply_exception_filters(self) -> None:
        if not self.proc:
            return
        filters = self._exception_filters
        is_cuda = "cuda" in os.path.basename(self.cuda_gdb).lower()
        if is_cuda:
            api_mode = "stop" if ("cuda" in filters or "cuda-api" in filters or "cuda-memory" in filters) else "ignore"
            self._console(f"set cuda api_failures {api_mode}")
            self._console("set cuda memcheck on" if "cuda-memory" in filters else "set cuda memcheck off")
        if "host-signals" in filters:
            self._console(f"handle {' '.join(_HOST_FATAL_SIGNALS)} stop print")
        for cp in self._catchpoints:
            self.mi(f"-catch-delete {cp}")
        self._catchpoints = []
        if "cpp-throw" in filters:
            rec = self.mi_sync("-catch-throw")
            wpt = (rec.get("results") or {}).get("wpt") or (rec.get("results") or {}).get("bkpt") or {}
            if isinstance(wpt, dict) and wpt.get("number"):
                self._catchpoints.append(str(wpt.get("number")))

    def _console(self, command: str) -> Dict[str, Any]:
        return self.mi_sync(f"-interpreter-exec console {_mi_quote(command)}")

    def req_setExceptionBreakpoints(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        values = _normalize_filters(args.get("filters"))
        options = args.get("filterOptions")
        if isinstance(options, list):
            for opt in options:
                if isinstance(opt, dict):
                    values += _normalize_filters([opt.get("filterId")])
        self._exception_filters = _dedupe(values)
        self._apply_exception_filters()
        self.send_response(req, True, {"breakpoints": [{"verified": True} for _ in self._exception_filters]})

    def req_exceptionInfo(self, req: Dict[str, Any]) -> None:
        exc = self._last_exception
        if not exc:
            self.send_response(req, False, message="no exception stop recorded")
            return
        body: Dict[str, Any] = {
            "exceptionId": exc.get("exceptionId", "exception"),
            "description": exc.get("description", ""),
            "breakMode": exc.get("breakMode", "always"),
        }
        description = exc.get("description")
        if description:
            body["details"] = {"message": description}
        self.send_response(req, True, body)

    # -- memory / disassembly --
    def _eval_address(self, expr: str, offset: int = 0) -> Optional[int]:
        if not self.proc or not isinstance(expr, str) or not expr.strip():
            return None
        rec = self.mi_sync(f"-data-evaluate-expression {_mi_quote(f'(unsigned long)({expr})')}", timeout=10.0)
        if rec.get("class") != "done":
            return None
        raw = str((rec.get("results") or {}).get("value") or "").strip()
        m = re.match(r"0[xX][0-9a-fA-F]+|\d+", raw)
        if not m:
            return None
        try:
            return int(m.group(0), 0) + offset
        except ValueError:
            return None

    def req_readMemory(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        offset = _int(args.get("offset"), 0)
        count = _int(args.get("count"), 0)
        if count <= 0:
            count = 32
        count = min(count, 65536)
        ref = args.get("memoryReference")
        addr: Optional[int] = _numeric_address(ref, offset)
        if addr is None and isinstance(ref, str) and ref.strip():
            addr = self._eval_address(ref, offset)
        if addr is None:
            self.send_response(req, False, message="readMemory requires a numeric or resolvable 'memoryReference'")
            return
        if addr < 0:
            self.send_response(req, False, message=f"readMemory address is negative: {addr}")
            return
        if not self.proc:
            self.send_response(req, False, message="debugger not started")
            return
        rec = self.mi_sync(f"-data-read-memory-bytes {_hex(addr)} {count}", timeout=15.0)
        if rec.get("class") != "done":
            msg = (rec.get("results") or {}).get("msg", "readMemory failed")
            self.send_response(req, False, message=str(msg))
            return
        data = bytearray()
        begin: Optional[str] = None
        for entry in (rec.get("results") or {}).get("memory") or []:
            if not isinstance(entry, dict):
                continue
            if begin is None and entry.get("begin"):
                begin = str(entry.get("begin"))
            contents = entry.get("contents")
            if not isinstance(contents, str):
                continue
            hexstr = re.sub(r"[^0-9a-fA-F]", "", contents)
            if len(hexstr) % 2:
                hexstr = hexstr[:-1]
            if not hexstr:
                continue
            try:
                data.extend(bytes.fromhex(hexstr))
            except ValueError:
                continue
        payload = bytes(data[:count])
        body: Dict[str, Any] = {
            "address": begin or _hex(addr),
            "data": base64.b64encode(payload).decode("ascii"),
        }
        if len(payload) < count:
            body["unreadableBytes"] = count - len(payload)
        self.send_response(req, True, body)

    def req_disassemble(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        instr_offset = max(_int(args.get("instructionOffset"), 0), 0)
        instr_count = _int(args.get("instructionCount"), 0)
        if instr_count <= 0:
            instr_count = 20
        instr_count = min(instr_count, 1000)
        resolve = bool(args.get("resolveSymbols"))
        offset = _int(args.get("offset"), 0)
        ref = args.get("memoryReference")
        if ref is None or (isinstance(ref, str) and not ref.strip()):
            ref = "$pc"
        base: Optional[int] = _numeric_address(ref, 0)
        if base is None and isinstance(ref, str):
            base = self._eval_address(ref)
        if base is None:
            self.send_response(req, False, message=f"cannot resolve disassembly address: {ref!r}")
            return
        if not self.proc:
            self.send_response(req, False, message="debugger not started")
            return
        start = max(base + offset, 0)
        # Request a generous window; instruction sizes vary (x86 vs SASS 16-byte).
        window = (instr_offset + instr_count + 8) * 16
        mode = 1 if resolve else 2
        rec = self.mi_sync(
            f"-data-disassemble -s {_hex(start)} -e {_hex(start + window)} -- {mode}",
            timeout=20.0,
        )
        if rec.get("class") != "done" and mode == 1:
            rec = self.mi_sync(
                f"-data-disassemble -s {_hex(start)} -e {_hex(start + window)} -- 2",
                timeout=20.0,
            )
        if rec.get("class") != "done":
            msg = (rec.get("results") or {}).get("msg", "disassemble failed")
            self.send_response(req, False, message=str(msg))
            return
        instructions = self._parse_disassembly(rec)
        sliced = instructions[instr_offset:instr_offset + instr_count]
        self.send_response(req, True, {"instructions": sliced})

    def _parse_disassembly(self, rec: Dict[str, Any]) -> List[Dict[str, Any]]:
        rows = (rec.get("results") or {}).get("asm_insns") or []
        out: List[Dict[str, Any]] = []
        if not isinstance(rows, list):
            return out
        for row in rows:
            if not isinstance(row, dict):
                continue
            block = row.get("src_and_asm_line")
            if isinstance(block, dict):
                src_file = block.get("file")
                src_line = _int(block.get("line"), 0)
                asm = block.get("line_asm_insn") or []
                if not isinstance(asm, list):
                    continue
                for ins in asm:
                    if isinstance(ins, dict):
                        entry = _disasm_entry(ins, str(src_file) if src_file else "", src_line)
                        if entry:
                            out.append(entry)
            else:
                entry = _disasm_entry(row, "", 0)
                if entry:
                    out.append(entry)
        return out

    def _terminate_gdb(self) -> None:
        if not self.proc:
            return
        try:
            self.mi("-gdb-exit")
        except Exception:
            pass
        try:
            self.proc.terminate()
        except Exception:
            pass

    def loop(self) -> None:
        while True:
            msg = self.dap.read()
            if msg is None:
                break
            if msg.get("type") == "request":
                self.handle(msg)
                if _ends_session(msg):
                    break
        # stdin closed or the client asked to disconnect
        self._terminate_gdb()


def _ends_session(msg: Dict[str, Any]) -> bool:
    """True when a DAP request closes the adapter session (gdb already stopped)."""
    return msg.get("type") == "request" and msg.get("command") == "disconnect"


def _mi_quote(s: str) -> str:
    # MI string argument: "..." with escaping
    esc = s.replace('\\', '\\\\').replace('"', '\\"').replace('\n', '\\n')
    return f'"{esc}"'


def _mi_quote_plain(s: str) -> str:
    # for -exec-arguments we pass space-separated tokens; quote if needed
    if not s:
        return '""'
    if any(c in s for c in ' \t\n"\'\\'):
        return _mi_quote(s)
    return s


def _mi_escape_path(path: str) -> str:
    # for -break-insert file:line spec, escape spaces/backslashes and line separators
    p = (path.replace('\\', '\\\\')
             .replace('\r', '\\r')
             .replace('\n', '\\n')
             .replace(' ', '\\ ')
             .replace('"', '\\"'))
    return p


def _opt_str(value: Any) -> Optional[str]:
    if not isinstance(value, str):
        return None
    value = value.strip()
    return value or None


def _single_line(value: str) -> str:
    # MI commands are line oriented: collapse newlines without touching inner spacing.
    return value.replace("\r", " ").replace("\n", " ").strip()


def _gdb_printf_literal(text: str) -> str:
    literal = text.replace("\\", "\\\\")
    literal = literal.replace("\r", "\\r").replace("\n", "\\n").replace("\t", "\\t")
    return literal.replace("%", "%%").replace('"', '\\"')


def _log_breakpoint_commands(message: str) -> List[str]:
    """Translate a DAP logMessage into gdb breakpoint commands.

    `{expr}` placeholders are printed with gdb's `output` command (works for any type);
    literals go through `printf` with escaping. The point never stops the target.
    """
    parts = re.split(r"\{([^{}]*)\}", message)
    commands: List[str] = ["silent"]
    for idx, part in enumerate(parts):
        if idx % 2 == 0:
            if part:
                commands.append('printf "' + _gdb_printf_literal(part) + '"')
        else:
            expr = _single_line(part)
            if expr:
                commands.append("output (" + expr + ")")
            else:
                commands.append('printf "{}"')
    commands.append('printf "\\n"')
    commands.append("continue")
    return commands


def _hex(value: int) -> str:
    return hex(int(value))


def _numeric_address(ref: Any, offset: int = 0) -> Optional[int]:
    if isinstance(ref, bool):
        return None
    if isinstance(ref, int):
        return ref + offset
    if isinstance(ref, float):
        return int(ref) + offset
    if not isinstance(ref, str):
        return None
    text = ref.strip()
    if not text:
        return None
    try:
        return int(text, 0) + offset
    except ValueError:
        pass
    if re.fullmatch(r"[0-9]+", text):
        return int(text) + offset
    return None


def _normalize_filters(values: Any) -> List[str]:
    if values is None:
        return []
    if isinstance(values, str):
        items: List[Any] = re.split(r"[\s,]+", values)
    elif isinstance(values, (list, tuple)):
        items = list(values)
    else:
        return []
    known = {f["filter"] for f in EXCEPTION_FILTERS}
    out: List[str] = []
    for item in items:
        if not isinstance(item, str):
            continue
        key = item.strip().lower()
        if not key:
            continue
        if key in known:
            out.append(key)
        elif key in _FILTER_ALIASES:
            out.append(_FILTER_ALIASES[key])
    return out


def _dedupe(values: List[str]) -> List[str]:
    seen = set()
    out: List[str] = []
    for value in values:
        if value not in seen:
            seen.add(value)
            out.append(value)
    return out


_CUDA_ADDRESS_SPACE_RE = re.compile(r"@[A-Za-z_][A-Za-z0-9_]*")
_CV_QUALIFIER_RE = re.compile(r"\b(?:const|volatile|restrict|__restrict__)\b")
_WHITESPACE_RE = re.compile(r"\s+")
_USER_DEFINED_TYPE_RE = re.compile(r"[A-Z][A-Za-z0-9_]*(?:<.*>)?(?: \*)?$")


def _strip_type_qualifiers(type_str: str) -> str:
    """Drop cuda-gdb address spaces and C/C++ cv-qualifiers before the shape checks."""
    without_address_spaces = _CUDA_ADDRESS_SPACE_RE.sub(" ", type_str or "")
    without_cv = _CV_QUALIFIER_RE.sub(" ", without_address_spaces)
    return _WHITESPACE_RE.sub(" ", without_cv).strip()


def _is_user_defined_type(normalized: str) -> bool:
    """True for a bare, capitalised type name such as `Point` (structs lose the `struct` keyword)."""
    return bool(_USER_DEFINED_TYPE_RE.match(normalized))


def _disasm_entry(ins: Dict[str, Any], src_file: str, src_line: int) -> Optional[Dict[str, Any]]:
    address = ins.get("address")
    inst = ins.get("inst")
    if address is None or inst is None:
        return None
    entry: Dict[str, Any] = {"address": str(address), "instruction": str(inst).strip()}
    symbol = ins.get("func-name")
    if isinstance(symbol, str) and symbol:
        entry["symbol"] = symbol
    if src_file:
        entry["location"] = {
            "name": os.path.basename(src_file),
            "path": src_file,
            "line": src_line if src_line > 0 else 1,
        }
    return entry


def _self_test() -> int:
    """Stdlib-only checks for the pure helpers; no cuda-gdb or target required."""
    failures: List[str] = []

    def check(cond: bool, what: str) -> None:
        if cond:
            print(f"ok   {what}")
        else:
            print(f"FAIL {what}")
            failures.append(what)

    commands = _log_breakpoint_commands("hit i={i} p={pp->x} 100%")
    check(commands[0] == "silent" and commands[-1] == "continue", "log point: silent ... continue")
    check("output (i)" in commands and "output (pp->x)" in commands, "log point: expressions use output")
    check('printf "hit i="' in commands and 'printf " p="' in commands, "log point: literals escaped")
    check('printf " 100%%"' in commands, "log point: percent escaped")
    check(_log_breakpoint_commands("plain") == ["silent", 'printf "plain"', 'printf "\\n"', "continue"],
          "log point: literal-only message")

    check(_normalize_filters(["ALL", "memcheck", "bogus"]) == ["cuda", "cuda-memory"], "filter aliases")
    check(_dedupe(_normalize_filters("cuda, host-signals host-signals")) == ["cuda", "host-signals"],
          "filter string form")
    check(_dedupe(["a", "b", "a"]) == ["a", "b"], "filter dedupe")

    check(_ends_session({"type": "request", "command": "disconnect"}),
          "session: disconnect ends the loop")
    check(not _ends_session({"type": "request", "command": "threads"}),
          "session: other requests keep the loop")
    check(not _ends_session({"type": "event", "event": "disconnect"}),
          "session: events never end the loop")

    class BrokenStdout:
        def write(self, _data: Any) -> int:
            raise BrokenPipeError()

        def flush(self) -> None:
            raise BrokenPipeError()

    closed_dap = DapIO(None, BrokenStdout())
    try:
        closed_dap.send({"seq": 1, "type": "response"})
        swallowed = True
    except BrokenPipeError:
        swallowed = False
    check(swallowed, "dap: BrokenPipeError on a closed stdout is swallowed")

    check(_numeric_address("0x10", 4) == 20, "address: hex + offset")
    check(_numeric_address("42", 0) == 42, "address: decimal string")
    check(_numeric_address(7, 3) == 10, "address: int + offset")
    check(_numeric_address("&x", 0) is None, "address: symbol is not numeric")
    check(_hex(255) == "0xff", "address: hex formatting")

    adapter = CudaGdbDapAdapter("cuda-gdb", [])
    frame = adapter._frame_handle(3, 0)
    check(frame > 0 and adapter._frame_handle(3, 0) == frame, "handles: frame handle is stable")
    check(adapter._frame_handle(4, 0) != frame, "handles: distinct frames get distinct handles")
    var = adapter._varobj_handle("var1")
    check(var != frame and adapter._varobj_handle("var1") == var, "handles: varobj handle is stable")
    reg = adapter._register_handle(3, 0)
    check(len({frame, var, reg}) == 3, "handles: unique references")
    expr = adapter._expr_handle("p", 3, 0)
    check(adapter._handles[expr]["expr"] == "p" and adapter._handles[expr]["kind"] == "expr",
          "handles: expr handle round-trips its descriptor")
    adapter._release_varobjs(delete=False)
    check(not adapter._handles and not adapter._varobj_refs, "handles: released on resume")
    check(adapter._alloc_handle({"kind": "frame"}) > 0, "handles: allocator survives release")

    # A client may send setBreakpoints before launch/attach. Those requests must survive the
    # launch request (they used to live in the launch arguments and were overwritten by it).
    class _RecordingDap:
        def __init__(self) -> None:
            self.messages: List[Dict[str, Any]] = []

        def send(self, msg: Dict[str, Any]) -> None:
            self.messages.append(msg)

    early = CudaGdbDapAdapter("cuda-gdb", [])
    early.dap = _RecordingDap()
    early.req_setBreakpoints({
        "seq": 1, "type": "request", "command": "setBreakpoints",
        "arguments": {"source": {"path": "/tmp/pre_launch.cu"}, "breakpoints": [{"line": 7}]},
    })
    check(early._pending_bps.get("/tmp/pre_launch.cu") == [{"line": 7}],
          "breakpoints: request before gdb is kept")
    inserted: List[str] = []
    early._insert_line_breakpoint = lambda source, bp: (inserted.append(source)
                                                       or ({"verified": True}, "1"))
    early._reapply_breakpoints()
    check(inserted == ["/tmp/pre_launch.cu"], "breakpoints: replayed once gdb exists")
    early._reapply_breakpoints()
    check(inserted == ["/tmp/pre_launch.cu"], "breakpoints: replay does not duplicate")

    sent: List[str] = []
    adapter._current_thread_id = 4
    adapter.mi_sync = lambda cmd, timeout=10.0: (sent.append(cmd) or {"class": "done",
                                                                   "results": {"new-thread-id": "7"}})
    adapter._ensure_thread(4)
    check(not sent, "threads: current thread is not re-selected")
    adapter._ensure_thread(7)
    check(sent == ["-thread-select 7"] and adapter._current_thread_id == 7,
          "threads: a real thread change is sent")
    adapter._ensure_thread(7)
    check(sent == ["-thread-select 7"], "threads: repeated selection is skipped")

    adapter._exception_filters = ["cuda"]
    exc = adapter._classify_exception(
        "signal-received", {"signal-name": "CUDA_EXCEPTION_12_OUT_OF_RANGE_ADDRESS"}
    )
    check(bool(exc) and exc["exceptionId"] == "CUDA_EXCEPTION_12_OUT_OF_RANGE_ADDRESS"
          and "out of range address" in exc["description"], "exception: CUDA signal mapping")
    adapter._exception_filters = ["host-signals"]
    exc = adapter._classify_exception(
        "signal-received", {"signal-name": "SIGSEGV", "signal-meaning": "Segmentation fault"}
    )
    check(bool(exc) and exc["exceptionId"] == "SIGSEGV" and "SIGSEGV" in exc["description"],
          "exception: host signal mapping")
    adapter._exception_filters = ["cuda-memory"]
    exc = adapter._classify_exception(
        "signal-received",
        {"signal-name": "CUDA_EXCEPTION_14", "signal-meaning": "Warp Illegal Address"}
    )
    check(bool(exc) and exc["exceptionId"] == "CUDA_EXCEPTION_14"
          and "warp illegal address" in exc["description"], "exception: real CUDA signal form")
    adapter._exception_filters = []
    check(adapter._classify_exception("signal-received", {"signal-name": "SIGSEGV"}) is None,
          "exception: host signals ignored without filter")
    adapter._cuda_exception_text = "CUDA Exception: Warp Out-of-range Address"
    exc = adapter._classify_exception("signal-received", {})
    check(bool(exc) and "Warp Out-of-range Address" in exc["description"], "exception: console text mapping")
    check(adapter._cuda_exception_text is None, "exception: console text consumed once")

    check(adapter._has_children(0, "struct Point") and adapter._has_children(0, "int *"),
          "variables: aggregates/pointers expand")
    check(not adapter._has_children(0, "int") and not adapter._has_children(0, ""),
          "variables: scalars do not expand")
    check(_strip_type_qualifiers("@generic Point * @local") == "Point *",
          "variables: CUDA address spaces stripped")
    check(_strip_type_qualifiers("@register int") == "int", "variables: register space stripped")
    check(_strip_type_qualifiers("const Point") == "Point", "variables: cv qualifiers stripped")
    check(adapter._has_children(0, "@local Point") and adapter._has_children(0, "@generic Point * @parameter"),
          "variables: qualified device types expand")
    check(not adapter._has_children(0, "@register int"),
          "variables: qualified scalars stay scalars")
    check(adapter._has_children(0, "const Point") and not adapter._has_children(0, "const int"),
          "variables: cv-qualified aggregates expand, scalars do not")
    check(_is_user_defined_type("Point") and not _is_user_defined_type("size_t"),
          "variables: user-defined type heuristic")

    rec = {"type": "result", "class": "done", "results": {"asm_insns": [
        {"address": "0x1000", "func-name": "main", "inst": "mov r1, r2"},
        {"src_and_asm_line": {"line": "4", "file": "/tmp/a.c",
                              "line_asm_insn": [{"address": "0x1004", "inst": "nop"}]}},
    ]}}
    parsed = adapter._parse_disassembly(rec)
    check(len(parsed) == 2 and parsed[0]["instruction"] == "mov r1, r2", "disassembly: asm-only rows")
    check(parsed[1]["location"]["path"] == "/tmp/a.c" and parsed[1]["location"]["line"] == 4,
          "disassembly: mixed source rows")

    if failures:
        print(f"FAILED {len(failures)} check(s)")
        return 1
    print("self-test: all checks passed")
    return 0


def main(argv: Optional[List[str]] = None) -> int:
    ap = argparse.ArgumentParser(description="cuda-gdb MI->DAP adapter")
    ap.add_argument("--cuda-gdb", default=os.environ.get("CUDA_GDB", "cuda-gdb"), help="Path to cuda-gdb executable")
    ap.add_argument("--gdb-arg", action="append", default=[], help="Extra argument passed to cuda-gdb (repeatable)")
    ap.add_argument("--self-test", action="store_true", help="Run built-in helper checks and exit")
    args = ap.parse_args(argv)

    if args.self_test:
        return _self_test()

    adapter = CudaGdbDapAdapter(cuda_gdb=args.cuda_gdb, extra_gdb_args=list(args.gdb_arg or []))
    try:
        adapter.loop()
    except KeyboardInterrupt:
        pass
    except Exception as e:
        _log(f"adapter fatal: {e}")
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
