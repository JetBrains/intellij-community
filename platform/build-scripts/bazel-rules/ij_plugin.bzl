load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load(
    "@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl",
    _IdeBuildNumberProvider = "IdeBuildNumberProvider",
    _IdeStabilityLevelProvider = "IdeStabilityLevelProvider",
    _PluginVersionProvider = "PluginVersionProvider",
)
load(
    "@community//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl",
    "IJ_TARGET_HOST_PLATFORM",
    "IJ_TARGET_PLATFORMS",
    _IjTargetPlatformInfo = "IjTargetPlatformInfo",
    _ij_target_platform = "ij_target_platform",
)
load("@rules_java//java/common:java_common.bzl", "java_common")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load("//platform/build-scripts/bazel-rules:ij_plugin_module.bzl", _PluginModuleInfo = "PluginModuleInfo")
load(":content_module_jar.bzl", _module_output_jar = "module_output_jar")

IjPluginInfo = provider(
    doc = "The plugin that an `ij_plugin` target builds, and the files of its distribution.",
    fields = {
        "plugin_descriptor_module": "The name of the module that holds `META-INF/plugin.xml`.",
        "platform": "The target platform of the variant: `jvm` or an `IJ_TARGET_PLATFORMS` entry. `None` for a plugin without platform-specific data.",
        "plugin_directory": "The plugin directory in the dist directory.",
        "packed_modules_file": "The `packed-modules.yaml` file in the dist directory.",
        "file_attributes_file": "The `file-attributes.txt` file in the dist directory.",
    },
)

