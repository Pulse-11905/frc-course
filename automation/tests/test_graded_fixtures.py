"""The recorded grader output (fixtures/graded/, made by record_graded.py) still passes the course
side's strict validation against today's chapter.yml.

When a chapter gains, loses or renames a check, its recorded results.json goes stale and course-ops
rightly refuses it; the end-to-end tests then see an empty checklist. This test names the stale
case and the reason instead: re-record it (delete fixtures/graded/<case>, then run
``python automation/tests/record_graded.py --work <dir> --only <case> --lock``).
"""

import json
import shutil
import tempfile
import unittest
from pathlib import Path

from helpers import HERE, REAL_COURSE

from courseauto import ops
from courseauto.chapters import Course

GRADED = HERE / "fixtures" / "graded"


class GradedFixturesTest(unittest.TestCase):
    def test_recorded_results_pass_ops_validation(self):
        course = Course(REAL_COURSE)
        cases = sorted(p for p in GRADED.glob("*/*/results.json") if p.parent.name in ("public", "hidden"))
        self.assertTrue(cases, "no recorded grader output")
        for res in cases:
            case, set_ = res.parent.parent.name, res.parent.name
            with self.subTest(case=case, set=set_):
                chapter = course.chapter(json.loads(res.read_text(encoding="utf-8"))["chapter"])
                with tempfile.TemporaryDirectory() as d:
                    tmp = Path(d) / set_
                    tmp.mkdir()
                    shutil.copy2(res, tmp / "results.json")    # validation cleans the file in place
                    try:
                        ops.validate_results_dir(tmp, chapter, set_, require_all=(set_ == "public"))
                    except ops.Rejected as e:
                        self.fail(f"fixtures/graded/{case}/{set_} is stale for chapter {chapter.id}: {e}; "
                                  f"re-record it with record_graded.py --only {case}")


if __name__ == "__main__":
    unittest.main()
