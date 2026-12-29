"""The jars of an installer with their late content, as a replacement tree of `intellij_components_dist`."""

load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":dist_plugin_stamps.bzl", "PLUGIN_STAMP_ATTRS", "add_plugin_stamp_args")
load(":intellij_dist.bzl", "IntellijDistInfo", "dist_home_path")

def _installer_jars_resources(_os, _inputs):
    """`dist-installer installer-jars` rewrites the jars in parallel."""
    return {"cpu": 4, "memory": 256}

def _runfile_path(ctx, file):
    path = file.short_path
    return path[3:] if path.startswith("../") else ctx.workspace_name + "/" + path

def _dist_installer_jars_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    out = ctx.actions.declare_directory(ctx.label.name)
    args = ctx.actions.args()
    args.add("installer-jars")
    args.add("--layout=" + ctx.file.layout.path)
    args.add("--application-info-module=" + ctx.attr.application_info_module)
    direct_inputs = [ctx.file.layout, info.home] + add_plugin_stamp_args(ctx, args, info.plugin_stamps)
    if ctx.file.options:
        args.add("--options=" + ctx.file.options.path)
        direct_inputs.append(ctx.file.options)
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
        executable = ctx.executable._dist_installer,
        arguments = [args],
        inputs = depset(direct_inputs, transitive = transitive_inputs),
        outputs = [out],
        mnemonic = "DistInstallerJars",
        progress_message = "Writing the installer jars of %s" % ctx.attr.dist.label,
        # The main jar of each bundled plugin states the build number.
        execution_requirements = installer_stamps_execution_requirements(ctx, {"block-network": "1"}),
        resource_set = _installer_jars_resources,
    )
    return [DefaultInfo(files = depset([out]))]

dist_installer_jars = rule(
    doc = """Writes the jars of an export or local launch that get late content in an installer, as one tree.

A jar gets its searchable options, with the rules of `JarPackager`. The main jar of each bundled plugin gets the version
and the range of its published zip, from the stamps table of `dist` and the build number. So the actions that pack the
jars do not read the build number. The core plugin, the built-in help plugin and a plugin that another build packs get no
version. `dist-installer installer-jars` states the rules.

The tree has the paths of the jars relative to the home. A final export takes it in `replacement_trees`, so the composer
places each jar of the tree in place of the component jar. With `bases`, the tree also holds every file of each base tree,
and a jar of a base tree gets its late content there, so one tree replaces each destination once. Two base trees never
have the same path.""",
    implementation = _dist_installer_jars_impl,
    attrs = {
        "dist": attr.label(
            doc = "The export or local launch (`*_launch`) whose jars the tree replaces, an `intellij_components_dist` target.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "options": attr.label(
            doc = "The output directory of `traverseUI`, with `content.json`. Without it, no jar gets options.",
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
        "_dist_installer": attr.label(
            default = "//build/dist-tools/bins/dist-installer:dist-installer",
            executable = True,
            cfg = "exec",
        ),
    } | INSTALLER_STAMPS_ATTRS | PLUGIN_STAMP_ATTRS,
)
