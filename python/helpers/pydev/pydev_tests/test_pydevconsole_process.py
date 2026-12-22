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


@pytest.mark.skipif(sys.version_info < (3, 4), reason='The -I option of isolated mode came in Python 3.4')
def test_starts_in_isolated_mode(tmpdir):
    # PY-86589: an isolated or an embedded Python does not put the directory of the script on sys.path
    status, stderr = _run_python(['-I', os.path.join(PYDEV_DIR, 'pydevconsole.py')], str(tmpdir))
    # with no --mode, the console exits with -1 once its imports ran
    expected_status, _ = _run_python(['-c', 'import sys; sys.exit(-1)'], str(tmpdir))
    assert (status, stderr) == (expected_status, '')
