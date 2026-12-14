# Copyright (c) Microsoft Corporation. All rights reserved.
# Licensed under the MIT License.
#
# Permission is hereby granted, free of charge, to any person obtaining a copy
# of this software and associated documentation files (the "Software"), to deal
# in the Software without restriction, including without limitation the rights
# to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
# copies of the Software, and to permit persons to whom the Software is
# furnished to do so, subject to the following conditions:
#
# The above copyright notice and this permission notice shall be included in all
# copies or substantial portions of the Software.
#
# THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
# IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
# FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
# AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
# LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
# OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
# SOFTWARE.

import json
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest
import xml.etree.ElementTree as ET


SCRIPT = Path(__file__).with_name("compare_coverage.py")


class CoveredDeletionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.directory = Path(self.temp.name)
        self.repo = self.directory / "repo"
        self.repo.mkdir()
        self.git("init", "-q")
        self.source = self.repo / "src" / "p" / "Foo.java"
        self.source.parent.mkdir(parents=True)
        self.base_xml = self.directory / "base.xml"
        self.pr_xml = self.directory / "pr.xml"
        self.output = self.directory / "result.json"
        self.changed = self.directory / "changed.txt"
        self.changed.write_text("src/p/Foo.java\n", encoding="utf-8")

    def git(self, *args):
        return subprocess.run(
            ["git", "-C", str(self.repo), "-c", "user.name=Coverage tests",
             "-c", "user.email=coverage@example.invalid", *args],
            check=True, capture_output=True, encoding="utf-8",
        ).stdout.strip()

    def commit(self, lines):
        self.source.write_text("\n".join(lines) + "\n", encoding="utf-8")
        self.git("add", ".")
        self.git("commit", "-qm", "Coverage fixture")
        return self.git("rev-parse", "HEAD")

    def report(self, path, lines, covered):
        root = ET.Element("report")
        package = ET.SubElement(root, "package", name="p")
        cls = ET.SubElement(package, "class", name="p/Foo", sourcefilename="Foo.java")
        for metric in ("LINE", "BRANCH"):
            ET.SubElement(cls, "counter", type=metric, covered=str(len(covered)),
                          missed=str(len(lines) - len(covered)))
        source = ET.SubElement(package, "sourcefile", name="Foo.java")
        for line in range(1, len(lines) + 1):
            ET.SubElement(source, "line", nr=str(line), mi=str(int(line not in covered)),
                          ci=str(int(line in covered)), mb="0", cb="0")
        ET.SubElement(source, "counter", type="LINE", covered=str(len(covered)),
                      missed=str(len(lines) - len(covered)))
        ET.ElementTree(root).write(path, encoding="utf-8")

    def prepare(self, before=None, after=None, base_covered=None, pr_covered=None,
                duplicate=False):
        before = before or ["first();", "flight();", "oldGap();", "last();"]
        after = after or ["first();", "oldGap();", "last();"]
        if duplicate:
            other = self.repo / "other" / "p" / "Foo.java"
            other.parent.mkdir(parents=True)
            other.write_text("ambiguous();\n", encoding="utf-8")
        self.base_ref = self.commit(before)
        self.pr_ref = self.commit(after)
        self.report(self.base_xml, before, {1, 2, 4} if base_covered is None else base_covered)
        self.report(self.pr_xml, after, {1, 3} if pr_covered is None else pr_covered)

    def run_gate(self, *extra, verify=True, scoped=True):
        args = [
            sys.executable, "-B", str(SCRIPT), "--base", str(self.base_xml),
            "--pr", str(self.pr_xml), "--tolerance", "0.01", "--out-json", str(self.output),
        ]
        if scoped:
            args += ["--changed-files", str(self.changed)]
        if verify:
            args += ["--source-root", str(self.repo), "--base-ref", self.base_ref,
                     "--pr-ref", self.pr_ref]
        result = subprocess.run(args + list(extra), capture_output=True, encoding="utf-8")
        return result, json.loads(self.output.read_text(encoding="utf-8"))

    def run_template(self, base_ref=None, pr_ref=None, separate_source=False,
                     missing_base=False):
        template = SCRIPT.with_name("compare-code-coverage.yml").read_text(encoding="utf-8")
        script = next(
            block.split("          displayName:")[0]
            for block in template.split("        - bash: |\n")[1:]
            if "          displayName: Compare Jacoco Coverage\n" in block
        )
        common_root = self.directory / "coverage common" if separate_source else self.repo
        script_dir = common_root / "azure-pipelines" / "code-coverage"
        script_dir.mkdir(parents=True, exist_ok=True)
        shutil.copy2(SCRIPT, script_dir / SCRIPT.name)
        workspace = self.directory / "pipeline workspace"
        for artifact, report in (("jacocoReport", self.pr_xml),
                                 ("jacocoReportDev", self.base_xml)):
            folder = workspace / artifact
            folder.mkdir(parents=True, exist_ok=True)
            if missing_base and report == self.base_xml:
                (folder / "jacocoTestReport.xml").unlink(missing_ok=True)
            else:
                shutil.copy2(report, folder / "jacocoTestReport.xml")
        shutil.copy2(self.changed, workspace / "jacocoReport" / "changed-files.txt")
        values = {
            "$(Pipeline.Workspace)": workspace.as_posix(),
            "$(Build.SourcesDirectory)": common_root.as_posix(),
            "$(coverageCommonRoot)": common_root.as_posix(),
            "$(coverageSourceRoot)": self.repo.as_posix(),
            "$(Build.ArtifactStagingDirectory)": self.directory.as_posix(),
            "$(noFailFlag)": "",
            "${{ parameters.prBranchReportArtifact }}": "jacocoReport",
            "${{ parameters.devBranchReportArtifact }}": "jacocoReportDev",
            "${{ parameters.metric }}": "LINE",
            "${{ parameters.tolerance }}": "0.01",
            "${{ parameters.skipLabel }}": "skip-coverage-check",
        }
        for key, value in values.items():
            script = script.replace(key, value)
        # Use the test interpreter even when python3 is absent from Windows PATH.
        script = (f"python3() {{ {shlex.quote(Path(sys.executable).as_posix())} -B \"$@\"; }}\n"
                  + textwrap.dedent(script))
        result = subprocess.run(
            [shutil.which("bash"), "-c", script],
            env=dict(os.environ, BASE_SOURCE_REVISION=self.base_ref if base_ref is None else base_ref,
                     PR_SOURCE_REVISION=self.pr_ref if pr_ref is None else pr_ref),
            capture_output=True, encoding="utf-8",
        )
        output = self.directory / "coverage-comparison.json"
        self.assertTrue(output.exists(), result.stdout + result.stderr)
        return result, json.loads(output.read_text(encoding="utf-8"))

    def test_template_invalid_revisions_preserve_percentage_verdict(self):
        self.prepare()
        for base_ref, pr_ref, covered, expected in (
            ("dev", self.pr_ref, {1, 2, 3}, 0),
            (self.base_ref, "bad-sha", {1, 2, 3}, 0),
            ("dev", self.pr_ref, {1, 3}, 1),
        ):
            with self.subTest(base_ref=base_ref, pr_ref=pr_ref, expected=expected):
                self.report(self.pr_xml, ["first();", "oldGap();", "last();"], covered)
                result, data = self.run_template(base_ref=base_ref, pr_ref=pr_ref)
                self.assertEqual(expected, result.returncode, result.stderr)
                self.assertIn("WARNING: Invalid source revisions", result.stderr)
                self.assertIsNone(data["deletionVerification"])
        result, data = self.run_template(base_ref="dev", missing_base=True)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("skipped", data["status"])

    def test_template_uses_measured_checkout_for_source_verification(self):
        self.prepare()
        self.git("remote", "add", "origin", str(self.repo))
        for separate_source in (False, True):
            with self.subTest(separate_source=separate_source):
                result, data = self.run_template(separate_source=separate_source)
                self.assertEqual(0, result.returncode, result.stderr)
                self.assertTrue(data["deletionVerification"]["verified"])
                self.assertEqual(1, data["deletionVerification"]["deletedCoveredLines"])

    def test_template_fetch_failure_keeps_percentage_failure(self):
        self.prepare()
        self.git("remote", "add", "origin", str(self.directory / "missing-origin"))
        result, data = self.run_template(base_ref="0" * 40, separate_source=True)
        self.assertEqual(1, result.returncode)
        self.assertIn("WARNING: Source revisions could not be fetched", result.stderr)
        self.assertTrue(data["failed"])
        self.assertIsNone(data["deletionVerification"])

    def test_deleted_covered_line_passes_without_changing_raw_percentages(self):
        self.prepare()
        result, data = self.run_gate()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual((75.0, 66.67), (data["basePercentage"], data["prPercentage"]))
        self.assertFalse(data["failed"])
        self.assertTrue(data["deletionVerification"]["verified"])
        self.assertEqual(1, data["deletionVerification"]["deletedCoveredLines"])

    def test_deleted_uncovered_line_cannot_offset_retained_coverage_loss(self):
        self.prepare(
            before=["flight();", "oldGap();", "keep();", "last();"],
            after=["keep();", "last();"], base_covered={1, 3, 4}, pr_covered={2},
        )
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertTrue(data["failed"])
        self.assertIn("Retained line lost coverage", data["deletionVerification"]["reason"])

    def test_covered_deletion_adjacent_to_covered_edit_passes(self):
        self.prepare(
            before=["first();", "flight();", "conditionWithFlight();", "oldGap();", "last();"],
            after=["first();", "condition();", "oldGap();", "last();"],
            base_covered={1, 2, 3, 5}, pr_covered={1, 2, 4},
        )
        result, data = self.run_gate()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(1, data["deletionVerification"]["deletedCoveredLines"])

    def test_added_or_modified_uncovered_code_still_fails(self):
        for after in (["first();", "oldGap();", "last();", "newGap();"],
                      ["first();", "changedGap();", "last();"]):
            with self.subTest(after=after):
                self.prepare(after=after)
                result, data = self.run_gate()
                self.assertEqual(1, result.returncode)
                self.assertIn("not fully covered", data["deletionVerification"]["reason"])

    def test_partially_covered_modified_line_still_fails(self):
        self.prepare(after=["changedFirst();", "oldGap();", "last();"])
        tree = ET.parse(self.pr_xml)
        tree.find("./package/sourcefile/line[@nr='1']").set("mi", "1")
        tree.write(self.pr_xml)
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertIn("not fully covered", data["deletionVerification"]["reason"])

    def test_loss_within_retained_covered_line_still_fails(self):
        self.prepare()
        tree = ET.parse(self.pr_xml)
        tree.find("./package/sourcefile/line[@nr='1']").set("mi", "1")
        tree.write(self.pr_xml)
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertIn("Retained line lost coverage", data["deletionVerification"]["reason"])

    def test_missing_retained_line_data_does_not_exempt_drop(self):
        self.prepare()
        tree = ET.parse(self.pr_xml)
        source = tree.find("./package/sourcefile")
        source.remove(source.find("./line[@nr='1']"))
        tree.write(self.pr_xml)
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertIn("lost coverage data", data["deletionVerification"]["reason"])

    def test_omitted_added_uncovered_line_does_not_exempt_drop(self):
        self.prepare(after=["first();", "oldGap();", "last();", "newGap();"])
        tree = ET.parse(self.pr_xml)
        source = tree.find("./package/sourcefile")
        source.remove(source.find("./line[@nr='4']"))
        tree.write(self.pr_xml)
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertEqual((75.0, 50.0), (data["basePercentage"], data["prPercentage"]))
        self.assertIn("does not match LINE counters", data["deletionVerification"]["reason"])

    def test_incomplete_or_inconsistent_source_counters_do_not_exempt_drop(self):
        for report, change in (
            ("base", "omit"),
            ("pr", "counter"),
            ("pr", "duplicate"),
            ("pr", "source_counter"),
            ("pr", "missing_counter"),
        ):
            with self.subTest(report=report, change=change):
                self.prepare()
                path = self.base_xml if report == "base" else self.pr_xml
                tree = ET.parse(path)
                source = tree.find("./package/sourcefile")
                if change == "omit":
                    source.remove(source.find("./line[@nr='3']"))
                elif change == "counter":
                    line = source.find("./line[@nr='2']")
                    line.set("mi", "0")
                    line.set("ci", "1")
                elif change == "duplicate":
                    ET.SubElement(source, "line", nr="1", mi="0", ci="1")
                elif change == "source_counter":
                    source.find("./counter[@type='LINE']").set("missed", "2")
                else:
                    source.remove(source.find("./counter[@type='LINE']"))
                tree.write(path)
                result, data = self.run_gate()
                self.assertEqual(1, result.returncode)
                self.assertFalse(data["deletionVerification"]["verified"])

    def test_ambiguous_source_paths_do_not_exempt_drop(self):
        self.prepare(duplicate=True)
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertIn("Ambiguous source path", data["deletionVerification"]["reason"])
        self.assertIn("WARNING:", result.stderr)

    def test_missing_source_line_data_does_not_exempt_drop(self):
        self.prepare()
        tree = ET.parse(self.pr_xml)
        source = tree.find("./package/sourcefile")
        for line in list(source):
            source.remove(line)
        tree.write(self.pr_xml)
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertIn("Missing source-line coverage", data["deletionVerification"]["reason"])

    def test_missing_commit_keeps_percentage_failure(self):
        self.prepare()
        self.base_ref = "0" * 40
        result, data = self.run_gate()
        self.assertEqual(1, result.returncode)
        self.assertIn("verification unavailable", data["deletionVerification"]["reason"])

    def test_whole_report_mode_still_checks_unchanged_classes(self):
        (self.source.parent / "Bar.java").write_text("untouched();\n", encoding="utf-8")
        self.prepare()
        for path, covered in ((self.base_xml, 1), (self.pr_xml, 0)):
            tree = ET.parse(path)
            package = tree.find("./package")
            cls = ET.SubElement(package, "class", name="p/Bar", sourcefilename="Bar.java")
            ET.SubElement(cls, "counter", type="LINE", covered=str(covered),
                          missed=str(1 - covered))
            source = ET.SubElement(package, "sourcefile", name="Bar.java")
            ET.SubElement(source, "line", nr="1", ci=str(covered), mi=str(1 - covered))
            ET.SubElement(source, "counter", type="LINE", covered=str(covered),
                          missed=str(1 - covered))
            tree.write(path)
        result, data = self.run_gate(scoped=False)
        self.assertEqual(1, result.returncode)
        self.assertFalse(data["scoped"])
        self.assertIn("p/Bar.java:1", data["deletionVerification"]["reason"])

    def test_moving_ref_is_rejected(self):
        self.prepare()
        self.base_ref = "dev"
        result, data = self.run_gate()
        self.assertEqual(2, result.returncode)
        self.assertEqual("error", data["status"])

    def test_existing_modes_keep_their_behavior(self):
        self.prepare()
        for verify, flags, expected in (
            (False, (), 1),
            (True, ("--metric", "BRANCH"), 1),
            (True, ("--no-fail-on-drop",), 0),
        ):
            with self.subTest(verify=verify, flags=flags):
                result, data = self.run_gate(*flags, verify=verify)
                self.assertEqual(expected, result.returncode, result.stderr)
                self.assertIsNone(data["deletionVerification"])


if __name__ == "__main__":
    unittest.main()
