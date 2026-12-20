"""Typed preparation rules for plugins: Jupyter frontend assets and Python debugger eggs."""

load(":dev_plugin_source_tree.bzl", "source_tree_entries", "source_tree_prefix")
load(":dist_tool_info.bzl", "dist_tool_inputs")

_SOURCE_TREE_PACKER = attr.label(
    default = "//platform/build-scripts/bazel-rules:content_module_packer",
    executable = True,
    cfg = "exec",
)

def _catalogue_id(value):
    if not value or value.strip() != value or "\000" in value or "\r" in value or "\n" in value:
        fail("invalid source tree ID: %r" % value)
    return value

def _declare_source_trees(ctx):
    by_id = {}
    for identifier, target in ctx.attr.source_tree_targets.items():
        by_id[_catalogue_id(identifier)] = target
    if sorted(by_id.keys()) != sorted(ctx.attr.source_tree_prefixes.keys()):
        fail("source tree IDs and prefix IDs differ: trees=%s, prefixes=%s" % (
            sorted(by_id.keys()),
            sorted(ctx.attr.source_tree_prefixes.keys()),
        ))
    optional = {identifier: True for identifier in ctx.attr.optional_source_trees}
    if any([identifier not in by_id for identifier in optional]):
        fail("optional source tree IDs are not declared source trees: %s" % sorted(optional.keys()))

    result = {}
    for index, identifier in enumerate(sorted(by_id.keys())):
        target = by_id[identifier]
        prefix = source_tree_prefix(ctx.attr.source_tree_prefixes[identifier], identifier)
        entries = source_tree_entries(target[DefaultInfo].files.to_list(), prefix, identifier, target.label, optional = identifier in optional)

        archive = ctx.actions.declare_file(ctx.label.name + ".source-tree-%d.zip" % index)
        directory = ctx.actions.declare_directory(ctx.label.name + ".source-tree-%d" % index)

        recipe = ctx.actions.args()
        recipe.add(archive, format = "output=%s")
        extracted = ctx.actions.args()
        inputs = []
        for entry in sorted(entries.keys()):
            file = entries[entry]
            inputs.append(file)
            recipe.add("file=%s=%s" % (entry, file.path))
            extracted.add(entry)
        recipe.use_param_file("--flagfile=%s", use_always = True)
        recipe.set_param_file_format("multiline")
        extracted.use_param_file("@%s", use_always = True)
        extracted.set_param_file_format("multiline")
        if entries:
            ctx.actions.run(
                executable = ctx.executable._source_tree_packer,
                tools = dist_tool_inputs(ctx.attr._source_tree_packer),
                arguments = [recipe],
                inputs = inputs,
                outputs = [archive],
                mnemonic = "DevPluginSourceTreeArchive",
                progress_message = "Normalizing source tree %s" % identifier,
            )
        else:
            ctx.actions.write(archive, "PK\005\006" + ("\000" * 18))
        ctx.actions.run(
            executable = ctx.executable._zipper,
            arguments = ["x", archive.path, "-d", directory.path, extracted],
            inputs = [archive],
            outputs = [directory],
            mnemonic = "DevPluginSourceTreeExtract",
            progress_message = "Materializing source tree %s" % identifier,
        )
        result[identifier] = directory
    return result

def _properties_value(value):
    return value.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("=", "\\=").replace(":", "\\:").replace(" ", "\\ ")

