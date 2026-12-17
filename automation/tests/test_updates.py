"""courseauto.updates: deliver changed course files to students who already have them."""

import unittest

import yaml

import helpers  # noqa: F401  (sys.path)
from courseauto import materials, setup_student, updates
from courseauto.chapters import Course
from courseauto.gh import git_blob_sha
from fakes import FakeGitHub
from helpers import REAL_COURSE

ORG = "Pulse-test"
TPL = f"{ORG}/robot-template"
COURSE_REPO = f"{ORG}/frc-course"
REPO = f"{ORG}/noa-robot"
MOD = "src/main/java/frc/robot/subsystems/drive/Module.java"
GRADLE = "build.gradle"
WF = ".github/workflows/grade.yml"
PROGRESS = updates.PROGRESS
ROSTER = {"org": ORG, "courseRepo": "frc-course", "templateRepo": "robot-template", "mentor": "mentor-x",
          "students": [{"github": "noa", "name": "Noa"}]}
WF_TEMPLATE = b"uses: COURSE_ORG/COURSE_REPO/.github/workflows/grade.yml@v1\n"
WF_FILLED = setup_student.fill_placeholders(WF_TEMPLATE.decode(), ORG, "frc-course").encode()


def quiet(*_):
    pass


class UpdatesTest(unittest.TestCase):
    def setUp(self):
        self.course = Course(REAL_COURSE)
        self.fake = FakeGitHub()
        self.gh = self.fake.client()
        self.template({MOD: b"module v1", GRADLE: b"gradle v1", WF: WF_TEMPLATE, "course.yml": b"name: TEMPLATE\n"})
        self.student({MOD: b"module v1", GRADLE: b"gradle v1", WF: WF_FILLED,
                      "course.yml": b"name: Noa\nlanguage: en\n"})
        self.adopt()

    # ------------------------------------------------------------ helpers
    def template(self, files):
        self.fake.seed_branch(TPL, "main", files)

    def student(self, files):
        self.fake.seed_branch(REPO, "main", files)

    def change_student(self, path, data):
        files = self.fake.branch_files(REPO, "main")
        files[path] = data
        self.student(files)

    def adopt(self):
        return updates.adopt(self.gh, REPO, self.course, updates.Template(self.gh, TPL), org=ORG,
                             course_repo="frc-course")

    def run_updates(self, **kw):
        return updates.run(self.gh, self.course, ROSTER, course_repo=COURSE_REPO, log=quiet, **kw)[0]

    def on_main(self, path):
        return self.fake.branch_files(REPO, "main").get(path)

    def record(self):
        raw = self.fake.branch_files(REPO, "main")[PROGRESS]
        return yaml.safe_load(raw)["delivered"]

    def open_pr(self, number, files):
        self.fake.pulls_list.setdefault(REPO, []).append(
            {"number": number, "base": {"ref": "main"},
             "head": {"ref": f"ch-{number}", "sha": f"{number:040x}", "repo": {"full_name": REPO}}})
        self.fake.pull_files[(REPO, number)] = [{"filename": f} for f in files]

    # ------------------------------------------------------------ cases
    def test_adopt_records_course_files_only(self):
        rec = self.record()
        self.assertEqual(rec[MOD], git_blob_sha(b"module v1"))
        self.assertEqual(rec[WF], git_blob_sha(WF_FILLED))
        self.assertNotIn("course.yml", rec)
        self.assertEqual(self.adopt(), [])                      # nothing new to record

    def test_untouched_file_is_delivered_with_a_note(self):
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        res = self.run_updates()
        self.assertEqual(res.delivered, [MOD])
        self.assertEqual(res.mentor, [])
        self.assertEqual(self.on_main(MOD), b"module v2")
        self.assertEqual(self.record()[MOD], git_blob_sha(b"module v2"))
        issue = self.fake.issues[REPO][-1]
        self.assertEqual(issue["title"], "Course update")
        self.assertIn(MOD, issue["body"])
        self.assertIn("Swerve steering fix", issue["body"])     # chapters/updates.yml matched the path
        self.assertIn("git pull", issue["body"])

    def test_second_run_changes_nothing(self):
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        self.run_updates()
        head = self.fake.refs[(REPO, "main")]
        issues = len(self.fake.issues[REPO])
        res = self.run_updates()
        self.assertEqual((res.delivered, res.mentor, res.commit), ([], [], None))
        self.assertEqual(self.fake.refs[(REPO, "main")], head)
        self.assertEqual(len(self.fake.issues[REPO]), issues)

    def test_changed_file_goes_to_the_mentor_once(self):
        self.change_student(MOD, b"module v1 + my tuning")
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        res = self.run_updates()
        self.assertEqual(res.delivered, [])
        self.assertEqual(res.mentor, [(MOD, "the student changed it")])
        self.assertEqual(self.on_main(MOD), b"module v1 + my tuning")
        self.assertNotIn(REPO, self.fake.issues)                # the student isn't bothered
        alerts = self.fake.issues[COURSE_REPO]
        self.assertEqual(len(alerts), 1)
        self.assertIn("@mentor-x", alerts[0]["body"])
        self.assertIn(MOD, alerts[0]["body"])
        self.run_updates()                                      # same list: no new issue, no comment
        self.assertEqual(len(self.fake.issues[COURSE_REPO]), 1)
        self.assertFalse(self.fake.comments.get((COURSE_REPO, alerts[0]["number"])))

    def test_student_catching_up_by_hand_is_recorded(self):
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        self.change_student(MOD, b"module v2")
        res = self.run_updates()
        self.assertEqual((res.delivered, res.recorded), ([], [MOD]))
        self.assertEqual(self.record()[MOD], git_blob_sha(b"module v2"))
        self.assertNotIn(REPO, self.fake.issues)

    def test_open_pr_touching_the_file_goes_to_the_mentor(self):
        self.open_pr(7, [MOD])
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        res = self.run_updates()
        self.assertEqual(res.delivered, [])
        self.assertEqual(res.mentor, [(MOD, "open PR #7 changes it")])

    def test_open_prs_are_updated_after_a_delivery(self):
        self.open_pr(7, ["src/main/java/frc/robot/Other.java"])
        self.open_pr(8, ["src/main/java/frc/robot/Else.java"])
        self.fake.update_branch_fails.add((REPO, 8))
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        res = self.run_updates()
        self.assertEqual(res.delivered, [MOD])
        self.assertEqual((res.prs_updated, res.prs_failed), ([7], [8]))
        self.assertEqual(self.fake.update_branch, [(REPO, 7, f"{7:040x}")])
        self.assertIn(updates.PR_MARKER, self.fake.comments[(REPO, 7)][-1]["body"])
        body = self.fake.issues[REPO][-1]["body"]
        self.assertIn("#7", body)
        self.assertIn("git pull origin main", body)            # what to do for #8

    def test_workflow_files_need_the_mentors_token(self):
        new_wf = WF_TEMPLATE + b"# v2\n"
        self.template({MOD: b"module v1", GRADLE: b"gradle v1", WF: new_wf})
        res = self.run_updates()
        self.assertEqual(res.delivered, [])
        self.assertEqual([p for p, _ in res.mentor], [WF])
        res = self.run_updates(workflows=True)
        self.assertEqual(res.delivered, [WF])
        self.assertEqual(self.on_main(WF), setup_student.fill_placeholders(new_wf.decode(), ORG, "frc-course").encode())

    def test_new_template_file_is_delivered(self):
        self.template({MOD: b"module v1", GRADLE: b"gradle v1", WF: WF_TEMPLATE, "scripts/new.sh": b"echo hi\n"})
        res = self.run_updates()
        self.assertEqual(res.delivered, ["scripts/new.sh"])
        self.assertEqual(self.on_main("scripts/new.sh"), b"echo hi\n")

    def test_a_file_the_course_never_delivered_goes_to_the_mentor(self):
        self.change_student("scripts/new.sh", b"student's own\n")
        self.template({MOD: b"module v1", GRADLE: b"gradle v1", WF: WF_TEMPLATE, "scripts/new.sh": b"echo hi\n"})
        res = self.run_updates()
        self.assertEqual([p for p, _ in res.mentor], ["scripts/new.sh"])
        self.assertEqual(self.on_main("scripts/new.sh"), b"student's own\n")

    def test_unlocked_chapter_materials_win_over_the_template(self):
        ch = next(c for c in self.course.ids
                  if MOD in materials.materials_files(self.course, c))   # the chapter shipping Module.java
        upto = self.course.ids[: self.course.index(ch) + 1]
        v = updates.course_versions(self.course, updates.Template(self.gh, TPL), upto, org=ORG,
                                    course_repo="frc-course")
        self.assertEqual(v[MOD].source, ch)
        v = updates.course_versions(self.course, updates.Template(self.gh, TPL), upto[:-1], org=ORG,
                                    course_repo="frc-course")
        self.assertEqual(v[MOD].source, "template")

    def test_no_record_means_adopt_first(self):
        files = self.fake.branch_files(REPO, "main")
        del files[PROGRESS]
        self.student(files)
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        res = self.run_updates()
        self.assertEqual(res.delivered, [])
        self.assertIn("adopt", res.mentor[0][1])

    def test_plan_writes_nothing(self):
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        head = self.fake.refs[(REPO, "main")]
        res = self.run_updates(dry_run=True)
        self.assertEqual(res.delivered, [MOD])
        self.assertEqual(self.fake.refs[(REPO, "main")], head)
        self.assertNotIn(REPO, self.fake.issues)

    def test_hebrew_student_gets_a_hebrew_note(self):
        self.change_student("course.yml", b"name: Noa\nlanguage: he\n")
        self.template({MOD: b"module v2", GRADLE: b"gradle v1", WF: WF_TEMPLATE})
        self.run_updates()
        issue = self.fake.issues[REPO][-1]
        self.assertEqual(issue["title"], "עדכון קורס")
        self.assertIn('dir="rtl"', issue["body"])
        self.assertIn("תיקון היגוי", issue["body"])


