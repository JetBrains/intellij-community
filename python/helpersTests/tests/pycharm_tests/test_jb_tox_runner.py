import os
import subprocess
import sys
import textwrap

from testing import HelpersTestCase
from testing import _helpers_pycharm_root
from testing import _helpers_root
from testing import python3_only


@python3_only
class JbToxRunnerTest(HelpersTestCase):
    @staticmethod
    def run_plugin(script):
        """
        Calls the hooks of the plugin in the order of tox
        """
        prologue = textwrap.dedent("""\
            from types import SimpleNamespace

            from tox.config.types import Command

            from _jb_tox_runner_4 import JBToxPlugin

            command = Command(["pytest", "test_example.py"])
            env = SimpleNamespace(name="py314", environment_variables={}, conf={"commands": [command]})
            plugin = JBToxPlugin()
        """)

        env = os.environ.copy()
        env["PYTHONPATH"] = os.pathsep.join([_helpers_pycharm_root, _helpers_root])

        return subprocess.run([sys.executable, "-c", prologue + textwrap.dedent(script)], capture_output=True, text=True, env=env)

    # PY-85513
    def test_runner_without_install_hook(self):
        result = self.run_plugin("""\
            plugin.tox_before_run_commands(env)
            print(command.args)
            plugin.tox_after_run_commands(env, 0, [])
            plugin.tox_env_teardown(env)
        """)

        self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
        self.assertIn("_jb_pytest_runner.py", result.stdout)
        self.assertEqual(1, result.stdout.count("##teamcity[testStarted name='py314'"), msg=result.stdout)
        self.assertEqual(1, result.stdout.count("##teamcity[testFinished name='py314'"), msg=result.stdout)
        self.assertNotIn("testFailed", result.stdout)

    def test_env_is_started_once(self):
        result = self.run_plugin("""\
            plugin.tox_on_install(env, SimpleNamespace(requirements=[]), "PythonRun", "deps")
            plugin.tox_before_run_commands(env)
            plugin.tox_after_run_commands(env, 1, [])
            plugin.tox_env_teardown(env)
        """)

        self.assertEqual(result.returncode, 0, msg=result.stdout + result.stderr)
        self.assertEqual(1, result.stdout.count("##teamcity[testStarted name='py314'"), msg=result.stdout)
        self.assertEqual(1, result.stdout.count("##teamcity[testFailed name='py314'"), msg=result.stdout)