def _dev_jupyter_frontend_impl(ctx):
    resources = ctx.actions.declare_directory(ctx.label.name + "/jupyter-web") if ctx.attr.operation == "RESOURCES_AND_LICENSES" else None
    if ctx.attr.skip:
        if resources == None:
            return [DefaultInfo(files = depset())]

        # An empty archive extracted by the zipper, not a shell `mkdir`: a Windows build agent has no bash.
        archive = ctx.actions.declare_file(ctx.label.name + ".omitted.zip")
        ctx.actions.write(archive, "PK\005\006" + ("\000" * 18))
        ctx.actions.run(
            executable = ctx.executable._zipper,
            arguments = ["x", archive.path, "-d", resources.path],
            inputs = [archive],
            outputs = [resources],
            mnemonic = "JupyterFrontendOmitted",
        )
        return [DefaultInfo(files = depset([resources]))]
    temporary = ctx.actions.declare_directory(ctx.label.name + ".temporary")
    metadata = ctx.actions.declare_file(ctx.label.name + ".licenses.json")
    cache_key = ctx.actions.declare_file(ctx.label.name + ".cache-key")
    parameters = dict(ctx.attr.parameters)
    parameters.update({
        "allowLocal": str(ctx.attr.allow_local).lower(),
        "operation": ctx.attr.operation,
        "remoteConfiguration": ctx.file.remote_configuration.path,
        "licenseMetadataFile": metadata.path,
        "cacheKeyFile": cache_key.path,
        "temporaryDirectory": temporary.path,
        "frontendDirectory": temporary.path + ".unused-frontend",
    })
    if resources:
        parameters["targetDirectory"] = resources.dirname
    inputs = [ctx.file.remote_configuration]
    materialized_inputs = None
    if ctx.file.local_configuration:
        parameters["localConfiguration"] = ctx.file.local_configuration.path
        inputs.append(ctx.file.local_configuration)
    if ctx.file.archive:
        parameters["archiveFile"] = ctx.file.archive.path
        inputs.append(ctx.file.archive)
    else:
        materialized_inputs = ctx.actions.declare_directory(ctx.label.name + ".inputs")
        parameters["materializedInputsDirectory"] = materialized_inputs.path
        if ctx.attr.operation == "LICENSES_ONLY":
            for file in ctx.attr.source_tree_targets["frontend"][DefaultInfo].files.to_list():
                if file.short_path.endswith("/resources/jupyter-web/licenses.json"):
                    parameters["localLicenseFile"] = file.path
                    inputs.append(file)
        else:
            trees = _declare_source_trees(ctx)
            parameters["frontendDirectory"] = trees["frontend"].path
            inputs.extend(trees.values())
            if "tools" in trees:
                root = trees["tools"].path
                parameters["localInputsRoot"] = root
                if ctx.file.local_parameters:
                    parameters["localToolsFile"] = ctx.file.local_parameters.path
                    inputs.append(ctx.file.local_parameters)
                for key, relative in ctx.attr.local_paths.items():
                    parameters["path." + key] = relative
            if ctx.files.native_tools:
                parameters["nativeInputsRoot"] = ctx.files.native_tools[0].dirname
                inputs.extend(ctx.files.native_tools)
    request = ctx.actions.declare_file(ctx.label.name + ".properties")
    ctx.actions.write(request, "\n".join([key + "=" + _properties_value(parameters[key]) for key in sorted(parameters)]) + "\n")
    outputs = [metadata, cache_key, temporary]
    if materialized_inputs:
        outputs.append(materialized_inputs)
    if ctx.attr.operation == "RESOURCES_AND_LICENSES":
        outputs.append(resources)
    ctx.actions.run(
        executable = ctx.executable.preparer,
        tools = [ctx.attr.preparer[DefaultInfo].files_to_run],
        arguments = [request.path],
        inputs = depset(inputs + [request]),
        outputs = outputs,
        mnemonic = "JupyterFrontendPreparation",
        progress_message = "Preparing Jupyter frontend %{label}",
        execution_requirements = {"block-network": "1", "no-remote-exec": "1"} if ctx.files.native_tools else {"block-network": "1"},
    )
    return [
        DefaultInfo(files = depset([resources] if ctx.attr.operation == "RESOURCES_AND_LICENSES" else [metadata])),
        OutputGroupInfo(licenses = depset([metadata]), cache_key = depset([cache_key])),
    ]

dev_jupyter_frontend = rule(
    implementation = _dev_jupyter_frontend_impl,
    attrs = {
        "preparer": attr.label(mandatory = True, executable = True, cfg = "exec"),
        "remote_configuration": attr.label(allow_single_file = True),
        "local_configuration": attr.label(allow_single_file = True),
        "archive": attr.label(allow_single_file = True),
        "allow_local": attr.bool(default = True),
        "skip": attr.bool(),
        "operation": attr.string(default = "RESOURCES_AND_LICENSES", values = ["RESOURCES_AND_LICENSES", "LICENSES_ONLY"]),
        "parameters": attr.string_dict(),
        "local_parameters": attr.label(allow_single_file = True),
        "native_tools": attr.label_list(allow_files = True),
        "local_paths": attr.string_dict(),
        "source_tree_targets": attr.string_keyed_label_dict(allow_files = True),
        "source_tree_prefixes": attr.string_dict(),
        "optional_source_trees": attr.string_list(),
        "_source_tree_packer": _SOURCE_TREE_PACKER,
        "_zipper": attr.label(default = "@bazel_tools//tools/zip:zipper", executable = True, cfg = "exec"),
    },
    doc = "Runs typed Jupyter preparation with resolved inputs. Skipping contributes an empty resource tree and no licenses.",
)

