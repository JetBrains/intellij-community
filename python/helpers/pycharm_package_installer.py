#!/usr/bin/env python3
r"""
This script will install Package and its dependencies in an isolated fashion.

It will perform the following steps:
    * Create a new virtual environment using the built-in venv module, or the virtualenv zipapp if venv is unavailable.
      This will be created at a platform-specific path:
        - `~/Library/Application Support/package_name` on macOS
        - `$XDG_DATA_HOME/package_name` on Linux/Unix (`$XDG_DATA_HOME` is `~/.local/share` if unset)
        - `%APPDATA%\package_name` on Windows
    * Update pip inside the virtual environment to avoid bugs in older versions.
    * Install the latest (or a given) version of package inside this virtual environment using pip.
    * Install a script into a platform-specific path:
        - `~/.local/bin` on Unix
        - `%APPDATA%\Python\Scripts` on Windows
    * Upon failure, write an error log to `package-installer-error-<hash>.log and restore any previous environment.

This script performs minimal magic, and should be relatively stable. However, it is optimized for interactive developer
use and trivial pipelines. If you are considering using this script in production, you should consider manually-managed
installs, or use of pipx as alternatives to executing arbitrary, unversioned code from the internet. If you prefer this
script to alternatives, consider maintaining a local copy as part of your infrastructure.
"""  # noqa: E501
import sys

# Eager version check so we fail nicely before possible syntax errors
if sys.version_info < (3, 6):  # noqa: UP036
    sys.stdout.write("Installer requires Python 3.6 or newer to run!\n")
    sys.exit(1)

import argparse
import base64
import os
import shutil
import subprocess
import sysconfig
import tempfile

from contextlib import contextmanager
from pathlib import Path
from typing import Optional
from urllib.request import Request
from urllib.request import urlopen
from enum import Enum

SHELL = os.getenv("SHELL", "")
WINDOWS = sys.platform.startswith("win") or (sys.platform == "cli" and os.name == "nt")
MINGW = sysconfig.get_platform().startswith("mingw")
MACOS = sys.platform == "darwin"

class PipRunCommand(Enum):
    PIP = ("-m", "pip")
    WHL = (f"pip-25.0.1-py3-none-any.whl{os.sep}pip", )

def data_dir(package_dir_name) -> Path:
    if WINDOWS:
        base_dir = Path(_get_win_folder("CSIDL_APPDATA"))
    elif MACOS:
        base_dir = Path("~/Library/Application Support").expanduser()
    else:
        base_dir = Path(os.getenv("XDG_DATA_HOME", "~/.local/share")).expanduser()

    base_dir = base_dir.resolve()
    return base_dir / package_dir_name

def bin_dir() -> Path:
    if WINDOWS and not MINGW:
        return Path(_get_win_folder("CSIDL_APPDATA")) / "Python/Scripts"
    else:
        return Path("~/.local/bin").expanduser()

def _get_win_folder_from_registry(csidl_name):
    import winreg as _winreg

    shell_folder_name = {
        "CSIDL_APPDATA": "AppData",
        "CSIDL_COMMON_APPDATA": "Common AppData",
        "CSIDL_LOCAL_APPDATA": "Local AppData",
    }[csidl_name]

    key = _winreg.OpenKey(
        _winreg.HKEY_CURRENT_USER,
        r"Software\Microsoft\Windows\CurrentVersion\Explorer\Shell Folders",
    )
    path, _ = _winreg.QueryValueEx(key, shell_folder_name)

    return path

def _get_win_folder_with_ctypes(csidl_name):
    import ctypes

    csidl_const = {
        "CSIDL_APPDATA": 26,
        "CSIDL_COMMON_APPDATA": 35,
        "CSIDL_LOCAL_APPDATA": 28,
    }[csidl_name]

    buf = ctypes.create_unicode_buffer(1024)
    ctypes.windll.shell32.SHGetFolderPathW(None, csidl_const, None, 0, buf)

    # Downgrade to short path name if have highbit chars. See
    # <http://bugs.activestate.com/show_bug.cgi?id=85099>.
    has_high_char = False
    for c in buf:
        if ord(c) > 255:
            has_high_char = True
            break
    if has_high_char:
        buf2 = ctypes.create_unicode_buffer(1024)
        if ctypes.windll.kernel32.GetShortPathNameW(buf.value, buf2, 1024):
            buf = buf2

    return buf.value


