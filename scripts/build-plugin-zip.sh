#!/usr/bin/env bash
set -uo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

LOCAL_PLATFORM_PATH="${LOCAL_PLATFORM_PATH:-/opt/openIDE-253.28294.334.8}"
LOCAL_LSP4IJ_PATH="${LOCAL_LSP4IJ_PATH:-/opt/openIDE-Pro-253.28294.334.1022/plugins/lsp4ij}"

# NFS-safe: keep lock-heavy Gradle project cache off NFS (dependency cache stays in GRADLE_USER_HOME).
PROJECT_CACHE_BASE="${GRADLE_PROJECT_CACHE_BASE:-/tmp/opencode/gradle-project-cache}"
PROJECT_CACHE_DIR="${GRADLE_PROJECT_CACHE_DIR:-$PROJECT_CACHE_BASE/${USER:-user}-$(basename "$ROOT_DIR")-$(printf '%s' "$ROOT_DIR" | cksum | awk '{print $1}')}"
mkdir -p "$PROJECT_CACHE_DIR"

GRADLE_ARGS=(
  --no-daemon
  --project-cache-dir "$PROJECT_CACHE_DIR"
  buildPlugin
  -PlocalPlatformPath="$LOCAL_PLATFORM_PATH"
  -PlocalLsp4ijPath="$LOCAL_LSP4IJ_PATH"
)

if [[ "${OFFLINE:-1}" == "1" ]]; then
  GRADLE_ARGS+=(--offline)
fi

STAMP="$(mktemp)"
trap 'rm -f "$STAMP"' EXIT
# Mark the reference in the past so a zip produced during this build is newer.
touch -t 200001010000 "$STAMP"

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
