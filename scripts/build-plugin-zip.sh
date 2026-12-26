#!/usr/bin/env bash
set -uo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

LOCAL_PLATFORM_PATH="${LOCAL_PLATFORM_PATH:-/opt/openIDE-253.28294.334.8}"
LOCAL_LSP4IJ_PATH="${LOCAL_LSP4IJ_PATH:-/opt/openIDE-Pro-253.28294.334.1022/plugins/lsp4ij}"

GRADLE_ARGS=(
  --no-daemon
  buildPlugin
  -PlocalPlatformPath="$LOCAL_PLATFORM_PATH"
  -PlocalLsp4ijPath="$LOCAL_LSP4IJ_PATH"
)

if [[ "${OFFLINE:-1}" == "1" ]]; then
  GRADLE_ARGS+=(--offline)
fi

STAMP="$(mktemp)"
trap 'rm -f "$STAMP"' EXIT

./gradlew "${GRADLE_ARGS[@]}"
GRADLE_EXIT=$?

ZIP="$(find "$ROOT_DIR/build/distributions" -maxdepth 1 -type f \
  -name 'gpu-dev-accelerator-ultimate-*.zip' -newer "$STAMP" -print 2>/dev/null \
  | sort | tail -1 || true)"

echo
if [[ -n "$ZIP" ]]; then
  echo "ZIP: $ZIP"
  ls -lh "$ZIP"
else
  echo "No zip was produced by this build."
fi

if [[ $GRADLE_EXIT -ne 0 ]]; then
  echo "WARN: gradlew exited with code $GRADLE_EXIT (often NFS .gradle lock release on this machine)." >&2
  if [[ -n "$ZIP" ]]; then
    exit 0
  fi
  exit "$GRADLE_EXIT"
fi
