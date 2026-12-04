"""Materialize a clean source snapshot and apply CI API overlays for verification."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile

from manage import HERE, git


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("destination", type=Path, help="New directory outside the App repository")
    parser.add_argument("--api-sources", type=Path, default=HERE.parents[2], help="Local API Git repositories")
    args = parser.parse_args()
    app = HERE.parents[1]
    destination = args.destination.resolve()
    if destination.exists() or destination.is_relative_to(app):
        raise RuntimeError("Destination must be new and outside the App repository")
    # Include reviewed working changes, but no ignored caches or build outputs.
    with tempfile.TemporaryDirectory(prefix="ci-source-snapshot-") as temporary:
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(temporary) / "index"))
        git(app, "read-tree", "HEAD", env=env)
        git(app, "add", "-A", env=env)
        tree = git(app, "write-tree", env=env).decode().strip()
        archive = Path(temporary) / "app.tar"
        with archive.open("wb") as output:
            subprocess.run(["git", "-C", str(app), "archive", tree], stdout=output, check=True)
        destination.mkdir(parents=True)
        with tarfile.open(archive) as source:
            source.extractall(destination, filter="data")
    git(destination, "init", "--quiet")
    git(destination, "config", "core.autocrlf", "false")
    git(destination, "add", "-A")
    git(
        destination, "-c", "user.name=CI verification", "-c", "user.email=ci@example.invalid",
        "commit", "--quiet", "-m", "Local CI verification snapshot",
    )
    print(f"APP SNAPSHOT tree={tree} directory={destination}", flush=True)
    manifest = json.loads((HERE / "manifest.json").read_text(encoding="utf-8"))
    for entry in manifest["repositories"]:
        target = destination / "_api" / entry["name"]
        subprocess.run(
            ["git", "clone", "--quiet", "--no-local", "--no-checkout",
             str(args.api_sources.resolve() / entry["name"]), str(target)], check=True,
        )
        git(target, "config", "core.autocrlf", "false")
        git(target, "checkout", "--quiet", "--detach", entry["base"])
    subprocess.run(
        [sys.executable, str(destination / "api/patches/manage.py"), "apply", str(destination / "_api")],
        check=True,
    )
    print("READY: clean App source and verified CI APIs; no project build outputs copied", flush=True)


if __name__ == "__main__":
    main()
