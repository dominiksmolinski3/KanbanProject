import json
import os
import tempfile
import unittest
from base64 import b64decode, b64encode
from datetime import datetime, timezone
from hashlib import sha256

import key_log_witness as witness

LEAVES = [sha256(b"\x00" + bytes([i])).digest() for i in range(7)]


def root(leaves):
    if len(leaves) == 1:
        return leaves[0]
    split = 1 << ((len(leaves) - 1).bit_length() - 1)
    return witness.inner(root(leaves[:split]), root(leaves[split:]))


def subproof(m, leaves, complete):
    n = len(leaves)
    if m == n:
        return [] if complete else [root(leaves)]
    split = 1 << ((n - 1).bit_length() - 1)
    if m <= split:
        return subproof(m, leaves[:split], complete) + [root(leaves[split:])]
    return subproof(m - split, leaves[split:], False) + [root(leaves[:split])]


def head(size):
    return {"treeSize": size, "rootHash": b64encode(root(LEAVES[:size])).decode(), "signedAt": "2026-12-09T10:00:00Z",
            "keyId": "0011223344556677"}


def proof_between(first, second):
    return {"proof": [b64encode(p).decode() for p in subproof(first, LEAVES[:second], True)]}


NOW = datetime(2026, 12, 9, 12, 0, tzinfo=timezone.utc)


class WitnessTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.path = os.path.join(self.directory.name, "heads.jsonl")

    def fetch(self, first, second):
        return proof_between(first, second)

    def test_consistency_proofs_hold_for_every_pair_and_fail_for_a_wrong_root(self):
        for second in range(1, 8):
            for first in range(1, second + 1):
                proof = [b64decode(p) for p in proof_between(first, second)["proof"]]
                if first == second:
                    proof = []
                self.assertTrue(witness.consistency_holds(first, second, proof, root(LEAVES[:first]), root(LEAVES[:second])))
                self.assertFalse(witness.consistency_holds(first, second, proof, root(LEAVES[1:first + 1]) if first < 7 else b"x",
                                                           root(LEAVES[:second])))

    def test_the_first_head_is_recorded_and_a_repeat_is_not(self):
        self.assertTrue(witness.record(self.path, head(3), witness.last_recorded(self.path), self.fetch, NOW))
        self.assertFalse(witness.record(self.path, head(3), witness.last_recorded(self.path), self.fetch, NOW))
        with open(self.path, encoding="utf-8") as handle:
            lines = handle.read().splitlines()
        self.assertEqual(len(lines), 1)
        self.assertEqual(json.loads(lines[0])["observedAt"], "2026-12-09T12:00:00Z")

    def test_a_head_that_extends_the_last_one_is_appended(self):
        witness.record(self.path, head(3), None, self.fetch, NOW)
        self.assertTrue(witness.record(self.path, head(7), witness.last_recorded(self.path), self.fetch, NOW))
        self.assertEqual(witness.last_recorded(self.path)["treeSize"], 7)

    def test_a_fork_is_refused_and_nothing_is_written(self):
        witness.record(self.path, head(3), None, self.fetch, NOW)
        forged = head(7)
        forged["rootHash"] = b64encode(b"\x09" * 32).decode()
        with self.assertRaises(witness.Fork):
            witness.record(self.path, forged, witness.last_recorded(self.path), self.fetch, NOW)
        same_size = head(3)
        same_size["rootHash"] = forged["rootHash"]
        with self.assertRaises(witness.Fork):
            witness.record(self.path, same_size, witness.last_recorded(self.path), self.fetch, NOW)
        with self.assertRaises(witness.Fork):
            witness.record(self.path, head(2), witness.last_recorded(self.path), self.fetch, NOW)
        self.assertEqual(witness.last_recorded(self.path)["treeSize"], 3)

    def test_a_missing_file_has_no_last_head(self):
        self.assertIsNone(witness.last_recorded(self.path))


if __name__ == "__main__":
    unittest.main()
