# coding=utf-8
from __future__ import unicode_literals, print_function

import os
import sys
import time

from testing import HelpersTestCase, _helpers_root, python3_only

_pydevd_root = os.path.join(_helpers_root, 'debugpy', '_vendored', 'pydevd')


class _Command(object):
    def __init__(self):
        self.after_send = []

    def call_after_send(self, callback):
        self.after_send.append(callback)


class _CommandFactory(object):
    def make_process_about_to_be_replaced_message(self):
        return _Command()


class _Writer(object):
    """A writer thread which sends each command at once, or a writer thread which a fork stopped."""

    def __init__(self, alive):
        self.alive = alive
        self.commands = []

    def is_alive(self):
        return self.alive

    def add_command(self, cmd):
        self.commands.append(cmd)
        if self.alive:
            for callback in cmd.after_send:
                callback()


class _Debugger(object):
    def __init__(self, writer):
        self.writer = writer
        self.cmd_factory = _CommandFactory()


@python3_only
class PydevdProcessReplacedTest(HelpersTestCase):
    """
    PY-87087: IPython runs `!cmd` in a child of `os.forkpty`. The child keeps the debugger of the parent,
    and its `os.execv` waited 5 seconds for a writer thread that the fork stopped.
    """

    @classmethod
    def setUpClass(cls):
        super(PydevdProcessReplacedTest, cls).setUpClass()
        sys.path.insert(0, _pydevd_root)
        import pydevd
        cls.send = staticmethod(pydevd.PyDB.send_process_about_to_be_replaced)

    @classmethod
    def tearDownClass(cls):
        sys.path.remove(_pydevd_root)
        super(PydevdProcessReplacedTest, cls).tearDownClass()

    def test_a_stopped_writer_gets_no_message_and_no_wait(self):
        writer = _Writer(alive=False)
        start = time.time()
        self.send(_Debugger(writer))
        self.assertLess(time.time() - start, 1)
        self.assertEqual([], writer.commands)

    def test_a_live_writer_sends_the_message(self):
        writer = _Writer(alive=True)
        self.send(_Debugger(writer))
        self.assertEqual(1, len(writer.commands))
