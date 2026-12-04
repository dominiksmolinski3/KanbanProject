import json
import unittest
from unittest.mock import patch

import hybrid_mls_watch as watch


def release(tag, number, date, notes=""):
    return dict(tag_name=tag, id=number, published_at=date, body=notes, draft=False, prerelease=False)


class HybridMlsWatch(unittest.TestCase):
    def test_reads_pq_ids_and_rejects_an_unrecognized_registry(self):
        source = """export const ciphersuites = {
          MLS_128_CLASSICAL: 1,
          MLS_256_XWING_AES: 0xf00d,
          MLS_256_MLKEM768_X25519: 42,
        } as const"""
        self.assertEqual(watch.pq_suites(source), {"MLS_256_XWING_AES": 0xf00d, "MLS_256_MLKEM768_X25519": 42})
        with self.assertRaises(ValueError):
            watch.pq_suites(source.replace("42,", "suiteId,"))

    def test_catches_missed_releases_and_a_repeat_run_posts_nothing(self):
        releases = [
            release("v2.0.0", 1, "2026-11-30"),
            release("v2.0.1", 2, "2026-12-01", "Fix logging"),
            release("v2.1.0", 3, "2026-12-02"),
            release("v2.1.1", 4, "2026-12-03", "OpenMLS interoperability"),
            release("v2.2.0-rc.1", 5, "2026-12-04", "Hybrid support"),
        ]
        comments = []

        def fake_api(path, *args, body=None):
            if path == watch.ISSUE:
                return '{"state":"open"}'
            self.assertEqual(path, watch.ISSUE + "/comments")
            comments.append(dict(user={"login": "github-actions[bot]"}, **json.loads(body)))

        def suites(tag):
            return {"MLS_256_XWING_AES": 0xf00d if tag in ("v2.0.0", "v2.0.1") else 42}

        with patch.object(watch, "api", fake_api), patch.object(watch, "released_suites", suites), patch.object(
            watch, "pages", side_effect=lambda path: comments if path.endswith("/comments") else releases
        ):
            watch.check()
            watch.check()
        self.assertEqual(len(comments), 2)
        self.assertIn("0x002a", comments[0]["body"])
        self.assertIn("ts-mls-watch:4", comments[1]["body"])
