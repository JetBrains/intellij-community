"""The repository rules that fetch a downloaded build dependency, and the code they run.

An extension of the owner of an archive calls these rules. The owner derives each URL from the version that a file of
the checkout pins, so a version bump refetches only the repository that it changed. A test dependency repository of
`test_deps_extension.bzl` writes its files the same way.

This file defines the identity of every download repository: Bazel keys a repository by the digest of the file that
defines its rule and of everything that file loads. So this file loads only `@bazel_tools`, and a helper that an
extension needs goes into `download_helpers.bzl`.
"""

load("@bazel_tools//tools/build_defs/repo:cache.bzl", "DEFAULT_CANONICAL_ID_ENV", "get_default_canonical_id")
load("@bazel_tools//tools/build_defs/repo:utils.bzl", "get_auth")

# The manifest that `PreloadedDownloadsManifest` reads
MANIFEST_NAME = "preloaded-downloads-v1.tsv"

_MANIFEST_HEADER = "intellij-build-downloads\t1"

# The executable list of an `extracted_download_repo`. See `_executable_files`.
EXECUTABLE_LIST_NAME = "executables.json"

# The archive checksums of an `extracted_download_repo` with `archive_checksums = True`.
ARCHIVE_CHECKSUMS_NAME = "archive-checksums.json"

# The filegroups of an `extracted_download_repo` with the files of `files` that the executable list names as
# executable, without the links, and as links. Analysis reads them, because an action cannot tell analysis the mode of
# a file.
EXECUTABLE_FILES_NAME = "executable_files"
LINK_FILES_NAME = "link_files"

def write_downloads_repo(repository_ctx, files):
    """Fetches every declared file and materializes the repository the build sees.

    `files` is a list of `struct(name, url, sha256)`. An empty `sha256` downloads unpinned, which
    only makes sense for a repository whose URLs are derived from versions the checkout owns: such
    a repository is refetched exactly when its artifact changed, so there is no cached copy a
    checksum could have spared us. The manifest records the hash Bazel observed either way, so the
    runtime keeps its content-addressed lookup.

    Returns True only if the repository contains all files and each file has a pinned checksum.
    """
    conflict = find_download_conflict(files)
    if conflict:
        fail(conflict)

    _write_downloads_build(repository_ctx, files)
    if repository_ctx.getenv("INTELLIJ_PATRONUS_QUERY") == "1":
        return False

    downloads = []
    for f in files:
        # Without a canonical id, any cache entry whose checksum matches satisfies the request, whatever
        # URL put it there. Bazel recommends one wherever a checksum is given, and an unpinned entry gets
        # the same treatment so that its cache hit is still tied to the URL it came from.
        downloads.append(repository_ctx.download(
            url = f.url,
            output = f.name,
            sha256 = f.sha256,
            block = False,
            canonical_id = get_default_canonical_id(repository_ctx, [f.url]),
            auth = get_auth(repository_ctx, [f.url]),
        ))

    pinned = True
    rows = []
    for index, download in enumerate(downloads):
        f = files[index]
        if not f.sha256:
            pinned = False
        rows.append("%s\t%s\t%s" % (f.name, download.wait().sha256, f.url))

    repository_ctx.file(MANIFEST_NAME, manifest_content(rows))
    return pinned

def _write_downloads_build(repository_ctx, files):
    names = [f.name for f in files]
    repository_ctx.file(
        "BUILD",
        """
package(default_visibility = ["//visibility:public"])
exports_files([
{exported}
])
filegroup(
    name = "files",
    srcs = [
{artifacts}
    ],
)
""".format(
            exported = ",\n".join(["  \"%s\"" % name for name in names + [MANIFEST_NAME]]),
            artifacts = "\n".join(["        \"%s\"," % name for name in names]),
        ),
    )

def manifest_content(rows):
    """The preloaded-downloads manifest holding [rows], each already `name<tab>sha256<tab>url`.

    Joined with the header rather than concatenated after it, because a repository that declares no file
    has no rows, and concatenation would leave a blank line that `PreloadedDownloads.parse` rejects.
    """
    return "\n".join([_MANIFEST_HEADER] + rows) + "\n"

