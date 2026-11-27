"""Rules and providers for the `non_classpath_data` attribute of `ij_plugin_module`."""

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