if WINDOWS:
    try:
        from ctypes import windll  # noqa: F401

        _get_win_folder = _get_win_folder_with_ctypes
    except ImportError:
        _get_win_folder = _get_win_folder_from_registry

PRE_MESSAGE = """# Welcome to {package}!

This will download and install the latest version of {package},
a dependency and package manager for Python.

It will add the `{package}` command to {package}'s bin directory, located at:

{package_home_bin}

You can uninstall at any time by executing this script with the --uninstall option,
and these changes will be reverted.
"""

POST_MESSAGE = """{package} ({version}) is installed now. Great!

You can test that everything is set up by executing:

`{test_command}`
"""

POST_MESSAGE_CONFIGURE_FISH = """set -U fish_user_paths {package_home_bin} $fish_user_paths"""

# Prefixes the one line of POST_MESSAGE_NOT_IN_PATH that carries the reason, so that the IDE can
# pick it out of a run it does not otherwise read: it keeps only the last line of this output, the
# path of the installed executable. Everything else is for whoever runs this script by hand.
PATH_NOT_UPDATED_MARKER = "PYCHARM-PATH-NOT-UPDATED: "

POST_MESSAGE_NOT_IN_PATH = """{package} ({version}) is installed now, but its bin directory could not be added to your PATH:

{package_home_bin}

{marker}{reason}

Add that directory to your PATH yourself to invoke {package} by name. Until then, call it by full path:

`{package_executable}`
"""

# Appends the bin directory to the user PATH: one registry write of the value and its type, then a
# deletion of a variable that does not exist, which is how WM_SETTINGCHANGE gets broadcast, so shells
# started afterwards see the new PATH without a re-login.
ADD_TO_WINDOWS_PATH = r"""
$ErrorActionPreference = 'Stop'
# Best effort: a mode that forbids the type also forbids most of what follows, and the reason for that
# has to reach stdout rather than die on the encoding.
try { [Console]::OutputEncoding = [System.Text.Encoding]::UTF8 } catch { }
try {
    # The variable name is read from the environment so that this can be exercised against a scratch
    # variable instead of the real PATH; nothing sets it in production.
    $name = $env:PYCHARM_TOOL_PATH_VAR
    if (-not $name) { $name = 'Path' }
    $dir = $env:PYCHARM_TOOL_BIN_DIR
    if (-not $dir) { throw 'PYCHARM_TOOL_BIN_DIR is not set' }
    # A plain pattern rather than [System.IO.Path]::IsPathRooted, which throws on a path holding a
    # character Win32 forbids - a `"` among them - instead of answering the question it was asked.
    if ($dir -notmatch '^([a-zA-Z]:[\\/]|[\\/][\\/])') { throw "PYCHARM_TOOL_BIN_DIR is not an absolute path: $dir" }

    $key = 'HKCU:\Environment'
    $item = Get-Item $key
    # A PATH that does not exist yet is created as REG_EXPAND_SZ, the type the registry itself gives
    # it, so that a %VAR% entry a user adds by hand later still expands.
    $kind = 'ExpandString'
    if ($item.GetValue($name, $null) -ne $null) { $kind = $item.GetValueKind($name) }
    $raw = [string]$item.GetValue($name, '', 'DoNotExpandEnvironmentNames')

    $entries = @()
    if ($raw) { $entries = @($raw -split ';' | Where-Object { $_ }) }

    $listed = $false
    foreach ($entry in $entries) {
        if ([System.Environment]::ExpandEnvironmentVariables($entry).TrimEnd('\', '/') -ieq $dir.TrimEnd('\', '/')) {
            $listed = $true
        }
    }

    if (-not $listed) {
        Set-ItemProperty -Path $key -Name $name -Value (($entries + $dir) -join ';') -Type $kind
        # The write above reaches the registry and nothing else. Deleting a variable that is not there
        # changes nothing either, and broadcasts WM_SETTINGCHANGE, which is what this call is for.
        [System.Environment]::SetEnvironmentVariable('PYCHARM_TOOL_PATH_BROADCAST', $null, 'User')
    }
}
catch {
    # Only a failure reason is printed, and on stdout, because PowerShell wraps its other streams in
    # CLIXML once they are redirected. Write-Output rather than [Console], which the mode this message
    # most often reports forbids.
    Write-Output $_.Exception.Message
    exit 1
}

exit 0
"""

