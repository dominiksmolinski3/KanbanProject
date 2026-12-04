"""Notify #816 when a stable ts-mls release changes PQ suites or announces interop."""

import json
import re
import subprocess
from functools import lru_cache

UPSTREAM = "LukaJCB/ts-mls"
ISSUE = "repos/dominiksmolinski3/KanbanProject/issues/816"
BASELINE = "v2.0.0"
SUITE_FILE = "src/crypto/ciphersuite.ts"
RELEVANT_NOTES = re.compile(
    r"\b(?:interop(?:erab\w*)?|openmls|mlspp|mls\+\+|hybrid|post[- ]?quantum|"
    r"x[- ]?wing|ml[- ]?kem|ml[- ]?dsa|pq[- ]?ciphersuites?)", re.I
)


def api(path, *args, body=None):
    return subprocess.run(
        ["gh", "api", path, *args], input=body,
        stdout=subprocess.PIPE, encoding="utf-8", check=True,
    ).stdout


def pages(path):
    return [item for page in json.loads(api(path + "?per_page=100", "--paginate", "--slurp"))
            for item in page]


def pq_suites(source):
    table = re.search(r"export const ciphersuites\s*=\s*\{([^}]+)\}", source)
    if not table:
        raise ValueError("Upstream ciphersuite registry format changed")
    suites = {}
    for row in table[1].splitlines():
        if not row.strip() or row.lstrip().startswith("//"):
            continue
        entry = re.fullmatch(r"\s*(MLS_\w+):\s*(0x[\da-fA-F]+|\d+),?\s*(?://.*)?", row)
        if not entry:
            raise ValueError("Unrecognized entry in upstream ciphersuite registry")
        if re.search(r"XWING|ML_?KEM|HYBRID|KYBER|ML_?DSA", entry[1], re.I):
            suites[entry[1]] = int(entry[2], 0)
    return suites


@lru_cache(maxsize=None)
def released_suites(tag):
    source = api(f"repos/{UPSTREAM}/contents/{SUITE_FILE}?ref={tag}",
                 "-H", "Accept: application/vnd.github.raw+json")
    return pq_suites(source)


def report(release, previous):
    tag = release["tag_name"]
    before, after = released_suites(previous), released_suites(tag)
    changes = [f"- `{name}` → `0x{value:04x}`" for name, value in sorted(after.items())
               if before.get(name) != value]
    if not changes and not RELEVANT_NOTES.search(release["body"] or ""):
        return None
    root = f"https://github.com/{UPSTREAM}"
    message = f"[ts-mls {tag}]({root}/releases/tag/{tag}) shipped. "
    if changes:
        message += f"New or renumbered PQ suites since `{previous}`:\n\n" + "\n".join(changes)
    else:
        message += "The release notes mention post-quantum cryptography or interoperability."
    return (message + f"\n\n[Tagged suite registry]({root}/blob/{tag}/{SUITE_FILE}). "
            "Check the hybrid suite and wire ID against the MLS specification, then verify key "
            "packages, Welcomes and commits with a second implementation before rollout.")


def check():
    if json.loads(api(ISSUE))["state"] != "open":
        print("Issue #816 is closed.")
        return
    stable = {}
    for release in pages(f"repos/{UPSTREAM}/releases"):
        version = re.fullmatch(r"v?(\d+)\.(\d+)\.(\d+)", release["tag_name"])
        if version and not release["draft"] and not release["prerelease"]:
            stable[tuple(map(int, version.groups()))] = release
    baseline = next(r for r in stable.values() if r["tag_name"] == BASELINE)
    releases = sorted(stable)
    candidates = [v for v in releases if stable[v]["published_at"] > baseline["published_at"]]
    if not candidates:
        print(f"No stable releases published since {BASELINE}.")
        return
    posted = {line for comment in pages(ISSUE + "/comments")
              if comment["user"]["login"] == "github-actions[bot]"
              for line in comment["body"].splitlines()}
    for version in candidates:
        release = stable[version]
        marker = f"<!-- ts-mls-watch:{release['id']} -->"
        if marker in posted:
            continue
        previous = max(v for v in releases if v < version)
        message = report(release, stable[previous]["tag_name"])
        if message:
            api(ISSUE + "/comments", "--method", "POST", "--input", "-",
                body=json.dumps({"body": f"{message}\n\n{marker}"}))
            print(f"Reported {release['tag_name']} on #816.")


if __name__ == "__main__":
    check()
