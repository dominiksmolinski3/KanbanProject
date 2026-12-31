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
            release("v2.0.1", 2, "2026-12-01", "* Bump @noble/post-quantum from 0.7.1 to 0.8.0 by @dependabot[bot]\n* Fix logging"),
            release("v2.1.0", 3, "2026-12-02"),
            release("v2.1.1", 4, "2026-12-03", "* Bump knip from 6.1.0 to 6.2.0\n* OpenMLS interoperability"),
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
        ), patch.object(
            watch, "fetch_json", return_value={"rev": "08", "versions": [], "objects": []}
        ):
            watch.check()
            watch.check()
        self.assertEqual(len(comments), 2)
        self.assertIn("0x002a", comments[0]["body"])
        self.assertIn("ts-mls-watch:4", comments[1]["body"])

    def test_draft_catches_up_and_skips_reported_revisions(self):
        with patch.object(watch, "fetch_json", return_value={"rev": "10", "objects": []}):
            messages = list(watch.draft_updates(set()))
            self.assertEqual(len(messages), 2)
            self.assertIn(watch.DRAFT + "-09", messages[0])
            self.assertIn(watch.DRAFT + "-10", messages[1])
            self.assertEqual(list(watch.draft_updates(set(messages[0].splitlines()))), messages[1:])

    def test_reports_the_rfc_once(self):
        published = {"rev": "08", "objects": [{"target": "/api/v1/doc/document/rfc9999/"}]}
        with patch.object(watch, "fetch_json", return_value=published):
            message, = watch.draft_updates(set())
            self.assertIn("RFC9999", message)
            self.assertEqual(list(watch.draft_updates(set(message.splitlines()))), [])

    def test_groups_stable_crates_and_only_reports_new_versions_on_rerun(self):
        def version(number, date="2026-12-18T00:00:00Z", yanked=False):
            return dict(num=number, created_at=date, yanked=yanked)

        versions = [version("0.8.4"), version("0.10.0-rc.3"), version("0.9.1", yanked=True),
                    version("0.9.0", "2026-12-17T11:16:32.591534Z")]
        provider = [version("0.5.0")]

        def metadata(url):
            return {"versions": versions if url.endswith("/openmls") else provider}

        with patch.object(watch, "fetch_json", metadata):
            crates = watch.RUST_PROJECTS["OpenMLS"]
            message, = watch.rust_updates("OpenMLS", crates, set())
            self.assertIn("openmls 0.8.4", message)
            self.assertIn("openmls_libcrux_crypto 0.5.0", message)
            self.assertEqual(message.count("<!--"), 2)
            posted = set(message.splitlines())
            self.assertEqual(list(watch.rust_updates("OpenMLS", crates, posted)), [])
            provider.append(version("0.5.1"))
            update, = watch.rust_updates("OpenMLS", crates, posted)
            self.assertIn("0.5.1", update)
            self.assertEqual(update.count("<!--"), 1)

    def test_failed_draft_check_still_checks_rust_and_triggers_alarm(self):
        with patch.object(watch, "api", return_value='{"state":"open"}'), patch.object(
            watch, "pages", return_value=[]
        ), patch.object(watch, "ts_updates", return_value=[]), patch.object(
            watch, "fetch_json", side_effect=TimeoutError
        ), patch.object(watch, "rust_updates", return_value=[]) as rust:
            with self.assertRaisesRegex(RuntimeError, watch.DRAFT):
                watch.check()
            self.assertEqual(rust.call_count, 2)
