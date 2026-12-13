"""Static checks on every workflow YAML: it parses, callers match the reusable workflows'
inputs/secrets/permissions, `python -m courseauto...` lines parse with the real CLIs, and
`steps.<id>.outputs.<name>` references point at steps and outputs that exist."""

import argparse
import importlib
import re
import shlex
import unittest
from pathlib import Path
from unittest import mock

import yaml

from helpers import REAL_COURSE, REAL_TEMPLATE

from courseauto import setup_student

COURSE_WF = REAL_COURSE / ".github" / "workflows"
TEMPLATE_WF = REAL_TEMPLATE / ".github" / "workflows"
REUSABLE = {"grade", "robot-run", "notify"}          # run in the student repos: no secrets
RUNNERS = {"grade", "robot-run"}                     # ... and check out the course at .course
SCHEDULED = {"mentor-page", "calibrate", "docs"}
DISPATCH = {"prove", "variance", "fidelity", "course-ops", "deploy-webhook", "add-student"}  # manual / tag / ci_prove.py
LEVEL = {"none": 0, "read": 1, "write": 2}


def load(p: Path) -> dict:
    return yaml.safe_load(p.read_text(encoding="utf-8"))


def on(wf: dict) -> dict:
    return wf.get("on", wf.get(True)) or {}


class _Parsed(Exception):
    pass


def check_cli(module: str, argv: list[str]):
    """Parse argv with the module's real argparse setup, without running anything."""
    mod = importlib.import_module(f"courseauto.{module}")
    orig = argparse.ArgumentParser.parse_args

    def fake(self, args=None, namespace=None):
        ns = orig(self, args, namespace)
        raise _Parsed(ns)

    with mock.patch.object(argparse.ArgumentParser, "parse_args", fake):
        try:
            mod.main(argv)
        except _Parsed as p:
            return p.args[0]
    raise AssertionError(f"{module} {argv}: main() returned without parsing")