def find_download_conflict(files):
    """Returns an error for duplicate output names or URLs, or `None` when [files] are safe to fetch."""
    names = set()
    urls = set()
    for f in files:
        if f.name in names:
            return "download repository has duplicate output file name: %s" % f.name
        if f.url in urls:
            return "download repository has duplicate URL: %s" % f.url
        names.add(f.name)
        urls.add(f.url)
    return None

def all_downloads_pinned(files):
    """Whether every file has a checksum known before it is downloaded."""
    return all([f.sha256 for f in files])

def _file_name(url):
    name = url.rpartition("/")[2]
    if not name or "?" in name or "#" in name:
        fail("cannot derive a repository file name from '%s'" % url)
    return name

def _download_repo_impl(repository_ctx):
    urls = repository_ctx.attr.urls
    sha256s = repository_ctx.attr.sha256s
    if sha256s and len(sha256s) != len(urls):
        fail("download_repo got %d URLs but %d checksums" % (len(urls), len(sha256s)))
    files = [
        struct(name = _file_name(url), url = url, sha256 = sha256s[index] if sha256s else "")
        for index, url in enumerate(urls)
    ]
    write_downloads_repo(repository_ctx, files)

    # Reproducible even where the checksum was not known up front: every URL here carries its own
    # version, so the same URL is the same artifact, and the repo contents cache may share it.
    return repository_ctx.repo_metadata(reproducible = all_downloads_pinned(files))

download_repo = repository_rule(
    doc = """Files that a build reads as they are downloaded, with the preloaded-downloads manifest beside them.

    The repository exports each file, the `files` filegroup of all of them, and `preloaded-downloads-v1.tsv`.
    """,
    implementation = _download_repo_impl,
    environ = [DEFAULT_CANONICAL_ID_ENV],
    attrs = {
        # optional, and only where the checkout already owns a trustworthy hash - see write_downloads_repo
        "sha256s": attr.string_list(),
        "urls": attr.string_list(mandatory = True),
    },
)

def _executable_files(repository_ctx):
    """The sorted paths of the extracted files with an executable mode bit, or `None` on a Windows host.

    Only the fetch sees the modes of the archive. Bazel can restore the repository from the remote repo contents cache,
    and then it writes each file that an action reads with the mode `0555`. The list is part of the repository
    contents, so it keeps the modes of the archive. A Windows file system has no executable bit, so the list is unknown
    there. `-L` follows a link, as the collector does.
    """
    if repository_ctx.os.name.startswith("windows"):
        return None
    result = repository_ctx.execute(["find", "-L", ".", "-type", "f", "(", "-perm", "-100", "-o", "-perm", "-010", "-o", "-perm", "-001", ")"])
    if result.return_code != 0:
        fail("cannot list the executable files of %s: %s" % (repository_ctx.attr.url, result.stderr))
    return sorted([line.removeprefix("./") for line in result.stdout.splitlines() if line])

def _archive_links(repository_ctx):
    """The links of the extracted archive, each path with its target, or `None` on a Windows host.

    Bazel extracts a link of an archive as a link, but an action reads the file that it names, and the repo contents
    cache can restore the repository without the link. So the list keeps the links of the archive, as the executable
    list keeps the modes. `readlink` prints the target as the archive states it.
    """
    if repository_ctx.os.name.startswith("windows"):
        return None
    result = repository_ctx.execute(["find", ".", "-type", "l", "-exec", "readlink", "{}", ";", "-print"])
    if result.return_code != 0:
        fail("cannot list the links of %s: %s" % (repository_ctx.attr.url, result.stderr))
    lines = result.stdout.splitlines()
    if len(lines) % 2 != 0:
        fail("cannot list the links of %s: a link path or target holds a line end" % repository_ctx.attr.url)
    return {lines[index + 1].removeprefix("./"): lines[index] for index in range(0, len(lines), 2)}

