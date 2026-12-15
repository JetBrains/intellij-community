"""Removes distrusted root CAs from the pip wheels that PyCharm bundles in ``community/python/helpers``.

pip vendors certifi. Each pip release keeps the CA list of its certifi, so an old pip keeps a CA after Mozilla
distrusts it. Run this script on each new pip wheel and on each new virtualenv zipapp before you add it to the
helpers. ``tests/test_bundled_pip.py`` fails when a bundled pip still has a distrusted CA.

Usage::

    python patch_bundled_pip.py wheel <in.whl> <out.whl>
    python patch_bundled_pip.py zipapp <in.pyz> <out.pyz> [--pip <pip.whl> --pip-from 3.10] [--build-tag 1]

``wheel`` edits ``pip/_vendor/certifi/cacert.pem`` and the ``RECORD`` entry of that file. The name of the wheel stays.

``zipapp`` makes the same edit in each pip wheel in ``virtualenv/seed/wheels/embed/``. Each edited wheel gets
``--build-tag`` in its file name, because virtualenv caches the extracted wheels by file name. The tables
``BUNDLE_SUPPORT`` and ``BUNDLE_SHA256`` of ``embed/__init__.py`` and the ``RECORD`` of virtualenv name the new
files. ``--pip`` adds an unchanged wheel, and the Python versions from ``--pip-from`` on use it. An edited wheel
that no Python version uses after that is removed.

The script runs nothing from the archives. Its output is the same for the same input.
"""
import argparse
import base64
import hashlib
import io
import re
import sys
import zipfile

# The SHA-256 of the DER certificate, as the "# SHA256 Fingerprint:" comment of certifi shows it.
DISTRUSTED_CAS = {
    "86a1ecba089c4a8d3bbe2734c612ba341d813e043cf9e8a862cd5c57a36bbe6b": "emSign ECC Root CA - G3",
    "d7a7a0fb5d7e2731d771e9484ebcdef71d5f0c3e0a2948782bc83ee0ea699ef4": "AAA Certificate Services",
}

CACERT_SUFFIX = "certifi/cacert.pem"
EMBED = "virtualenv/seed/wheels/embed/"
EMBED_INIT = EMBED + "__init__.py"

_PEM_BLOCK = re.compile(
    r"\n(# Issuer:[^\n]*\n(?:#[^\n]*\n)*)-----BEGIN CERTIFICATE-----\n([A-Za-z0-9+/=\n]+?)-----END CERTIFICATE-----\n")


def distrusted_cas(pem_text):
    """Returns the names of the distrusted CAs in ``pem_text``, a ``cacert.pem`` of certifi."""
    return [DISTRUSTED_CAS[fingerprint] for fingerprint in _fingerprints(pem_text) if fingerprint in DISTRUSTED_CAS]


def _fingerprints(pem_text):
    return [hashlib.sha256(base64.b64decode(m.group(2))).hexdigest() for m in _PEM_BLOCK.finditer(pem_text)]


def strip_pem(pem_text):
    """Returns ``pem_text`` without the distrusted CAs, and the names of the removed CAs."""
    removed = []

    def replace(m):
        fingerprint = hashlib.sha256(base64.b64decode(m.group(2))).hexdigest()
        if fingerprint not in DISTRUSTED_CAS:
            return m.group(0)
        removed.append(DISTRUSTED_CAS[fingerprint])
        return ""

    result = _PEM_BLOCK.sub(replace, pem_text)
    before = pem_text.count("-----BEGIN CERTIFICATE-----")
    after = result.count("-----BEGIN CERTIFICATE-----")
    if before - after != len(removed) or distrusted_cas(result):
        raise ValueError("unexpected layout of cacert.pem")
    return result, removed


def _record_hash(data):
    return "sha256=" + base64.urlsafe_b64encode(hashlib.sha256(data).digest()).rstrip(b"=").decode("ascii")


def _record_line(path, data):
    return "{},{},{}\n".format(path, _record_hash(data), len(data))


