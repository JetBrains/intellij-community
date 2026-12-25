"""The jars of an IDE export with their searchable options, as a replacement tree of `intellij_components_dist`."""

load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":intellij_dist.bzl", "IntellijDistInfo", "dist_home_path")

def _injector_resources(_os, _inputs):
    """Rust `dist-installer searchable-options` rewrites target jars in parallel."""
    return {"cpu": 4, "memory": 256}

def _runfile_path(ctx, file):
    path = file.short_path
    return path[3:] if path.startswith("../") else ctx.workspace_name + "/" + path

def _dist_searchable_options_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    out = ctx.actions.declare_directory(ctx.label.name)
    args = ctx.actions.args()
    args.add("searchable-options")
    options = ctx.file.options
    if options:
        args.add("--options=" + options.path)
    else:
        options = ctx.actions.declare_file(ctx.label.name + ".no-options/content.json")
        ctx.actions.write(options, "{}")
        args.add("--options=" + options.dirname)
    args.add("--layout=" + ctx.file.layout.path)
    args.add("--application-info-module=" + ctx.attr.application_info_module)
    direct_inputs = [options, ctx.file.layout, info.home]
    transitive_inputs = []
    if info.mac_binaries:
        args.add("--home=" + dist_home_path(info))
    else:
        runtime_files = info.runtime_files.to_list()
        spec = ctx.actions.declare_file(ctx.label.name + ".home.json")
        ctx.actions.write(spec, json.encode({
            "layout": dist_home_path(info) + "/local-layout.json",
            "runfiles": {_runfile_path(ctx, file): file.path for file in runtime_files if not file.is_directory},
            "directoryRunfiles": {_runfile_path(ctx, file): file.path for file in runtime_files if file.is_directory},
        }))
        args.add("--home-spec=" + spec.path)
        direct_inputs.append(spec)
        transitive_inputs.append(info.runtime_files)
    for base in ctx.files.bases:
        args.add("--base=" + base.path)
        direct_inputs.append(base)
    args.add("--out=" + out.path)
    ctx.actions.run(
        executable = ctx.executable._injector,
        arguments = [args],
        inputs = depset(direct_inputs, transitive = transitive_inputs),
        outputs = [out],
        mnemonic = "DistSearchableOptions",
        progress_message = "Injecting the searchable options into the jars of %s" % ctx.attr.dist.label,
        # The jars of the export state the build number.
        execution_requirements = installer_stamps_execution_requirements(ctx, {"block-network": "1"}),
        resource_set = _injector_resources,
    )
    return [DefaultInfo(files = depset([out]))]

dist_searchable_options = rule(
    doc = """Writes the jars of an export or local launch that get searchable options, each with its options, as one tree.

The tree has the paths of the jars relative to the home. A final export takes it in `replacement_trees`, so the composer
places each jar of the tree in place of the component jar. `dist-installer searchable-options` states the rules of the
injection, as production states them in `JarPackager`. With `bases`, the tree also holds every file of each base tree,
and a jar of a base tree gets its options there, so one tree replaces each destination once. Two base trees never have
the same path.""",
    implementation = _dist_searchable_options_impl,
    attrs = {
        "dist": attr.label(
            doc = "The export or local launch (`*_launch`) whose jars get the options, an `intellij_components_dist` target.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "options": attr.label(
            doc = "The output directory of `traverseUI`, with `content.json`. Without it, the tree holds only `bases`.",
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
            default = "//build/dist-tools/bins/dist-installer:dist-installer",
            executable = True,
            cfg = "exec",
        ),
    } | INSTALLER_STAMPS_ATTRS,
)