def windows_entry_path(name):
    """The path of a zip entry whose name has `\\` as the separator, or `None` for a directory entry."""
    if name.endswith("\\"):
        return None
    return name.replace("\\", "/")

def _restore_windows_paths(repository_ctx):
    """Moves the files of a zip that a Windows tool wrote with `\\` separators to their directories.

    Outside Windows, Bazel extracts such an entry as one file with `\\` in its name, and a directory entry as an empty
    file.
    """
    if repository_ctx.os.name.startswith("windows"):
        return
    for path in repository_ctx.path(".").readdir():
        if "\\" not in path.basename:
            continue
        if not repository_ctx.attr.windows_paths:
            fail("%s separates entry names with `\\`. Set `windows_paths = True`, or a Windows host cannot extract it." % repository_ctx.attr.url)
        target = windows_entry_path(path.basename)
        if target == None:
            repository_ctx.delete(path)
        else:
            repository_ctx.rename(path, target)

def _download_and_extract_windows_paths(repository_ctx, urls):
    """Downloads a zip with `\\` separators on a Windows host and extracts it with .NET.

    Bazel takes a directory entry such as `runtimes\\` for a file and then cannot create the files below it.
    """
    if repository_ctx.attr.strip_prefix:
        fail("`windows_paths` does not support `strip_prefix`: %s" % repository_ctx.attr.url)
    archive = "_archive_download_" + _file_name(repository_ctx.attr.url)
    download = repository_ctx.download(
        url = urls,
        output = archive,
        sha256 = repository_ctx.attr.sha256,
        canonical_id = get_default_canonical_id(repository_ctx, urls),
        auth = get_auth(repository_ctx, urls),
    )
    extraction = repository_ctx.execute(
        [
            "powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            "$ErrorActionPreference = 'Stop'; Add-Type -AssemblyName System.IO.Compression.FileSystem; " +
            "[IO.Compression.ZipFile]::ExtractToDirectory($env:ARCHIVE, $env:DESTINATION)",
        ],
        environment = {
            "ARCHIVE": str(repository_ctx.path(archive)).replace("/", "\\"),
            "DESTINATION": str(repository_ctx.path(".")).replace("/", "\\"),
        },
    )
    if extraction.return_code != 0:
        fail("cannot extract %s: %s" % (repository_ctx.attr.url, extraction.stderr))
    repository_ctx.delete(archive)
    return download

def _is_hex(value):
    return all([ch in "0123456789abcdef" for ch in value.elems()])

def parse_sha1_output(stdout, is_windows = False):
    """Parses a 40-char lowercase SHA-1 hex digest from `sha1sum`, `shasum`, `openssl`, or `certutil` output."""
    lines = [line.strip() for line in stdout.splitlines() if line.strip()]
    if is_windows:
        if len(lines) < 2:
            return None
        candidate = lines[1].replace(" ", "").lower()
    else:
        if not lines:
            return None
        candidate = lines[0].split(" ")[0].split("\t")[0].lower()
    if len(candidate) != 40 or not _is_hex(candidate):
        return None
    return candidate

def _archive_sha1(repository_ctx, archive_path):
    """Computes the lowercase SHA-1 hex digest of an archive file inside a repository fetch."""
    is_windows = repository_ctx.os.name.startswith("windows")
    if is_windows:
        cmd = ["certutil", "-hashfile", archive_path, "SHA1"]
    elif repository_ctx.which("sha1sum"):
        cmd = [repository_ctx.which("sha1sum"), archive_path]
    elif repository_ctx.which("shasum"):
        cmd = [repository_ctx.which("shasum"), "-a", "1", archive_path]
    elif repository_ctx.which("openssl"):
        cmd = [repository_ctx.which("openssl"), "dgst", "-sha1", "-r", archive_path]
    else:
        fail("cannot compute SHA-1 of %s: neither sha1sum, shasum nor openssl is on PATH" % repository_ctx.attr.url)
    result = repository_ctx.execute(cmd)
    if result.return_code != 0:
        fail("cannot compute SHA-1 of %s: %s" % (repository_ctx.attr.url, result.stderr))
    sha1 = parse_sha1_output(result.stdout, is_windows = is_windows)
    if not sha1:
        fail("unexpected SHA-1 output for %s: %r" % (repository_ctx.attr.url, result.stdout))
    return sha1

