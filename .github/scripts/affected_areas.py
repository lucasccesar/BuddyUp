"""Report the monorepo checks needed for a pull request."""

import subprocess
import sys


def affected_areas(paths):
    areas = {"backend": False, "web": False, "mobile": False}
    for path in paths:
        if path.startswith("backend/"):
            areas["backend"] = True
        elif path.startswith("web/"):
            areas["web"] = True
        elif path.startswith("mobile/"):
            areas["mobile"] = True
        elif path.startswith("docs/") or path in {"README.md", "AGENTS.md", ".gitignore"}:
            continue
        else:
            return {area: True for area in areas}
    return areas


def main(base_sha, head_sha):
    changed = subprocess.check_output(
        ["git", "diff", "--name-only", "-z", "--diff-filter=ACMRTD", base_sha, head_sha]
    )
    paths = [path.decode("utf-8") for path in changed.split(b"\0") if path]
    for area, enabled in affected_areas(paths).items():
        print(f"{area}={str(enabled).lower()}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: affected_areas.py BASE_SHA HEAD_SHA")
    main(sys.argv[1], sys.argv[2])
