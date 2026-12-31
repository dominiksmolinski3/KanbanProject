"""Track hybrid MLS implementations and IETF suite revisions for #816."""

import json
import re
import subprocess
import urllib.request
from datetime import datetime
from functools import lru_cache

UPSTREAM = "LukaJCB/ts-mls"
ISSUE = "repos/dominiksmolinski3/KanbanProject/issues/816"
BASELINE = "v2.0.0"
SUITE_FILE = "src/crypto/ciphersuite.ts"
DRAFT = "draft-ietf-mls-pq-ciphersuites"
DRAFT_BASELINE = 8
DATATRACKER = "https://datatracker.ietf.org"
# Publication cutoff includes the AWS-LC 0.28.2 release. Watch backports too.
RUST_BASELINE = datetime.fromisoformat("2026-12-17T11:16:32.591534+00:00")
RUST_PROJECTS = {
    "OpenMLS": ("openmls", "openmls_libcrux_crypto"),
    "mls-rs": ("mls-rs", "mls-rs-crypto-awslc"),
}
USER_AGENT = "hybrid-mls-watch (https://github.com/dominiksmolinski3/KanbanProject)"
RELEVANT_NOTES = re.compile(
    r"\b(?:interop(?:erab\w*)?|openmls|mlspp|mls\+\+|hybrid|post[- ]?quantum|"
    r"x[- ]?wing|ml[- ]?kem|ml[- ]?dsa|pq[- ]?ciphersuites?)", re.I
)
DEPENDENCY_BUMP = re.compile(r"^\W*Bump \S+ from .*$", re.M)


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
    if not changes and not RELEVANT_NOTES.search(DEPENDENCY_BUMP.sub("", release["body"] or "")):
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


def ts_updates(posted):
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
    for version in candidates:
        release = stable[version]
        marker = f"<!-- ts-mls-watch:{release['id']} -->"
        if marker in posted:
            continue
        previous = max(v for v in releases if v < version)
        message = report(release, stable[previous]["tag_name"])
        if message:
            yield f"{message}\n\n{marker}"


def fetch_json(url):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def draft_updates(posted):
    document = fetch_json(f"{DATATRACKER}/api/v1/doc/document/{DRAFT}/?format=json")
    latest = int(document["rev"])
    for revision in range(DRAFT_BASELINE + 1, latest + 1):
        name = f"{DRAFT}-{revision:02d}"
        marker = f"<!-- hybrid-mls-watch:{name} -->"
        if marker not in posted:
            yield (f"[{name}]({DATATRACKER}/doc/html/{name}) is available. "
                   "Review hybrid suite IDs, HPKE parameters and signature requirements "
                   f"against the implementations before interoperability testing.\n\n{marker}")
    published = fetch_json(f"{DATATRACKER}/api/v1/doc/relateddocument/?format=json"
                           f"&source__name={DRAFT}&relationship=became_rfc")
    for relation in published["objects"]:
        rfc = relation["target"].rstrip("/").rsplit("/", 1)[-1]
        marker = f"<!-- hybrid-mls-watch:{rfc} -->"
        if marker not in posted:
            yield (f"{DRAFT} is now [{rfc.upper()}]({DATATRACKER}/doc/{rfc}/), so its suites are final. "
                   "Look again at docs/post-quantum/group-authentication.md.\n\n" + marker)


def rust_updates(project, crates, posted):
    releases, markers = [], []
    for crate in crates:
        metadata = fetch_json(f"https://crates.io/api/v1/crates/{crate}")
        for version in metadata["versions"]:
            number = version["num"]
            if version["yanked"] or not re.fullmatch(r"\d+\.\d+\.\d+", number):
                continue
            marker = f"<!-- hybrid-mls-watch:{crate}:{number} -->"
            if datetime.fromisoformat(version["created_at"].replace("Z", "+00:00")) <= RUST_BASELINE or marker in posted:
                continue
            releases.append(f"- [{crate} {number}](https://docs.rs/crate/{crate}/{number}/source/)")
            markers.append(marker)
    if releases:
        yield (f"Stable {project} releases to check for hybrid MLS interoperability:\n\n"
               + "\n".join(releases)
               + "\n\nCheck the provider and feature flags against the "
               f"[current draft]({DATATRACKER}/doc/{DRAFT}/). Verify KeyPackages, Welcomes "
               "and commits with ts-mls before rollout.\n\n" + "\n".join(markers))


def check():
    if json.loads(api(ISSUE))["state"] != "open":
        print("Issue #816 is closed.")
        return
    posted = {line for comment in pages(ISSUE + "/comments")
              if comment["user"]["login"] == "github-actions[bot]"
              for line in comment["body"].splitlines()}
    sources = {"ts-mls": ts_updates(posted), DRAFT: draft_updates(posted)}
    for project, crates in RUST_PROJECTS.items():
        sources[project] = rust_updates(project, crates, posted)
    failures = []
    for name, updates in sources.items():
        try:
            for message in updates:
                api(ISSUE + "/comments", "--method", "POST", "--input", "-",
                    body=json.dumps({"body": message}))
                print(f"Reported {name} on #816.")
        except Exception as error:
            print(f"{name} check failed: {error}")
            failures.append(name)
    if failures:
        raise RuntimeError("Failed to check " + ", ".join(failures))


if __name__ == "__main__":
    check()
