#!/usr/bin/env python3
"""Example command for a gpu-dev project plugin: standard library only.

Contract:
  - Writes exactly one JSON document to stdout on success and exits 0.
  - Writes diagnostics only to stderr, never to stdout.
  - Exits 2 with a usage line on stderr for bad arguments.

The host keeps stdout and stderr as diagnostics for the hello command.
"""

import json
import sys

PROGRAM = "example.py"
USAGE = "usage: example.py [--hello] [-h | --help]"
HELP = """\
%s

Print one JSON document to stdout and exit 0. Diagnostics go to stderr.
With no options, or with --hello, prints the same greeting object.

Options:
  --hello       Print the greeting JSON document (default behavior).
  -h, --help    Show this help text on stdout and exit 0.

Exit status:
  0             A single JSON document was written to stdout.
  2             Bad arguments; the reason and usage were written to stderr.
""" % USAGE


def hello():
    print(json.dumps({"message": "Hello from the example project plugin."}))
    return 0


def usage_error(message):
    sys.stderr.write("%s: %s\n" % (PROGRAM, message))
    sys.stderr.write(USAGE + "\n")
    return 2


def main(argv):
    for arg in argv:
        if arg in ("-h", "--help"):
            sys.stdout.write(HELP)
            return 0
        if arg != "--hello":
            return usage_error("unknown argument: %s" % arg)
    return hello()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