def _ij_plugin_impl(ctx):
    _check_platform_specific_modules(ctx)
    plugin_descriptor_module_info = _plugin_module_info(ctx.attr.descriptor_module)
    dir_name = _computeDirectoryName(ctx.attr.directory_name, plugin_descriptor_module_info.module_name)
    dist_dir_name = ctx.label.name + _DIST_DIRECTORY_SUFFIX
    output_dir = ctx.actions.declare_directory(dist_dir_name + "/" + dir_name)
    packed_modules_file = ctx.actions.declare_file(dist_dir_name + "/packed-modules.yaml")
    file_attributes_file = ctx.actions.declare_file(dist_dir_name + "/file-attributes.txt")

    ide_build_number = ctx.attr._ide_build_number[_IdeBuildNumberProvider].build_number
    explicit_plugin_version = ctx.attr._plugin_version[_PluginVersionProvider].plugin_version
    default_ide_build_number_file = ctx.file._default_ide_build_number_file
    ide_stability_level = ctx.attr._ide_stability_level[_IdeStabilityLevelProvider].stability_level
    force_exact_build_compatibility = ctx.attr._force_exact_build_compatibility[BuildSettingInfo].value

    plugin_version = _computePluginVersion(explicit_plugin_version, ide_build_number)
    use_exact_build_compatibility = force_exact_build_compatibility or ctx.attr.until_build == "$since_build"
    since_build = _computeSinceBuild(ctx.attr.since_build, ide_build_number, use_exact_build_compatibility)
    until_build = _computeUntilBuild(ctx.attr.until_build, since_build, ide_build_number, ide_stability_level, use_exact_build_compatibility)

    inputs = []
    plugin_descriptor_jars = plugin_descriptor_module_info.all_output_jars
    inputs.extend(plugin_descriptor_jars)

    # Files are added to `args` as artifacts and not as strings, so their paths are rewritten when path mapping is enabled.
    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("--flagfile=%s", use_always = True)
    args.add_all([output_dir], expand_directories = False)

    args.add("--plugin_version")
    args.add(plugin_version)
    args.add("--since_build")
    args.add(since_build)
    args.add("--until_build")
    args.add(until_build)
    if plugin_version == _build_number_from_file or since_build == _build_number_from_file or until_build == _build_number_from_file:
        args.add("--build_number_file")
        args.add(default_ide_build_number_file)
        inputs.append(default_ide_build_number_file)

    target_platform = ctx.attr._target_platform[_IjTargetPlatformInfo].platform
    if ctx.attr.platform_specific and target_platform:
        args.add("--target_platform")
        args.add(target_platform)

    args.add("--packed_modules")
    args.add(packed_modules_file)
    args.add("--file_attributes")
    args.add(file_attributes_file)

    # the standalone community repository has no ultimate modules, so a community plugin is packed without them
    if not ctx.attr._inside_ultimate[BuildSettingInfo].value:
        args.add("--skip_unresolved_optional_modules")
    args.add_joined(
        "--descriptor_module",
        plugin_descriptor_jars,
        format_joined = plugin_descriptor_module_info.module_name + ":%s",
        join_with = ",",
    )
    _add_non_classpath_data(args, inputs, plugin_descriptor_module_info)
    _add_entry_renamings(args, plugin_descriptor_module_info)
    for content_module in ctx.attr.content_modules:
        content_module_info = _plugin_module_info(content_module)
        content_module_jars = content_module_info.all_output_jars
        args.add_joined(
            "--content_module",
            content_module_jars,
            format_joined = content_module_info.module_name + ":%s",
            join_with = ",",
        )
        inputs.extend(content_module_jars)
        _add_entry_renamings(args, content_module_info)
        _add_non_classpath_data(
            args,
            inputs,
            content_module_info,
            root_output_directory = "modules/" + content_module_info.module_name,
        )

    java_runtime = ctx.attr._tool_java_runtime[java_common.JavaRuntimeInfo]
    ctx.actions.run(
        # the JBR files are intentionally not declared as inputs: their exec paths and digests are platform-specific,
        # so they would make the action key differ across Linux/macOS/Windows (see `bazel_scrubbing.cfg`).
        # `JvmCompile` in `@rules_jvm` relies on the same JBR-is-available-in-the-exec-root assumption.
        inputs = depset(inputs),
        outputs = [output_dir, packed_modules_file, file_attributes_file],
        tools = [ctx.file._packager_launcher, ctx.file._packager],
        executable = java_runtime.java_executable_exec_path,
        execution_requirements = {
            "supports-workers": "1",
            "supports-multiplex-workers": "1",
            "supports-worker-cancellation": "1",
            "supports-path-mapping": "1",
            "supports-multiplex-sandboxing": "1",
        },
        arguments = ctx.attr._packager_jvm_flags[BuildSettingInfo].value + [
            ctx.file._packager_launcher.path,
            ctx.file._packager.path,
            args,
        ],
        mnemonic = "IjPluginPackaging",
        progress_message = "Packaging plugin %{label}",
    )
    return [
        DefaultInfo(files = depset([output_dir, packed_modules_file, file_attributes_file])),
        IjPluginInfo(
            plugin_descriptor_module = plugin_descriptor_module_info.module_name,
            platform = (target_platform or "jvm") if ctx.attr.platform_specific else None,
            plugin_directory = output_dir,
            packed_modules_file = packed_modules_file,
            file_attributes_file = file_attributes_file,
        ),
    ]

def _check_platform_specific_modules(ctx):
    if ctx.attr.platform_specific:
        return
    for target in [ctx.attr.descriptor_module] + ctx.attr.content_modules:
        if _PluginModuleInfo in target and target[_PluginModuleInfo].platform_specific:
            fail(
                "%s has platform-specific data, so the plugin must have `platform_specific = True`. " % target.label +
                "Without it, the plugin is always built for the `jvm` platform, and the data of each platform is left out.",
                attr = "platform_specific",
            )

def _plugin_module_info(target):
    if _PluginModuleInfo in target:
        return target[_PluginModuleInfo]
    kt_jvm_info = target[_KtJvmInfo]
    module_jar = _module_output_jar(target)
    if module_jar == None:
        fail("%s has a module name ('%s') but produced no output jar" % (target.label, kt_jvm_info.module_name))
    return _PluginModuleInfo(
        module_name = kt_jvm_info.module_name,
        all_output_jars = [module_jar],
        non_classpath_data = [],
        packed_jar_entry_renamings = [],
        platform_specific = False,
    )

