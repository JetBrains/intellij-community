"""The generated resources of the bundled plugins of an installer, and the doc authoring assets of an installer build.

A plugin layout of the build scripts can state a resource generator as `LayoutAssetSpec.OMITTED`. A plain distribution
then has no file for it. The legacy build scripts run the generator, often an IDE run, and write its files into the
home. For an installer that takes its content from a Bazel export, an action of this file runs the IDE of the
distribution of the host instead, and a component places the files in the installer export:

- `ide_shared_index` runs `dump-shared-index` with the native launcher of an export, as the `isIde` mode of
  `PreSharedIndexesGenerator` of the build scripts does, and `dist shared-index` names the index as that generator does;
- `ide_generated_resource_component` is the component of one target platform that places those files;
- `ide_generated_resources` declares both for each resource of a product and gives the components of each platform to
  the installer distribution of that platform.

The files are new files of the export, not replacements of component files, so a component places them. The local
launch of the installer distribution states their modes too, because it composes the same components.

`ide_doc_authoring_assets` declares the IDE runs of `inspectopedia-generator` and `keymap` and their zips, the files
that `buildAdditionalAuthoringArtifacts` of the build scripts publishes.
"""

load("//platform/build-scripts/bazel-rules:dist_app_starter_run.bzl", "dist_app_starter_run")
load("//platform/build-scripts/bazel-rules:intellij_dist.bzl", "DistPlacementInfo", "IntellijDevComponentInfo", "IntellijDistInfo", "dist_home_path")
load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "ide_run_execution_requirements", "installer_stamps_execution_requirements")
load(":host_platforms.bzl", "host_select")
load(":installer_selection.bzl", "selected_by_step")

_SHARED_INDEX_TOOL = "//build/dist-tools/bins/shared-index:shared-index"

GeneratedResourceInfo = provider(
    doc = "The files of one generated resource of a bundled plugin.",
    fields = {
        "tree": "The directory that holds each file of the resource at its path below `destination`.",
        "records": "The file records of the collector, `--files-file`, which name each file of `tree` at its destination.",
        "destination": "The home-relative slash path of the directory that gets the files.",
    },
)

# The arguments that `PreSharedIndexesGenerator` adds to each command: `trustMeMySharedIndexesAreOsIndependent` and
# `makeMyBinariesReproducible`.
SHARED_INDEX_COMMON_ARGUMENTS = [
    "--additional-os=windows",
    "--additional-os=linux",
    "--additional-os=mac",
    "--generate-binary-reproducible-maps=true",
]

def shared_index_resource(
        name,
        command,
        destination,
        arguments = [],
        roots = [],
        root_option = "--root",
        dist = None,
        launcher = None):
    """One shared index of a bundled plugin, an entry of the `resources` of `ide_generated_resources`.

    Args:
        name: the name of the resource in the target names.
        command: the `dump-shared-index` command, such as `python-sdk`. It starts the file name of the index.
        destination: the home-relative directory of the index, the directory of the generator in the plugin.
        arguments: the arguments of the command after the root arguments, as the build scripts pass them.
        roots: the files that the command indexes. Each becomes `<root_option>=<path>` before `arguments`.
        root_option: the option that names each root, `--root` by default.
        dist: optional export target or `select` to run `dump-shared-index` on instead of `<dist_name>_dist_<host>`.
            Set this with `launcher` when the product bundles the plugin without `intellij.indexing.shared`.
        launcher: the file name of the native launcher of `dist` when `dist` is set.
    """
    if (dist == None) != (launcher == None):
        fail("shared_index_resource %s: `dist` and `launcher` must be set together" % name)
    return struct(
        name = name,
        command = command,
        destination = destination,
        arguments = arguments,
        roots = roots,
        root_option = root_option,
        dist = dist,
        launcher = launcher,
    )

def _app_starter_resources(_os, _inputs):
    """One IDE process that indexes on every core: the JVM heap of the export's vmoptions and its threads."""
    return {"cpu": 8, "memory": 4096}

