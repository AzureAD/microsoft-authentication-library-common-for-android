#!/usr/bin/env python3
# Copyright (c) Microsoft Corporation. All rights reserved.
# Licensed under the MIT License.
"""Compare JaCoCo coverage between a base (target/dev) report and a PR report.

Used as a blocking PR check: it fails (exit 1) when overall coverage drops by more
than the allowed tolerance, and prints a per-class breakdown of WHERE coverage
regressed so the PR author knows exactly which classes need tests.

Usage:
  compare_coverage.py --base <dev.xml>...  --pr <pr.xml>...
      [--metric LINE|BRANCH] [--tolerance PP] [--unit-tolerance PP]
      [--min-missed N] [--top N] [--out-md FILE] [--out-json FILE]
      [--changed-files FILE] [--no-fail-on-drop]
      [--source-root DIR --base-ref SHA --pr-ref SHA]

For LINE coverage, exact tested source revisions allow a percentage drop caused
by deleting covered lines, but only after verifying retained coverage and checking
that added/modified executable lines are covered. Other comparisons are unchanged.

Stdlib only - runs on any pipeline image with Python 3.
"""

import argparse
import difflib
import glob
import json
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


def _pct(covered, missed):
    total = covered + missed
    return round(100.0 * covered / total, 2) if total else 0.0


def _class_units(xml_path, metric):
    """Return {class_name: {'Covered': c, 'Missed': m}} for a JaCoCo report."""
    root = ET.parse(xml_path).getroot()
    units = {}
    for cls in root.iter("class"):
        name = (cls.get("name") or "").replace("/", ".")
        for counter in cls.findall("counter"):
            if counter.get("type", "").upper() == metric:
                entry = units.setdefault(name, {"Covered": 0, "Missed": 0})
                entry["Covered"] += int(counter.get("covered", 0))
                entry["Missed"] += int(counter.get("missed", 0))
                break
    return units


def _aggregate(paths, metric):
    agg = {}
    for path in sorted(set(paths)):
        try:
            for name, cm in _class_units(path, metric).items():
                entry = agg.setdefault(name, {"Covered": 0, "Missed": 0})
                entry["Covered"] += cm["Covered"]
                entry["Missed"] += cm["Missed"]
        except (ET.ParseError, OSError) as exc:
            sys.stderr.write(f"WARNING: skipping {path}: {exc}\n")
    return agg


def _class_sources(paths):
    """Return {dotted_class_name: 'package/sourcefilename'} across JaCoCo reports.

    Maps each JaCoCo class to the source file it was compiled from so the gate can be
    scoped to only the files a PR actually changed. Inner/anonymous classes (Foo$1)
    share their outer class's sourcefilename, so they map to the same source file.
    """
    sources = {}
    for path in sorted(set(paths)):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            continue
        for pkg in root.iter("package"):
            pkg_name = pkg.get("name") or ""
            for cls in pkg.findall("class"):
                name = (cls.get("name") or "").replace("/", ".")
                src = cls.get("sourcefilename")
                if not name or not src:
                    continue
                sources[name] = f"{pkg_name}/{src}" if pkg_name else src
    return sources


def _read_changed_files(path):
    """Read a newline-delimited list of changed repo-relative paths.

    Normalizes separators and keeps only Java/Kotlin source files (the only files that
    map to JaCoCo classes); tests/resources/YAML are ignored.
    """
    try:
        with open(path, encoding="utf-8") as handle:
            raw = handle.read().splitlines()
    except OSError as exc:
        sys.stderr.write(f"WARNING: could not read --changed-files {path}: {exc}\n")
        return []
    out = []
    for line in raw:
        candidate = line.strip().replace("\\", "/")
        if candidate and candidate.lower().endswith((".java", ".kt")):
            out.append(candidate)
    return out


def _in_scope_classes(sources, changed):
    """Return the set of dotted class names whose source file the PR changed.

    A class is in scope when its 'package/sourcefilename' suffix is the tail of a
    changed repo-relative path (e.g. changed 'app/src/main/java/com/x/Foo.java'
    matches class suffix 'com/x/Foo.java').
    """
    scoped = set()
    for name, suffix in sources.items():
        for changed_path in changed:
            if changed_path == suffix or changed_path.endswith("/" + suffix):
                scoped.add(name)
                break
    return scoped


