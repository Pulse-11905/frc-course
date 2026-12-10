#!/usr/bin/env bash
# Time dilation for the grader on a Linux CI runner (grader README, "Time dilation"):
#   1. fetches the pinned libfaketime build (Ubuntu 24.04's libfaketime 0.9.10-2.1 .deb, checked
#      against its sha256 from Launchpad) and unpacks it next to this script: no apt, no sudo, the
#      same binary on any runner image (ubuntu-latest moved to 26.04, which ships an unvalidated
#      0.9.10+2024-06 snapshot that also wraps sem_clockwait itself),
#   2. builds the clockwait shim (build/cwshim.so),
#   3. checks the pair on a 1 s sleep at the requested rate.
# GradeMain finds build/cwshim.so and build/libfaketime.so.1 by itself (COURSE_TIMEWARP_PRELOAD
# overrides). Usage: tools/timewarp/setup.sh <rate>   (rate 1: nothing to do)
# Exits non-zero if anything is off: the workflow step fails before a single scenario runs.
set -euo pipefail
RATE="${1:-1}"
HERE="$(cd "$(dirname "$0")" && pwd)"
B="$HERE/build"
DEB=libfaketime_0.9.10-2.1_amd64.deb
SHA256=25fc8987f1f700c58603f68edd93ac03a1b7dea35da1e84509f29f444d5b11e9   # Launchpad binaryFileUrls
URLS=("https://launchpad.net/ubuntu/+archive/primary/+files/$DEB"
      "http://archive.ubuntu.com/ubuntu/pool/universe/libf/libfaketime/$DEB")

if [ -z "$RATE" ] || [ "$RATE" = "1" ]; then
  echo "[timewarp] rate 1: real time, nothing to set up"
  exit 0
fi
if [ "$(uname -s)" != "Linux" ] || [ "$(uname -m)" != "x86_64" ]; then
  echo "[timewarp] needs Linux x86_64 (this is $(uname -s) $(uname -m))" >&2
  exit 1
fi
mkdir -p "$B"

if [ ! -f "$B/libfaketime.so.1" ]; then
  ok=
  for u in "${URLS[@]}"; do
    if curl -fsSL --retry 3 -o "$B/$DEB" "$u" && echo "$SHA256  $B/$DEB" | sha256sum -c --quiet -; then
      ok=1
      break
    fi
    echo "[timewarp] $u: download failed or wrong sha256" >&2
  done
  [ -n "$ok" ] || { echo "[timewarp] couldn't fetch $DEB" >&2; exit 1; }
  rm -rf "$B/deb"
  dpkg-deb -x "$B/$DEB" "$B/deb"
  cp "$B/deb/usr/lib/x86_64-linux-gnu/faketime/libfaketime.so.1" "$B/libfaketime.so.1"
fi

gcc -O2 -Wall -shared -fPIC -o "$B/cwshim.so" "$HERE/cwshim.c" -ldl
PRELOAD="$B/cwshim.so:$B/libfaketime.so.1"

# a 1 s sleep (dilated time) must take 1/rate s of real time, and still read as 1 s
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
try:
    fake = float(out.stdout.strip())
except ValueError:
    fake = float("nan")
print(f"[timewarp] x{rate:g}: a 1 s sleep took {real:.3f} s real, {fake:.3f} s as the program saw it")
if not (0.95 <= fake <= 1.2) or real > 1.0 / rate + 0.5:
    sys.exit("[timewarp] the preload doesn't dilate time as asked: " + out.stderr[-500:])
EOF
echo "[timewarp] libfaketime 0.9.10-2.1 (Ubuntu 24.04 build) + shim ready: LD_PRELOAD=$PRELOAD"
