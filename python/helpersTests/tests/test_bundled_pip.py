"""Checks the pip wheels in the helpers: the standalone pip wheels and the pip wheels in the virtualenv zipapps.

The test needs only the standard library and pytest, so it also runs on Python 3.8.
"""
import ast
import hashlib
import io
import os
import re
import subprocess
import sys
import zipfile

import pytest

pytestmark = pytest.mark.skipif(sys.version_info < (3, 8), reason="Python 3.8 or later only test")

_helpers_tests_root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
_helpers_root = os.path.join(os.path.dirname(_helpers_tests_root), "helpers")
_zipapp = os.path.join(_helpers_root, "virtualenv-py3.pyz")

# certifi 2026.10.18 is the first release without both distrusted CAs. A pip with an older certifi and without these
# CAs went through patch_bundled_pip.py.
_FIRST_CERTIFI_WITHOUT_DISTRUSTED_CAS = (2026, 10, 18)


@pytest.fixture(scope="module")
def script():
    """patch_bundled_pip.py, next to the tests directory. pytest does not put that directory on sys.path."""
    import importlib.util
    spec = importlib.util.spec_from_file_location("patch_bundled_pip", os.path.join(_helpers_tests_root, "patch_bundled_pip.py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def _zipapps():
    return sorted(os.path.join(_helpers_root, n) for n in os.listdir(_helpers_root) if n.endswith(".pyz"))


def _pip_wheels(script):
    """Returns (label, wheel name, wheel content, embedded in a zipapp) for each pip wheel in the helpers."""
    result = []
    for name in sorted(os.listdir(_helpers_root)):
        if name.startswith("pip-") and name.endswith(".whl"):
            with open(os.path.join(_helpers_root, name), "rb") as f:
                result.append((name, name, f.read(), False))
    for path in _zipapps():
        with zipfile.ZipFile(path) as zipapp:
            for entry in zipapp.namelist():
                name = entry[len(script.EMBED):]
                if entry.startswith(script.EMBED) and name.startswith("pip-") and name.endswith(".whl"):
                    result.append(("{}!{}".format(os.path.basename(path), entry), name, zipapp.read(entry), True))
    return result


def _cacert(script, wheel):
    with zipfile.ZipFile(io.BytesIO(wheel)) as z:
        pem = [n for n in z.namelist() if n.endswith(script.CACERT_SUFFIX)][0]
        init = z.read(pem[:-len("cacert.pem")] + "__init__.py").decode("utf-8")
        version = re.search(r'^__version__ = "([^"]+)"', init, re.MULTILINE).group(1)
        return z.read(pem).decode("utf-8"), tuple(int(part) for part in version.split("."))


def _embed_tables(script, zipapp):
    """Returns BUNDLE_SUPPORT and BUNDLE_SHA256 of the embed module of ``zipapp``. The module does not run."""
    tables = {}
    for node in ast.parse(zipapp.read(script.EMBED_INIT)).body:
        targets = node.targets if isinstance(node, ast.Assign) else [node.target] if isinstance(node, ast.AnnAssign) else []
        for target in targets:
            if isinstance(target, ast.Name) and target.id in ("BUNDLE_SUPPORT", "BUNDLE_SHA256"):
                tables[target.id] = ast.literal_eval(node.value)
    return tables["BUNDLE_SUPPORT"], tables.get("BUNDLE_SHA256")


def test_no_bundled_pip_has_a_distrusted_ca(script):
    wheels = _pip_wheels(script)
    assert wheels, "no pip wheel in {}".format(_helpers_root)
    found = {label: script.distrusted_cas(_cacert(script, wheel)[0]) for label, _, wheel, _ in wheels}
    assert {label: cas for label, cas in found.items() if cas} == {}, "run patch_bundled_pip.py on these wheels"


def test_edited_pip_in_a_zipapp_has_a_build_tag(script):
    # virtualenv caches the extracted wheels by file name. Under the upstream name, a cached upstream wheel wins.
    untagged = [label for label, name, wheel, embedded in _pip_wheels(script)
                if embedded and _cacert(script, wheel)[1] < _FIRST_CERTIFI_WITHOUT_DISTRUSTED_CAS
                and len(name[:-len(".whl")].split("-")) != 6]
    assert untagged == []


def test_zipapp_tables_name_the_bundled_wheels(script):
    for path in _zipapps():
        with zipfile.ZipFile(path) as zipapp:
            support, sha256 = _embed_tables(script, zipapp)
            wheels = {n[len(script.EMBED):] for n in zipapp.namelist() if n.startswith(script.EMBED) and n.endswith(".whl")}
            named = {name for mapping in support.values() for name in mapping.values()}
            assert named - wheels == set(), "BUNDLE_SUPPORT of {} names a wheel that is not in it".format(path)
            if sha256 is not None:
                assert set(sha256) == wheels, "BUNDLE_SHA256 of {} must list each of its wheels".format(path)
                for name in sorted(wheels):
                    assert sha256[name] == hashlib.sha256(zipapp.read(script.EMBED + name)).hexdigest(), name


def test_new_environment_gets_the_bundled_pip(script, tmp_path):
    env_dir = tmp_path / "venv"
    subprocess.run([sys.executable, _zipapp, "--app-data", str(tmp_path / "app-data"), "--no-periodic-update", str(env_dir)],
                   check=True, capture_output=True, text=True)
    env_python = env_dir / "Scripts" / "python.exe" if os.name == "nt" else env_dir / "bin" / "python"
    output = subprocess.run([str(env_python), "-I", "-c", "import pip, pip._vendor.certifi as c; print(pip.__version__); print(c.where())"],
                            check=True, capture_output=True, text=True).stdout.splitlines()

    with zipfile.ZipFile(_zipapp) as zipapp:
        support, _ = _embed_tables(script, zipapp)
    version = "{}.{}".format(*sys.version_info[:2])
    expected_wheel = (support.get(version) or support[list(support)[-1]])["pip"]
    assert output[0] == expected_wheel.split("-")[1]
    with open(output[1], encoding="utf-8") as f:
        assert script.distrusted_cas(f.read()) == []