def _source_lines(path, classes):
    """Read source-level counters for the classes participating in the gate."""
    result = {}
    expected = {}
    source_totals = {}
    seen = set()
    for pkg in ET.parse(path).getroot().iter("package"):
        filenames = set()
        for cls in pkg.findall("class"):
            name = (cls.get("name") or "").replace("/", ".")
            if name in classes:
                if name in seen:
                    raise ValueError(f"Ambiguous class coverage for {name}.")
                seen.add(name)
                filename = cls.get("sourcefilename")
                if not filename:
                    raise ValueError("A measured class has no sourcefilename.")
                filenames.add(filename)
                key = f"{pkg.get('name')}/{filename}" if pkg.get("name") else filename
                totals = expected.setdefault(key, {"Covered": 0, "Missed": 0})
                for counter in totals:
                    totals[counter] += classes[name][counter]
        for filename in filenames:
            sources = [item for item in pkg.findall("sourcefile") if item.get("name") == filename]
            if not sources or sources[0].find("line") is None:
                raise ValueError(f"Missing source-line coverage for {filename}.")
            if len(sources) != 1:
                raise ValueError(f"Ambiguous source-line coverage for {filename}.")
            source = sources[0]
            key = f"{pkg.get('name')}/{filename}" if pkg.get("name") else filename
            if key in result:
                raise ValueError(f"Ambiguous source-line coverage for {key}.")
            counters = [item for item in source.findall("counter") if item.get("type") == "LINE"]
            if len(counters) != 1:
                raise ValueError(f"Missing or ambiguous source LINE counter for {key}.")
            source_totals[key] = {
                "Covered": int(counters[0].get("covered", "")),
                "Missed": int(counters[0].get("missed", "")),
            }
            result[key] = {}
            for line in source.findall("line"):
                nr = int(line.get("nr", ""))
                missed, covered = int(line.get("mi", "")), int(line.get("ci", ""))
                if (nr < 1 or nr in result[key] or missed < 0 or covered < 0
                        or not (missed or covered)):
                    raise ValueError(f"Invalid source-line coverage for {key}:{nr}.")
                result[key][nr] = (missed, covered)
    if seen != set(classes):
        raise ValueError("Missing source-line coverage for a measured class.")
    return result, expected, source_totals


def _git(root, *args):
    return subprocess.run(
        ["git", "-C", root, *args], check=True, capture_output=True,
        encoding="utf-8",
    ).stdout


