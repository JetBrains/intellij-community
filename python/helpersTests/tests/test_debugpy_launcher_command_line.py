# coding=utf-8
from __future__ import unicode_literals, print_function

import sys

from testing import HelpersTestCase, _helpers_root, python3_only


@python3_only
class DebugpyLauncherCommandLineTest(HelpersTestCase):
    """
    PY-91726: the debugpy launcher shows the command line of the debuggee in the console, as pydevd does.
    The adapter access token is a secret, so the console line hides it.
    """

    @classmethod
    def setUpClass(cls):
        super(DebugpyLauncherCommandLineTest, cls).setUpClass()
        sys.path.insert(0, _helpers_root)
        from debugpy.launcher import debuggee
        cls.debuggee = debuggee

    @classmethod
    def tearDownClass(cls):
        sys.path.remove(_helpers_root)
        super(DebugpyLauncherCommandLineTest, cls).tearDownClass()

    def test_the_command_line_hides_the_adapter_access_token(self):
        line = self.debuggee.console_command_line([
            '/venv/bin/python', '/helpers/debugpy', '--connect', '127.0.0.1:5678',
            '--adapter-access-token', 'secret', 'main.py',
        ])
        self.assertNotIn('secret', line)
        self.assertIn('--adapter-access-token', line)
        self.assertTrue(line.startswith('/venv/bin/python /helpers/debugpy --connect 127.0.0.1:5678'), line)
        self.assertTrue(line.endswith('main.py'), line)

    def test_the_command_line_quotes_an_argument_with_a_space(self):
        line = self.debuggee.console_command_line(['/venv/bin/python', 'main.py', 'a b'])
        expected = '"a b"' if sys.platform == 'win32' else "'a b'"
        self.assertTrue(line.endswith(expected), line)

    def test_the_command_line_of_the_launcher_stays_unchanged(self):
        cmdline = ['/venv/bin/python', '--adapter-access-token', 'secret']
        self.debuggee.console_command_line(cmdline)
        self.assertEqual('secret', cmdline[2], 'The launcher starts the debuggee with the real token')
