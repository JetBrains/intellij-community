import os
import re
import subprocess
import sys
import textwrap
import unittest

from testing import HelpersTestCase
from testing import _helpers_pycharm_root
from testing import python3_only


@python3_only
class TeamcityPluginTest(HelpersTestCase):
    @staticmethod
    def run_pytest(test_file, extra_args=None):
        args = [sys.executable, "-m", "pytest", "-p", "teamcity.pytest_plugin", "--teamcity"]
        if extra_args:
            args.extend(extra_args)
        args.append(test_file)

        env = os.environ.copy()
        env["PYTHONPATH"] = _helpers_pycharm_root

        return subprocess.run(args, capture_output=True, text=True, env=env)

    # PY-84850
    def test_teamcity_plugin_with_xdist(self):
        test_file = os.path.join(self.temp_dir, "test_example.py")
        with open(test_file, "w") as f:
            f.write(textwrap.dedent("""\
                def test_example_1():
                    assert 1 + 1 == 2

                def test_example_2():
                    assert 2 * 2 == 4

                def test_example_3():
                    assert 3 - 1 == 2
            """))

        result = self.run_pytest(test_file, extra_args=["-n", "2"])

        self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
        self.assertIn("##teamcity[testStarted", result.stdout)
        self.assertIn("##teamcity[testFinished", result.stdout)

    # PY-84850
    def test_teamcity_plugin_without_xdist(self):
        test_file = os.path.join(self.temp_dir, "test_basic.py")
        with open(test_file, "w") as f:
            f.write(textwrap.dedent("""\
                def test_basic():
                    assert True
            """))

        result = self.run_pytest(test_file)

        self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
        self.assertIn("##teamcity[testStarted", result.stdout)
        self.assertIn("##teamcity[testFinished", result.stdout)

    def run_fixture_test(self, source, extra_args=None):
        """
        :return: the result of the run and [(message name, test name, attributes)]
        """
        test_file = os.path.join(self.temp_dir, "test_fixture.py")
        with open(test_file, "w") as f:
            f.write(textwrap.dedent(source))

        result = self.run_pytest(test_file, extra_args)
        messages = []
        for name, attributes in re.findall(r"##teamcity\[(test\w+) (.*)]", result.stdout):
            attributes = dict(re.findall(r"(\w+)='((?:\|.|[^'|])*)'", attributes))
            if "name" in attributes:
                messages.append((name, attributes["name"].rsplit(".", 1)[-1], attributes))
        return result, messages

    def check_fixture_time_in_duration(self, extra_args=None):
        result, messages = self.run_fixture_test("""\
            import time
            import pytest

            @pytest.fixture
            def slow_setup():
                time.sleep(0.5)

            @pytest.fixture
            def slow_teardown():
                yield
                time.sleep(0.5)

            def test_setup(slow_setup):
                pass

            def test_teardown(slow_teardown):
                pass

            def test_failed(slow_setup, slow_teardown):
                assert False

            def test_skipped(slow_setup, slow_teardown):
                pytest.skip()

            def test_fast():
                pass
        """, extra_args)

        durations = {test: int(attributes["duration"]) for name, test, attributes in messages if name == "testFinished"}
        self.assertEqual({"test_setup", "test_teardown", "test_failed", "test_skipped", "test_fast"}, set(durations),
                         msg=result.stdout + result.stderr)
        self.assertGreaterEqual(durations["test_setup"], 500)
        self.assertGreaterEqual(durations["test_teardown"], 500)
        self.assertGreaterEqual(durations["test_failed"], 1000)
        self.assertGreaterEqual(durations["test_skipped"], 1000)
        self.assertLess(durations["test_fast"], 500)

    # PY-77256
    def test_duration_includes_fixtures(self):
        self.check_fixture_time_in_duration()

    # PY-77256
    def test_duration_includes_fixtures_with_xdist(self):
        self.check_fixture_time_in_duration(["-n", "2"])

    # PY-77256
    def test_failed_teardown_is_separate_test(self):
        _, messages = self.run_fixture_test("""\
            import pytest

            @pytest.fixture
            def bad_teardown():
                yield
                raise ValueError()

            def test_passed(bad_teardown):
                pass

            def test_failed(bad_teardown):
                assert False
        """)

        self.assertEqual([
            ("testStarted", "test_passed"),
            ("testFinished", "test_passed"),
            ("testStarted", "test_passed_teardown"),
            ("testFailed", "test_passed_teardown"),
            ("testFinished", "test_passed_teardown"),
            ("testStarted", "test_failed"),
            ("testFailed", "test_failed"),
            ("testFinished", "test_failed"),
            ("testStarted", "test_failed_teardown"),
            ("testFailed", "test_failed_teardown"),
            ("testFinished", "test_failed_teardown"),
        ], [(name, test) for name, test, _ in messages])

    # PY-77256
    def test_interrupted_teardown_keeps_outcome(self):
        result, messages = self.run_fixture_test("""\
            import pytest

            @pytest.fixture
            def interrupted():
                yield
                raise KeyboardInterrupt()

            def test_failed(interrupted):
                assert False
        """)

        self.assertEqual([
            ("testStarted", "test_failed"),
            ("testFailed", "test_failed"),
            ("testFinished", "test_failed"),
        ], [(name, test) for name, test, _ in messages], msg=result.stdout + result.stderr)