class UnlockRecordTest(unittest.TestCase):
    def test_unlock_records_what_it_delivers(self):
        c = Course(REAL_COURSE)
        files, prog, _ = materials.plan_unlock(c, "0.1", False, "en", {"delivered": {"keep.txt": "abc"}})
        delivered = prog["delivered"]
        self.assertEqual(delivered["keep.txt"], "abc")
        mats = materials.materials_files(c, "1.1")
        for path, data in mats.items():
            if materials.is_course_file(path):
                self.assertEqual(delivered[path], git_blob_sha(data))
        self.assertNotIn(materials.PR_TEMPLATE, delivered)
        self.assertNotIn(materials.PROGRESS, delivered)
        self.assertIn(b"delivered:", files[materials.PROGRESS])


class CommitModesTest(unittest.TestCase):
    def test_existing_mode_is_kept_and_modes_override(self):
        fake = FakeGitHub()
        gh = fake.client()
        fake.seed_branch("o/r", "main", {"gradlew": b"#!/bin/sh\n"})
        tree_sha = fake.commits[fake.refs[("o/r", "main")]]["tree"]
        orig = fake.route

        def route(method, path, q, data, headers):         # the fake's trees have no modes: add one
            status, out = orig(method, path, q, data, headers)
            if method == "GET" and path.endswith(f"/git/trees/{tree_sha}"):
                for t in out["tree"]:
                    t["mode"] = "100755"
            return status, out
        fake.route = route
        gh.commit_files("o/r", "main", {"gradlew": b"#!/bin/sh\necho\n", "new.sh": b"x"}, "m",
                        modes={"new.sh": "100755"})
        posted = [d for m, p, d in fake.log if m == "POST" and p.endswith("/git/trees")][-1]["tree"]
        self.assertEqual({e["path"]: e["mode"] for e in posted}, {"gradlew": "100755", "new.sh": "100755"})


if __name__ == "__main__":
    unittest.main()
