"""Rules and providers for the `non_classpath_data` attribute of `ij_plugin_module`."""

load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", _jvm_platform_transition = "jvm_platform_transition")
load("@rules_pkg//pkg:providers.bzl", "PackageFilesInfo")
load(":ij_plugin_library_jars.bzl", "library_jars", "select_library_jar")

_TAR_TOOLCHAIN_TYPE = "@tar.bzl//tar/toolchain:type"

IjPluginArchiveDataInfo = provider(
    doc = "A TAR archive that the packager extracts into the plugin distribution. The `ij_plugin_archive_data` rule gives it.",
    fields = {
        "archive": "The TAR archive, optionally compressed",
        "strip_components": "The number of leading path components to remove from each entry",
        "destination": "The directory for the entries, relative to the plugin directory or to the directory of a content module; `\"\"` is the root",
    },
)

def _ij_plugin_archive_data_impl(ctx):
    destination = ctx.attr.destination
    if destination.startswith("/") or destination.endswith("/") or any([c in destination for c in [":", "\n"]]):
        fail("unsupported destination %r: expected a relative path without a trailing '/', ':' and line breaks" % destination, attr = "destination")
    if ctx.attr.strip_components < 0:
        fail("strip_components must not be negative", attr = "strip_components")
    return [IjPluginArchiveDataInfo(
        archive = ctx.file.archive,
        strip_components = ctx.attr.strip_components,
        destination = destination,
    )]

ij_plugin_archive_data = rule(
    doc = """A TAR archive for the `non_classpath_data` attribute of `ij_plugin_module`.

    The packager extracts the entries of the archive into the plugin distribution. It does not unpack them into a Bazel directory first,
    so the files are written once. Each regular file gets the mode of its entry in `file-attributes.txt`, without the setuid, setgid and
    sticky bits.
    A relative symbolic link to a path inside `destination` stays a symbolic link. The packager refuses a hard link and a link that points
    outside `destination`.
    """,
    implementation = _ij_plugin_archive_data_impl,
    attrs = {
        "archive": attr.label(
            mandatory = True,
            allow_single_file = [".tar", ".tar.gz", ".tgz"],
            doc = "The archive to extract, for example the `files` target of a `download_repo` repository.",
        ),
        "strip_components": attr.int(
            doc = "The number of leading path components to remove from each entry. An entry with fewer components is not extracted.",
            default = 0,
        ),
        "destination": attr.string(
            doc = "The directory for the entries, relative to the plugin directory. The default `\"\"` puts the entries at the root.",
            default = "",
        ),
    },
    provides = [IjPluginArchiveDataInfo],
)

def _ij_plugin_library_entries_impl(ctx):
    library = ctx.attr.library[0]
    jar = select_library_jar(ctx.attr.jar_name, library_jars(library), library.label, attr = "jar_name")
    if not ctx.attr.entries:
        fail("entries must not be empty", attr = "entries")
    dest_src_map = {}
    for entry, destination in ctx.attr.entries.items():
        is_directory = entry.endswith("/")
        entry_path = entry.removesuffix("/")
        if (not entry_path or entry_path.startswith("/") or "//" in entry or not destination or destination.startswith("/") or
            destination.endswith("/") or ".." in destination.split("/")):
            fail(
                "unsupported mapping %r -> %r: expected a file or directory entry and a relative path without a trailing '/'" %
                (entry, destination),
                attr = "entries",
            )
        if entry_path.rpartition("/")[2] != destination.rpartition("/")[2]:
            fail("the entry %r and its destination %r must have the same name" % (entry, destination), attr = "entries")
        if is_directory:
            output = ctx.actions.declare_directory(ctx.label.name + "/" + destination)
            bsdtar = ctx.toolchains[_TAR_TOOLCHAIN_TYPE]

            # A pattern matches the directory and each entry under it. bsdtar fails if the pattern matches no entry.
            ctx.actions.run(
                executable = bsdtar.tarinfo.binary,
                arguments = [
                    "-x",
                    "-f",
                    jar.path,
                    "-C",
                    output.path,
                    "--strip-components",
                    str(len(entry_path.split("/"))),
                    entry_path,
                ],
                inputs = [jar],
                tools = bsdtar.default.files,
                outputs = [output],
                env = bsdtar.tarinfo.default_env,
                mnemonic = "ExtractLibraryDirectory",
                progress_message = "Extracting %s from %s for %%{label}" % (entry, jar.basename),
            )
        else:
            output = ctx.actions.declare_file(ctx.label.name + "/" + destination)

            # `f` puts the entry into the `-d` directory without its own directories, so the file gets the declared path.
            ctx.actions.run(
                executable = ctx.executable._zipper,
                arguments = ["xf", jar.path, "-d", output.dirname, entry],
                inputs = [jar],
                outputs = [output],
                mnemonic = "ExtractLibraryEntry",
                progress_message = "Extracting %s from %s for %%{label}" % (entry, jar.basename),
            )
        dest_src_map[destination] = output
    return [
        DefaultInfo(files = depset(dest_src_map.values())),
        PackageFilesInfo(dest_src_map = dest_src_map, attributes = {"mode": "0644"}),
    ]

ij_plugin_library_entries = rule(
    doc = """Entries of a library JAR for the `non_classpath_data` attribute of `ij_plugin_module`.

    The rule extracts each entry of `entries` from the JAR, and maps it to its path in the plugin distribution with the mode `0644`.
    An entry that ends with `/` is a directory. The rule extracts each entry under it, and gives each regular file the mode `0644`.
    Use it with `packed_deps_entry_renaming` that skips the same entries, to move files from a JAR to the plugin directory.
    The JNA plugin does this for the native files of JNA, see `community/plugins/jna/plugin/BUILD.bazel`.
    """,
    implementation = _ij_plugin_library_entries_impl,
    attrs = {
        "library": attr.label(
            mandatory = True,
            providers = [JavaInfo],
            # the JAR is the same for each target platform, as in `packed_deps`
            cfg = _jvm_platform_transition,
            doc = "The library target, for example `@lib//:libraries-jna-jna`.",
        ),
        "jar_name": attr.string(
            mandatory = True,
            doc = "The file name of the JAR of `library`, with or without the version, for example `jna.jar`.",
        ),
        "entries": attr.string_dict(
            mandatory = True,
            doc = """Maps the path of an entry in the JAR to its path in the plugin distribution, relative to the plugin directory or to
            the directory of a content module. The two paths must have the same last name. An entry that ends with `/` maps a
            directory, for example `"resources/com/pty4j/native/win/x86-64/": "lib/pty4j/win/x86-64"`. The destination has no
            trailing `/`.""",
        ),
        "_zipper": attr.label(
            default = Label("@bazel_tools//tools/zip:zipper"),
            executable = True,
            cfg = "exec",
        ),
    },
    provides = [PackageFilesInfo],
    toolchains = [_TAR_TOOLCHAIN_TYPE],
)
