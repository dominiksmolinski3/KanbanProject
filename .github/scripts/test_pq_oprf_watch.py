import json
import unittest
from unittest.mock import patch

import pq_oprf_watch as watch


def document(name, title, abstract="", kind="draft"):
    return dict(name=name, title=title, abstract=abstract, type=f"/api/v1/name/doctypename/{kind}/")


CLASSICAL = document("rfc9497", "Oblivious Pseudorandom Functions (OPRFs) Using Prime-Order Groups", kind="rfc")
OHTTP = document("draft-ietf-ohai-ohttp", "Oblivious HTTP", "post-quantum key configuration")
SLIDES = document("slides-120-cfrg-pq-oprf", "Lattice OPRF", kind="slides")
LATTICE = document("draft-doe-cfrg-lattice-oprf", "A Lattice-Based Oblivious Pseudorandom Function",
                   "Built on module-LWE.")


class PqOprfWatch(unittest.TestCase):
    def test_keeps_only_post_quantum_oprf_drafts_and_rfcs(self):
        self.assertEqual(watch.candidates([CLASSICAL, OHTTP, SLIDES, LATTICE, LATTICE]), [LATTICE])

    def test_tells_the_stages_apart(self):
        self.assertEqual(watch.stage(LATTICE), "individual")
        self.assertEqual(watch.stage(dict(LATTICE, name="draft-irtf-cfrg-lattice-oprf")), "adopted")
        self.assertEqual(watch.stage(CLASSICAL), "rfc")

    def test_reports_each_stage_once_and_a_repeat_run_posts_nothing(self):
        tracker = [CLASSICAL, LATTICE]
        comments = []

        def fake_api(path, *args, body=None):
            if path == watch.ISSUE:
                return '{"state":"open"}'
            self.assertEqual(path, watch.ISSUE + "/comments")
            comments.append(dict(user={"login": "github-actions[bot]"}, **json.loads(body)))

        with patch.object(watch, "api", fake_api), patch.object(
            watch, "datatracker", lambda query: tracker
        ), patch.object(watch, "pages", lambda path: comments):
            watch.check()
            watch.check()
            tracker.append(dict(LATTICE, name="draft-irtf-cfrg-lattice-oprf"))
            watch.check()
        self.assertEqual(len(comments), 2)
        self.assertIn("pq-oprf-watch:draft-doe-cfrg-lattice-oprf:individual", comments[0]["body"])
        self.assertIn("adopted by a working or research group", comments[1]["body"])


if __name__ == "__main__":
    unittest.main()
