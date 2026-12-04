import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "consumer_checkout.py"


def git(repo, *args):
    return subprocess.check_output(
        ["git", "-c", "user.name=CI", "-c", "user.email=ci@example.invalid",
         "-c", "protocol.file.allow=always", "-C", repo, *args], text=True
    ).strip()


class ConsumerCheckoutTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.common = self.root / "tested"
        self.remote = self.root / "upstream"
        self.repo = self.root / "consumer"
        for path in [self.common, self.remote]:
            path.mkdir()
            git(path, "init", "-qb", "dev")
        git(self.common, "commit", "-q", "--allow-empty", "-m", "target")
        git(self.remote, "submodule", "add", "-q", self.common.as_posix(), "common")
        self.dev = self.commit_pin("1.0.+")
        git(self.remote, "switch", "-qc", "working/release/8.7.1")
        self.release = self.commit_pin("25.1.1-RC1")
        git(self.remote, "switch", "-qc", "working/release/8.7.2")
        self.commit_pin("25.1.10")
        git(self.remote, "switch", "-q", "dev")
        git(self.root, "clone", "-q", self.remote.as_uri(), self.repo.name)
        git(self.common, "switch", "-qc", "topic")
        git(self.common, "commit", "-q", "--allow-empty", "-m", "change")
        git(self.common, "switch", "-q", "dev")
        git(self.common, "merge", "--no-ff", "-qm", "tested merge", "topic")
        self.merge = git(self.common, "rev-parse", "HEAD")

    def commit_pin(self, version):
        path = self.remote / "msal" / "build.gradle"
        path.parent.mkdir(exist_ok=True)
        path.write_text(f'def commonVersion = "{version}"\n')
        git(self.remote, "add", ".")
        git(self.remote, "commit", "-qm", "pin dependency")
        return git(self.remote, "rev-parse", "HEAD")

    def run_ci(self, target, *args, success=True):
        env = dict(os.environ, BUILD_REASON="PullRequest",
                   SYSTEM_PULLREQUEST_TARGETBRANCH=target, BUILD_SOURCEVERSION=self.merge,
                   BUILD_SOURCEBRANCH="refs/pull/42/merge", GIT_ALLOW_PROTOCOL="file")
        result = subprocess.run([sys.executable, SCRIPT, *args], cwd=self.repo, env=env,
                                text=True, capture_output=True)
        self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
        return result.stdout + result.stderr

    def test_dev_preserves_resource_commit_and_builds_tested_merge(self):
        self.assertIn(self.dev, self.run_ci("dev", "resolve", "msal"))
        shallow = self.root / "depth-two"
        git(self.root, "clone", "-q", "--depth=2", self.common.as_uri(), str(shallow))
        self.run_ci("refs/heads/dev", "prepare", self.dev, str(shallow))
        self.assertEqual(git(self.repo / "common", "rev-parse", "HEAD"), self.merge)

    def test_final_release_uses_final_consumer_family(self):
        git(self.remote, "switch", "-qc", "release/8.7.1", self.release)
        final = self.commit_pin("25.1.1")
        self.assertIn(final, self.run_ci("release/25.1.1", "resolve", "msal"))

    def test_release_uses_consumer_pin_not_consumer_branch_version(self):
        self.assertIn(self.release, self.run_ci("refs/heads/working/release/25.1.1", "resolve", "msal"))
        self.run_ci("working/release/25.1.1", "prepare", self.release, str(self.common))
        self.assertEqual(git(self.repo, "rev-parse", "HEAD"), self.release)
        self.assertEqual(git(self.repo / "common", "rev-parse", "HEAD"), self.merge)

    def test_missing_ambiguous_and_unsafe_targets_fail_closed(self):
        for target in ["release/25.1.1", "dev;echo unexpected", "working/release/25.1.1~1"]:
            self.run_ci(target, "resolve", "msal", success=False)
        git(self.remote, "branch", "working/release/8.7.3", self.release)
        self.assertIn("ambiguous", self.run_ci("working/release/25.1.1", "resolve", "msal", success=False))


if __name__ == "__main__":
    unittest.main()