# Long enough for a start that an antivirus scan holds up, short enough that an installation does not
# hang on it.
POWERSHELL_TIMEOUT_SECONDS = 60


def windows_powershell() -> str:
    """The interpreter by full path, falling back to the name when `SystemRoot` is not set."""
    # CreateProcess searches the directory of the running python.exe, and the current directory,
    # before PATH, and the interpreter is the one the user chose.
    system_root = os.environ.get("SystemRoot")
    if not system_root:
        return "powershell"
    return os.path.join(system_root, "System32", "WindowsPowerShell", "v1.0", "powershell.exe")


class PackageInstallationError(RuntimeError):
    def __init__(self, return_code: int = 0, log: Optional[str] = None):
        super().__init__()
        self.return_code = return_code
        self.log = log


class VirtualEnvironment:
    def __init__(self, path: Path) -> None:
        self._path = path
        self._bin_path = self._path.joinpath(
            "Scripts" if WINDOWS and not MINGW else "bin"
        )
        # str is for compatibility with subprocess.run on CPython <= 3.7 on Windows
        self._python = str(
            self._path.joinpath(self._bin_path, "python.exe" if WINDOWS else "python")
        )

    @property
    def path(self):
        return self._path

    @property
    def bin_path(self):
        return self._bin_path

    @classmethod
    def make(cls, target: Path) -> "VirtualEnvironment":
        if not sys.executable:
            raise ValueError(
                "Unable to determine sys.executable. Set PATH to a sane value or set it"
                " explicitly with PYTHONEXECUTABLE."
            )

        try:
            # on some linux distributions (eg: debian), the distribution provided python
            # installation might not include ensurepip, causing the venv module to
            # fail when attempting to create a virtual environment
            # we import ensurepip but do not use it explicitly here
            import ensurepip  # noqa: F401
            import venv

            builder = venv.EnvBuilder(clear=True, with_pip=True, symlinks=False)
            context = builder.ensure_directories(target)

            if (
                    WINDOWS
                    and hasattr(context, "env_exec_cmd")
                    and context.env_exe != context.env_exec_cmd
            ):
                target = target.resolve()

            builder.create(target)
        except ImportError:
            # fallback to using virtualenv package if venv is not available, eg: ubuntu
            python_version = f"{sys.version_info.major}.{sys.version_info.minor}"
            virtualenv_bootstrap_url = (
                f"https://bootstrap.pypa.io/virtualenv/{python_version}/virtualenv.pyz"
            )

            with tempfile.TemporaryDirectory(prefix="package-installer") as temp_dir:
                virtualenv_pyz = Path(temp_dir) / "virtualenv.pyz"
                request = Request(
                    virtualenv_bootstrap_url, headers={"User-Agent": "Python Package Installer"}
                )
                virtualenv_pyz.write_bytes(urlopen(request).read())
                cls.run(
                    sys.executable, virtualenv_pyz, "--clear", "--always-copy", target
                )

        # We add a special file so that package can detect
        # its own virtual environment
        target.joinpath("package_env").touch()

        env = cls(target)

        return env

    @staticmethod
    def run(*args, **kwargs) -> subprocess.CompletedProcess:
        completed_process = subprocess.run(
            args,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            **kwargs,
        )
        if completed_process.returncode != 0:
            raise PackageInstallationError(
                return_code=completed_process.returncode,
                log=completed_process.stdout,
            )
        return completed_process

    def python(self, *args, **kwargs) -> subprocess.CompletedProcess:
        return self.run(self._python, *args, **kwargs)

    def pip(self, pip_command, *args, **kwargs) -> subprocess.CompletedProcess:
        return self.python(*pip_command, *args, **kwargs)

    def find_pip_command(self):
        try:
            self.pip(PipRunCommand.PIP.value, "--version")
            return PipRunCommand.PIP
        except:
            return PipRunCommand.WHL

