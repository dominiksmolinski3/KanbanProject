import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
from base64 import b64decode
from datetime import datetime, timezone
from hashlib import sha256


def inner(left, right):
    return sha256(b"\x01" + left + right).digest()


def consistency_holds(first, second, proof, first_root, second_root):
    if first < 1 or first > second:
        return False
    if first == second:
        return not proof and first_root == second_root
    path = list(proof) if first & (first - 1) else [first_root, *proof]
    if not path:
        return False
    fn, sn = first - 1, second - 1
    while fn & 1:
        fn >>= 1
        sn >>= 1
    fr = tr = path[0]
    for sibling in path[1:]:
        if sn == 0:
            return False
        if fn & 1 or fn == sn:
            fr = inner(sibling, fr)
            tr = inner(sibling, tr)
            if not fn & 1:
                while not fn & 1 and fn != 0:
                    fn >>= 1
                    sn >>= 1
        else:
            tr = inner(tr, sibling)
        fn >>= 1
        sn >>= 1
    return sn == 0 and fr == first_root and tr == second_root


class Fork(Exception):
    pass


def last_recorded(path):
    if not os.path.exists(path):
        return None
    with open(path, encoding="utf-8") as handle:
        lines = [line for line in handle.read().splitlines() if line.strip()]
    return json.loads(lines[-1]) if lines else None


def record(path, head, previous, fetch_consistency, now):
    if previous:
        if head["treeSize"] < previous["treeSize"]:
            raise Fork(f"the head went back from {previous['treeSize']} to {head['treeSize']} entries")
        if head["treeSize"] == previous["treeSize"]:
            if head["rootHash"] != previous["rootHash"]:
                raise Fork(f"two different roots at {head['treeSize']} entries")
            return False
        proof = fetch_consistency(previous["treeSize"], head["treeSize"])
        if not consistency_holds(previous["treeSize"], head["treeSize"], [b64decode(p) for p in proof["proof"]],
                                 b64decode(previous["rootHash"]), b64decode(head["rootHash"])):
            raise Fork(f"the head at {head['treeSize']} entries does not extend the one at {previous['treeSize']}")
    entry = {key: head[key] for key in ("treeSize", "rootHash", "signedAt", "keyId")}
    entry["observedAt"] = now.strftime("%Y-%m-%dT%H:%M:%SZ")
    with open(path, "a", encoding="utf-8") as handle:
        handle.write(json.dumps(entry, sort_keys=True) + "\n")
    return True


def call(base, path, token=None, body=None):
    request = urllib.request.Request(
        base + path, data=None if body is None else json.dumps(body).encode(),
        headers={"Content-Type": "application/json", **({"Authorization": f"Bearer {token}"} if token else {})})
    with urllib.request.urlopen(request, timeout=30) as response:
        return json.load(response)


def main():
    base = os.environ["KEY_LOG_URL"].rstrip("/")
    out = os.environ["HEADS_FILE"]
    token = call(base, "/api/auth/login", body={
        "email": os.environ["KEY_LOG_WITNESS_EMAIL"], "password": os.environ["KEY_LOG_WITNESS_PASSWORD"]})["token"]
    try:
        head = call(base, "/api/crypto/log/head", token)
    except urllib.error.HTTPError as error:
        if error.code == 404:
            print("The server has published no head yet.")
            return 0
        raise

    def fetch(first, second):
        return call(base, "/api/crypto/log/consistency?" + urllib.parse.urlencode({"from": first, "to": second}), token)

    try:
        added = record(out, head, last_recorded(out), fetch, datetime.now(timezone.utc))
    except Fork as fork:
        print(f"::error::key log fork: {fork}")
        return 1
    print("Recorded a new head." if added else "No new head.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