class WorkflowTest(unittest.TestCase):
    def setUp(self):
        self.course = {p.stem: load(p) for p in COURSE_WF.glob("*.yml")}
        self.template = {p.stem: load(p) for p in TEMPLATE_WF.glob("*.yml")}

    def test_all_files_parse(self):
        self.assertEqual(set(self.course), REUSABLE | SCHEDULED | DISPATCH)
        self.assertEqual(set(self.template), {"grade", "next-chapter", "robot-run", "hint"})
        for p in [REAL_TEMPLATE / ".github" / "ISSUE_TEMPLATE" / "robot-run.yml", REAL_TEMPLATE / "course.yml",
                  REAL_COURSE / "roster.yml", REAL_COURSE / "chapters" / "order.yml"]:
            self.assertIsInstance(load(p), dict, p)
        form = load(REAL_TEMPLATE / ".github" / "ISSUE_TEMPLATE" / "robot-run.yml")
        self.assertEqual(form["labels"], ["robot-run"])
        labels = [b["attributes"]["label"] for b in form["body"] if b["type"] != "markdown"]
        self.assertEqual(labels, ["Milestone", "Log (zipped)", "Notes"])   # robot_run.parse_form reads these
        for name in REUSABLE:
            self.assertIn("workflow_call", on(self.course[name]), name)

    def test_callers_match_reusables(self):
        for tname, wf in self.template.items():
            perms = wf.get("permissions") or {}
            for job_id, job in wf["jobs"].items():
                m = re.match(r"^COURSE_ORG/COURSE_REPO/\.github/workflows/([\w-]+)\.yml@v1$", job.get("uses", ""))
                self.assertTrue(m, f"{tname}.{job_id} must call a course workflow at @v1")
                target = self.course[m.group(1)]
                call = on(target)["workflow_call"]
                inputs = call.get("inputs") or {}
                given = job.get("with") or {}
                self.assertTrue(set(given) <= set(inputs), (tname, set(given) - set(inputs)))
                for k, spec in inputs.items():
                    if spec.get("required"):
                        self.assertIn(k, given, f"{tname}.{job_id} misses required input {k}")
                self.assertNotIn("secrets", job, f"{tname}.{job_id}: a student repo has no secrets to pass")
                self.assertNotIn("secrets", call, f"{m.group(1)}: a student-side workflow takes no secrets")
                self.assertEqual(given.get("course-repo"), "COURSE_ORG/COURSE_REPO")
                # caller permissions must cover every permission the reusable jobs ask for
                for rjob in target["jobs"].values():
                    for scope, level in (rjob.get("permissions") or {}).items():
                        self.assertGreaterEqual(LEVEL[perms.get(scope, "none")], LEVEL[level],
                                                f"{tname} lacks {scope}: {level} for {m.group(1)}")

    def test_required_check_name(self):
        """The required check is the course App's check run (courseauto.ops), not a job in the
        student repo: the student-side grade job is named so it can't be mistaken for it (the
        ruleset pins the App anyway, see SetupStudentTest)."""
        from courseauto import ops
        self.assertEqual(setup_student.REQUIRED_CHECK, ops.CHECK_NAME)
        caller_job = next(iter(self.template["grade"]["jobs"]))
        reusable_job = self.course["grade"]["jobs"]["grade"]["name"]
        self.assertNotEqual(setup_student.REQUIRED_CHECK, f"{caller_job} / {reusable_job}")

    def test_placeholders_are_filled(self):
        for p in TEMPLATE_WF.glob("*.yml"):
            text = p.read_text(encoding="utf-8")
            self.assertIn("COURSE_ORG/COURSE_REPO", text)
            filled = setup_student.fill_placeholders(text, "pulse-11905", "frc-course")
            self.assertNotIn("COURSE_", filled)
            self.assertIsInstance(yaml.safe_load(filled), dict)
        self.assertEqual(set(setup_student.CALLER_WORKFLOWS),
                         {f".github/workflows/{n}.yml" for n in self.template})

    def test_inputs_and_secrets_references(self):
        for name, wf in self.course.items():
            text = (COURSE_WF / f"{name}.yml").read_text(encoding="utf-8")
            trig = on(wf)
            declared_in = set()
            declared_sec = set()
            if "workflow_call" in trig:
                declared_in |= set((trig["workflow_call"].get("inputs") or {}))
                declared_sec |= set((trig["workflow_call"].get("secrets") or {}))
            if "workflow_dispatch" in (trig or {}) and isinstance(trig["workflow_dispatch"], dict):
                declared_in |= set((trig["workflow_dispatch"].get("inputs") or {}))
            for ref in re.findall(r"inputs\.([\w-]+)", text):
                self.assertIn(ref, declared_in, f"{name}: inputs.{ref} not declared")
            if "workflow_call" in trig:
                for ref in re.findall(r"secrets\.([\w]+)", text):
                    self.assertIn(ref, declared_sec, f"{name}: secrets.{ref} not declared")

    def test_step_outputs_exist(self):
        produced = {
            "prep": self._outputs("grade"),
            "check": self._outputs("robot_run"),
        }
        for name, wf in self.course.items():
            for job in wf["jobs"].values():
                ids = {s.get("id") for s in job.get("steps", []) if s.get("id")}
                text = yaml.safe_dump(job)
                for sid, out in re.findall(r"steps\.([\w-]+)\.outputs\.([\w-]+)", text):
                    self.assertIn(sid, ids, f"{name}: no step id {sid}")
                    if sid in produced:
                        self.assertIn(out, produced[sid], f"{name}: step {sid} never sets {out}")

    @staticmethod
    def _outputs(module: str) -> set[str]:
        src = (REAL_COURSE / "automation" / "courseauto" / f"{module}.py").read_text(encoding="utf-8")
        return set(re.findall(r'set_output\("([\w-]+)"', src))

    def test_cli_lines_parse(self):
        seen = 0
        for p in list(COURSE_WF.glob("*.yml")):
            wf = load(p)
            for job in wf["jobs"].values():
                for step in job.get("steps", []):
                    run = step.get("run") or ""
                    for m in re.finditer(r"python (?:-P )?-m courseauto\.(\w+)((?:[^\n|&;]|\n(?!\s*\n))*)", run):
                        module, rest = m.group(1), m.group(2)
                        rest = re.sub(r"\$\{\{[^}]*\}\}", "X", rest).replace("\\\n", " ")   # bash line continuation
                        rest = re.sub(r"\"\$\{?[\w@\[\]]+\}?[^\"]*\"|\$\{?[\w@\[\]]+\}?", "1", rest)
                        argv = [a for a in shlex.split(rest) if a not in ("\\",)]
                        if module == "mentor_page":
                            argv = [a for a in argv if a not in ("X", "1")] + ["--weekly"]
                        elif module == "setup_student":
                            argv = ["en" if (i > 0 and argv[i - 1] == "--language") else a for i, a in enumerate(argv)]
                            argv = [a for i, a in enumerate(argv)
                                    if a != "1" or (i > 0 and argv[i - 1] in ("--github", "--name"))]
                        check_cli(module, argv)
                        seen += 1
        self.assertGreaterEqual(seen, 10)

    def test_toolchain_versions_in_one_place(self):
        """Every workflow takes the JDK/Python version from the course's .java-version /
        .python-version (the 2027 port changes one file), and the JDK matches the build."""
        jdk = (REAL_COURSE / ".java-version").read_text().strip()
        gradle = (REAL_COURSE / "build.gradle").read_text(encoding="utf-8")
        self.assertRegex(gradle, rf"JavaVersion\.VERSION_{jdk}\b")
        self.assertRegex(gradle, rf"options\.release = {jdk}\b")
        self.assertRegex((REAL_COURSE / ".python-version").read_text().strip(), r"^3\.\d+$")
        for name, wf in self.course.items():
            for job in wf["jobs"].values():
                for s in job.get("steps", []):
                    w = s.get("with") or {}
                    uses = str(s.get("uses"))
                    if "setup-java" in uses or "setup-python" in uses:
                        self.assertNotIn("java-version", w, name)
                        self.assertNotIn("python-version", w, name)
                        key = "java-version-file" if "setup-java" in uses else "python-version-file"
                        prefix = ".course/" if name in REUSABLE else ""
                        self.assertEqual(w.get(key), prefix + key.replace("-version-file", "").join([".", "-version"]),
                                         name)

    def test_pythonpath_points_at_automation(self):
        for name in RUNNERS:
            job = next(iter(self.course[name]["jobs"].values()))
            self.assertEqual(job["env"]["PYTHONPATH"], ".course/automation", name)
            paths = [s.get("with", {}).get("path") for s in job["steps"] if "checkout" in str(s.get("uses", ""))]
            self.assertIn(".course", paths, name)
        for name in ("mentor-page",):
            self.assertEqual(self.course[name]["jobs"]["mentor-page"]["env"]["PYTHONPATH"], "automation")
        # course-ops runs courseauto from the pinned course version, like the student side
        self.assertEqual(self.course["course-ops"]["jobs"]["ops"]["env"]["PYTHONPATH"], ".course/automation")

    def test_author_jobs_cap_themselves(self):
        """Author matrices (prove, variance, calibrate) take their parallelism from an org/repo
        variable, so during class hours the author can leave runners for the students' grade jobs
        and course-ops (the org's 20 concurrent jobs are shared; GitHub Free has no priorities)."""
        import wfrun
        want = {"prove": ("AUTHOR_MAX_PARALLEL", 6), "variance": ("AUTHOR_MAX_PARALLEL", 8),
                "calibrate": ("CALIBRATE_MAX_PARALLEL", 4), "fidelity": ("CALIBRATE_MAX_PARALLEL", 4)}
        seen = set()
        for name, wf in self.course.items():
            for jid, job in wf["jobs"].items():
                strat = job.get("strategy") or {}
                if not strat.get("matrix"):
                    continue
                self.assertIn(name, want, f"{name}:{jid}: a matrix outside the author workflows")
                var, default = want[name]
                expr = str(strat.get("max-parallel"))
                self.assertIn(f"vars.{var}", expr, f"{name}:{jid}")
                for vars_, n in (({}, default), ({var: "2"}, 2)):
                    ev = wfrun.Evaluator({"vars": vars_}, wfrun.base_functions(REAL_COURSE))
                    self.assertEqual(wfrun.deep_interpolate(expr, ev), n, f"{name}:{jid} {vars_}")
                seen.add(name)
        self.assertEqual(seen, set(want))
        # the nightly calibration runs off class hours (UTC; class is in the afternoon in Israel)
        cron = on(self.course["calibrate"])["schedule"][0]["cron"]
        self.assertLess(int(cron.split()[1]), 4, cron)
        # course-ops and the student-side runs never wait for each other or for author runs in a
        # concurrency group: course-ops has its own, a student's grade run is per PR
        self.assertEqual(self.course["course-ops"]["concurrency"]["group"], "course-ops")

    def test_grade_concurrency_and_failure_rules(self):
        job = self.course["grade"]["jobs"]["grade"]
        self.assertTrue(job["concurrency"]["cancel-in-progress"])
        self.assertIn("pull_request.number", job["concurrency"]["group"])
        names = [s.get("name", "") for s in job["steps"]]
        self.assertTrue(any("hidden" in n for n in names))
        upload = next(s for s in job["steps"] if "upload-artifact" in str(s.get("uses")))
        self.assertIn("always()", upload["if"])
        java = next(s for s in job["steps"] if "setup-java" in str(s.get("uses")))
        self.assertEqual(java["with"]["java-version-file"], ".course/.java-version")
        self.assertTrue(any("setup-gradle" in str(s.get("uses")) for s in job["steps"]))
        run = "\n".join(s.get("run", "") for s in job["steps"])
        self.assertIn("-I .course/gradle/course-init.gradle courseGrade", run)


if __name__ == "__main__":
    unittest.main()