def _launcher_path(ctx, info):
    home = dist_home_path(info)
    if info.home_prefix == "Contents":
        return home + "/MacOS/" + ctx.attr.launcher
    if ctx.attr.launcher.endswith(".exe"):
        fail("%s: the run script is a shell script, so a Windows export cannot run" % ctx.label, attr = "launcher")
    return home + "/bin/" + ctx.attr.launcher

def _ide_shared_index_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    if not info.mac_binaries:
        fail("%s: `dist` must be an export, not a local launch" % ctx.label, attr = "dist")
    output = ctx.actions.declare_directory(ctx.label.name + ".output")

    # The IDE takes each path relative to the execution root, its working directory. The name of the index and its
    # text file take the file name of each root, so they do not depend on the execution root.
    roots = ctx.files.roots
    ide_arguments = [ctx.attr.root_option + "=" + root.path for root in roots] + ctx.attr.arguments
    named_arguments = [ctx.attr.root_option + "=" + root.basename for root in roots] + ctx.attr.arguments
    run = ctx.actions.args()
    run.add(ctx.file._script)
    run.add(_launcher_path(ctx, info))
    run.add(output.path)
    run.add("--")
    run.add_all(["dump-shared-index", ctx.attr.command, "--output=" + output.path, "--compression=plain"] + ide_arguments)
    ctx.actions.run(
        # The shell runs the script, as `dist_app_starter_run` runs it.
        executable = "/bin/sh",
        arguments = [run],
        inputs = [ctx.file._script, info.home] + roots,
        outputs = [output],
        # The JVM takes the file name encoding from the locale. The action environment has no locale, so a root with a
        # non-ASCII file name, such as `Þfoo.go` of the Go SDK, fails to extract.
        env = {"LC_ALL": "C.UTF-8"},
        mnemonic = "DistSharedIndex",
        progress_message = "Generating the shared index %s with %s" % (ctx.attr.command, ctx.attr.dist.label),
        # As for `dist_app_starter_run`: a macOS run reaches the keychain and the daemon of the user, and the export of an
        # installer build can state its build number.
        execution_requirements = {"block-network": "1", "no-remote-cache": "1"} if info.home_prefix == "Contents" else ide_run_execution_requirements(ctx, {"block-network": "1"}),
        resource_set = _app_starter_resources,
    )

    tree = ctx.actions.declare_directory(ctx.label.name)
    records = ctx.actions.declare_file(ctx.label.name + ".files.json")
    name = ctx.actions.args()
    name.add(output.path, format = "--index-output=%s")
    name.add(ctx.attr.command, format = "--command=%s")
    name.add_all(named_arguments, format_each = "--arg=%s")
    name.add(ctx.attr.destination, format = "--destination=%s")
    name.add(tree.path, format = "--out=%s")
    name.add(records, format = "--records=%s")
    ctx.actions.run(
        executable = ctx.executable._shared_index,
        arguments = [name],
        inputs = [output],
        outputs = [tree, records],
        mnemonic = "DistSharedIndexName",
        progress_message = "Naming the shared index %{label}",
        execution_requirements = ide_run_execution_requirements(ctx),
    )
    return [
        DefaultInfo(files = depset([tree])),
        GeneratedResourceInfo(tree = tree, records = records, destination = ctx.attr.destination),
    ]

ide_shared_index = rule(
    doc = """A shared index of a bundled plugin: one `dump-shared-index` run of an export, as the build scripts name it.

The action starts the native launcher of the export with `dist_app_starter_run.sh`, as `dist_app_starter_run` does, and
runs `dump-shared-index <command> --output=<dir> --compression=plain`, then a `<root_option>=<path>` argument for each root,
then the `arguments`. `dist shared-index` writes `<command>-<argument hash>-<weak hash>.ijx` and the `.txt` file with the
arguments, as `PreSharedIndexesGenerator` does. The argument hash takes the file name of each root, not its path.

The output is the directory of the two files, and `GeneratedResourceInfo` names them at `destination`. A Windows export
cannot run.""",
    implementation = _ide_shared_index_impl,
    attrs = {
        "arguments": attr.string_list(doc = "The arguments of the command after the root arguments."),
        "command": attr.string(doc = "The `dump-shared-index` command.", mandatory = True),
        "destination": attr.string(doc = "The home-relative slash path of the directory of the index.", mandatory = True),
        "dist": attr.label(
            doc = "The export to run, an `intellij_components_dist` target without `local_launch`.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "launcher": attr.string(doc = "The file name of the native launcher of the export.", mandatory = True),
        "root_option": attr.string(default = "--root", doc = "The option that names each root."),
        "roots": attr.label_list(doc = "The files that the command indexes.", allow_files = True),
        "_script": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:dist_app_starter_run.sh"),
            allow_single_file = True,
        ),
        "_shared_index": attr.label(default = Label(_SHARED_INDEX_TOOL), executable = True, cfg = "exec"),
    } | INSTALLER_STAMPS_ATTRS,
)

