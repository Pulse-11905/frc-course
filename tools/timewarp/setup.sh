#!/usr/bin/env bash
# Time dilation for the grader on a Linux CI runner (grader README, "Time dilation"):
#   1. installs libfaketime at the pinned version (apt; Ubuntu 24.04's package),
#   2. builds the clockwait shim next to this script (build/cwshim.so),
#   3. checks the pair on a 1 s sleep at the requested rate, and
#   4. prints the LD_PRELOAD value GradeMain will use (it finds both files by itself; set
#      COURSE_TIMEWARP_PRELOAD to override).
# Usage: tools/timewarp/setup.sh <rate>      (rate 1: nothing to do)
# Exit non-zero if anything is off: the workflow step fails before a single scenario runs.
set -euo pipefail
RATE="${1:-1}"
LIBFAKETIME_VERSION="${LIBFAKETIME_VERSION:-0.9.10-2.1}"   # the version the A/B validated
HERE="$(cd "$(dirname "$0")" && pwd)"

if [ "$RATE" = "1" ] || [ -z "$RATE" ]; then
  echo "[timewarp] rate 1: real time, nothing to set up"
  exit 0
fi
if [ "$(uname -s)" != "Linux" ]; then
  echo "[timewarp] not Linux: the grader runs in real time here" >&2
  exit 1
fi

if ! dpkg-query -W -f='${Version}' libfaketime 2>/dev/null | grep -qx "$LIBFAKETIME_VERSION"; then
  sudo apt-get update -q -o Acquire::Retries=3 >/dev/null
  sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -q --no-install-recommends \
    -o Acquire::Retries=3 "libfaketime=$LIBFAKETIME_VERSION"
fi
FT="$(dpkg -L libfaketime | grep -E '/libfaketime\.so\.1$' | head -1)"
[ -n "$FT" ] && [ -f "$FT" ] || { echo "[timewarp] libfaketime.so.1 not found" >&2; exit 1; }

mkdir -p "$HERE/build"
gcc -O2 -Wall -shared -fPIC -o "$HERE/build/cwshim.so" "$HERE/cwshim.c" -ldl
PRELOAD="$HERE/build/cwshim.so:$FT"

# a 1 s sleep (fake time) must take 1/rate s of real time, and report 1 s
python3 - "$PRELOAD" "$RATE" <<'EOF'
import os, subprocess, sys, time
preload, rate = sys.argv[1], float(sys.argv[2])
env = dict(os.environ, LD_PRELOAD=preload, FAKETIME=f"+0 x{sys.argv[2]}", FAKETIME_NO_CACHE="1")
env.pop("FAKETIME_DONT_FAKE_MONOTONIC", None)
t0 = time.monotonic()
out = subprocess.run([sys.executable, "-c",
                      "import time;t=time.monotonic();time.sleep(1);print(time.monotonic()-t)"],
                     env=env, capture_output=True, text=True, timeout=30)
real = time.monotonic() - t0
fake = float(out.stdout.strip() or "nan")
print(f"[timewarp] x{rate:g}: a 1 s sleep took {real:.3f} s real, {fake:.3f} s as the program saw it")
if not (0.95 <= fake <= 1.2) or real > 1.0 / rate + 0.5:
    sys.exit("[timewarp] the preload doesn't dilate time as asked: " + out.stderr[-500:])
EOF
echo "[timewarp] libfaketime $(dpkg-query -W -f='${Version}' libfaketime), shim built; LD_PRELOAD=$PRELOAD"
