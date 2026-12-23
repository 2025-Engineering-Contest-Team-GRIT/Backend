import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from audit import audit
import run
from watch import monitor


class HarnessTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.dir = Path(temp.name)

    def dump(self, name, value):
        file = self.dir / name
        file.write_text(json.dumps(value), encoding="utf-8")
        return file

    def test_failed_check_requires_fix_and_fresh_review(self):
        with patch.object(run, "OUT", self.dir), patch.object(run, "ARCHIVE", self.dir), \
                patch.object(run, "fingerprint", return_value="v1") as digest, \
                patch.object(run, "checks", return_value=[("validation", self.dir, ["dummy"])]), \
                patch.object(run, "execute", side_effect=[1, 0, 0]):
            state = {"work": {}}
            start = SimpleNamespace(command="start", task="H00", plan="check")
            check = SimpleNamespace(command="check")
            finish = SimpleNamespace(command="finish", review="review", evidence="evidence", risk="risk")
            run.transition(state, start)
            self.assertEqual(run.transition(state, check), 1)
            state = json.loads((self.dir / "state.json").read_text())
            self.assertEqual(state["work"]["H00"]["phase"], "수정 필요")
            with self.assertRaises(ValueError):
                run.transition(state, finish)
            self.assertEqual(run.transition(state, check), 0)
            digest.return_value = "changed"
            with self.assertRaises(ValueError):
                run.transition(state, finish)
            self.assertEqual(run.transition(state, check), 0)
            run.transition(state, finish)
            self.assertEqual(state["work"]["H00"]["phase"], "완료")
            self.assertIsNone(state["active"])

    def test_records_interruption_and_blocks_double_start(self):
        with patch.object(run, "OUT", self.dir):
            state = {"work": {}}
            start = SimpleNamespace(command="start", task="H00", plan="prepare")
            run.transition(state, start)
            run.transition(state, SimpleNamespace(command="note", blocked=True, text="resume step"))
            restored = json.loads((self.dir / "state.json").read_text())
            self.assertEqual(restored["work"]["H00"]["note"], "resume step")
            with self.assertRaises(ValueError):
                run.transition(restored, start)

    def test_missing_and_duplicate_major_rows(self):
        self.dump("terms.json", [{"code": "20181"}])
        self.dump("20181-majors.json", [{"code": "A040"}, {"code": "D040"}])
        row = dict(code="R010057", name="마케팅원론", category="전선", profileKey="201801R010057")
        self.dump("20181-A040-rows.json", [row])
        with self.assertRaisesRegex(ValueError, "누락"):
            audit(self.dir)
        self.dump("20181-D040-rows.json", [row, row])
        with self.assertRaisesRegex(ValueError, "중복"):
            audit(self.dir)
        self.dump("20181-D040-rows.json", [{**row, "category": "전지"}])
        self.assertEqual(audit(self.dir), dict(terms=1, courses=1, tracks=2, profile_targets=1, source_pages=1))

    def test_monitor_detects_failure_and_stagnation(self):
        path = self.dump("progress.json", {"state": "PARTIAL", "failures": 1})
        self.assertEqual(monitor(path, 60, 1), 1)
        self.dump(path.name, {"state": "LISTS"})
        os.utime(path, (0, 0))
        self.assertEqual(monitor(path, 60, 1), 2)
        self.dump(path.name, {"state": "COMPLETED", "failures": 0})
        self.assertEqual(monitor(path, 60, 1), 0)
