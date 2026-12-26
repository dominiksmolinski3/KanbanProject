import unittest
from datetime import datetime, timedelta, timezone

from dependabot_queue import PATIENCE, decide

NOW = datetime(2026, 12, 26, 12, 0, tzinfo=timezone.utc)
RECENT = NOW - timedelta(minutes=5)
STALE = NOW - PATIENCE - timedelta(minutes=1)


def pr(number, behind=1, conflicting=False, failed=False, head_at=STALE, asked_at=None):
    return {"number": number, "behind": behind, "conflicting": conflicting, "failed": failed,
            "head_at": head_at, "asked_at": asked_at}


def chosen(*prs):
    return decide(list(prs), NOW)[0]


class Decide(unittest.TestCase):
    def test_asks_for_the_oldest_pull_request_that_is_behind(self):
        self.assertEqual(953, chosen(pr(953), pr(956)))

    def test_waits_while_an_up_to_date_one_can_still_merge(self):
        self.assertIsNone(chosen(pr(953), pr(956, behind=0, head_at=RECENT)))

    def test_stops_waiting_for_an_up_to_date_one_that_never_merges(self):
        self.assertEqual(953, chosen(pr(953), pr(956, behind=0, head_at=STALE)))

    def test_waits_for_a_rebase_it_has_asked_for(self):
        self.assertIsNone(chosen(pr(953), pr(956, asked_at=RECENT)))

    def test_passes_over_one_dependabot_never_rebased(self):
        self.assertEqual(956, chosen(pr(953, asked_at=STALE), pr(956)))

    def test_a_red_or_conflicting_one_does_not_hold_up_the_rest(self):
        self.assertEqual(956, chosen(pr(951, failed=True), pr(952, conflicting=True), pr(956)))
        self.assertEqual(956, chosen(pr(953, behind=0, failed=True, head_at=RECENT), pr(956)))

    def test_has_nothing_to_do_when_nothing_is_behind(self):
        self.assertIsNone(chosen())
        self.assertIsNone(chosen(pr(953, behind=0)))


if __name__ == "__main__":
    unittest.main()