# The directory of the pydev tree with the attach binaries of the debugger egg.
_ATTACH_BINARIES_DIRECTORY = "pydevd_attach_to_process"

def _dev_debugger_egg_impl(ctx):
    if sorted(ctx.attr.source_tree_targets.keys()) != ["metadata", "pydev"]:
        fail("debugger egg source tree IDs must be exactly metadata and pydev")
    file_name = ctx.attr.file_name
    if file_name in ["", ".", ".."] or any([char in file_name for char in ["/", "\\", ":", "\000"]]):
        fail("debugger egg file_name must be a single safe file name: %r" % file_name)
    source_trees = _declare_source_trees(ctx)
    egg = ctx.actions.declare_file(ctx.label.name + "/" + file_name)
    temporary = ctx.actions.declare_directory(ctx.label.name + ".temporary")
    arguments = [
        source_trees["pydev"].path,
        source_trees["metadata"].path,
        ctx.attr.build_number,
        egg.path,
        temporary.path,
    ]
    inputs = list(source_trees.values())

    # With a build number file, `build_number` is the prefix of the text of that file.
    if ctx.file.build_number_file:
        arguments.append("--build-number-file=" + ctx.file.build_number_file.path)
        inputs.append(ctx.file.build_number_file)
    attach_binaries = {_ATTACH_BINARIES_DIRECTORY + "/" + file.basename: file for file in ctx.files.attach_binaries}
    if len(attach_binaries) != len(ctx.files.attach_binaries):
        fail("two attach binaries of the debugger egg have the same file name", attr = "attach_binaries")
    for path, file in sorted(attach_binaries.items()):
        arguments.append("--file=%s=%s" % (path, file.path))
        inputs.append(file)
    ctx.actions.run(
        executable = ctx.executable.preparer,
        tools = [ctx.attr.preparer[DefaultInfo].files_to_run],
        arguments = arguments,
        inputs = inputs,
        outputs = [egg, temporary],
        mnemonic = "DebuggerEggPreparation",
        progress_message = "Preparing debugger egg %{label}",
    )
    return [DefaultInfo(files = depset([egg]))]

dev_debugger_egg = rule(
    implementation = _dev_debugger_egg_impl,
    attrs = {
        "source_tree_targets": attr.string_keyed_label_dict(
            mandatory = True,
            allow_files = True,
            doc = "Declared source targets keyed by pydev and metadata.",
        ),
        "source_tree_prefixes": attr.string_dict(
            mandatory = True,
            doc = "Repository-relative source prefixes keyed by pydev and metadata.",
        ),
        "optional_source_trees": attr.string_list(),
        "build_number": attr.string(
            mandatory = True,
            doc = "The build number of the egg, or with `build_number_file` its prefix, such as `PY-`.",
        ),
        "build_number_file": attr.label(
            allow_single_file = True,
            doc = "The file whose text follows `build_number` in the build number, such as `ide_build_number_file`.",
        ),
        "file_name": attr.string(default = "pydevd-pycharm.egg"),
        "attach_binaries": attr.label(
            allow_files = True,
            doc = "The attach binaries that the egg holds in `pydevd_attach_to_process/` of the pydev tree, in place of the files of that tree.",
        ),
        "preparer": attr.label(mandatory = True, executable = True, cfg = "exec"),
        "_source_tree_packer": _SOURCE_TREE_PACKER,
        "_zipper": attr.label(
            default = "@bazel_tools//tools/zip:zipper",
            executable = True,
            cfg = "exec",
        ),
    },
    doc = "Prepares a debugger egg from two declared source trees and a build number.",
)