def _ide_generated_resource_component_impl(ctx):
    resource = ctx.attr.resource[GeneratedResourceInfo]
    manifest = ctx.actions.declare_file(ctx.label.name + ".component.json")
    args = ctx.actions.args()
    args.add(manifest, format = "--component-manifest=%s")
    args.add(ctx.attr.component_name, format = "--kind=%s")
    args.add(ctx.attr.target_platform, format = "--platform=%s")
    args.add(resource.records, format = "--files-file=%s")
    ctx.actions.run(
        executable = ctx.executable._collector,
        arguments = [args],
        inputs = [resource.records, resource.tree],
        outputs = [manifest],
        mnemonic = "IntellijDevFiles",
        progress_message = "Naming the generated resource files of %{label}",
        execution_requirements = installer_stamps_execution_requirements(ctx),
    )
    return [
        DefaultInfo(files = depset([manifest, resource.tree]), runfiles = ctx.runfiles(files = [resource.tree])),
        IntellijDevComponentInfo(
            name = ctx.attr.component_name,
            manifest = manifest,
            payload = depset([resource.tree]),
            plugin_classpath_part = None,
            plugin_classpath_prefix = None,
        ),
        DistPlacementInfo(files = {}, trees = {resource.destination: resource.tree}, executables = []),
    ]

ide_generated_resource_component = rule(
    doc = """The component of one target platform that places the files of a generated resource.

The collector names each file of the resource at its destination, with the mode 0644. The directory of the files is
the payload, and the placement links it as a whole at the destination. So no other component may place a file below
the destination.""",
    implementation = _ide_generated_resource_component_impl,
    attrs = {
        "component_name": attr.string(doc = "The name of the component in its manifest and the completeness check.", mandatory = True),
        "resource": attr.label(doc = "The generated resource.", mandatory = True, providers = [GeneratedResourceInfo]),
        "target_platform": attr.string(doc = "The `HOST_PLATFORMS` key of the component.", mandatory = True),
        "_collector": attr.label(default = Label("//build:dist_packed_jars"), executable = True, cfg = "exec"),
    } | INSTALLER_STAMPS_ATTRS,
)

def ide_generated_resources(prefix, dist_name, launcher, platforms, resources):
    """Declares the generated resources of the installers of one product in its package, and returns their components.

    For each resource, `<prefix>_<resource name>` runs on `resource.dist` when set, or on `<dist_name>_dist_<host platform>`,
    as the searchable options of `ide_installer_targets` do. `<prefix>_<resource name>_<platform>` is its component for each
    platform. Every target is `manual`.

    Args:
        prefix: the prefix of the target names, the prefix of the installer targets of `ide_installer_targets`.
        dist_name: the prefix of the names of the distributions.
        launcher: the file name of the native launcher, `plan.launch.model["baseFileName"]`.
        platforms: the platforms of the installers.
        resources: the resources, each a value of `shared_index_resource`.

    Returns:
        A dict from each platform to `struct(components, names)`: the labels of its components and their names. The
        installer distribution of the platform adds both to its platform components. Both are empty when the build skips
        the step `prebuild_shared_indexes`.
    """
    result = {platform: struct(components = [], names = []) for platform in platforms}
    for resource in resources:
        index = "%s_%s" % (prefix, resource.name)
        ide_shared_index(
            name = index,
            arguments = resource.arguments,
            command = resource.command,
            destination = resource.destination,
            dist = resource.dist if resource.dist != None else ":%s_dist_host" % dist_name,
            launcher = resource.launcher if resource.launcher != None else launcher,
            root_option = resource.root_option,
            roots = resource.roots,
            tags = ["manual"],
        )
        for platform in platforms:
            component = "%s_%s" % (index, platform)
            ide_generated_resource_component(
                name = component,
                component_name = "generated_" + resource.name,
                resource = ":" + index,
                target_platform = platform,
                tags = ["manual"],
            )
            result[platform].components.append(":" + component)
            result[platform].names.append("generated_" + resource.name)
    return {
        platform: struct(
            components = selected_by_step("installer_generated_shared_indexes", generated.components, empty = []),
            names = selected_by_step("installer_generated_shared_indexes", generated.names, empty = []),
        )
        for platform, generated in result.items()
    }