def _verify_covered_deletions(base_paths, pr_paths, base_classes, pr_classes,
                              root, base_ref, pr_ref):
    """Conservatively prove a drop is harmless; equal missed totals alone cannot."""
    if len(set(base_paths)) != 1 or len(set(pr_paths)) != 1:
        raise ValueError("Deletion verification requires one report per revision.")
    base, base_expected, base_totals = _source_lines(base_paths[0], base_classes)
    pr, pr_expected, pr_totals = _source_lines(pr_paths[0], pr_classes)
    changed = _git(root, "diff", "--no-ext-diff", "--no-renames", "--name-only",
                   "-z", base_ref, pr_ref, "--").split("\0")
    trees = [
        set(_git(root, "ls-tree", "-r", "--name-only", "-z", ref).split("\0"))
        for ref in (base_ref, pr_ref)
    ]
    removed = 0
    for source in sorted(set(base) | set(pr)):
        before, after = base.get(source, {}), pr.get(source, {})
        matches = [path for path in changed
                   if path == source or path.endswith("/" + source)]
        if not matches:
            for ref, tree in zip((base_ref, pr_ref), trees):
                candidates = [p for p in tree if p == source or p.endswith("/" + source)]
                if len(candidates) != 1:
                    raise ValueError(f"Missing or ambiguous source path for {source} at {ref}.")
            mapping = {line: line for line in before}
        else:
            if len(matches) != 1:
                raise ValueError(f"Ambiguous changed source path for {source}.")
            path = matches[0]
            texts = []
            for ref, tree, counters in zip((base_ref, pr_ref), trees, (before, after)):
                candidates = [p for p in tree if p == source or p.endswith("/" + source)]
                if candidates and candidates != [path]:
                    raise ValueError(f"Ambiguous source path for {source} at {ref}.")
                text = _git(root, "show", f"{ref}:{path}").splitlines() if candidates else []
                if any(line < 1 or line > len(text) for line in counters):
                    raise ValueError(f"Coverage line numbers do not match {source} at {ref}.")
                texts.append(text)
            mapping = {}
            for tag, i, end_i, j, end_j in difflib.SequenceMatcher(
                None, *texts, autojunk=False
            ).get_opcodes():
                if tag == "equal":
                    mapping.update(zip(range(i + 1, end_i + 1), range(j + 1, end_j + 1)))
                elif tag in ("delete", "replace"):
                    removed += max(
                        0,
                        sum(before.get(line, (0, 0))[1] > 0 for line in range(i + 1, end_i + 1))
                        - sum(after.get(line, (0, 0))[1] > 0 for line in range(j + 1, end_j + 1)),
                    )
        reverse = {new: old for old, new in mapping.items()}
        for old, new in mapping.items():
            if old not in before:
                continue
            if new not in after:
                return False, removed, f"Retained line lost coverage data: {source}:{new}."
            old_missed, old_covered = before[old]
            new_missed, new_covered = after[new]
            if new_missed > old_missed or new_covered < old_covered:
                return False, removed, f"Retained line lost coverage: {source}:{new}."
        for line, (missed, _) in after.items():
            if reverse.get(line) not in before and missed:
                return False, removed, f"Added/modified line is not fully covered: {source}:{line}."
    for lines, expected, totals in ((base, base_expected, base_totals),
                                    (pr, pr_expected, pr_totals)):
        for source, counters in lines.items():
            covered = sum(ci > 0 for mi, ci in counters.values())
            missed = sum(ci == 0 and mi > 0 for mi, ci in counters.values())
            if (expected[source] != {"Covered": covered, "Missed": missed}
                    or totals[source] != {"Covered": covered, "Missed": missed}):
                raise ValueError(f"Source-line coverage does not match LINE counters for {source}.")
    if not removed:
        return False, 0, "No deleted covered lines were verified."
    return True, removed, (
        f"Verified {removed} deleted covered source line(s); retained lines lost no "
        "coverage and added/modified executable lines are fully covered."
    )


# JaCoCo <counter type="..."> values. Guards against silent 0% when a caller passes
# a typo'd or wrong-cased metric (which would otherwise match no counters).
VALID_METRICS = {"INSTRUCTION", "LINE", "BRANCH", "COMPLEXITY", "METHOD", "CLASS"}


