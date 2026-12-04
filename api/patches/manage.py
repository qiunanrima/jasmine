"""Export API overlays with a temporary index, or apply them to fresh CI checkouts."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile


HERE = Path(__file__).resolve().parent


def git(root, *args, env=None):
    return subprocess.check_output(
        ["git", "-C", str(root), *args], env=env, stderr=subprocess.PIPE,
    )


def export(entry, sources):
    root = sources / entry["name"]
    with tempfile.TemporaryDirectory(prefix="api-overlay-") as temporary:
        env = dict(os.environ, GIT_INDEX_FILE=str(Path(temporary) / "index"))
        git(root, "read-tree", entry["base"], env=env)
        git(root, "add", "-A", "--", *entry["paths"], env=env)
        patch = git(
            root, "diff", "--cached", "--binary", "--full-index",
            "--no-ext-diff", "--no-renames", entry["base"], env=env,
        )
        entry["tree"] = git(root, "write-tree", env=env).decode().strip()
    entry["patch"] = entry["name"] + ".patch"
    entry["sha256"] = hashlib.sha256(patch).hexdigest()
    (HERE / entry["patch"]).write_bytes(patch)
    print(f"EXPORTED {entry['name']} tree={entry['tree']} bytes={len(patch)}", flush=True)


def apply(entry, sources):
    root = sources / entry["name"]
    patch = HERE / entry["patch"]
    if hashlib.sha256(patch.read_bytes()).hexdigest() != entry["sha256"]:
        raise RuntimeError(f"Patch SHA-256 mismatch: {patch}")
    actual = git(root, "rev-parse", "HEAD").decode().strip()
    if actual != entry["base"]:
        raise RuntimeError(f"{root}: expected base {entry['base']}, got {actual}")
    if git(root, "status", "--porcelain", "--untracked-files=all").strip():
        raise RuntimeError(f"{root}: apply requires a clean checkout")
    git(root, "apply", "--check", "--index", str(patch))
    git(root, "apply", "--index", str(patch))
    actual = git(root, "write-tree").decode().strip()
    if actual != entry["tree"]:
        raise RuntimeError(f"{root}: expected tree {entry['tree']}, got {actual}")
    print(f"VERIFIED {entry['name']} base={entry['base']} tree={actual}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("export", "apply"))
    parser.add_argument("sources", type=Path, help="Directory containing the four API repositories")
    args = parser.parse_args()
    manifest_path = HERE / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest["version"] != 1:
        raise RuntimeError("Unsupported API manifest version")
    for entry in manifest["repositories"]:
        (export if args.operation == "export" else apply)(entry, args.sources.resolve())
    if args.operation == "export":
        manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
