"""Fit an arm's feedforward from a robot log's SysId tests, the way WPILib's SysId tool does.

    python tools/fit_arm_sysid.py <robot.wpilog> [--prefix Arm]

Reads AdvantageKit's ``<prefix>/PositionDegrees``, ``<prefix>/VelocityDegPerSec``,
``<prefix>/AppliedVolts`` (inputs) and ``RealOutputs/<prefix>/SysIdState`` (the test states), keeps
the samples inside the four tests, and fits SysId's discrete arm model by ordinary least squares,

    v[k+1] = a v[k] + b V[k] + c sgn(v[k]) + d cos(theta[k])

then recovers kV = (1 - a) / b, kA = (a - 1) T / (b ln a), kS = -c / b, kG = -d / b (SysId's
FeedforwardAnalysis; T = the median loop period). Prints the gains per degree (as the SysId tool
shows them with Degrees units) and per arm rotation (x 360, the Talon's units for an arm measured
in rotations), and the fit's r^2.

For authors re-deriving the gains a chapter states (1.5's reference, 1.7's sim-config notes)
after the world or the toolchain changed (PORTING.md §4): it stands in for the SysId GUI, which
needs a person. Students use the SysId tool.
"""
from __future__ import annotations

import argparse
import math
import statistics
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "automation"))
from courseauto import wpilog  # noqa: E402


def series(log, name):
    hits = log.find(name)
    if not hits:
        raise SystemExit(f"no {name} in the log")
    return sorted(log.values(hits[0]))


def at(s, t):
    """Last value at or before t (sample-and-hold, like the log's own loop values)."""
    lo, hi = 0, len(s) - 1
    if t < s[0][0]:
        return s[0][1]
    while lo < hi:
        mid = (lo + hi + 1) // 2
        if s[mid][0] <= t:
            lo = mid
        else:
            hi = mid - 1
    return s[lo][1]


def solve(rows, ys):
    """Least squares by the normal equations (4 unknowns): returns x, r²."""
    n = len(rows[0])
    ata = [[sum(r[i] * r[j] for r in rows) for j in range(n)] for i in range(n)]
    aty = [sum(r[i] * y for r, y in zip(rows, ys)) for i in range(n)]
    m = [ata[i] + [aty[i]] for i in range(n)]
    for c in range(n):
        p = max(range(c, n), key=lambda r: abs(m[r][c]))
        m[c], m[p] = m[p], m[c]
        for r in range(n):
            if r != c:
                f = m[r][c] / m[c][c]
                m[r] = [x - f * y for x, y in zip(m[r], m[c])]
    x = [m[i][n] / m[i][i] for i in range(n)]
    mean = sum(ys) / len(ys)
    ss_tot = sum((y - mean) ** 2 for y in ys)
    ss_res = sum((y - sum(a * b for a, b in zip(r, x))) ** 2 for r, y in zip(rows, ys))
    return x, 1 - ss_res / ss_tot if ss_tot else float("nan")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("log")
    ap.add_argument("--prefix", default="Arm")
    a = ap.parse_args(argv)
    log = wpilog.read(a.log)
    pos = series(log, f"{a.prefix}/PositionDegrees")
    vel = series(log, f"{a.prefix}/VelocityDegPerSec")
    volts = series(log, f"{a.prefix}/AppliedVolts")
    state = series(log, f"{a.prefix}/SysIdState")
    loops = [t for t, _ in pos]  # one input sample per robot loop
    period = statistics.median(b - c for b, c in zip(loops[1:], loops[:-1])) / 1e6
    rows, ys, tests = [], [], set()
    for k in range(len(loops) - 1):
        t, t1 = loops[k], loops[k + 1]
        s, s1 = at(state, t), at(state, t1)
        if not s or s == "none" or s != s1:
            continue
        v, v1 = at(vel, t), at(vel, t1)
        if abs(v) < 1e-6:
            continue  # SysId drops samples at rest (sgn undefined)
        tests.add(s)
        rows.append([v, at(volts, t), math.copysign(1.0, v), math.cos(math.radians(at(pos, t)))])
        ys.append(v1)
    if len(rows) < 20:
        raise SystemExit(f"only {len(rows)} usable samples in the SysId tests")
    (al, be, ga, de), r2 = solve(rows, ys)
    kv = (1 - al) / be
    ka = (al - 1) * period / (be * math.log(al)) if 0 < al < 1 else float("nan")
    ks, kg = -ga / be, -de / be
    print(f"{len(rows)} samples in {len(tests)} tests ({', '.join(sorted(tests))}); T = {period * 1000:.1f} ms; r^2 {r2:.5f}")
    if not 0 < al < 1:
        # the arm's electrical-mechanical time constant (kA/kV) is shorter than one loop: the log
        # can't see the acceleration (SysId's GUI then reports a noisy kA too)
        print(f"alpha {al:.4f}: kA isn't identifiable at this loop period")
    print(f"per degree:   kS {ks:.4f} V  kV {kv:.6f} V/(deg/s)  kA {ka:.6f} V/(deg/s^2)  kG {kg:.4f} V")
    print(f"per rotation: kS {ks:.4f} V  kV {kv * 360:.3f} V/(rot/s)  kA {ka * 360:.4f} V/(rot/s^2)  kG {kg:.4f} V")
    return 0


if __name__ == "__main__":
    sys.exit(main())
