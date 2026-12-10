"""Render the course robot's spec into its docs page, in English and Hebrew.

The numbers come from robot-spec.yml (the same file the world and the template read), and go
between these two markers in docs/en/robot.md and docs/he/robot.md:

    <!-- robot-spec:start -->
    <!-- robot-spec:end -->

Everything outside the markers is hand-written prose and is left alone.

    python tools/render_robot_spec.py            # rewrite both pages
    python tools/render_robot_spec.py --check    # exit 1 if a page is out of date
    python tools/render_robot_spec.py --spec world/build/robot-spec.json   # JSON works too

Friction, damping and other "true" world values are left out on purpose: chapters 1.5, 1.7 and
3.3 have students measure them.
"""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

import yaml

COURSE = Path(__file__).resolve().parent.parent
DEFAULT_SPEC = COURSE / "robot-spec.yml"
PAGES = {"en": COURSE / "docs" / "en" / "robot.md", "he": COURSE / "docs" / "he" / "robot.md"}
START = "<!-- robot-spec:start -->"
END = "<!-- robot-spec:end -->"

# Every human word the tables use, per language. Code names, units and numbers stay in English.
T = {
    "en": {
        "generated": "Generated from `robot-spec.yml` by `tools/render_robot_spec.py`. Change the "
        "numbers there, not here.",
        "motors": "Motors",
        "motors_intro": "Every motor on the robot is a {model} on a TalonFX. Its numbers at 12 V:",
        "free_speed": "Free speed",
        "stall_torque": "Stall torque",
        "stall_current": "Stall current",
        "free_current": "Free current",
        "can": "CAN IDs",
        "can_intro": "Everything is on the `{bus}` bus. Every ID is unique across the whole robot, not "
        "just per device type, because Phoenix's simulator has one bus.",
        "id": "ID",
        "device": "Device",
        "part": "Part",
        "notes": "Notes",
        "ratios": "Gear ratios",
        "ratios_intro": "Rotor rotations per mechanism rotation.",
        "ratio": "Ratio",
        "robot": "Robot",
        "mass": "Mass",
        "bumpers": "Bumpers (length × width)",
        "drivetrain": "Drivetrain",
        "dt_type": "Type",
        "module": "Module",
        "drive": "Drive",
        "steer": "Steer",
        "position": "Position (x, y)",
        "wheel_radius": "Wheel radius (nominal; 3.3 measures the real one)",
        "max_speed": "Top speed",
        "coupling": "Coupling ratio",
        "arm": "Intake arm",
        "arm_intro": "Angles are measured from horizontal, pointing out of the robot; positive is up.",
        "length": "Length, pivot to roller",
        "com": "Center of mass from the pivot",
        "hard_stops": "Hard stops",
        "deployed": "Deployed",
        "stowed": "Stowed",
        "magnet_offset": "CANcoder magnet offset",
        "cancoder_ratio": "CANcoder to arm",
        "elevator": "Elevator",
        "elevator_intro": "Two motors: the follower turns the opposite way to the leader. There is no "
        "absolute sensor, so the elevator must home against its bottom stop.",
        "drum_radius": "Drum radius",
        "carriage_mass": "Carriage mass (includes the shooter)",
        "travel": "Travel (hard stops)",
        "soft_limits": "Soft limits",
        "indexer": "Indexer",
        "piece_distance": "Piece present when the CANrange reads closer than",
        "shooter": "Shooter",
        "shooter_intro": "A flywheel on two motors (the follower opposed), at a fixed angle, riding "
        "on the elevator.",
        "flywheel_moi": "Flywheel moment of inertia",
        "exit_angle": "Exit angle",
        "shooter_wheel_radius": "Wheel radius",
        "spec": "Spec",
        "value": "Value",
        "conflict": "The built-in conflict",
        "conflict_text": "The elevator may not go below **{h}** unless the arm is deployed. The arm "
        "counts as deployed below **{a}**. The low shot sits below that height, so it needs the "
        "arm deployed.",
        "shot": "Shot",
        "elevator_height": "Elevator height",
        "flywheel_speed": "Flywheel speed",
        "low": "Low",
        "high": "High",
        "sensors": "Sensors, LEDs and cameras",
        "camera": "Camera",
        "coprocessor": "Coprocessor: {c}.",
        "cam_pos": "Position (x, y, z)",
        "cam_angle": "Pitch, yaw",
        "cam_img": "Image",
        "cam_fov": "Field of view",
        "cam_latency": "Latency",
        "leds": "LEDs: a CANdle (ID {id}) driving {n} LEDs.",
        "field": "The course field",
        "field_intro": "A carpet area with printed AprilTags, a pickup zone and a goal at two "
        "heights. It isn't any season's game, and a team can build it cheaply.",
        "size": "Size (length × width)",
        "pickup": "Pickup zone (x, y; size)",
        "goal": "Goal (x, y)",
        "goal_heights": "Goal heights (low, high)",
        "tags": "AprilTags",
        "tags_value": "8 printed tags, poses in `{f}`",
        "left_out": "Friction, damping and the other values the world uses to be realistic aren't "
        "listed: chapters 1.5, 1.7 and 3.3 have you measure them.",
        # part names
        "p_fl": "Front left", "p_fr": "Front right", "p_bl": "Back left", "p_br": "Back right",
        "p_swerve": "Swerve, {m}",
        "p_gyro": "Drivetrain gyro",
        "p_arm": "Intake arm",
        "p_roller": "Intake roller",
        "p_elev": "Elevator",
        "p_indexer": "Indexer",
        "p_shooter": "Shooter",
        "p_leds": "LEDs",
        "n_drive": "drive motor",
        "n_steer": "steer motor",
        "n_cancoder": "absolute steer angle",
        "n_arm_motor": "arm pivot motor",
        "n_arm_cancoder": "on the arm axle (remote sensor)",
        "n_roller": "roller at the arm's tip",
        "n_leader": "leader",
        "n_follower": "follower, opposed",
        "n_indexer": "indexer motor",
        "n_canrange": "game-piece sensor",
    },
    "he": {
        "generated": "נוצר מ־`robot-spec.yml` על ידי `tools/render_robot_spec.py`. משנים את "
        "המספרים שם, לא כאן.",
        "motors": "מנועים",
        "motors_intro": "כל מנוע ברובוט הוא {model} על TalonFX. הנתונים שלו ב־`12 V`:",
        "free_speed": "מהירות חופשית",
        "stall_torque": "מומנט בתקיעה",
        "stall_current": "זרם בתקיעה",
        "free_current": "זרם חופשי",
        "can": "מזהי CAN",
        "can_intro": "הכול על ה־bus `{bus}`. כל מזהה ייחודי בכל הרובוט, לא רק לכל סוג התקן, כי "
        "לסימולטור של Phoenix יש bus אחד.",
        "id": "מזהה",
        "device": "התקן",
        "part": "חלק",
        "notes": "הערות",
        "ratios": "יחסי תמסורת",
        "ratios_intro": "סיבובי רוטור לכל סיבוב של המנגנון.",
        "ratio": "יחס",
        "robot": "הרובוט",
        "mass": "מסה",
        "bumpers": "באמפרים (אורך × רוחב)",
        "drivetrain": "מערכת ההנעה",
        "dt_type": "סוג",
        "module": "מודול",
        "drive": "נסיעה",
        "steer": "היגוי",
        "position": "מיקום (x, y)",
        "wheel_radius": "רדיוס גלגל (נומינלי; ב־3.3 מודדים את האמיתי)",
        "max_speed": "מהירות מרבית",
        "coupling": "יחס צימוד (coupling)",
        "arm": "זרוע האיסוף",
        "arm_intro": "זוויות נמדדות מהאופק, כשהזרוע מצביעה החוצה מהרובוט; חיובי זה למעלה.",
        "length": "אורך, מהציר עד הרולר",
        "com": "מרכז מסה מהציר",
        "hard_stops": "עצירות קשיחות",
        "deployed": "פתוחה (deployed)",
        "stowed": "מקופלת (stowed)",
        "magnet_offset": "היסט המגנט של ה־CANcoder",
        "cancoder_ratio": "CANcoder לזרוע",
        "elevator": "מעלית",
        "elevator_intro": "שני מנועים: ה־follower מסתובב הפוך מה־leader. אין חיישן מוחלט, אז "
        "המעלית חייבת לעשות homing מול העצירה התחתונה.",
        "drum_radius": "רדיוס התוף",
        "carriage_mass": "מסת העגלה (כולל המשגר)",
        "travel": "טווח תנועה (עצירות קשיחות)",
        "soft_limits": "גבולות רכים",
        "indexer": "Indexer",
        "piece_distance": "יש פריט כשה־CANrange מודד פחות מ־",
        "shooter": "המשגר",
        "shooter_intro": "גלגל תנופה על שני מנועים (ה־follower הפוך), בזווית קבועה, יושב על "
        "המעלית.",
        "flywheel_moi": "מומנט התמד של גלגל התנופה",
        "exit_angle": "זווית יציאה",
        "shooter_wheel_radius": "רדיוס הגלגל",
        "spec": "נתון",
        "value": "ערך",
        "conflict": "הקונפליקט המובנה",
        "conflict_text": "אסור למעלית לרדת מתחת ל־{h} אלא אם הזרוע פתוחה. הזרוע נחשבת פתוחה מתחת "
        "ל־{a}. הזריקה הנמוכה נמצאת מתחת לגובה הזה, אז היא צריכה זרוע פתוחה.",
        "shot": "זריקה",
        "elevator_height": "גובה המעלית",
        "flywheel_speed": "מהירות גלגל התנופה",
        "low": "נמוכה",
        "high": "גבוהה",
        "sensors": "חיישנים, נורות ומצלמות",
        "camera": "מצלמה",
        "coprocessor": "מעבד עזר: {c}.",
        "cam_pos": "מיקום (x, y, z)",
        "cam_angle": "pitch, yaw",
        "cam_img": "תמונה",
        "cam_fov": "שדה ראייה",
        "cam_latency": "השהיה",
        "leds": "נורות: CANdle (מזהה {id}) שמפעיל {n} נורות LED.",
        "field": "מגרש הקורס",
        "field_intro": "שטח שטיח עם AprilTags מודפסים, אזור איסוף ומטרה בשני גבהים. הוא לא "
        "המשחק של אף עונה, וקבוצה יכולה לבנות אותו בזול.",
        "size": "גודל (אורך × רוחב)",
        "pickup": "אזור איסוף (x, y; גודל)",
        "goal": "מטרה (x, y)",
        "goal_heights": "גובהי המטרה (נמוך, גבוה)",
        "tags": "AprilTags",
        "tags_value": "8 תגים מודפסים, המיקומים ב־`{f}`",
        "left_out": "חיכוך, ריסון ושאר הערכים שהעולם משתמש בהם כדי להיות מציאותי לא מופיעים כאן: "
        "בפרקים 1.5, 1.7 ו־3.3 אתם מודדים אותם.",
        "p_fl": "קדמי שמאלי", "p_fr": "קדמי ימני", "p_bl": "אחורי שמאלי", "p_br": "אחורי ימני",
        "p_swerve": "סוורב, {m}",
        "p_gyro": "ג'יירו של מערכת ההנעה",
        "p_arm": "זרוע האיסוף",
        "p_roller": "רולר האיסוף",
        "p_elev": "מעלית",
        "p_indexer": "Indexer",
        "p_shooter": "משגר",
        "p_leds": "נורות",
        "n_drive": "מנוע נסיעה",
        "n_steer": "מנוע היגוי",
        "n_cancoder": "זווית היגוי מוחלטת",
        "n_arm_motor": "מנוע הציר של הזרוע",
        "n_arm_cancoder": "על ציר הזרוע (חיישן מרוחק)",
        "n_roller": "רולר בקצה הזרוע",
        "n_leader": "leader",
        "n_follower": "follower, הפוך",
        "n_indexer": "מנוע ה־indexer",
        "n_canrange": "חיישן פריטי משחק",
    },
}

