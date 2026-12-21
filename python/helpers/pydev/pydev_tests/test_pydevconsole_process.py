"""How the pydevconsole.py process starts and exits. Each test runs the console module in a new Python process."""
import os
import subprocess
import sys

import pytest

PYDEV_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def _run_python(args, cwd):
    """Runs the current Python with `args` in `cwd`. Returns (the exit status, the stderr text)."""
    process = subprocess.Popen([sys.executable] + args, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               universal_newlines=True)
    _, stderr = process.communicate()
    return process.returncode, stderr


@pytest.mark.parametrize('exit_args, expected_status, expected_stderr', [
    ('', 0, ''),
    ('None', 0, ''),
    ('3', 3, ''),
    ('"error message"', 1, 'error message\n'),
])
def test_exit_follows_the_rules_of_sys_exit(exit_args, expected_status, expected_stderr):
    # PY-65637: the console replaces sys.exit with do_exit, so do_exit prints an object that is not an integer and exits with 1
    status, stderr = _run_python(['-c', 'import pydevconsole; pydevconsole.do_exit(%s)' % exit_args], PYDEV_DIR)
    assert (status, stderr) == (expected_status, expected_stderr)

