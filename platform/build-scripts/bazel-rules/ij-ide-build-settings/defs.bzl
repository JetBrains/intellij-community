load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")

IdeBuildNumberProvider = provider(
    doc = "The value of `ide_build_number`.",
    fields = {
        "build_number": "The build number, or an empty string without the flag.",
        "snapshot": "True without the flag and for a number such as `271.SNAPSHOT`, the form of `build.txt`.",
    },
)
PluginVersionProvider = provider(fields = ["plugin_version"])
IdeStabilityLevelProvider = provider(fields = ["stability_level"])

stability_levels = [
    "snapshot",  # built from source code without fixed number
    "nightly",  # has a fixed number, but isn't supposed to be available for general audience
    "EAP",  # a public EAP or Beta build
    "release",  # a public release or release candidate build (`isEap=false` in ApplicationInfo.xml)
]

def _ide_build_number(ctx):
    build_number = ctx.build_setting_value
    base = build_number.removesuffix(".SNAPSHOT")
    if build_number:
        for component in base.split("."):
            if not component.isdigit():
                fail("build_number must contain only numbers separated by dots, with an optional .SNAPSHOT at the end, got %r" % build_number)

    return [IdeBuildNumberProvider(build_number = build_number, snapshot = not build_number or base != build_number)]

ide_build_number = rule(
    implementation = _ide_build_number,
    build_setting = config.string(flag = True),
)

def _plugin_version(ctx):
    plugin_version = ctx.build_setting_value
    return [PluginVersionProvider(plugin_version = plugin_version)]

ij_plugin_version = rule(
    implementation = _plugin_version,
    build_setting = config.string(flag = True),
)

def _ide_stability_level(ctx):
    stability_level = ctx.build_setting_value
    if stability_level not in stability_levels:
        fail("ide_stability_level build setting can be one of [" + ", ".join(stability_levels) + "], got " + stability_level)
    return [IdeStabilityLevelProvider(stability_level = stability_level)]

ide_stability_level = rule(
    implementation = _ide_stability_level,
    build_setting = config.string(flag = True),
)

def _ide_build_number_file_impl(ctx):
    build_number = ctx.attr._ide_build_number[IdeBuildNumberProvider].build_number
    if not build_number:
        # The file itself, not a copy, so a build without the flag keeps the action keys of its readers.
        return [DefaultInfo(files = depset([ctx.file._default_build_number_file]))]
    file = ctx.actions.declare_file(ctx.label.name + "/build.txt")
    ctx.actions.write(file, build_number)
    return [DefaultInfo(files = depset([file]))]

ide_build_number_file = rule(
    doc = """The file whose text is the build number of the IDE: the value of `ide_build_number`, else `build.txt`.

`build.txt` holds the snapshot number without a line end, and the file of the flag holds the value the same way.""",
    implementation = _ide_build_number_file_impl,
    attrs = {
        "_ide_build_number": attr.label(default = ":ide_build_number", providers = [IdeBuildNumberProvider]),
        "_default_build_number_file": attr.label(allow_single_file = True, default = Label("@community//:build.txt")),
    },
)

def _ide_build_marker_impl(ctx):
    build_number = ctx.attr._ide_build_number[IdeBuildNumberProvider].build_number
    if not build_number:
        return [DefaultInfo(files = depset())]
    full_build_number = "%s-%s" % (ctx.attr.product_code, build_number)
    file = ctx.actions.declare_file("%s/build-marker-%s" % (ctx.label.name, full_build_number))
    ctx.actions.write(file, full_build_number)
    return [DefaultInfo(files = depset([file]))]

ide_build_marker = rule(
    doc = """`lib/build-marker-<product code>-<build number>` of a Linux distribution, whose text is its full build number.

`LinuxDistributionBuilder.generateVersionMarker` writes it. The name holds the build number, so the target gives the file
only with the `ide_build_number` flag. Without the flag, it gives no file: the build number of `build.txt` is unknown at
analysis, when the placement of a distribution names its files.""",
    implementation = _ide_build_marker_impl,
    attrs = {
        "product_code": attr.string(mandatory = True, doc = "The product code of the application info, such as `IU`."),
        "_ide_build_number": attr.label(default = ":ide_build_number", providers = [IdeBuildNumberProvider]),
    },
)

InstallerStampsInfo = provider(
    doc = "Whether a build sets a flag of an installer build, see `ide_installer_stamps`.",
    fields = {
        "ide_run_stamped": "True when the build sets `ide_build_number` or `ide_build_date_in_seconds`, the flags that change the home of an IDE run.",
        "stamped": "True when the build sets at least one of the flags.",
    },
)

def _ide_installer_stamps_impl(ctx):
    ide_run_values = [ctx.attr._ide_build_number[IdeBuildNumberProvider].build_number, ctx.attr._build_date[BuildSettingInfo].value]
    values = ide_run_values + [flag[BuildSettingInfo].value for flag in ctx.attr._flags]
    return [InstallerStampsInfo(ide_run_stamped = any(ide_run_values), stamped = any(values))]

ide_installer_stamps = rule(
    doc = """Whether a build sets a flag of an installer build: `ide_build_number`, `ide_build_date_in_seconds`,
`ide_git_revision` or `ide_plugin_repository_artifacts_url`.

Each installer build gives these flags new values. So an action whose key depends on one of them gets a new key in each
build, and its result in the remote cache never gets a hit. `installer_stamps_execution_requirements` keeps such an
action out of the remote cache.

The host distribution of the installers states neither the revision nor the URL, see `installer_stamps` of
`dist_product_files`. So these two flags do not change the key of an IDE run.""",
    implementation = _ide_installer_stamps_impl,
    attrs = {
        "_ide_build_number": attr.label(default = ":ide_build_number", providers = [IdeBuildNumberProvider]),
        "_build_date": attr.label(default = ":ide_build_date_in_seconds", providers = [BuildSettingInfo]),
        "_flags": attr.label_list(
            default = [":ide_git_revision", ":ide_plugin_repository_artifacts_url"],
            providers = [BuildSettingInfo],
        ),
    },
)

# The attribute of a rule whose action reads a flag of an installer build, or a file that such a flag changes.
INSTALLER_STAMPS_ATTRS = {
    "_installer_stamps": attr.label(
        default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:installer_stamps"),
        providers = [InstallerStampsInfo],
    ),
}

def ide_run_execution_requirements(ctx, requirements = {}):
    """`requirements` with `no-remote-cache` when a flag of an installer build changes the home of an IDE run.

    As `installer_stamps_execution_requirements`, for an action whose only stamped input is the home of the host
    distribution of the installers, or an output of a run of that home.
    """
    if not ctx.attr._installer_stamps[InstallerStampsInfo].ide_run_stamped:
        return requirements
    return requirements | {"no-remote-cache": "1"}

def installer_stamps_execution_requirements(ctx, requirements = {}):
    """`requirements` with `no-remote-cache` when the build sets a flag of an installer build.

    The rule of `ctx` declares `INSTALLER_STAMPS_ATTRS`. Use it for an action whose key depends on such a flag, also
    through an input. Its result then stays in the disk cache, and the build reads and writes no remote cache entry. A
    build without the flags keeps the requirements and the action key.

    Args:
        ctx: the rule context.
        requirements: the other execution requirements of the action.

    Returns:
        The execution requirements of the action.
    """
    if not ctx.attr._installer_stamps[InstallerStampsInfo].stamped:
        return requirements
    result = dict(requirements)
    result["no-remote-cache"] = "1"
    return result