MODULES = [("frontLeft", "p_fl"), ("frontRight", "p_fr"), ("backLeft", "p_bl"), ("backRight", "p_br")]


def num(x: float, digits: int = 3) -> str:
    """A number without trailing zeros: 6.75, 21.429, 60."""
    text = f"{x:.{digits}f}".rstrip("0").rstrip(".")
    return "0" if text == "-0" else text


class Page:
    def __init__(self, lang: str) -> None:
        self.lang = lang
        self.t = T[lang]
        self.lines: list[str] = []

    def v(self, text: str) -> str:
        """A value: numbers and units read left to right, so Hebrew pages put them in code."""
        return f"`{text}`" if self.lang == "he" else text

    def h2(self, key: str, anchor: str) -> None:
        self.lines += [f"## {self.t[key]} {{#{anchor}}}", ""]

    def para(self, text: str) -> None:
        self.lines += [text, ""]

    def table(self, header: list[str], rows: list[list[str]]) -> None:
        self.lines.append("| " + " | ".join(header) + " |")
        self.lines.append("|" + "---|" * len(header))
        for row in rows:
            self.lines.append("| " + " | ".join(row) + " |")
        self.lines.append("")

    def kv(self, rows: list[tuple[str, str]]) -> None:
        """A two-column table of label → value."""
        self.table([self.t["spec"], self.t["value"]], [[self.t[k] if k in self.t else k, val] for k, val in rows])


