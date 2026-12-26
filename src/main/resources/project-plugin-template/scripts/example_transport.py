#!/usr/bin/env python3
"""Example transport-report command for a gpu-dev project plugin.

Standard library only. Reads the selected log file in bounded chunks, writes one
schema-1 transport report JSON document to --out, and exits 0. The report is
deliberately minimal: it parses no requests and emits a warning saying so.
"""

import json
import os
import sys

USAGE = "usage: example_transport.py --log FILE --out FILE"

MAX_LINES = 100000
MAX_BYTES = 8 * 1024 * 1024
MAX_LINE_BYTES = 64 * 1024


def scan_bounded(log_path):
    """Counts log lines without loading the whole file into memory."""
    lines_scanned = 0
    bytes_read = 0
    truncated = False
    with open(log_path, "rb") as handle:
        while lines_scanned < MAX_LINES and bytes_read < MAX_BYTES:
            chunk = handle.readline(MAX_LINE_BYTES)
            if not chunk:
                break
            bytes_read += len(chunk)
            lines_scanned += 1
        if lines_scanned >= MAX_LINES or bytes_read >= MAX_BYTES:
            truncated = bool(handle.read(1))
    return lines_scanned, bytes_read, truncated


def load_transport_meta():
    """Reads the optional `transport` block from ../data/transport.json, if present."""
    path = os.path.join(
        os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
        "data",
        "transport.json",
    )
    try:
        with open(path, "r", encoding="utf-8-sig") as handle:
            document = json.load(handle)
    except (OSError, ValueError):
        return None
    meta = document.get("transport") if isinstance(document, dict) else None
    if not isinstance(meta, dict):
        return None
    result = {}
    for key in ("kind", "source", "destination"):
        value = meta.get(key)
        if isinstance(value, str) and value.strip():
            result[key] = value.strip()
    return result or None


def parse_args(argv):
    log_path = None
    out_path = None
    index = 0
    while index < len(argv):
        arg = argv[index]
        if arg in ("--log", "--out"):
            if index + 1 >= len(argv):
                sys.stderr.write("example_transport.py: %s requires a value\n" % arg)
                sys.stderr.write(USAGE + "\n")
                return None
            value = argv[index + 1]
            if arg == "--log":
                log_path = value
            else:
                out_path = value
            index += 2
            continue
        sys.stderr.write("example_transport.py: unknown argument: %s\n" % arg)
        sys.stderr.write(USAGE + "\n")
        return None
    if not log_path or not out_path:
        sys.stderr.write("example_transport.py: --log and --out are required\n")
        sys.stderr.write(USAGE + "\n")
        return None
    return log_path, out_path


def main(argv):
    parsed = parse_args(argv)
    if parsed is None:
        return 2
    log_path, out_path = parsed
    if not os.path.exists(log_path):
        sys.stderr.write("example_transport.py: log file does not exist: %s\n" % log_path)
        return 2
    if not os.path.isfile(log_path):
        sys.stderr.write("example_transport.py: log path is not a regular file: %s\n" % log_path)
        return 2
    try:
        lines_scanned, _bytes_read, truncated = scan_bounded(log_path)
    except OSError as failure:
        sys.stderr.write("example_transport.py: cannot read log file: %s\n" % failure)
        return 2

    warnings = [
        "Example template report: this is an example, no transport log lines matched; "
        "replace scripts/example_transport.py with a parser for your project log."
    ]
    if truncated:
        warnings.append(
            "Stopped scanning the log after %d lines or %d bytes; the report is incomplete."
            % (MAX_LINES, MAX_BYTES)
        )

    report = {
        "schema": 1,
        "source": log_path,
        "requests": [],
        "counters": {
            "lines_scanned": lines_scanned,
            "lines_matched": 0,
            "lines_unmatched": lines_scanned,
            "requests": 0,
            "patterns": {},
        },
        "phases": [],
        "evidence": {
            "timestamp": "none",
            "patterns": {},
        },
        "warnings": warnings,
    }

    meta = load_transport_meta()
    if meta:
        report["transport"] = meta

    try:
        with open(out_path, "w", encoding="utf-8") as handle:
            json.dump(report, handle, indent=2)
            handle.write("\n")
    except OSError as failure:
        sys.stderr.write("example_transport.py: cannot write output file: %s\n" % failure)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