def _extracted_download_repo_impl(repository_ctx):
    if repository_ctx.attr.patronus_filegroups_only and repository_ctx.getenv("INTELLIJ_PATRONUS_QUERY") == "1":
        targets = ['package(default_visibility = ["//visibility:public"])', 'filegroup(name = "files")']
        if repository_ctx.attr.executable_list:
            targets.extend([
                'exports_files(["%s"])' % EXECUTABLE_LIST_NAME,
                'filegroup(name = "%s")' % EXECUTABLE_FILES_NAME,
                'filegroup(name = "%s")' % LINK_FILES_NAME,
            ])
        if repository_ctx.attr.archive_checksums:
            targets.append('exports_files(["%s"])' % ARCHIVE_CHECKSUMS_NAME)
        repository_ctx.file("BUILD", "\n".join(targets) + "\n")
        return repository_ctx.repo_metadata(reproducible = False)

    urls = [repository_ctx.attr.url]
    exported = []
    if repository_ctx.attr.archive_checksums:
        archive_name = _file_name(repository_ctx.attr.url)
        tmp_archive = "_archive_download_" + archive_name
        result = repository_ctx.download(
            url = urls,
            output = tmp_archive,
            sha256 = repository_ctx.attr.sha256,
            canonical_id = get_default_canonical_id(repository_ctx, urls),
            auth = get_auth(repository_ctx, urls),
        )
        sha1 = _archive_sha1(repository_ctx, tmp_archive)
        repository_ctx.extract(
            archive = tmp_archive,
            strip_prefix = repository_ctx.attr.strip_prefix,
        )
        repository_ctx.delete(tmp_archive)
        repository_ctx.file(
            ARCHIVE_CHECKSUMS_NAME,
            json.encode({
                "archiveName": archive_name,
                "sha256": result.sha256,
                "sha1": sha1,
                "url": repository_ctx.attr.url,
                "version": repository_ctx.attr.archive_version,
            }) + "\n",
            executable = False,
        )
        exported.append(ARCHIVE_CHECKSUMS_NAME)
    elif repository_ctx.attr.windows_paths and repository_ctx.os.name.startswith("windows"):
        result = _download_and_extract_windows_paths(repository_ctx, urls)
    else:
        result = repository_ctx.download_and_extract(
            url = urls,
            sha256 = repository_ctx.attr.sha256,
            strip_prefix = repository_ctx.attr.strip_prefix,
            canonical_id = get_default_canonical_id(repository_ctx, urls),
            auth = get_auth(repository_ctx, urls),
        )
    _restore_windows_paths(repository_ctx)
    executables = None
    executable_files = ""
    if repository_ctx.attr.executable_list:
        executables = _executable_files(repository_ctx)
        links = _archive_links(repository_ctx)
        repository_ctx.file(EXECUTABLE_LIST_NAME, json.encode({"executables": executables, "links": links}) + "\n", executable = False)
        exported.append(EXECUTABLE_LIST_NAME)

        # The filegroups exist on every host, so a query that walks every select branch finds them. On a Windows host
        # the modes and the links are unknown, so both are empty.
        executable_files = """
filegroup(
    name = "%s",
    srcs = [path for path in %s if path in files],
)
filegroup(
    name = "%s",
    srcs = [path for path in %s if path in files],
)
""" % (
            EXECUTABLE_FILES_NAME,
            repr([path for path in (executables or []) if path not in (links or {})]),
            LINK_FILES_NAME,
            repr(sorted((links or {}).keys())),
        )
    repository_ctx.file(
        "BUILD",
        """
package(default_visibility = ["//visibility:public"])
files = glob(["**"], exclude = %s, allow_empty = False)
exports_files(files + %s)
filegroup(
    name = "files",
    srcs = files,
)
""" % (repr(["BUILD", "BUILD.bazel", "REPO.bazel"] + exported + repository_ctx.attr.excludes), repr(exported)) + executable_files,
    )

    # A repository with an unknown executable list stays out of the repo contents cache, so a Windows fetch cannot
    # hand it to a macOS or Linux host. A repository without a list stays reproducible on every host.
    pinned = bool(repository_ctx.attr.sha256) or bool(result.sha256)
    known_list = not repository_ctx.attr.executable_list or executables != None
    return repository_ctx.repo_metadata(reproducible = pinned and known_list)

