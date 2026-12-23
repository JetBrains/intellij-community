import os
from unittest import TestCase


class SpamTest(TestCase):
    def test_always_passes(self):
        pass

    def test_passes_in_first(self):
        self.assertEqual("1", os.environ["SPAM"])
