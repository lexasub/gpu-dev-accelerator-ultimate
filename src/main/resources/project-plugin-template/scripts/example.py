#!/usr/bin/env python3
"""Example command for a gpu-dev project plugin: standard library only.

Prints one JSON object on stdout. Any argument other than --hello exits 2.
"""

import json
import sys

USAGE = "usage: example.py [--hello]"


def hello():
    print(json.dumps({"message": "Hello from the example project plugin."}))
    return 0


def main(argv):
    for arg in argv:
        if arg != "--hello":
            sys.stderr.write("example.py: unknown argument: %s\n" % arg)
            sys.stderr.write(USAGE + "\n")
            return 2
    return hello()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