extracted_download_repo = repository_rule(
    doc = """An archive a build needs *unpacked*, extracted once by Bazel instead of by the build.

    [download_repo] takes the network out of an assembly: the archive arrives as a declared input and the
    downloader reads it from there. An archive whose *contents* the build reads is extracted here, and the consumer
    is handed files rather than a directory it has to populate. The `excludes` globs drop the junk entries an
    archive carries, such as `.DS_Store`.

    With `executable_list`, the repository also exports its executable list, `executables.json`, apart from
    `files`. The list names each file that the archive gives an executable mode bit, and each link of the archive with its
    target, as `{"executables": [<path>, ...], "links": {<path>: <target>, ...}}`. On a Windows host both values are
    `null`, and the repository is not reproducible. The `executable_files` filegroup holds the files of `files` that
    the list names as executable, without the links, and `link_files` holds the links. On a Windows host both are empty.
    """,
    implementation = _extracted_download_repo_impl,
    environ = [DEFAULT_CANONICAL_ID_ENV],
    attrs = {
        # writes and exports `archive-checksums.json` with the name, the SHA-256, the SHA-1, the URL and `archive_version` of the
        # downloaded archive. The software bill of materials of the installers reads it.
        "archive_checksums": attr.bool(default = False),
        "archive_version": attr.string(),
        # globs of the extracted files that the `files` filegroup leaves out, beside the BUILD files and the `REPO.bazel`
        # boundary file that Bazel writes into the repository
        "excludes": attr.string_list(),
        # writes and exports `executables.json`. Only a repository whose list the collector reads sets it,
        # because a fetch on a Windows host then keeps the repository out of the repo contents cache.
        "executable_list": attr.bool(default = False),
        "patronus_filegroups_only": attr.bool(
            doc = "Skip extraction in Patronus queries when no target names an individual file in the archive.",
        ),
        # optional, exactly as in download_repo: these URLs carry their version, so the same URL is the same
        # artifact and an unpinned fetch costs a re-download only when the version moves
        "sha256": attr.string(),
        "strip_prefix": attr.string(),
        "url": attr.string(mandatory = True),
        "windows_paths": attr.bool(doc = "The archive is a zip that separates entry names with `\\\\`, as some Windows tools write it."),
    },
)

def text_repo_files(file_name, content):
    """The files of a [text_repo], by path: `file_name` with `content`, and a BUILD that exports it."""
    return {
        "BUILD": 'package(default_visibility = ["//visibility:public"])\n\nexports_files(["%s"])\n' % file_name,
        file_name: content,
    }

def _text_repo_impl(repository_ctx):
    for path, content in text_repo_files(repository_ctx.attr.file_name, repository_ctx.attr.content).items():
        repository_ctx.file(path, content, executable = False)
    return repository_ctx.repo_metadata(reproducible = True)

text_repo = repository_rule(
    doc = """One file that holds a pinned value as text, byte for byte, such as a version a plugin ships.

    Not a download: it has no preloaded-downloads manifest and joins no dev-launch set. A plugin component reads it as a
    declared input, so the layout of the plugin copies a file instead of running the production generator. The
    extension passes the value as `content`, so a bump of it refetches this repository and no other.
    """,
    implementation = _text_repo_impl,
    attrs = {
        "content": attr.string(mandatory = True),
        "file_name": attr.string(mandatory = True),
    },
)