class Installer:
    def __init__(
            self,
            name,
            target_version: Optional[str] = None,
            path: Optional[str] = None,
    ) -> None:
        self._name = name
        self._version = target_version
        self._path = path
        self._bin_dir = None
        self._data_dir = None

    @property
    def bin_dir(self) -> Path:
        if self._path is not None:
            return Path(self._path).resolve()
        if not self._bin_dir:
            self._bin_dir = bin_dir()
        return self._bin_dir

    @property
    def data_dir(self) -> Path:
        if not self._data_dir:
            self._data_dir = data_dir(self._name)
        return self._data_dir

    @property
    def executable(self) -> Path:
        name = "{package}.exe".format(package=self._name) if WINDOWS else self._name
        return self.bin_dir.joinpath(name)

    def run(self):
        install_version = self._version

        self.display_pre_message()
        self.ensure_directories()

        try:
            self.install(install_version)
        except subprocess.CalledProcessError as e:
            raise PackageInstallationError(
                return_code=e.returncode, log=e.output.decode()
            ) from e

        self._write("")
        self.display_post_message_and_add_to_path(install_version)

        self._write(str(self.executable))

        return 0

    def install(self, version):
        """
        Installs Package.
        """
        self._write(
            "Installing {} ({})".format(self._name,
                                        version if version is not None else "latest")
        )

        with self.make_env(version) as env:
            self.install_package(version, env)
            self.make_bin(version, env)
            self._install_comment(version, "Done")

            return 0

    def _install_comment(self, version: str, message: str):
        self._write(
            "Installing {} ({}): {}".format(
                self._name,
                version if version is not None else "latest",
                message
            )
        )

    @contextmanager
    def make_env(self, version: str) -> VirtualEnvironment:
        env_path = self.data_dir.joinpath("venv")
        env_path_saved = env_path.with_suffix(".save")

        if env_path.exists():
            self._install_comment(version, "Saving existing environment")
            if env_path_saved.exists():
                shutil.rmtree(env_path_saved)
            shutil.move(env_path, env_path_saved)

        try:
            self._install_comment(version, "Creating environment")
            yield VirtualEnvironment.make(env_path)
        except Exception as e:
            if env_path.exists():
                self._install_comment(
                    version, "An error occurred. Removing partial environment."
                )
                shutil.rmtree(env_path)

            if env_path_saved.exists():
                self._install_comment(
                    version, "Restoring previously saved environment."
                )
                shutil.move(env_path_saved, env_path)

            raise e
        else:
            if env_path_saved.exists():
                shutil.rmtree(env_path_saved, ignore_errors=True)

    def make_bin(self, version: str, env: VirtualEnvironment) -> None:
        self._install_comment(version, "Creating script")
        self.bin_dir.mkdir(parents=True, exist_ok=True)

        script = "{package}.exe".format(package=self._name) if WINDOWS else "{package}".format(package=self._name)
        target_script = env.bin_path.joinpath(script)

        if self.bin_dir.joinpath(script).exists():
            self.bin_dir.joinpath(script).unlink()

        try:
            self.bin_dir.joinpath(script).symlink_to(target_script)
        except OSError:
            # This can happen if the user
            # does not have the correct permission on Windows
            shutil.copy(target_script, self.bin_dir.joinpath(script))

    def install_package(self, version: str, env: VirtualEnvironment) -> None:
        self._install_comment(version, "Installing {package}".format(package=self._name))

        if version is not None:
            specification = "{package}=={version}".format(package=self._name, version=version)
        else:
            specification = "{package}".format(package=self._name)

        env.pip(env.find_pip_command().value, "install", specification)

    def display_pre_message(self) -> None:
        kwargs = {
            "package": self._name,
            "package_home_bin": self.bin_dir,
        }
        self._write(PRE_MESSAGE.format(**kwargs))

    def display_post_message_and_add_to_path(self, version: str) -> None:
        if version is None:
            version = "latest"

        try:
            if WINDOWS:
                return self.display_post_message_windows_and_add_to_path(version)

            if SHELL == "fish":
                return self.display_post_message_fish_and_add_to_path(version)

            return self.display_post_message_unix(version)
        except Exception as error:
            # The package is installed by the time we get here, so failing to advertise it must not
            # fail the run. It must not go unnoticed either, which is what the bare `pass` made it:
            # a PATH that was never updated looked exactly like one that was.
            self._write_not_in_path(version, "{kind}: {error}".format(kind=type(error).__name__, error=error))

    def display_post_message_windows_and_add_to_path(self, version: str) -> None:
        reason = self._add_to_windows_path()

        if reason is not None:
            return self._write_not_in_path(version, reason)

        self._write(
            POST_MESSAGE.format(
                package=self._name,
                version=version,
                test_command="{package} --version".format(package=self._name),
            )
        )

    def _write_not_in_path(self, version: str, reason: str) -> None:
        self._write(
            POST_MESSAGE_NOT_IN_PATH.format(
                package=self._name,
                version=version,
                package_home_bin=self.bin_dir,
                package_executable=self.executable,
                marker=PATH_NOT_UPDATED_MARKER,
                # PowerShell reports a failure over several lines when it feels like it, and the
                # marker is only useful while it stays one line long.
                reason=" ".join(reason.split()),
            )
        )

    def _add_to_windows_path(self) -> Optional[str]:
        """Puts the bin directory on the user PATH, and answers with why it could not, if it could not."""
        if self._path is not None:
            return None

        bin_dir = str(self.bin_dir)
        env = dict(os.environ)
        env["PYCHARM_TOOL_BIN_DIR"] = bin_dir
        # UTF-16 so that the script survives a console code page that cannot spell it, which is also
        # why the bin directory is handed over in the environment rather than inlined into it.
        command = base64.b64encode(ADD_TO_WINDOWS_PATH.encode("utf-16-le")).decode("ascii")

        try:
            completed = subprocess.run(
                [windows_powershell(), "-NoProfile", "-NonInteractive", "-EncodedCommand", command],
                env=env,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                timeout=POWERSHELL_TIMEOUT_SECONDS,
            )
        except OSError as error:
            return "PowerShell could not be started: {error}".format(error=error)
        except subprocess.TimeoutExpired:
            return "PowerShell did not answer within {seconds} seconds".format(
                seconds=POWERSHELL_TIMEOUT_SECONDS
            )

        if completed.returncode != 0:
            reported = completed.stdout.decode("utf-8", "replace").strip()
            return reported or "PowerShell exited with code {code}".format(code=completed.returncode)

        os.environ["PATH"] = os.pathsep.join([entry for entry in (os.environ.get("PATH", ""), bin_dir) if entry])
        return None

    def display_post_message_fish_and_add_to_path(self, version: str) -> None:
        fish_user_paths = subprocess.check_output(
            ["fish", "-c", "echo $fish_user_paths"]
        ).decode("utf-8")

        if not fish_user_paths or str(self.bin_dir) not in fish_user_paths:
            command = POST_MESSAGE_CONFIGURE_FISH.format(
                package_home_bin=self.bin_dir
            )
            os.system(command)

        self._write(
            POST_MESSAGE.format(
                package=self._name,
                version=version,
                test_command="{package} --version".format(package=self._name),
            )
        )

    def display_post_message_unix(self, version: str) -> None:
        paths = os.getenv("PATH", "").split(":")

        if not paths or str(self.bin_dir) not in paths:
            home = os.path.expanduser("~")
            if SHELL and "zsh" in SHELL:
                config_file = os.path.join(home, ".zshrc")
            else:
                config_file = os.path.join(home, ".bashrc")

            if not os.path.exists(config_file):
                with open(config_file, "w") as file:
                    file.write("#Created config file\n")

            with open(config_file, "a") as file:
                file.write("\nexport PATH=$PATH:{new_path}\n".format(new_path=self.bin_dir))

        self._write(
            POST_MESSAGE.format(
                package=self._name,
                version=version,
                test_command="{package} --version".format(package=self._name),
            )
        )

    def ensure_directories(self) -> None:
        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.bin_dir.mkdir(parents=True, exist_ok=True)

    def _write(self, line) -> None:
        sys.stdout.write(line + "\n")


def main():
    parser = argparse.ArgumentParser(
        description="Installs the latest (or given) version of package"
    )
    parser.add_argument("-n", "--name", required=True)
    parser.add_argument("-v", "--version", help="install named version", dest="version")
    parser.add_argument("-p", "--path")
    args = parser.parse_args()

    installer = Installer(
        name=args.name,
        target_version=args.version,
        path=args.path,
    )

    try:
        return installer.run()
    except PackageInstallationError as e:
        installer._write("{package} installation failed.".format(package=args.name))

        if e.log is not None:
            import traceback

            _, path = tempfile.mkstemp(
                suffix=".log",
                prefix="package-installer-error-",
                dir=str(Path.cwd()),
                text=True,
            )
            installer._write(f"See {path} for error logs.")
            tb = "".join(traceback.format_tb(e.__traceback__))
            text = f"{e.log}\nTraceback:\n\n{tb}"
            Path(path).write_text(text)

        return e.return_code


if __name__ == "__main__":
    sys.exit(main())