def render(spec: dict, lang: str) -> str:
    p = Page(lang)
    t = p.t
    v = p.v
    motor, robot, dt = spec["motor"], spec["robot"], spec["drivetrain"]
    arm, elev, idx, sh = spec["arm"], spec["elevator"], spec["indexer"], spec["shooter"]
    ss, leds, vis, field = spec["superstructure"], spec["leds"], spec["vision"], spec["field"]
    kraken = motor["model"]

    p.para(f"<!-- {t['generated']} -->")

    p.h2("robot", "robot")
    p.kv([
        ("mass", v(f"{num(robot['massKg'])} kg")),
        ("bumpers", v(f"{num(robot['bumperLengthM'])} m × {num(robot['bumperWidthM'])} m")),
    ])

    p.h2("motors", "motors")
    p.para(t["motors_intro"].format(model=kraken))
    p.kv([
        ("free_speed", v(f"{num(motor['freeSpeedRps'])} rps ({num(motor['freeSpeedRps'] * 60)} rpm)")),
        ("stall_torque", v(f"{num(motor['stallTorqueNm'])} N·m")),
        ("stall_current", v(f"{num(motor['stallCurrentA'])} A")),
        ("free_current", v(f"{num(motor['freeCurrentA'])} A")),
    ])

    # CAN IDs, in ID order.
    rows: list[tuple[int, str, str, str]] = []
    for key, part in MODULES:
        m = dt["modules"][key]
        name = t["p_swerve"].format(m=t[part].lower())
        rows += [
            (m["drive"], f"TalonFX ({kraken})", name, t["n_drive"]),
            (m["steer"], f"TalonFX ({kraken})", name, t["n_steer"]),
            (m["cancoder"], "CANcoder", name, t["n_cancoder"]),
        ]
    rows.append((dt["pigeonId"], "Pigeon 2", t["p_gyro"], ""))
    rows += [
        (arm["motorId"], f"TalonFX ({kraken})", t["p_arm"], t["n_arm_motor"]),
        (arm["cancoderId"], "CANcoder", t["p_arm"], t["n_arm_cancoder"]),
        (arm["roller"]["motorId"], f"TalonFX ({kraken})", t["p_roller"], t["n_roller"]),
        (elev["leaderId"], f"TalonFX ({kraken})", t["p_elev"], t["n_leader"]),
        (elev["followerId"], f"TalonFX ({kraken})", t["p_elev"], t["n_follower"]),
        (idx["motorId"], f"TalonFX ({kraken})", t["p_indexer"], t["n_indexer"]),
        (idx["sensor"]["id"], idx["sensor"]["type"], t["p_indexer"], t["n_canrange"]),
        (sh["leaderId"], f"TalonFX ({kraken})", t["p_shooter"], t["n_leader"]),
        (sh["followerId"], f"TalonFX ({kraken})", t["p_shooter"], t["n_follower"]),
        (leds["candleId"], "CANdle", t["p_leds"], ""),
    ]
    ids = [r[0] for r in rows]
    if len(ids) != len(set(ids)):
        sys.exit(f"robot-spec: CAN IDs are not unique: {sorted(ids)}")
    p.h2("can", "can-ids")
    p.para(t["can_intro"].format(bus=spec["canBus"]))
    p.table([t["id"], t["device"], t["part"], t["notes"]],
            [[v(str(i)), d, part, note] for i, d, part, note in sorted(rows)])

    p.h2("ratios", "gear-ratios")
    p.para(t["ratios_intro"])
    p.table([t["part"], t["ratio"]], [
        [t["p_swerve"].format(m=t["drive"].lower()), v(f"{num(dt['driveGearRatio'])} : 1")],
        [t["p_swerve"].format(m=t["steer"].lower()), v(f"{num(dt['steerGearRatio'])} : 1")],
        [t["p_arm"], v(f"{num(arm['gearRatio'])} : 1")],
        [t["p_roller"], v(f"{num(arm['roller']['gearRatio'])} : 1")],
        [t["p_elev"], v(f"{num(elev['gearRatio'])} : 1")],
        [t["p_indexer"], v(f"{num(idx['gearRatio'])} : 1")],
        [t["p_shooter"], v(f"{num(sh['gearRatio'])} : 1")],
    ])

    p.h2("drivetrain", "drivetrain")
    p.kv([
        ("dt_type", dt["type"]),
        ("coupling", v(num(dt["couplingRatio"]))),
        ("wheel_radius", v(f"{num(dt['wheelRadiusM'], 4)} m")),
        ("max_speed", v(f"{num(dt['maxSpeedMps'])} m/s")),
    ])
    p.table([t["module"], t["position"]], [
        [t[part], v(f"({num(dt['modules'][key]['xM'])} m, {num(dt['modules'][key]['yM'])} m)")]
        for key, part in MODULES
    ])

    p.h2("arm", "arm")
    p.para(t["arm_intro"])
    p.kv([
        ("length", v(f"{num(arm['lengthM'])} m")),
        ("mass", v(f"{num(arm['massKg'])} kg")),
        ("com", v(f"{num(arm['centerOfMassM'])} m")),
        ("hard_stops", v(f"{num(arm['hardStopMinDeg'])}° … {num(arm['hardStopMaxDeg'])}°")),
        ("deployed", v(f"{num(arm['deployedDeg'])}°")),
        ("stowed", v(f"{num(arm['stowedDeg'])}°")),
        ("cancoder_ratio", v(f"{num(arm['cancoderToArmRatio'])} : 1")),
        ("magnet_offset", v(f"{num(arm['cancoderMagnetOffsetRot'])} rot")),
    ])

    p.h2("elevator", "elevator")
    p.para(t["elevator_intro"])
    p.kv([
        ("drum_radius", v(f"{num(elev['drumRadiusM'], 4)} m")),
        ("carriage_mass", v(f"{num(elev['carriageMassKg'])} kg")),
        ("travel", v(f"{num(elev['hardStopMinM'])} m … {num(elev['hardStopMaxM'])} m")),
        ("soft_limits", v(f"{num(elev['softLimitMinM'])} m … {num(elev['softLimitMaxM'])} m")),
    ])

    p.h2("indexer", "indexer")
    p.kv([("piece_distance", v(f"{num(idx['sensor']['pieceDistanceM'])} m"))])

    p.h2("shooter", "shooter")
    p.para(t["shooter_intro"])
    p.kv([
        ("flywheel_moi", v(f"{num(sh['flywheelMoiKgM2'], 5)} kg·m²")),
        ("shooter_wheel_radius", v(f"{num(sh['wheelRadiusM'], 4)} m")),
        ("exit_angle", v(f"{num(sh['exitAngleDeg'])}°")),
    ])

    p.h2("conflict", "conflict")
    p.para(t["conflict_text"].format(
        h=f"`{num(ss['elevatorMinHeightWithArmStowedM'])} m`",
        a=f"`{num(ss['armDeployedBelowDeg'])}°`"))
    p.table([t["shot"], t["elevator_height"], t["flywheel_speed"]], [
        [t[name], v(f"{num(ss['shots'][name]['elevatorM'])} m"), v(f"{num(ss['shots'][name]['rpm'])} rpm")]
        for name in ("low", "high")
    ])

    p.h2("sensors", "sensors")
    p.para(t["coprocessor"].format(c=vis["coprocessor"]))
    cams = vis["cameras"]
    p.table([t["camera"], t["cam_pos"], t["cam_angle"], t["cam_img"], t["cam_fov"], t["cam_latency"]], [
        [f"`{c['name']}`",
         v(f"({num(c['xM'])}, {num(c['yM'])}, {num(c['zM'])}) m"),
         v(f"{num(c['pitchDeg'])}°, {num(c['yawDeg'])}°"),
         v(f"{c['widthPx']}×{c['heightPx']} @ {c['fps']} fps"),
         v(f"{num(c['fovDeg'])}°"),
         v(f"{num(c['latencyMs'])} ms")]
        for c in cams.values()
    ])
    p.para(t["leds"].format(id=v(str(leds["candleId"])), n=leds["count"]))

    p.h2("field", "field")
    p.para(t["field_intro"])
    pz, goal = field["pickupZone"], field["goal"]
    p.kv([
        ("size", v(f"{num(field['lengthM'])} m × {num(field['widthM'])} m")),
        ("pickup", v(f"({num(pz['xM'])} m, {num(pz['yM'])} m), {num(pz['widthM'])} m × {num(pz['heightM'])} m")),
        ("goal", v(f"({num(goal['xM'])} m, {num(goal['yM'])} m)")),
        ("goal_heights", v(f"{num(goal['lowHeightM'])} m, {num(goal['highHeightM'])} m")),
        ("tags", t["tags_value"].format(f=field["aprilTags"])),
    ])
    p.para(f"*{t['left_out']}*")

    return "\n".join(p.lines).rstrip() + "\n"


def splice(page: str, block: str, path: Path) -> str:
    if START not in page or END not in page:
        sys.exit(f"{path}: the markers {START} and {END} are missing.")
    head, rest = page.split(START, 1)
    _, tail = rest.split(END, 1)
    return f"{head}{START}\n{block}{END}{tail}"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    parser.add_argument("--spec", type=Path, default=DEFAULT_SPEC, help="robot-spec.yml or .json")
    parser.add_argument("--check", action="store_true", help="exit 1 if a page is out of date")
    args = parser.parse_args()

    spec = yaml.safe_load(args.spec.read_text(encoding="utf-8"))
    stale = []
    for lang, path in PAGES.items():
        old = path.read_text(encoding="utf-8")
        new = splice(old, render(spec, lang), path)
        if new == old:
            continue
        if args.check:
            stale.append(path)
        else:
            path.write_text(new, encoding="utf-8", newline="\n")
            print(f"updated {path.relative_to(COURSE)}")
    if stale:
        for path in stale:
            print(f"{path.relative_to(COURSE)} is out of date: run python tools/render_robot_spec.py")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
