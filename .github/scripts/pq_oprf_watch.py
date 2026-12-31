"""Notify #816 when the IETF/IRTF publishes or adopts a post-quantum OPRF."""

import json
import re
import subprocess
import urllib.parse
import urllib.request

ISSUE = "repos/dominiksmolinski3/KanbanProject/issues/816"
DATATRACKER = "https://datatracker.ietf.org"
QUERIES = ({"title__icontains": "oblivious"}, {"name__icontains": "oprf"})
OPRF = re.compile(r"oblivious pseudo-?random|\boprfs?\b|\bvoprf", re.I)
POST_QUANTUM = re.compile(
    r"post-?quantum|quantum-(?:safe|resistant|secure)|lattice|\b(?:ring-|module-)?lwe\b|"
    r"isogen|csidh|ml-?kem|kyber|legendre", re.I
)
STAGES = {"individual": "an individual draft", "adopted": "adopted by a working or research group",
          "rfc": "published as an RFC"}


def api(path, *args, body=None):
    return subprocess.run(
        ["gh", "api", path, *args], input=body,
        stdout=subprocess.PIPE, encoding="utf-8", check=True,
    ).stdout


def pages(path):
    return [item for page in json.loads(api(path + "?per_page=100", "--paginate", "--slurp"))
            for item in page]


def datatracker(query):
    params = urllib.parse.urlencode({**query, "format": "json", "limit": 500})
    request = urllib.request.Request(f"{DATATRACKER}/api/v1/doc/document/?{params}",
                                     headers={"User-Agent": "pq-oprf-watch"})
    with urllib.request.urlopen(request, timeout=60) as response:
        payload = json.load(response)
    if payload["meta"]["next"]:
        raise ValueError(f"more than 500 documents match {query}; page through them")
    return payload["objects"]


def stage(document):
    if document["type"].rstrip("/").endswith("/rfc"):
        return "rfc"
    if re.match(r"draft-(?:ietf|irtf)-", document["name"]):
        return "adopted"
    return "individual"


def candidates(documents):
    found = {}
    for document in documents:
        if not re.search(r"/(?:draft|rfc)/?$", document["type"]):
            continue
        text = f"{document['title']} {document['abstract']}"
        if OPRF.search(text) and POST_QUANTUM.search(text):
            found[document["name"]] = document
    return sorted(found.values(), key=lambda document: document["name"])


def report(document):
    name = document["name"]
    link = f"{DATATRACKER}/doc/{name}/"
    return (f"[{document['title']}]({link}) (`{name}`) is {STAGES[stage(document)]}. "
            "It may be a candidate to replace the P-256 PIN evaluator. Check its status and "
            "security analysis against docs/post-quantum/pin-evaluation.md; a new evaluator "
            "is a new `PinEvaluator.VERSION`, and accounts move to it as they moved to v2.")


def check():
    if json.loads(api(ISSUE))["state"] != "open":
        print("Issue #816 is closed.")
        return
    documents = candidates(document for query in QUERIES for document in datatracker(query))
    if not documents:
        print("No post-quantum OPRF document in the datatracker.")
        return
    posted = {line for comment in pages(ISSUE + "/comments")
              if comment["user"]["login"] == "github-actions[bot]"
              for line in comment["body"].splitlines()}
    for document in documents:
        marker = f"<!-- pq-oprf-watch:{document['name']}:{stage(document)} -->"
        if marker in posted:
            continue
        api(ISSUE + "/comments", "--method", "POST", "--input", "-",
            body=json.dumps({"body": f"{report(document)}\n\n{marker}"}))
        print(f"Reported {document['name']} on #816.")


if __name__ == "__main__":
    check()
