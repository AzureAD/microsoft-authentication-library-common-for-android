# Copyright (c) Microsoft Corporation. All rights reserved.
# Licensed under the MIT License.
"""Resolve the target snapshot of the GitHub merge actually tested by Azure Pipelines."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def target_parent():
    number = os.getenv("SYSTEM_PULLREQUEST_PULLREQUESTNUMBER", "")
    if not re.fullmatch(r"[1-9][0-9]*", number) or os.getenv("BUILD_SOURCEBRANCH") != f"refs/pull/{number}/merge":
        raise ValueError("expected the merge ref for the triggering GitHub PR")
    target = os.getenv("SYSTEM_PULLREQUEST_TARGETBRANCH", "")
    target = target[len("refs/heads/"):] if target.startswith("refs/heads/") else target
    if not target or target.startswith(("refs/", "-")) or target == "HEAD":
        raise ValueError("missing or invalid PR target branch")
    git("check-ref-format", f"refs/heads/{target}")

    head = git("rev-parse", "HEAD")
    if head != os.getenv("BUILD_SOURCEVERSION"):
        raise ValueError("HEAD differs from Build.SourceVersion")
    parents = git("show", "-s", "--format=%P", head).split()
    if len(parents) != 2:
        raise ValueError("tested commit must have two parents (checkout needs fetchDepth >= 2)")
    base, source = parents
    if source != os.getenv("SYSTEM_PULLREQUEST_SOURCECOMMITID"):
        raise ValueError("second parent differs from System.PullRequest.SourceCommitId")
    git("cat-file", "-e", base + "^{commit}")
    print(f"Coverage baseline: PR {number}, target {target}, tested merge {head}, target parent {base}",
          flush=True)
    return base


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    action = parser.add_mutually_exclusive_group()
    action.add_argument("--changed-files", type=Path)
    action.add_argument("--checkout", action="store_true")
    args = parser.parse_args()
    try:
        base = target_parent()
        if args.checkout:
            git("checkout", "--detach", base)
            git("submodule", "sync", "--recursive")
            git("submodule", "update", "--init", "--recursive")
        elif args.changed_files:
            files = subprocess.check_output(["git", "-c", "core.quotepath=false",
                                             "diff", "--name-only", base, "HEAD", "--"])
            args.changed_files.write_bytes(files)
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        sys.exit(f"Cannot establish PR coverage baseline: {exc}")


if __name__ == "__main__":
    main()
