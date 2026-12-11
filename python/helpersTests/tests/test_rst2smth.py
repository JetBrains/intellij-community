# coding=utf-8
from __future__ import unicode_literals, print_function

import os
import sys

from testing import HelpersTestCase, _helpers_root


class Rst2SmthTest(HelpersTestCase):
    def test_renders_without_pythonpath(self):
        """The helper finds the bundled docutils itself, so the IDE runs it with the PYTHONPATH of the user (PY-94822)."""
        helper_path = os.path.join(_helpers_root, 'rest_runners', 'rst2smth.py')
        result = self.run_process([sys.executable, helper_path, 'rst2html'],
                                  input='Title\n=====\n\nSome *text*.\n',
                                  env={'PYTHONPATH': None})
        self.assertEqual('', result.stderr)
        self.assertIn('<em>text</em>', result.stdout)