def _write_status(args, metric, status, reason, failed):
    """Write a status-only ('SKIPPED' or 'ERROR') Markdown + JSON so downstream publish
    steps that always run (succeededOrFailed) still find the expected output files, and
    so the published report matches the job outcome (skipped vs failed)."""
    if args.out_md:
        with open(args.out_md, "w", encoding="utf-8") as handle:
            handle.write(f"# Code Coverage Comparison ({metric}) - {status}\n\n{reason}\n")
    if args.out_json:
        with open(args.out_json, "w", encoding="utf-8") as handle:
            json.dump({"metric": metric, "status": status.lower(), "reason": reason,
                       "failed": failed}, handle, indent=2)


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base", nargs="+", required=True,
                        help="Baseline (target/dev) JaCoCo XML file(s) or glob(s).")
    parser.add_argument("--pr", nargs="+", required=True,
                        help="PR branch JaCoCo XML file(s) or glob(s).")
    parser.add_argument("--metric", default="LINE", help="LINE (default) or BRANCH.")
    parser.add_argument("--tolerance", type=float, default=0.0,
                        help="Allowed overall drop (percentage points) before failing.")
    parser.add_argument("--unit-tolerance", type=float, default=0.0, dest="unit_tolerance",
                        help="Per-class drop (pp) below which a class is listed as regressed.")
    parser.add_argument("--min-missed", type=int, default=1, dest="min_missed",
                        help="Ignore new classes with fewer missed units than this.")
    parser.add_argument("--top", type=int, default=25,
                        help="Show only the top N rows per table (0 = all).")
    parser.add_argument("--out-md", default="", dest="out_md")
    parser.add_argument("--out-json", default="", dest="out_json")
    parser.add_argument("--skip-label", default="skip-coverage-check", dest="skip_label",
                        help="Name of the PR label a developer can apply to bypass this "
                             "gate; surfaced in the failure message.")
    parser.add_argument("--changed-files", default="", dest="changed_files",
                        help="Path to a newline-delimited list of PR-changed repo-relative "
                             "source paths. When given (and non-empty), the pass/fail gate is "
                             "scoped to only the classes whose source file this PR changed - "
                             "coverage of unrelated (e.g. flaky/async) classes is ignored. "
                             "Omit for whole-report gating (backward-compatible default).")
    parser.add_argument("--no-fail-on-drop", action="store_false", dest="fail_on_drop",
                        help="Report the diff but never exit non-zero (non-gating).")
    parser.add_argument("--source-root", help="Git checkout containing the tested sources.")
    parser.add_argument("--base-ref", help="Exact commit used to generate the base report.")
    parser.add_argument("--pr-ref", help="Exact commit used to generate the PR report.")
    parser.set_defaults(fail_on_drop=True)
    args = parser.parse_args()

    metric = args.metric.upper()
    source_options = (args.source_root, args.base_ref, args.pr_ref)
    if any(source_options) and (
        not all(source_options)
        or not all(re.fullmatch(r"[0-9a-fA-F]{40}", ref or "")
                   for ref in (args.base_ref, args.pr_ref))
    ):
        reason = "Source verification requires --source-root and two full commit SHAs."
        sys.stderr.write("ERROR: " + reason + "\n")
        _write_status(args, metric, "ERROR", reason, failed=True)
        return 2
    if metric not in VALID_METRICS:
        sys.stderr.write(f"ERROR: --metric must be one of {sorted(VALID_METRICS)}; "
                         f"got {args.metric!r}\n")
        return 2
    if args.tolerance < 0 or args.unit_tolerance < 0:
        sys.stderr.write("ERROR: --tolerance and --unit-tolerance must be "
                         "non-negative percentage points.\n")
        return 2
    base_paths, pr_paths = [], []
    for pattern in args.base:
        base_paths.extend(glob.glob(pattern, recursive=True))
    for pattern in args.pr:
        pr_paths.extend(glob.glob(pattern, recursive=True))

    if not pr_paths:
        # PR coverage is required; a missing PR report is an error, not a skip.
        reason = ("No PR coverage report was found, so no comparison could be made. "
                  "PR coverage is required - failing.")
        sys.stderr.write(f"ERROR: no PR coverage files matched: {', '.join(args.pr)}\n")
        _write_status(args, metric, "ERROR", reason, failed=True)
        return 2
    if not base_paths:
        # No baseline (e.g. new module / first run): don't block the PR.
        reason = ("No base (dev) coverage report was found, so there is nothing to "
                  "compare against; skipping the coverage gate (not gating).")
        sys.stderr.write("WARNING: no base coverage files matched: "
                         f"{', '.join(args.base)}; skipping comparison (not gating).\n")
        _write_status(args, metric, "SKIPPED", reason, failed=False)
        return 0

    base = _aggregate(base_paths, metric)
    pr = _aggregate(pr_paths, metric)

    # _aggregate() only warns on unreadable/invalid XML. If every report failed to
    # parse the aggregate is empty, which would otherwise score 0% and produce a
    # misleading PASS/FAIL - so treat an empty aggregate explicitly.
    if not pr:
        reason = ("PR coverage report(s) matched but none could be parsed (empty/invalid "
                  f"JaCoCo XML or no '{metric}' counters). Failing.")
        sys.stderr.write("ERROR: " + reason + "\n")
        _write_status(args, metric, "ERROR", reason, failed=True)
        return 2
    if not base:
        reason = ("Base (dev) coverage report(s) matched but none could be parsed "
                  f"(empty/invalid JaCoCo XML or no '{metric}' counters); skipping the "
                  "coverage gate (not gating).")
        sys.stderr.write("WARNING: " + reason + "\n")
        _write_status(args, metric, "SKIPPED", reason, failed=False)
        return 0

    # Diff-scoped gating: when the caller supplies the PR's changed source files, restrict
    # the pass/fail decision (and the per-class tables) to only the classes whose source
    # file the PR actually changed. This stops unrelated flaky/async classes - whose
    # coverage jitters between the two independent test runs - from failing an innocent PR.
    # Omitting --changed-files preserves the original whole-report behavior.
    scoped = False
    scoped_class_count = 0
    changed_file_count = 0
    if args.changed_files:
        # The caller opted into diff-scoping. Once --changed-files is passed we stay in
        # scoped mode even if it lists no source files (e.g. a YAML/resource-only PR):
        # in that case nothing maps to a measured class, so there is nothing to gate and
        # we skip - we must NOT silently fall back to whole-report gating, which would
        # reintroduce the unrelated-flaky-class false positives this feature prevents.
        scoped = True
        changed = _read_changed_files(args.changed_files)
        changed_file_count = len(changed)
        sources = _class_sources(base_paths + pr_paths)
        in_scope = _in_scope_classes(sources, changed) if changed else set()
        base = {k: v for k, v in base.items() if k in in_scope}
        pr = {k: v for k, v in pr.items() if k in in_scope}
        scoped_class_count = len(set(base) | set(pr))
        if not base and not pr:
            reason = (f"Diff-scoped gating: none of the {changed_file_count} changed "
                      "source file(s) map to a measured class in the coverage reports "
                      "(e.g. only tests, resources, config, or new/uncompiled files "
                      "changed); there is nothing to gate - skipping the coverage gate "
                      "(not gating).")
            sys.stderr.write("WARNING: " + reason + "\n")
            _write_status(args, metric, "SKIPPED", reason, failed=False)
            return 0

    base_cov = sum(v["Covered"] for v in base.values())
    base_miss = sum(v["Missed"] for v in base.values())
    pr_cov = sum(v["Covered"] for v in pr.values())
    pr_miss = sum(v["Missed"] for v in pr.values())
    base_pct = _pct(base_cov, base_miss)
    pr_pct = _pct(pr_cov, pr_miss)
    delta = round(pr_pct - base_pct, 2)

    regressed, new_gaps, removed = [], [], 0
    for unit in sorted(set(base) | set(pr)):
        b = base.get(unit)
        p = pr.get(unit)
        if b is None:
            # New class in the PR: report it as a gap if it lacks coverage.
            p_pct = _pct(p["Covered"], p["Missed"])
            if p["Missed"] >= args.min_missed:
                new_gaps.append({"Unit": unit, "Percentage": p_pct,
                                 "Missed": p["Missed"],
                                 "Total": p["Covered"] + p["Missed"]})
            continue
        if p is None:
            # Class removed in the PR: not a coverage regression, so don't list it.
            removed += 1
            continue
        b_pct = _pct(b["Covered"], b["Missed"])
        p_pct = _pct(p["Covered"], p["Missed"])
        d = round(p_pct - b_pct, 2)
        if d < -args.unit_tolerance:
            regressed.append({"Unit": unit, "BasePct": b_pct, "PrPct": p_pct,
                              "Delta": d, "Missed": p["Missed"]})

    regressed.sort(key=lambda r: (r["Delta"], -r["Missed"]))
    new_gaps.sort(key=lambda r: (-r["Missed"], r["Percentage"]))

    failed = args.fail_on_drop and (pr_pct < base_pct - args.tolerance - 1e-9)
    deletion_verification = None
    if failed and metric == "LINE" and args.source_root:
        try:
            verified, removed_lines, reason = _verify_covered_deletions(
                base_paths, pr_paths, base, pr,
                args.source_root, args.base_ref, args.pr_ref,
            )
        except (ValueError, ET.ParseError, OSError, subprocess.CalledProcessError) as exc:
            verified, removed_lines = False, 0
            reason = f"Deletion verification unavailable: {exc}. Keeping the percentage gate."
            sys.stderr.write("WARNING: " + reason + "\n")
        deletion_verification = {
            "verified": verified, "deletedCoveredLines": removed_lines, "reason": reason,
        }
        failed = not verified
    verdict = "FAIL" if failed else "PASS"
    sign = "+" if delta >= 0 else ""

    lines = [
        f"# Code Coverage Comparison ({metric}) - {verdict}",
        "",
        "| | Base | PR | Delta |",
        "| --- | --- | --- | --- |",
        f"| **{metric} coverage** | {base_pct}% | {pr_pct}% | {sign}{delta} pp |",
        "",
    ]
    if args.tolerance:
        lines += [f"_Allowed drop (tolerance): {args.tolerance} pp._", ""]
    if scoped:
        lines += [f"_Gating is scoped to the {scoped_class_count} class(es) from the "
                  f"{changed_file_count} source file(s) changed by this PR; coverage of "
                  "classes this PR did not touch is ignored._", ""]
    if deletion_verification:
        lines += [f"_Deletion-aware verification: {deletion_verification['reason']}_", ""]
        if deletion_verification["verified"]:
            lines += ["_The raw percentage drop is not a loss of coverage; "
                      "no coverage threshold was relaxed._", ""]
    if failed:
        lines += [f"**Coverage dropped by {abs(delta)} pp** (base {base_pct}% -> PR "
                  f"{pr_pct}%), exceeding the allowed {args.tolerance} pp. "
                  "Add tests for the classes below to restore coverage.", ""]
        lines += ["> **Believe this coverage failure is wrong?** "
                  "(e.g. the regression is in flaky/async code unrelated to your change, "
                  "or the check itself is misbehaving) you can bypass this gate by adding "
                  f"the `{args.skip_label}` label to this PR, then **pushing a new commit "
                  "to the branch so the check fully re-runs** - applying the label alone "
                  "does not re-trigger the pipeline.", ""]

    if regressed:
        top_reg = regressed[:args.top] if args.top > 0 else regressed
        lines += [f"## Classes with reduced coverage ({len(regressed)})", "",
                  "| Class | Base | PR | Delta | Missed (PR) |",
                  "| --- | --- | --- | --- | --- |"]
        for r in top_reg:
            lines.append(f"| {r['Unit']} | {r['BasePct']}% | {r['PrPct']}% | "
                         f"{r['Delta']} pp | {r['Missed']} |")
        lines.append("")

    if new_gaps:
        top_new = new_gaps[:args.top] if args.top > 0 else new_gaps
        lines += [f"## New/changed classes lacking coverage ({len(new_gaps)})", "",
                  "| Class | Coverage | Missed | Covered/Total |",
                  "| --- | --- | --- | --- |"]
        for r in top_new:
            covered = r["Total"] - r["Missed"]
            lines.append(f"| {r['Unit']} | {r['Percentage']}% | {r['Missed']} | "
                         f"{covered}/{r['Total']} |")
        lines.append("")

    if not regressed and not new_gaps:
        lines += ["_No per-class coverage regressions detected._", ""]

    markdown = "\n".join(lines) + "\n"
    if args.out_md:
        with open(args.out_md, "w", encoding="utf-8") as handle:
            handle.write(markdown)
    if args.out_json:
        with open(args.out_json, "w", encoding="utf-8") as handle:
            json.dump({"metric": metric, "basePercentage": base_pct,
                       "prPercentage": pr_pct, "deltaPp": delta,
                       "tolerancePp": args.tolerance, "failed": failed,
                       "scoped": scoped, "scopedClasses": scoped_class_count,
                       "changedFiles": changed_file_count,
                       "removedClasses": removed,
                       "regressed": regressed, "newGaps": new_gaps,
                       "deletionVerification": deletion_verification}, handle, indent=2)

    print(markdown)
    if failed:
        print(f"ERROR: PR {metric} coverage {pr_pct}% is below base {base_pct}% "
              f"(drop {abs(delta)} pp > tolerance {args.tolerance} pp). Failing.",
              file=sys.stderr)
        print(f"If you believe this failure is wrong (e.g. flaky/unrelated coverage), "
              f"apply the '{args.skip_label}' label to the PR and push a new commit to "
              "the branch so the check fully re-runs.", file=sys.stderr)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
