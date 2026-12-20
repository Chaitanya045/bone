#!/usr/bin/env bash
# Fast (<2s) host-JVM unit test runner for Bone's pure-Java core modules
# (org.chromium.bone.motion, ui formatters, shell reducers, switcher geometry/state, parsers).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JDK_BIN="$ROOT/chromium/src/third_party/jdk/current/bin"
if [ ! -x "$JDK_BIN/javac" ]; then
  JDK_BIN="$(dirname "$(command -v javac)")"
fi

OUT="$(mktemp -d "${TMPDIR:-/tmp}/bone-core-tests.XXXXXX")"
trap 'rm -rf "$OUT"' EXIT

ANNOT_DIR="$ROOT/chromium/src/build/android/java/src/org/chromium/build/annotations"
CORE_SRC="$ROOT/src/android/java/src/org/chromium/bone"
TEST_SRC="$ROOT/src/android/javatests/src/org/chromium/bone"

CORE_FILES=(
  "$ANNOT_DIR/NullMarked.java"
  "$ANNOT_DIR/Nullable.java"
  "$ANNOT_DIR/NullUnmarked.java"
)

# Collect pure-Java core sources (all files under motion/, ui/BoneFormatters.java, shell/, switcher/, qr/ that have no android.* deps)
while IFS= read -r f; do
  if ! grep -qE '^import (android\.|androidx\.|org\.chromium\.(base|chrome|components|content|ui|url)\.)' "$f"; then
    CORE_FILES+=("$f")
  fi
done < <(find "$CORE_SRC" -type f -name '*.java' \( \
  -path '*/motion/*' -o \
  -path '*/shell/*' -o \
  -path '*/switcher/*' -o \
  -path '*/qr/*' -o \
  -name 'BoneFormatters.java' \
\) | sort)

while IFS= read -r f; do
  CORE_FILES+=("$f")
done < <(find "$TEST_SRC" -type f -name '*.java' | sort)

"$JDK_BIN/javac" --release 25 -g -encoding UTF-8 -d "$OUT" "${CORE_FILES[@]}"

# Discover all *Test classes compiled into $OUT
TEST_CLASSES=()
while IFS= read -r cls; do
  rel="${cls#"$OUT/"}"
  rel="${rel%.class}"
  TEST_CLASSES+=("${rel//\//.}")
done < <(find "$OUT" -type f -name '*Test.class' ! -name '*$*' | sort)

if [ "${#TEST_CLASSES[@]}" -eq 0 ]; then
  echo "No *Test classes found." >&2
  exit 1
fi

"$JDK_BIN/java" -cp "$OUT" org.chromium.bone.TestRunner "${TEST_CLASSES[@]}"