def _add_non_classpath_data(args, inputs, module_info, root_output_directory = ""):
    for data in module_info.non_classpath_data:
        relative_path = data.relative_path
        if root_output_directory:
            relative_path = root_output_directory + "/" + relative_path
        if hasattr(data, "archive"):
            args.add("--non_classpath_archive")
            args.add(data.archive, format = relative_path + ":" + str(data.strip_components) + ":%s")
            inputs.append(data.archive)
            continue
        args.add("--non_classpath_data")

        # A directory is one argument: the packager copies its tree and gives the mode to each regular file of it.
        args.add_all([data.file], expand_directories = False, format_each = relative_path + ":" + data.mode + ":%s")
        inputs.append(data.file)

def _add_entry_renamings(args, module_info):
    for renaming in module_info.packed_jar_entry_renamings:
        for source_path, target_path in renaming.renamed.items():
            prefix = "%s:%s:%s:" % (module_info.module_name, source_path, target_path)
            args.add_joined("--renamed_library_entry", renaming.jars, format_joined = prefix.replace("%", "%%") + "%s", join_with = ",")
        for source_path in renaming.skipped:
            prefix = "%s:%s:" % (module_info.module_name, source_path)
            args.add_joined("--skipped_library_entry", renaming.jars, format_joined = prefix.replace("%", "%%") + "%s", join_with = ",")

# The suffix that the rule adds to the target name to get the name of the dist directory.
# The dist directory is in the package of the target, and holds the plugin directory, `packed-modules.yaml` and `file-attributes.txt`.
# `BazelBuildFileGenerator` uses the same suffix in `bazel-targets.json`.
_DIST_DIRECTORY_SUFFIX = "_dist"

_build_number_from_file = "$build_number_from_file"

def _computePluginVersion(explicit_plugin_version, ide_build_number):
    if explicit_plugin_version:
        return explicit_plugin_version
    if ide_build_number:
        return ide_build_number
    return _build_number_from_file

def _computeSinceBuild(since_build, ide_build_number, use_exact_build_compatibility):
    if since_build != "$auto":
        return since_build
    if not ide_build_number:
        return _build_number_from_file
    components = ide_build_number.split(".")
    if use_exact_build_compatibility or len(components) <= 2:
        return ide_build_number
    return ".".join(components[:-1])

def _computeUntilBuild(until_build, since_build, ide_build_number, ide_stability_level, use_exact_build_compatibility):
    if use_exact_build_compatibility:
        return since_build
    if until_build != "$auto":
        return until_build
    if not ide_build_number:
        return _build_number_from_file
    components = ide_build_number.split(".")
    if ide_stability_level == "release":
        return components[0] + ".*"
    return ".".join(components[:-1]) + ".*"

def _computeDirectoryName(directory_name, descriptor_module_name):
    if directory_name == "$auto":
        return _module_name_to_directory_name(descriptor_module_name)
    if not directory_name or "/" in directory_name or "\\" in directory_name or directory_name in [".", ".."]:
        fail("`directory_name` must be `$auto` or a valid directory name, but it is '%s'" % directory_name)
    return directory_name

def _module_name_to_directory_name(module_name):
    if module_name.startswith("intellij."):
        module_name = module_name[len("intellij."):]
    if module_name.endswith(".plugin"):
        module_name = module_name[:-len(".plugin")]
    return module_name.replace(".", "-")

# The target platforms of the variants of a platform-specific plugin. See `//platform/build-scripts/bazel-rules/ij-target-platforms`.
_VARIANT_PLATFORMS = [_ij_target_platform(platform) for platform in IJ_TARGET_PLATFORMS]

_JVM_PLATFORM = Label("@rules_jvm//rules/impl/platforms:jvm")

# The variant for the OS and CPU of the machine that runs Bazel.
_HOST_VARIANT_PLATFORM = _ij_target_platform(IJ_TARGET_HOST_PLATFORM) if IJ_TARGET_HOST_PLATFORM else _JVM_PLATFORM

def _ij_plugin_platform_transition_impl(settings, attr):
    if not attr.platform_specific:
        return {"//command_line_option:platforms": [_JVM_PLATFORM]}
    platforms = settings["//command_line_option:platforms"]
    if len(platforms) == 1 and (platforms[0] in _VARIANT_PLATFORMS or platforms[0] == _JVM_PLATFORM):
        return {"//command_line_option:platforms": platforms}
    return {"//command_line_option:platforms": [_HOST_VARIANT_PLATFORM]}

