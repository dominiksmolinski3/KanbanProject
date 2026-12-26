#!/usr/bin/env python3
import json
import os
import subprocess
import sys
from datetime import datetime, timedelta, timezone

REBASE = "@dependabot rebase"
PATIENCE = timedelta(hours=1)


def gh(*args: str, token: str | None = None) -> str:
    env = {**os.environ, "GH_TOKEN": token} if token else None
    return subprocess.run(["gh", *args], check=True, capture_output=True, text=True, env=env).stdout


def when(stamp: str) -> datetime:
    return datetime.fromisoformat(stamp.replace("Z", "+00:00"))


def required_check_failed(repo: str, number: int) -> bool:
    # gh exits non-zero for pending and failed checks, and with no output before any check is reported.
    out = subprocess.run(["gh", "pr", "checks", str(number), "--repo", repo, "--required", "--json", "bucket"],
                         capture_output=True, text=True).stdout
    return any(check["bucket"] in ("fail", "cancel") for check in json.loads(out or "[]"))


def queued(repo: str) -> list[dict]:
    listing = json.loads(gh("pr", "list", "--repo", repo, "--state", "open", "--author", "app/dependabot",
                            "--limit", "100", "--json",
                            "number,autoMergeRequest,headRefOid,mergeable,comments"))
    prs = []
    for pr in sorted(listing, key=lambda pr: pr["number"]):
        if not pr["autoMergeRequest"]:
            continue
        sha = pr["headRefOid"]
        head_at = gh("api", f"repos/{repo}/commits/{sha}", "--jq", ".commit.committer.date").strip()
        asked = [when(comment["createdAt"]) for comment in pr["comments"] if comment["body"].strip() == REBASE]
        prs.append({
            "number": pr["number"],
            "behind": int(gh("api", f"repos/{repo}/compare/main...{sha}", "--jq", ".behind_by")),
            "conflicting": pr["mergeable"] == "CONFLICTING",
            "failed": required_check_failed(repo, pr["number"]),
            "head_at": when(head_at),
            "asked_at": max((at for at in asked if at > when(head_at)), default=None),
        })
    return prs


def decide(prs: list[dict], now: datetime) -> tuple[int | None, str]:
    live = [pr for pr in prs if not pr["failed"] and not pr["conflicting"]]
    for pr in live:
        if not pr["behind"] and now - pr["head_at"] < PATIENCE:
            return None, f"waiting for #{pr['number']}, which is up to date and can still merge"
        if pr["behind"] and pr["asked_at"] and now - pr["asked_at"] < PATIENCE:
            return None, f"waiting for Dependabot to rebase #{pr['number']}"
    for pr in live:
        if pr["behind"] and not pr["asked_at"]:
            return pr["number"], f"#{pr['number']} is {pr['behind']} commit(s) behind main"
    return None, "no auto-merge pull request needs a rebase"


def main() -> int:
    repo = os.environ["GH_REPO"]
    dry_run = os.environ.get("DRY_RUN") == "true"
    token = os.environ.get("PR_TOKEN")
    if not token and not dry_run:
        print("::error::the BASE_IMAGES_PR_TOKEN secret is not set; "
              "Dependabot ignores a rebase comment made with GITHUB_TOKEN")
        return 1
    number, reason = decide(queued(repo), datetime.now(timezone.utc))
    print(reason)
    if number is not None and not dry_run:
        gh("pr", "comment", str(number), "--repo", repo, "--body", REBASE, token=token)
        print(f"asked Dependabot to rebase #{number}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
