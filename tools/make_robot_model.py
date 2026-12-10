"""Generate the course robot's AdvantageScope model (boxes, a few KB) into the template.

    python tools/make_robot_model.py [--out ../template/assets/Robot_CourseBot]

AdvantageScope custom robot: config.json + model.glb (the chassis) + model_<i>.glb (one per
component, posed by the robot's `World/ComponentPoses` log key: 0 = arm, 1 = elevator carriage,
2 = shooter). Built in WPILib coordinates (x forward, y left, z up, meters, origin at the robot's
center on the floor); each component is drawn at its zero pose with `zeroedPosition` = the point
its logged pose moves (the arm's pivot, the carriage at height 0). Sizes come from robot-spec.yml.
"""

from __future__ import annotations

import argparse
import json
import struct
from pathlib import Path

import yaml

COURSE = Path(__file__).resolve().parent.parent

# (center xyz, size xyz, rgba)
Box = tuple[tuple[float, float, float], tuple[float, float, float], tuple[float, float, float, float]]


def glb(boxes: list[Box]) -> bytes:
    """A binary glTF with one mesh: a primitive (own material) per box."""
    pos, nrm, idx = bytearray(), bytearray(), bytearray()
    prims, mats, views, accs = [], [], [], []
    faces = [((1, 0, 0), (0, 1, 2)), ((-1, 0, 0), (0, 1, 2)), ((0, 1, 0), (1, 2, 0)),
             ((0, -1, 0), (1, 2, 0)), ((0, 0, 1), (2, 0, 1)), ((0, 0, -1), (2, 0, 1))]
    for (c, s, rgba) in boxes:
        p_off, n_off, i_off = len(pos), len(nrm), len(idx)
        verts = []
        lo = [c[i] - s[i] / 2 for i in range(3)]
        hi = [c[i] + s[i] / 2 for i in range(3)]
        for normal, (a, b, d) in faces:
            axis = [i for i in range(3) if normal[i] != 0][0]
            fixed = hi[axis] if normal[axis] > 0 else lo[axis]
            quad = []
            for u, v in ((0, 0), (1, 0), (1, 1), (0, 1)):
                pt = [0.0, 0.0, 0.0]
                pt[axis] = fixed
                pt[b] = lo[b] if u == 0 else hi[b]
                pt[d] = lo[d] if v == 0 else hi[d]
                quad.append(pt)
            # wind counter-clockwise when seen from outside
            e1 = [quad[1][i] - quad[0][i] for i in range(3)]
            e2 = [quad[2][i] - quad[0][i] for i in range(3)]
            cross = [e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0]]
            if sum(cross[i] * normal[i] for i in range(3)) < 0:
                quad = [quad[0], quad[3], quad[2], quad[1]]
            base = len(verts)
            verts.extend((q, normal) for q in quad)
            for t in (0, 1, 2, 0, 2, 3):
                idx += struct.pack("<H", base + t)
        for q, n in verts:
            pos += struct.pack("<3f", *q)
            nrm += struct.pack("<3f", *n)
        k = len(accs)
        mn = [min(v[0][i] for v in verts) for i in range(3)]
        mx = [max(v[0][i] for v in verts) for i in range(3)]
        accs += [
            {"bufferView": 0, "byteOffset": p_off, "componentType": 5126, "count": len(verts), "type": "VEC3",
             "min": mn, "max": mx},
            {"bufferView": 1, "byteOffset": n_off, "componentType": 5126, "count": len(verts), "type": "VEC3"},
            {"bufferView": 2, "byteOffset": i_off, "componentType": 5123, "count": 36, "type": "SCALAR"},
        ]
        mats.append({"pbrMetallicRoughness": {"baseColorFactor": list(rgba), "metallicFactor": 0.1,
                                              "roughnessFactor": 0.8}})
        prims.append({"attributes": {"POSITION": k, "NORMAL": k + 1}, "indices": k + 2, "material": len(mats) - 1})
    while len(idx) % 4:
        idx += b"\0"
    blob = bytes(pos) + bytes(nrm) + bytes(idx)
    views = [{"buffer": 0, "byteOffset": 0, "byteLength": len(pos)},
             {"buffer": 0, "byteOffset": len(pos), "byteLength": len(nrm)},
             {"buffer": 0, "byteOffset": len(pos) + len(nrm), "byteLength": len(idx)}]
    # glTF is y-up; rotate the WPILib (z-up) geometry with a root node rotation of -90° about x
    gltf = {"asset": {"version": "2.0", "generator": "course tools/make_robot_model.py"},
            "scene": 0, "scenes": [{"nodes": [0]}],
            "nodes": [{"mesh": 0, "rotation": [-0.7071068, 0, 0, 0.7071068]}],
            "meshes": [{"primitives": prims}], "materials": mats, "accessors": accs, "bufferViews": views,
            "buffers": [{"byteLength": len(blob)}]}
    js = json.dumps(gltf, separators=(",", ":")).encode()
    while len(js) % 4:
        js += b" "
    body = struct.pack("<II", len(js), 0x4E4F534A) + js + struct.pack("<II", len(blob), 0x004E4942) + blob
    return struct.pack("<III", 0x46546C67, 2, 12 + len(body)) + body


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(COURSE.parent / "template" / "assets" / "Robot_CourseBot"))
    out = Path(ap.parse_args().out)
    spec = yaml.safe_load((COURSE / "robot-spec.yml").read_text(encoding="utf-8"))
    L, W = spec["robot"]["bumperLengthM"], spec["robot"]["bumperWidthM"]
    arm = spec["arm"]
    blue, gray, dark = (0.1, 0.25, 0.8, 1), (0.6, 0.6, 0.62, 1), (0.2, 0.2, 0.22, 1)
    orange, green = (0.95, 0.5, 0.1, 1), (0.2, 0.7, 0.3, 1)
    pivot = (0.30, 0.0, 0.25)          # = ArmMechanism.componentPose()
    elev_x = -0.10                     # = ElevatorMechanism.componentPose()
    chassis = [
        ((0, 0, 0.09), (L, W, 0.12), blue),                         # bumpers
        ((0, 0, 0.17), (L - 0.12, W - 0.12, 0.04), gray),           # belly pan / frame
        ((elev_x, 0.20, 0.45), (0.05, 0.05, 0.80), dark),           # elevator towers
        ((elev_x, -0.20, 0.45), (0.05, 0.05, 0.80), dark),
        ((pivot[0], 0.20, 0.21), (0.05, 0.05, 0.10), dark),         # arm pivot blocks
        ((pivot[0], -0.20, 0.21), (0.05, 0.05, 0.10), dark),
    ]
    arm_len = arm["lengthM"]
    arm_model = [  # horizontal (0°), pointing out of the robot from the pivot
        ((pivot[0] + arm_len / 2, 0.17, pivot[2]), (arm_len, 0.03, 0.05), orange),
        ((pivot[0] + arm_len / 2, -0.17, pivot[2]), (arm_len, 0.03, 0.05), orange),
        ((pivot[0] + arm_len, 0, pivot[2]), (0.08, 0.40, 0.08), green),   # roller
    ]
    carriage = [((elev_x, 0, 0.25), (0.10, 0.44, 0.20), gray)]
    shooter = [((elev_x, 0, 0.42), (0.22, 0.36, 0.14), (0.8, 0.1, 0.1, 1))]
    out.mkdir(parents=True, exist_ok=True)
    (out / "model.glb").write_bytes(glb(chassis))
    for i, part in enumerate([arm_model, carriage, shooter]):
        (out / f"model_{i}.glb").write_bytes(glb(part))
    zero = [list(pivot), [elev_x, 0, 0], [elev_x, 0, 0.35]]
    config = {"name": "Course Bot", "isFTC": False, "disableSimplification": True,
              "rotations": [], "position": [0, 0, 0], "cameras": [],
              "components": [{"zeroedRotations": [], "zeroedPosition": z} for z in zero]}
    (out / "config.json").write_text(json.dumps(config, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {out}: model.glb + {len(zero)} components")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