def _copy_info(info, name=None):
    copy = zipfile.ZipInfo(name or info.filename, info.date_time)
    copy.compress_type = info.compress_type
    copy.external_attr = info.external_attr
    copy.create_system = info.create_system
    copy.comment = info.comment
    return copy


def patch_wheel(data):
    """Returns the wheel ``data`` without the distrusted CAs, and the names of the removed CAs.

    Returns ``data`` itself and an empty list when the wheel has no distrusted CA.
    """
    source = zipfile.ZipFile(io.BytesIO(data))
    pems = [n for n in source.namelist() if n.endswith(CACERT_SUFFIX)]
    if not pems:
        return data, []
    if len(pems) != 1:
        raise ValueError("more than one cacert.pem: {}".format(pems))
    pem = pems[0]
    pem_text, removed = strip_pem(source.read(pem).decode("utf-8"))
    if not removed:
        return data, []
    pem_bytes = pem_text.encode("utf-8")
    records = [n for n in source.namelist() if n.endswith(".dist-info/RECORD")]
    if len(records) != 1:
        raise ValueError("expected one RECORD: {}".format(records))

    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as target:
        for info in source.infolist():
            content = source.read(info.filename)
            if info.filename == pem:
                content = pem_bytes
            elif info.filename == records[0]:
                lines = content.decode("utf-8").splitlines(True)
                hits = [i for i, line in enumerate(lines) if line.split(",")[0] == pem]
                if len(hits) != 1:
                    raise ValueError("RECORD names cacert.pem {} times".format(len(hits)))
                lines[hits[0]] = _record_line(pem, pem_bytes)
                content = "".join(lines).encode("utf-8")
            target.writestr(_copy_info(info), content)
    return out.getvalue(), removed


def _with_build_tag(name, tag):
    parts = name[:-len(".whl")].split("-")
    if len(parts) != 5:
        raise ValueError("expected a wheel name without a build tag: {}".format(name))
    return "-".join(parts[:2] + [tag] + parts[2:]) + ".whl"


def _use_pip_from(text, wheel_name, from_minor):
    count = [0]

    def replace(m):
        if int(m.group(2)) < from_minor:
            return m.group(0)
        count[0] += 1
        return m.group(1) + wheel_name + m.group(4)

    text = re.sub(r'("3\.(\d+)": \{\s*"pip": ")([^"]+)(")', replace, text)
    if not count[0]:
        raise ValueError("no Python version from 3.{} in BUNDLE_SUPPORT".format(from_minor))
    return text


def _with_bundle_sha256(text, wheels):
    if "BUNDLE_SHA256" not in text:
        return text
    body = "".join('    "{}": "{}",\n'.format(name, hashlib.sha256(wheels[name]).hexdigest()) for name in sorted(wheels))
    text, count = re.subn(r"(BUNDLE_SHA256[^=\n]*= \{\n).*?\n?\}", lambda m: m.group(1) + body + "}", text, count=1,
                          flags=re.DOTALL)
    if count != 1:
        raise ValueError("cannot find BUNDLE_SHA256")
    return text