def _ide_tree_zip_impl(ctx):
    tree = ctx.file.tree
    if not tree.is_directory:
        fail("%s: `tree` must give one directory" % ctx.label, attr = "tree")
    out = ctx.actions.declare_file(ctx.attr.out)
    args = ctx.actions.args()

    # `c` writes the zip and `C` deflates each entry, as `zipWithCompression` does by default.
    args.add("cC")
    args.add(out)
    args.add_all([tree], map_each = _zip_entry, expand_directories = True)
    ctx.actions.run(
        executable = ctx.executable._zipper,
        arguments = [args],
        inputs = [tree],
        outputs = [out],
        mnemonic = "DistTreeZip",
        progress_message = "Zipping %{label}",
        execution_requirements = installer_stamps_execution_requirements(ctx),
    )
    return [DefaultInfo(files = depset([out]))]

def _zip_entry(file):
    return "%s=%s" % (file.tree_relative_path, file.path)

ide_tree_zip = rule(
    doc = "The zip `out` of the files of a directory, each at its path in the directory, as `zipWithCompression` of the build scripts writes it.",
    implementation = _ide_tree_zip_impl,
    attrs = {
        "out": attr.string(doc = "The file name of the zip.", mandatory = True),
        "tree": attr.label(doc = "The directory to zip.", mandatory = True, allow_single_file = True),
        "_zipper": attr.label(default = Label("@bazel_tools//tools/zip:zipper"), executable = True, cfg = "exec"),
    } | INSTALLER_STAMPS_ATTRS,
)

def ide_doc_authoring_assets(prefix, dist_name, launcher, product_code):
    """Declares the doc authoring assets of the installers of one product in its package, and returns them.

    `<prefix>_inspections` and `<prefix>_keymap` run `inspectopedia-generator` and `keymap` on the distribution
    `<dist_name>_dist_<host platform>`, as `buildAdditionalAuthoringArtifacts` of the build scripts does.
    `<prefix>_inspections_zip` and `<prefix>_keymap_zip` zip their outputs. Every target is `manual`.

    Args:
        prefix: the prefix of the target names, the prefix of the installer targets of `ide_installer_targets`.
        dist_name: the prefix of the names of the distributions.
        launcher: the file name of the native launcher, `plan.launch.model["baseFileName"]`.
        product_code: the product code, such as `PY`. The artifact names take it in lower case.

    Returns:
        A dict from the label of each zip to its artifact name, `inspections-<code>.zip` and `keymap-<code>.zip`, for the
        `files` of the artifact directory.
    """
    result = {}
    for kind, command, artifact in [
        ("inspections", "inspectopedia-generator", "inspections-%s" % product_code.lower()),
        ("keymap", "keymap", "keymap-%s" % product_code.lower()),
    ]:
        name = "%s_%s" % (prefix, kind)
        dist_app_starter_run(
            name = name,
            command = [command, "@OUT@"],
            dist = ":%s_dist_host" % dist_name,
            launcher = launcher,
            tags = ["manual"],
        )
        ide_tree_zip(
            name = name + "_zip",
            out = "%s_zip/%s.zip" % (name, artifact),
            tree = ":" + name,
            tags = ["manual"],
        )
        result[":%s_zip" % name] = artifact + ".zip"
    return result
