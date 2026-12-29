import re
import unittest
from pathlib import Path

ANSIBLE = Path(__file__).resolve().parents[2] / "ansible"


def galaxy() -> dict[str, str]:
    text = (ANSIBLE / "requirements.yml").read_text(encoding="utf-8")
    return dict(re.findall(r"- name: (\S+)\s+version: (\S+)", text))


def github() -> dict[str, str]:
    text = (ANSIBLE / "requirements-github.yml").read_text(encoding="utf-8")
    return dict(re.findall(r"/([\w.]+)\.git\s+type: git\s+version: [0-9a-f]{40}  # (\S+)", text))


class FallbackMatchesGalaxy(unittest.TestCase):
    def test_every_galaxy_pin_has_the_same_release_in_the_fallback(self):
        pins = galaxy()
        self.assertTrue(pins)
        self.assertEqual(pins, {name: version for name, version in github().items() if name in pins})


if __name__ == "__main__":
    unittest.main()