def patch_zipapp(data, build_tag, extra_pip=None, extra_pip_name=None, from_minor=None):
    """Returns the virtualenv zipapp ``data`` with each pip wheel inside it edited by :func:`patch_wheel`.

    ``extra_pip`` is the content of an unchanged wheel named ``extra_pip_name``. The Python versions from ``3.from_minor``
    on use it.
    """
    source = zipfile.ZipFile(io.BytesIO(data))
    prefix = data[:min(info.header_offset for info in source.infolist())]
    embedded = [n for n in source.namelist() if n.startswith(EMBED) and n.endswith(".whl")]

    renames = {}  # an old entry -> its new entry
    wheels = {}  # a wheel name -> its content, for each wheel of the result
    for entry in embedded:
        name = entry[len(EMBED):]
        content, removed = patch_wheel(source.read(entry))
        if removed:
            renames[entry] = EMBED + _with_build_tag(name, build_tag)
            print("{} -> {}: removed {}".format(name, renames[entry][len(EMBED):], ", ".join(removed)))
        wheels[renames.get(entry, entry)[len(EMBED):]] = content

    text = source.read(EMBED_INIT).decode("utf-8")
    for old, new in renames.items():
        old, new = '"{}"'.format(old[len(EMBED):]), '"{}"'.format(new[len(EMBED):])
        if old not in text:
            raise ValueError("embed/__init__.py does not name {}".format(old))
        text = text.replace(old, new)
    extra_entry = None
    if extra_pip is not None:
        extra_entry = EMBED + extra_pip_name
        if extra_entry in source.namelist():
            raise ValueError("the zipapp already has {}".format(extra_pip_name))
        text = _use_pip_from(text, extra_pip_name, from_minor)
        wheels[extra_pip_name] = extra_pip

    table = text[text.index("BUNDLE_SUPPORT"):text.index("\nMAX")]
    dropped = {new for new in renames.values() if '"{}"'.format(new[len(EMBED):]) not in table}
    for entry in sorted(dropped):
        print("{}: removed, no Python version uses it".format(entry[len(EMBED):]))
        del wheels[entry[len(EMBED):]]
    text = _with_bundle_sha256(text, wheels)

    new_content = {EMBED_INIT: text.encode("utf-8")}
    new_content.update((EMBED + name, content) for name, content in wheels.items())

    records = [n for n in source.namelist() if n.startswith("virtualenv-") and n.endswith(".dist-info/RECORD")]
    if len(records) != 1:
        raise ValueError("expected one RECORD of virtualenv: {}".format(records))
    lines = []
    for line in source.read(records[0]).decode("utf-8").splitlines(True):
        path = renames.get(line.split(",")[0], line.split(",")[0])
        if path in dropped:
            continue
        lines.append(_record_line(path, new_content[path]) if path in new_content else line)
        if extra_entry and path == EMBED_INIT:
            lines.append(_record_line(extra_entry, new_content[extra_entry]))
    new_content[records[0]] = "".join(lines).encode("utf-8")

    out = io.BytesIO()
    out.write(prefix)
    with zipfile.ZipFile(out, "a") as target:
        for info in source.infolist():
            name = renames.get(info.filename, info.filename)
            if name in dropped:
                continue
            target.writestr(_copy_info(info, name), new_content.get(name) or source.read(info.filename))
            if extra_entry and info.filename == EMBED_INIT:
                # Next to the table that names it, with the same time stamp, so that the output stays the same.
                target.writestr(_copy_info(info, extra_entry), new_content[extra_entry])
    return out.getvalue()


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    commands = parser.add_subparsers(dest="command")
    commands.required = True
    wheel = commands.add_parser("wheel", help="edit a pip wheel")
    zipapp = commands.add_parser("zipapp", help="edit the pip wheels of a virtualenv zipapp")
    for command in (wheel, zipapp):
        command.add_argument("source")
        command.add_argument("target")
    zipapp.add_argument("--build-tag", default="1", help="the build tag of an edited wheel (default: 1)")
    zipapp.add_argument("--pip", help="an unchanged pip wheel to add")
    zipapp.add_argument("--pip-from", help="the first Python version that uses --pip, such as 3.10")
    args = parser.parse_args(argv)
    if (args.command == "zipapp") and (args.pip is None) != (args.pip_from is None):
        parser.error("--pip and --pip-from go together")

    with open(args.source, "rb") as f:
        data = f.read()
    if args.command == "wheel":
        result, removed = patch_wheel(data)
        if not removed:
            parser.error("{} has no distrusted CA".format(args.source))
        print("removed {}".format(", ".join(removed)))
    elif args.pip is None:
        result = patch_zipapp(data, args.build_tag)
    else:
        with open(args.pip, "rb") as f:
            extra = f.read()
        name = args.pip.replace("\\", "/").rsplit("/", 1)[-1]
        result = patch_zipapp(data, args.build_tag, extra, name, int(args.pip_from.split(".")[1]))
    with open(args.target, "wb") as f:
        f.write(result)


if __name__ == "__main__":
    main(sys.argv[1:])
