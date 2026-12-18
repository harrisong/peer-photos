import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import worker


class WorkerTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.repo = self.root / "fixture"
        self.repo.mkdir()
        self.name = "web/src/view.ts"
        file = self.repo / self.name
        file.parent.mkdir(parents=True)
        file.write_text("export const title = 'before';\n")
        worker.run("git", "init", "--quiet", "-b", "main", cwd=self.repo)
        worker.run("git", "add", ".", cwd=self.repo)
        worker.run("git", "-c", "user.name=test", "-c", "user.email=test@localhost", "commit", "-qm", "fixture", cwd=self.repo)
        self.base = worker.run("git", "rev-parse", "HEAD", cwd=self.repo)
        self.state = self.root / "state.json"

    def cycle(self, candidate_ok):
        remote = self.root / "remote.git"
        worker.run("git", "clone", "--quiet", "--bare", str(self.repo), str(remote))
        issue = {"number": 1, "title": "Update title", "body": "Use after", "updatedAt": "today"}
        def api(*args):
            if args[0] == "api": return self.base
            if args[0] == "issue": return json.dumps([issue])
            if args[:2] in (("pr", "list"), ("run", "list")): return "[]"
            if args[:2] == ("pr", "create"): return "fixture draft PR"
            raise AssertionError(args)
        model = [{"files": [{"path": self.name}]}, {"edits": [{"path": self.name, "before": "'before'", "after": "'after'"}]}]
        with (patch.object(worker, "STATE", self.state), patch.object(worker, "URL", str(remote)),
              patch.object(worker, "gh", side_effect=api) as gh, patch.object(worker, "ask", side_effect=model),
              patch.object(worker, "test_image"), patch.object(worker, "test", side_effect=[(True, ""), (candidate_ok, "test output")]),
              patch.dict(worker.os.environ, {"CREDENTIALS_DIRECTORY": str(self.root)})):
            (self.root / "github.token").write_text("fixture")
            if candidate_ok:
                worker.cycle()
                # A repeat tick before the next baseline test must not regenerate this task.
                worker.cycle()
            else:
                with self.assertRaisesRegex(RuntimeError, "not publishing"): worker.cycle()
            return [c.args for c in gh.call_args_list if c.args[:2] == ("pr", "create")], remote

    def test_pass_opens_one_draft_on_a_separate_branch(self):
        calls, remote = self.cycle(True)
        self.assertEqual(len(calls), 1)
        self.assertIn("--draft", calls[0])
        self.assertEqual(worker.run("git", "rev-parse", "main", cwd=remote), self.base)
        self.assertIn("after", worker.run("git", "show", f"bugbot/oci-issue-1:{self.name}", cwd=remote))

    def test_failed_candidate_never_pushed(self):
        calls, remote = self.cycle(False)
        self.assertEqual(calls, [])
        self.assertEqual(worker.run("git", "branch", "--list", "bugbot/*", cwd=remote), "")

    def test_model_cannot_edit_workflows_or_escape_source_tree(self):
        for name in [".github/workflows/native.yml", "web/src/../../secret.ts"]:
            with patch.object(worker, "ask", return_value={"files": [{"path": name}]}):
                with self.assertRaisesRegex(ValueError, "outside allowed"): worker.propose(self.repo, "test")
        (self.repo / "web/src/link.ts").symlink_to(self.root / "outside")
        with patch.object(worker, "ask", return_value={"files": [{"path": "web/src/link.ts"}]}):
            with self.assertRaisesRegex(ValueError, "outside allowed"): worker.propose(self.repo, "test")


if __name__ == "__main__":
    unittest.main()
