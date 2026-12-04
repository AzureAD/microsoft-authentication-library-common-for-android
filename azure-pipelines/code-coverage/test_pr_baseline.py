# Copyright (c) Microsoft Corporation. All rights reserved.
# Licensed under the MIT License.
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).with_name("pr_baseline.py").resolve()


class CoverageBaselineTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory(dir=".")
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.repo = self.root / "source"
        self.repo.mkdir()
        self.git("init", "-b", "dev")
        self.git("config", "user.name", "Coverage fixture")
        self.git("config", "user.email", "fixture@example.invalid")
        self.commit("common")

    def git(self, *args):
        return subprocess.run(["git", *args], cwd=self.repo, text=True,
                              capture_output=True, check=True).stdout.strip()

    def commit(self, file):
        (self.repo / file).touch()
        self.git("add", file)
        self.git("-c", "commit.gpgSign=false", "commit", "-m", file)
        return self.git("rev-parse", "HEAD")

    def merge(self, target):
        if target != "dev":
            self.git("checkout", "-b", target)
        self.git("checkout", "-b", "topic")
        source = self.commit("Feature.kt")
        self.git("checkout", target)
        base = self.commit("Target.kt")
        self.git("checkout", "--detach")
        self.git("-c", "commit.gpgSign=false", "merge", "--no-ff", "--no-edit", source)
        merge = self.git("rev-parse", "HEAD")
        self.git("checkout", target)
        self.commit("AfterMerge.kt")
        self.git("checkout", "--detach", merge)
        self.metadata = dict(BUILD_SOURCEBRANCH="refs/pull/42/merge", BUILD_SOURCEVERSION=merge,
                             SYSTEM_PULLREQUEST_PULLREQUESTNUMBER="42",
                             SYSTEM_PULLREQUEST_SOURCECOMMITID=source,
                             SYSTEM_PULLREQUEST_TARGETBRANCH=target)
        return base

    def run_script(self, *args, **changes):
        return subprocess.run([sys.executable, str(SCRIPT), *args], cwd=self.repo,
                              env={**os.environ, **self.metadata, **changes},
                              text=True, capture_output=True)

    def shallow_checkout(self, depth):
        self.git("branch", "tested-merge", "HEAD")
        clone = self.root / "agent"
        self.git("clone", "--depth", str(depth), "--branch", "tested-merge",
                 self.repo.as_uri(), str(clone))
        self.repo = clone
        self.git("checkout", "--detach")
        self.assertEqual(self.git("rev-parse", "--is-shallow-repository"), "true")

    def check_target(self, target, ado_target):
        base = self.merge(target)
        self.shallow_checkout(2)
        result = self.run_script("--changed-files", "files.txt",
                                 SYSTEM_PULLREQUEST_TARGETBRANCH=ado_target)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((self.repo / "files.txt").read_text().splitlines(), ["Feature.kt"])
        result = self.run_script("--checkout", SYSTEM_PULLREQUEST_TARGETBRANCH=ado_target)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.git("rev-parse", "HEAD"), base)

    def test_dev_target(self):
        self.check_target("dev", "dev")

    def test_release_target(self):
        self.check_target("release/1.2", "refs/heads/release/1.2")

    def test_depth_one_checkout_fails_closed(self):
        self.merge("dev")
        self.shallow_checkout(1)
        result = self.run_script("--checkout")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("two parents", result.stderr)

    def test_invalid_metadata_never_checks_out_a_baseline(self):
        base = self.merge("dev")
        for key, value in (("BUILD_SOURCEBRANCH", "refs/heads/dev"),
                           ("BUILD_SOURCEVERSION", base),
                           ("SYSTEM_PULLREQUEST_PULLREQUESTNUMBER", "43"),
                           ("SYSTEM_PULLREQUEST_SOURCECOMMITID", base),
                           ("SYSTEM_PULLREQUEST_SOURCECOMMITID", ""),
                           ("SYSTEM_PULLREQUEST_TARGETBRANCH", ""),
                           ("SYSTEM_PULLREQUEST_TARGETBRANCH", "refs/heads/dev..next")):
            with self.subTest(key=key, value=value):
                result = self.run_script("--checkout", **{key: value})
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("coverage baseline", result.stderr)
                self.assertEqual(self.git("rev-parse", "HEAD"), self.metadata["BUILD_SOURCEVERSION"])

    def test_non_merge_commit_is_rejected(self):
        base = self.merge("dev")
        self.git("checkout", "--detach", base)
        result = self.run_script(BUILD_SOURCEVERSION=base)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("two parents", result.stderr)


if __name__ == "__main__":
    unittest.main()
