"""Checks the pip wheels in the helpers: the standalone pip wheels and the pip wheels in the virtualenv zipapps.

The test needs only the standard library, so it also runs on Python 3.8 without the project dependencies.
"""
import ast
import hashlib
import io
import os
import re
import shutil
import subprocess
import sys
import tempfile
import unittest
import zipfile

from patch_bundled_pip import CACERT_SUFFIX, EMBED, EMBED_INIT, distrusted_cas

_helpers_root = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))), "helpers")
_zipapp = os.path.join(_helpers_root, "virtualenv-py3.pyz")

# certifi 2026.10.18 is the first release without both distrusted CAs. A pip with an older certifi and without these
# CAs went through patch_bundled_pip.py.
_FIRST_CERTIFI_WITHOUT_DISTRUSTED_CAS = (2026, 10, 18)


def _zipapps():
    return sorted(os.path.join(_helpers_root, n) for n in os.listdir(_helpers_root) if n.endswith(".pyz"))


def _pip_wheels():
    """Returns (label, wheel name, wheel content, embedded in a zipapp) for each pip wheel in the helpers."""
    result = []
    for name in sorted(os.listdir(_helpers_root)):
        if name.startswith("pip-") and name.endswith(".whl"):
            with open(os.path.join(_helpers_root, name), "rb") as f:
                result.append((name, name, f.read(), False))
    for path in _zipapps():
        with zipfile.ZipFile(path) as zipapp:
            for entry in zipapp.namelist():
                name = entry[len(EMBED):]
                if entry.startswith(EMBED) and name.startswith("pip-") and name.endswith(".whl"):
                    result.append(("{}!{}".format(os.path.basename(path), entry), name, zipapp.read(entry), True))
    return result


def _cacert(wheel):
    with zipfile.ZipFile(io.BytesIO(wheel)) as z:
        pem = [n for n in z.namelist() if n.endswith(CACERT_SUFFIX)][0]
        init = z.read(pem[:-len("cacert.pem")] + "__init__.py").decode("utf-8")
        version = re.search(r'^__version__ = "([^"]+)"', init, re.MULTILINE).group(1)
        return z.read(pem).decode("utf-8"), tuple(int(part) for part in version.split("."))


def _embed_tables(zipapp):
    """Returns BUNDLE_SUPPORT and BUNDLE_SHA256 of the embed module of ``zipapp``. The module does not run."""
    tables = {}
    for node in ast.parse(zipapp.read(EMBED_INIT)).body:
        targets = node.targets if isinstance(node, ast.Assign) else [node.target] if isinstance(node, ast.AnnAssign) else []
        for target in targets:
            if isinstance(target, ast.Name) and target.id in ("BUNDLE_SUPPORT", "BUNDLE_SHA256"):
                tables[target.id] = ast.literal_eval(node.value)
    return tables["BUNDLE_SUPPORT"], tables.get("BUNDLE_SHA256")


@unittest.skipIf(sys.version_info < (3,), "Python 3 only test")
class BundledPipTest(unittest.TestCase):
    def test_no_bundled_pip_has_a_distrusted_ca(self):
        wheels = _pip_wheels()
        self.assertTrue(wheels, "no pip wheel in {}".format(_helpers_root))
        for label, _, wheel, _ in wheels:
            with self.subTest(label):
                pem, _ = _cacert(wheel)
                self.assertEqual([], distrusted_cas(pem), "run patch_bundled_pip.py on {}".format(label))

    def test_edited_pip_in_a_zipapp_has_a_build_tag(self):
        # virtualenv caches the extracted wheels by file name. Under the upstream name, a cached upstream wheel wins.
        for label, name, wheel, embedded in _pip_wheels():
            _, certifi_version = _cacert(wheel)
            if embedded and certifi_version < _FIRST_CERTIFI_WITHOUT_DISTRUSTED_CAS:
                with self.subTest(label):
                    self.assertEqual(6, len(name[:-len(".whl")].split("-")), "no build tag in {}".format(label))

    def test_zipapp_tables_name_the_bundled_wheels(self):
        for path in _zipapps():
            with self.subTest(os.path.basename(path)), zipfile.ZipFile(path) as zipapp:
                support, sha256 = _embed_tables(zipapp)
                wheels = {n[len(EMBED):] for n in zipapp.namelist() if n.startswith(EMBED) and n.endswith(".whl")}
                named = {name for mapping in support.values() for name in mapping.values()}
                self.assertEqual(set(), named - wheels, "BUNDLE_SUPPORT names a wheel that is not in the zipapp")
                if sha256 is not None:
                    self.assertEqual(wheels, set(sha256), "BUNDLE_SHA256 must list each wheel of the zipapp")
                    for name in sorted(wheels):
                        actual = hashlib.sha256(zipapp.read(EMBED + name)).hexdigest()
                        self.assertEqual(sha256[name], actual, "wrong BUNDLE_SHA256 of {}".format(name))

    @unittest.skipUnless(os.path.exists(_zipapp), "no virtualenv zipapp in the helpers")
    def test_new_environment_gets_the_bundled_pip(self):
        temp_dir = tempfile.mkdtemp(prefix="test_bundled_pip_")
        self.addCleanup(shutil.rmtree, temp_dir, True)
        env_dir = os.path.join(temp_dir, "venv")
        subprocess.run([sys.executable, _zipapp, "--app-data", os.path.join(temp_dir, "app-data"), "--no-periodic-update", env_dir],
                       check=True, capture_output=True, text=True)
        env_python = os.path.join(env_dir, "Scripts", "python.exe") if os.name == "nt" else os.path.join(env_dir, "bin", "python")
        output = subprocess.run([env_python, "-I", "-c", "import pip, pip._vendor.certifi as c; print(pip.__version__); print(c.where())"],
                                check=True, capture_output=True, text=True).stdout.splitlines()

        with zipfile.ZipFile(_zipapp) as zipapp:
            support, _ = _embed_tables(zipapp)
        version = "{}.{}".format(*sys.version_info[:2])
        expected_wheel = (support.get(version) or support[list(support)[-1]])["pip"]
        self.assertEqual(expected_wheel.split("-")[1], output[0])
        with open(output[1], encoding="utf-8") as f:
            self.assertEqual([], distrusted_cas(f.read()))


if __name__ == "__main__":
    unittest.main()
