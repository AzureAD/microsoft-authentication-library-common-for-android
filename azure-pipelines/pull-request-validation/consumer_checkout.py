"""Select a consumer from its origin; install the Common revision under test."""

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys


MODULE = {"msal": "msal", "broker": "AADAuthenticator"}
VERSION = r"[0-9]+\.[0-9]+\.[0-9]+"
SHA = r"[0-9a-f]{40}"


def git(*args, cwd=None):
    return subprocess.check_output(["git", *args], cwd=cwd, text=True, encoding="utf-8").strip()


def resolve(consumer):
    if os.environ["BUILD_REASON"] != "PullRequest":
        print("Non-PR run: using the dev consumer resource revision.")
        return git("rev-parse", "HEAD")
    target = os.environ["SYSTEM_PULLREQUEST_TARGETBRANCH"].removeprefix("refs/heads/")
    if target == "dev":
        return git("rev-parse", "HEAD")

    match = re.fullmatch(rf"((?:working/)?release)/({VERSION})", target)
    if not match:
        raise ValueError("Unsupported Common PR target; expected dev or a versioned release target.")
    family, version = match.groups()
    namespace = "refs/ci/consumer"
    git("fetch", "--quiet", "--no-tags", "--prune", "--depth=1", "--filter=blob:none", "origin",
        f"+refs/heads/{family}/*:{namespace}/*")
    refs = git("for-each-ref", "--format=%(refname) %(objectname)", namespace)
    matches = []
    path = f"{MODULE[consumer]}/build.gradle"
    # Release automation writes a literal commonVersion in the consumer module.
    pin = re.compile(r"""^\s*def\s+commonVersion\s*=\s*["']([^"']+)["']\s*(?://.*)?$""", re.M)
    for line in refs.splitlines():
        ref, sha = line.split()
        name = ref.removeprefix(namespace + "/")
        if not re.fullmatch(VERSION, name) or not git("ls-tree", sha, "--", path):
            continue
        pins = pin.findall(git("show", f"{sha}:{path}"))
        if any(re.fullmatch(re.escape(version) + r"(?:-RC[0-9]+)?", v) for v in pins):
            if len(pins) != 1:
                raise ValueError(f"ambiguous commonVersion declarations in {family}/{name}")
            matches.append((f"{family}/{name}", sha))
    if len(matches) != 1:
        names = ", ".join(name for name, _ in matches) or "none"
        raise ValueError(f"Missing or ambiguous {consumer} release for Common {version}; "
                         f"{family} branches declaring a matching {path} pin: {names}")
    name, sha = matches[0]
    print(f"Selected {consumer} {name} ({sha}) for Common {target}.")
    return sha


def prepare(revision, tested_repo):
    if not re.fullmatch(SHA, revision):
        raise ValueError("Expected an immutable consumer commit SHA.")
    if git("rev-parse", "HEAD") != revision:
        git("fetch", "--no-tags", "--depth=1", "origin", revision)
        git("checkout", "--detach", revision)
    if not git("ls-tree", "HEAD", "--", "common").startswith("160000 commit "):
        raise ValueError("Consumer does not pin a Common submodule at common/.")
    git("submodule", "sync", "--recursive")
    git("submodule", "update", "--init", "--recursive")
    common = Path("common")
    if os.environ["BUILD_REASON"] == "PullRequest":
        sha = os.environ["BUILD_SOURCEVERSION"]
        if (not re.fullmatch(SHA, sha)
                or not re.fullmatch(r"refs/pull/[0-9]+/merge", os.environ["BUILD_SOURCEBRANCH"])
                or git("rev-parse", "HEAD", cwd=tested_repo) != sha
                or len(git("show", "-s", "--format=%P", sha, cwd=tested_repo).split()) != 2):
            raise ValueError("Self checkout is not the tested two-parent PR merge.")
        git("fetch", "--no-tags", "--update-shallow", str(tested_repo.resolve()), "HEAD", cwd=common)
    elif os.environ.get("COMMONBRANCHNAME"):
        branch = os.environ["COMMONBRANCHNAME"].removeprefix("refs/heads/")
        ref = f"refs/heads/{branch}"
        git("check-ref-format", ref)
        git("fetch", "--no-tags", "origin", ref, cwd=common)
        sha = git("rev-parse", "FETCH_HEAD", cwd=common)
    else:
        print("No manual Common override: using the selected consumer's pinned Common.")
        sha = git("rev-parse", "HEAD", cwd=common)
    git("checkout", "--detach", sha, cwd=common)
    if git("rev-parse", "HEAD", cwd=common) != sha:
        raise ValueError("Common checkout does not match the selected commit.")
    print(f"Building consumer {revision} with Common {sha}.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("resolve").add_argument("consumer", choices=MODULE)
    checkout = commands.add_parser("prepare")
    checkout.add_argument("revision")
    checkout.add_argument("tested_repo", type=Path)
    args = parser.parse_args()
    try:
        if args.command == "resolve":
            sha = resolve(args.consumer)
            print(f"##vso[task.setvariable variable=revision;isOutput=true]{sha}")
        else:
            prepare(args.revision, args.tested_repo)
    except (ValueError, KeyError, subprocess.CalledProcessError) as error:
        sys.exit(str(error))
