"""The jars of an IDE export with their searchable options, as a replacement tree of `intellij_components_dist`."""

load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":intellij_dist.bzl", "IntellijDistInfo", "dist_home_path")

def _injector_resources(_os, _inputs):
    """One JVM that rewrites a few jars."""
    return {"cpu": 1, "memory": 512}

def _dist_searchable_options_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    if not info.mac_binaries:
        fail("%s: `dist` must be an export, not a local launch" % ctx.label, attr = "dist")
    out = ctx.actions.declare_directory(ctx.label.name)
    args = ctx.actions.args()
    args.add("--options=" + ctx.file.options.path)
    args.add("--layout=" + ctx.file.layout.path)
    args.add("--application-info-module=" + ctx.attr.application_info_module)
    args.add("--home=" + dist_home_path(info))
    inputs = [ctx.file.options, ctx.file.layout, info.home]
    for base in ctx.files.bases:
        args.add("--base=" + base.path)
        inputs.append(base)
    args.add("--out=" + out.path)
    ctx.actions.run(
        executable = ctx.executable._injector,
        arguments = [args],
        inputs = inputs,
        outputs = [out],
        mnemonic = "DistSearchableOptions",
        progress_message = "Injecting the searchable options into the jars of %s" % ctx.attr.dist.label,
        # The jars of the export state the build number.
        execution_requirements = installer_stamps_execution_requirements(ctx, {"block-network": "1"}),
        resource_set = _injector_resources,
    )
    return [DefaultInfo(files = depset([out]))]

dist_searchable_options = rule(
    doc = """Writes the jars of an export that get searchable options, each with its options, as one tree.

The tree has the paths of the jars relative to the home. A final export takes it in `replacement_trees`, so the composer
places each jar of the tree in place of the component jar. `searchable-options-injector` states the rules of the
injection, as production states them in `JarPackager`. With `bases`, the tree also holds every file of each base tree,
and a jar of a base tree gets its options there, so one tree replaces each destination once. Two base trees never have
the same path.""",
    implementation = _dist_searchable_options_impl,
    attrs = {
        "dist": attr.label(
            doc = "The export whose jars get the options, an `intellij_components_dist` target without `local_launch`.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "options": attr.label(
            doc = "The output directory of `traverseUI`, with `content.json`.",
            mandatory = True,
            allow_single_file = True,
        ),
        "layout": attr.label(
            doc = "The runtime module repository layout of the export, see `dist_runtime_module_repository.bzl`.",
            mandatory = True,
            allow_single_file = [".json"],
        ),
        "application_info_module": attr.string(
            doc = "The module of the core plugin whose jar gets the options of `com.intellij`.",
            mandatory = True,
        ),
        "bases": attr.label_list(
            doc = "Trees of files that replace files of the export already, with paths relative to the home.",
            allow_files = True,
        ),
        "_injector": attr.label(
            default = "//platform/build-scripts/bazel-rules/searchable-options-injector:searchable_options_injector",
            executable = True,
            cfg = "exec",
        ),
    } | INSTALLER_STAMPS_ATTRS,
)
