#!/usr/bin/env python3
# Copyright (c) 2026 Alex (github.com/lexasub).
# Licensed under the Apache License, Version 2.0. See LICENSE for details.
"""Minimal stdio DAP adapter that drives cuda-gdb via GDB/MI (mi2).

MVP: launch/attach, breakpoints, threads, stack, scopes/variables, step/continue,
pause, evaluate, disconnect/terminate. No CUDA lane/warp UI, no non-MI magic.
"""
from __future__ import annotations

import argparse
import json
import os
import queue
import shlex
import subprocess
import sys
import threading
from typing import Any, Dict, List, Optional, Tuple

DAP_SEP = b"\r\n\r\n"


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
        length = int(headers.get("content-length", "0"))
        if length <= 0:
            return None
        body = b""
        while len(body) < length:
            chunk = self._inp.read(length - len(body))
            if not chunk:
                return None
            body += chunk
        try:
            return json.loads(body.decode("utf-8", errors="replace"))
        except Exception as e:
            _log(f"dap decode error: {e}")
            return None

    def send(self, msg: Dict[str, Any]) -> None:
        body = json.dumps(msg, separators=(",", ":")).encode("utf-8")
        header = f"Content-Length: {len(body)}\r\n\r\n".encode("ascii")
        with self._lock:
            self._out.write(header)
            self._out.write(body)
            self._out.flush()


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
        self._func_breakpoints: List[str] = []
        self._launch_args: Dict[str, Any] = {}
        self._attach_args: Dict[str, Any] = {}
        self._mode: Optional[str] = None  # launch|attach
        self._configured = False
        self._running = False
        self._exit_sent = False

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
            self.send_event("output", {"category": cat, "output": rec.get("text", "")})
        elif rtype == "console":
            self.send_event("output", {"category": "console", "output": rec.get("text", "")})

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
        if cls == "running":
            tid = _int(res.get("thread-id"), 0)
            self._running = True
            body: Dict[str, Any] = {"allThreadsContinued": tid == 0}
            if tid:
                body["threadId"] = tid
            self.send_event("continued", body)
        elif cls == "stopped":
            self._running = False
            reason = res.get("reason", "breakpoint-hit")
            tid = _int(res.get("thread-id"), 1)
            dap_reason = self._map_stop_reason(reason)
            body = {"reason": dap_reason, "threadId": tid, "allThreadsStopped": True}
            if "stopped-threads" in res:
                body["allThreadsStopped"] = res.get("stopped-threads") == "all"
            # breakpoint id hint
            if "bkptno" in res:
                try:
                    body["hitBreakpointIds"] = [int(res["bkptno"])]
                except Exception:
                    pass
            desc = reason.replace("-", " ")
            body["description"] = f"Stopped: {desc}"
            body["text"] = desc
            self.send_event("stopped", body)

    def _map_stop_reason(self, reason: str) -> str:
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
        return m.get(reason, "pause")

    # -- DAP request handlers --
    def handle(self, req: Dict[str, Any]) -> None:
        cmd = req.get("command")
        handler = getattr(self, f"req_{cmd}", None)
        if handler is None:
            self.send_response(req, False, message=f"unsupported command: {cmd}")
            return
        try:
            handler(req)
        except Exception as e:
            _log(f"handler error for {cmd}: {e}")
            self.send_response(req, False, message=str(e))

    def req_initialize(self, req: Dict[str, Any]) -> None:
        # Advertise only capabilities this MVP actually supports.
        caps = {
            "supportsConfigurationDoneRequest": True,
            "supportsFunctionBreakpoints": True,
            "supportsTerminateRequest": True,
            "supportsEvaluateForHovers": True,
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

    def req_setBreakpoints(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        source = (args.get("source") or {}).get("path") or (args.get("source") or {}).get("name") or ""
        bps = args.get("breakpoints") or []
        # remember for later (and apply now if already configured/running context)
        # delete previous for this source
        old = self._breakpoints.get(source, [])
        for bp_id in old:
            self.mi(f"-break-delete {bp_id}")
        new_ids: List[str] = []
        dap_bps: List[Dict[str, Any]] = []
        for bp in bps:
            line = _int(bp.get("line"), 0)
            if not line or not source:
                dap_bps.append({"verified": False, "line": line, "message": "missing source/line"})
                continue
            if self.proc:
                # escape path for MI
                spec = _mi_escape_path(source) + f":{line}"
                rec = self.mi_sync(f"-break-insert -f {spec}")
                if rec.get("class") == "done":
                    bkpt = (rec.get("results") or {}).get("bkpt") or {}
                    bp_id = str(bkpt.get("number", ""))
                    if bp_id:
                        new_ids.append(bp_id)
                    actual_line = _int(bkpt.get("line"), line)
                    verified = bkpt.get("pending") is None
                    dap_bps.append({"id": _int(bp_id, 0), "verified": verified, "line": actual_line, "source": {"path": source}})
                else:
                    msg = (rec.get("results") or {}).get("msg", "insert failed")
                    dap_bps.append({"verified": False, "line": line, "message": msg, "source": {"path": source}})
            else:
                # no gdb yet; store requested, will apply at configurationDone
                dap_bps.append({"verified": False, "line": line, "source": {"path": source}})
        if source:
            self._breakpoints[source] = new_ids
            # stash requested lines for configurationDone replay
            self._launch_args.setdefault("_pending_bps", {})[source] = bps
            self._attach_args.setdefault("_pending_bps", {})[source] = bps
        self.send_response(req, True, {"breakpoints": dap_bps})

    def req_setFunctionBreakpoints(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        bps = args.get("breakpoints") or []
        for bp_id in self._func_breakpoints:
            self.mi(f"-break-delete {bp_id}")
        self._func_breakpoints = []
        out: List[Dict[str, Any]] = []
        for bp in bps:
            name = bp.get("name", "")
            if not name:
                out.append({"verified": False, "message": "missing name"})
                continue
            rec = self.mi_sync(f"-break-insert -f {name}") if self.proc else {"class": "error", "results": {"msg": "gdb not started"}}
            if rec.get("class") == "done":
                bkpt = (rec.get("results") or {}).get("bkpt") or {}
                bp_id = str(bkpt.get("number", ""))
                if bp_id:
                    self._func_breakpoints.append(bp_id)
                out.append({"id": _int(bp_id, 0), "verified": bkpt.get("pending") is None})
            else:
                out.append({"verified": False, "message": (rec.get("results") or {}).get("msg", "failed")})
        self.send_response(req, True, {"breakpoints": out})

    def req_configurationDone(self, req: Dict[str, Any]) -> None:
        self._configured = True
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

        # re-apply breakpoints (in case setBreakpoints happened before gdb ready / or to be safe)
        self._reapply_breakpoints(args)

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
        self._reapply_breakpoints(args)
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

    def _reapply_breakpoints(self, args: Dict[str, Any]) -> None:
        pending = args.get("_pending_bps") or {}
        # only reapply if we have pending and no gdb ids yet (avoid duplicates)
        for source, bps in pending.items():
            if self._breakpoints.get(source):
                continue  # already inserted
            new_ids: List[str] = []
            for bp in bps:
                line = _int(bp.get("line"), 0)
                if not line or not source:
                    continue
                spec = _mi_escape_path(source) + f":{line}"
                rec = self.mi_sync(f"-break-insert -f {spec}")
                if rec.get("class") == "done":
                    bkpt = (rec.get("results") or {}).get("bkpt") or {}
                    bp_id = str(bkpt.get("number", ""))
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
        # select thread first (best effort)
        self.mi_sync(f"-thread-select {thread_id}")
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

    def req_scopes(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        frame_id = _int(args.get("frameId"), 0)
        # encode frame_id back: (thread<<16)|level
        thread_id = frame_id >> 16
        level = frame_id & 0xFFFF
        scopes = [
            {"name": "Locals", "variablesReference": (1 << 20) | (thread_id << 8) | (level & 0xFF), "expensive": False},
            {"name": "Registers", "variablesReference": (2 << 20) | (thread_id << 8) | (level & 0xFF), "expensive": True},
        ]
        self.send_response(req, True, {"scopes": scopes})

    def req_variables(self, req: Dict[str, Any]) -> None:
        args = req.get("arguments") or {}
        ref = _int(args.get("variablesReference"), 0)
        kind = (ref >> 20) & 0xF
        thread_id = (ref >> 8) & 0xFFF
        level = ref & 0xFF
        variables: List[Dict[str, Any]] = []
        if kind == 1:
            # locals
            self.mi_sync(f"-thread-select {thread_id}")
            self.mi_sync(f"-stack-select-frame {level}")
            rec = self.mi_sync("-stack-list-variables --simple-values")
            if rec.get("class") == "done":
                for v in (rec.get("results") or {}).get("variables") or []:
                    if not isinstance(v, dict):
                        continue
                    variables.append({
                        "name": v.get("name", "?"),
                        "value": v.get("value", v.get("type", "<unavailable>")),
                        "type": v.get("type", ""),
                        "variablesReference": 0,
                    })
        elif kind == 2:
            rec = self.mi_sync("-data-list-register-values x")
            if rec.get("class") == "done":
                for r in (rec.get("results") or {}).get("register-values") or []:
                    if not isinstance(r, dict):
                        continue
                    variables.append({
                        "name": f"r{r.get('number', '?')}",
                        "value": r.get("value", ""),
                        "variablesReference": 0,
                    })
        self.send_response(req, True, {"variables": variables})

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
        expr = args.get("expression", "")
        frame_id = args.get("frameId")
        if frame_id is not None:
            fid = _int(frame_id, 0)
            thread_id = fid >> 16
            level = fid & 0xFFFF
            if thread_id:
                self.mi_sync(f"-thread-select {thread_id}")
            self.mi_sync(f"-stack-select-frame {level}")
        rec = self.mi_sync(f"-data-evaluate-expression {_mi_quote(expr)}")
        if rec.get("class") == "done":
            value = (rec.get("results") or {}).get("value", "")
            self.send_response(req, True, {"result": str(value), "variablesReference": 0})
        else:
            msg = (rec.get("results") or {}).get("msg", "evaluate failed")
            self.send_response(req, False, message=msg)

    def req_disconnect(self, req: Dict[str, Any]) -> None:
        self._terminate_gdb()
        self.send_response(req, True)

    def req_terminate(self, req: Dict[str, Any]) -> None:
        self._terminate_gdb()
        self.send_response(req, True)

    def req_setExceptionBreakpoints(self, req: Dict[str, Any]) -> None:
        # MVP: no MI exception-breakpoint mapping; accept to keep clients happy.
        self.send_response(req, True)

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
        # stdin closed
        self._terminate_gdb()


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
    # for -break-insert file:line spec, escape spaces/backslashes
    p = path.replace('\\', '\\\\').replace(' ', '\\ ').replace('"', '\\"')
    return p


def main(argv: Optional[List[str]] = None) -> int:
    ap = argparse.ArgumentParser(description="cuda-gdb MI->DAP adapter (MVP)")
    ap.add_argument("--cuda-gdb", default=os.environ.get("CUDA_GDB", "cuda-gdb"), help="Path to cuda-gdb executable")
    ap.add_argument("--gdb-arg", action="append", default=[], help="Extra argument passed to cuda-gdb (repeatable)")
    args = ap.parse_args(argv)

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