# For a platform-specific plugin, keeps a variant platform or the `jvm` platform, and changes each other platform to the host variant.
# For another plugin, sets the `jvm` platform.
_ij_plugin_platform_transition = transition(
    implementation = _ij_plugin_platform_transition_impl,
    inputs = ["//command_line_option:platforms"],
    outputs = ["//command_line_option:platforms"],
)

ij_plugin = rule(
    doc = """\
Builds a directory containing a plugin distribution for IntelliJ-based IDEs.

The rule writes its output to the `<name>_dist` directory in the package of the target, where `<name>` is the target name.
That directory holds only the plugin directory, `packed-modules.yaml` and `file-attributes.txt`.
The `packed-modules.yaml` file names each jar in the distribution, and under each jar the modules the packager put into it.

The `file-attributes.txt` file states the mode of each regular file in the plugin directory that has a mode other than `0644`.
Each line is `<relative path>:<mode>`, for example `bin/launcher.sh:0755`. The path is relative to the plugin directory and uses `/`.
The mode has four octal digits. The lines are sorted by path. The file is empty when all files have the mode `0644`.
The modes come from the `pkg_attributes` of `non_classpath_data`, and from the entries of an `ij_plugin_archive_data` archive. Bazel writes each file of the plugin directory with the mode `0555`,
so a consumer must take the modes from this file and not from the disk.

A plugin with platform-specific data has `platform_specific = True`. See the doc of that attribute.

This rule is experimental, and its API may change. Do not migrate plugins to it yet.
""",
    attrs = {
        "_packager": attr.label(
            default = Label("//platform/build-scripts/bazel-rules/ij-plugin-packager:ij-plugin-packager-scrubbed_host_tool"),
            allow_single_file = True,
            # The exec edge builds the packager once per execution platform, free of the Starlark flags of the
            # plugin's configuration (the ij-ide-build-settings flags differ per plugin fixture, and the packager does
            # not read them). The target behind the edge applies the scrubbed host platform to the deploy jar, so the
            # `IjPluginPackaging` action key, and thus its remote cache entries, is the same on Linux/macOS/Windows.
            cfg = "exec",
        ),
        "_packager_jvm_flags": attr.label(
            default = Label("//platform/build-scripts/bazel-rules/ij-plugin-packager:ij-plugin-packager-jvm_flags"),
        ),
        "_packager_launcher": attr.label(
            default = Label("@rules_jvm//:rules/impl/MemoryLauncher.java"),
            allow_single_file = True,
        ),
        "_tool_java_runtime": attr.label(
            default = Label("@bazel_tools//tools/jdk:current_java_runtime"),
            cfg = "exec",
        ),
        # No `cfg`, so the target platform is the one that `_ij_plugin_platform_transition` gives.
        "_target_platform": attr.label(
            default = Label("//platform/build-scripts/bazel-rules/ij-target-platforms:target_platform"),
            providers = [_IjTargetPlatformInfo],
        ),
        "_default_ide_build_number_file": attr.label(
            allow_single_file = True,
            default = Label("@community//:build.txt"),
        ),
        "_ide_build_number": attr.label(
            default = Label("@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number"),
        ),
        "_plugin_version": attr.label(
            default = Label("@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:ij_plugin_version"),
        ),
        "_ide_stability_level": attr.label(
            default = Label("@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_stability_level"),
        ),
        "_force_exact_build_compatibility": attr.label(
            default = Label("@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:ij_plugin_force_exact_build_compatibility"),
        ),
        "_inside_ultimate": attr.label(
            default = Label("@community//build:inside_ultimate"),
        ),
        "descriptor_module": attr.label(
            doc = "A target containing the plugin descriptor (`META-INF/plugin.xml`).",
            providers = [[_PluginModuleInfo], [_KtJvmInfo]],
            mandatory = True,
        ),
        "content_modules": attr.label_list(
            doc = """\
A list of targets that produce the plugin content modules registered in the plugin.

If a content module with the `required` or `embedded` loading rule in `plugin.xml` is not in the list, the rule reports an error.
For a module with the `optional` or `on-demand` loading rule, the result depends on the `inside_ultimate` setting:

- If the community repository is loaded inside the ultimate repository, such a module causes an error.
- In the standalone community repository, the rule skips such a module and removes its `module` tag from `plugin.xml`.
  The ultimate modules of a community plugin are not available there.
""",
            providers = [[_PluginModuleInfo], [_KtJvmInfo]],
        ),
        "directory_name": attr.string(
            doc = """\
The name of the plugin directory in the distribution.

The default value, `$auto`, takes the name from the name of the descriptor module.
The rule removes the `intellij.` prefix and the `.plugin` suffix, and replaces each `.` with `-`.
For example, `intellij.foo.bar.plugin` gives `foo-bar`.

`jps-to-bazel` keeps a manually written value of this attribute in `BUILD.bazel`.
""",
            default = "$auto",
        ),
        "platform_specific": attr.bool(
            doc = """\
Whether a module of the plugin has platform-specific data.

A module states such data in `non_classpath_data` with `select_for_target_platform` from
`//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl`.
The rule reports an error if a module has a `select()` there and this attribute is `False`.

If the value is `False`, the target platform of the plugin is always the `jvm` platform.
If the value is `True`, the target platform depends on the platform of the configuration:

- One of the `ij_target_<platform>` platforms in `//platform/build-scripts/bazel-rules/ij-target-platforms`: the rule keeps it.
  The plugin contains the data of that platform, and its output is in the `bazel-out/ij_target_<platform>-fastbuild` directory.
  The version in `plugin.xml` gets the `-<os>-<arch>` suffix, for example `-linux-x86_64`, and `<dependencies>` gets the
  `com.intellij.modules.os.<os>` and `com.intellij.modules.arch.<arch>` plugins, as the build scripts do for a layout of one platform.
  These dependencies replace the `<!-- OS/ARCH-DEPENDENCY-PLACEHOLDER -->` comment. Without the comment, they go to the end of `<dependencies>`.
  The command line or the transition of a consuming target can set the platform.
- The `jvm` platform of `@rules_jvm`: the rule keeps it, and the output is in the `bazel-out/jvm-fastbuild` directory.
  The `jvm` platform has no OS, so the default branch of each `select()` gives the data of this cross-platform variant.
- Any other platform, for example the host platform of a build without `--platforms`: the rule uses the `ij_target_<platform>`
  platform of the OS and CPU of the machine that runs Bazel.

`jps-to-bazel` keeps a manually written value of this attribute in `BUILD.bazel`.
""",
            default = False,
        ),
        "since_build": attr.string(
            doc = """\
The minimum IDE build number compatible with the plugin.

The value is used as the `since-build` attribute in the `idea-version` tag in `plugin.xml`.

The default value, `$auto`, is computed from the target IDE's build number and stability level, as specified by the `ide_build_number` and `ide_stability_level` settings,
and also depends on the value of `ij_plugin_force_exact_build_compatibility` setting and `until_build` attribute:

- For `release` builds the value is the build number without its third component, if the compatibility range isn't limited to the single IDE build
  via `ij_plugin_force_exact_build_compatibility` setting or `until_build` attribute. This makes the plugin compatible with other builds from the release branch.
- In other cases, the value is the exact build number.
""",
            default = "$auto",
        ),
        "until_build": attr.string(
            doc = """\
The maximum IDE build number compatible with the plugin.

The value is used as the `until-build` attribute in the `idea-version` tag in `plugin.xml`.

The following placeholders are supported:

- `$since_build`: Uses the `since-build` value, making the plugin compatible with only one IDE build.
- `$auto`: Computes the value from the `ide_stability_level` and `ij_plugin_force_exact_build_compatibility` settings:
    - If `ij_plugin_force_exact_build_compatibility` is enabled, uses the `since-build` value.
    - For `release` builds, adds `.*` to the first component in `since-build`, making the plugin compatible with all newer IDE builds of the same major version.
    - For other builds, replaces the last component in `since-build` with `*`, making the plugin compatible with all newer IDE builds from the same branch.
""",
            default = "$auto",
        ),
    },
    implementation = _ij_plugin_impl,
    cfg = _ij_plugin_platform_transition,
)
