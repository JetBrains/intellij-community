"""The jar of the source files of modules, as `zipSourcesOfModules` of the build scripts writes it."""

def _entry_path(file, source_roots):
    """The path of `file` in the jar: its path below the first source root of its package that holds it."""
    package_directory = "/".join([part for part in [file.owner.workspace_root, file.owner.package] if part])
    relative = file.path[len(package_directory) + 1:] if package_directory else file.path
    if package_directory and not file.path.startswith(package_directory + "/"):
        fail("%s is not below the directory of its package %s" % (file.path, package_directory), attr = "srcs")
    for root in source_roots:
        if relative.startswith(root + "/"):
            return relative[len(root) + 1:]
    fail("%s is below none of the source roots %s of its package" % (file.path, source_roots), attr = "srcs")

def _module_sources_jar_impl(ctx):
    out = ctx.actions.declare_file(ctx.attr.out)
    entries = {}
    for file in ctx.files.srcs:
        path = _entry_path(file, ctx.attr.source_roots)
        if path in entries:
            fail("%s and %s go to the same entry %s" % (entries[path].path, file.path, path), attr = "srcs")
        entries[path] = file
    entry_arguments = ctx.actions.args()
    for path in sorted(entries.keys()):
        entry_arguments.add("%s=%s" % (path, entries[path].path))

    # The entries go in a file: on Windows they exceed the limit of the command line.
    entry_arguments.use_param_file("@%s", use_always = True)
    entry_arguments.set_param_file_format("multiline")
    ctx.actions.run(
        executable = ctx.executable._zipper,
        # `c` writes the zip and `C` deflates each entry, as `zipWithCompression` does.
        arguments = ["cC", out.path, entry_arguments],
        inputs = ctx.files.srcs,
        outputs = [out],
        mnemonic = "ModuleSourcesJar",
        progress_message = "Writing the sources jar %{label}",
    )
    return [DefaultInfo(files = depset([out]))]

module_sources_jar = rule(
    doc = """The jar `out` of the source files `srcs`, each at its path below a source root of the package of the file.

The files can come from more than one package, for example from the filegroups of the source files of two modules.
The entries are deflated, as in the jar of the build scripts, in the order of their paths. The zipper gives each entry
the same time, so the same files give the same bytes. The jar holds no directory entry.""",
    implementation = _module_sources_jar_impl,
    attrs = {
        "out": attr.string(doc = "The file name of the jar.", mandatory = True),
        "source_roots": attr.string_list(
            doc = "The source roots of the modules, relative to the package of each file. The first root that holds a file applies.",
            mandatory = True,
            allow_empty = False,
        ),
        "srcs": attr.label_list(doc = "The source files of the modules.", allow_files = True, mandatory = True),
        "_zipper": attr.label(default = Label("@bazel_tools//tools/zip:zipper"), executable = True, cfg = "exec"),
    },
)
