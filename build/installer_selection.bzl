"""The part of the installers that a build asks for: the platforms, and the steps that the build scripts skip.

The build scripts publish only the platforms of `intellij.build.target.os` and `intellij.build.target.arch`, and they skip
the steps of `intellij.build.skip.build.steps`. They start after Bazel has built the data of the installer target, so Bazel
needs the same choice as flags:

- `--@community//build:installer_target_os`: `all`, `linux`, `windows`, `mac` or `none`;
- `--@community//build:installer_target_arch`: `x64` or `aarch64`, empty for both;
- `--@community//build:installer_skip_steps`: the comma-separated ids of the skipped steps, the constants of `BuildOptions`;
- `--@community//build:installer_mac_notarize`: whether Apple notarizes the signed macOS archives, which
  `intellij.build.mac.notarize` selects for the build scripts. The step `mac_notarize` skips the notarization too;
- `--@community//build:installer_snaps`: whether the Linux platforms have the snap packages of the product, which
  `intellij.build.unix.snaps` selects for the build scripts.

`--@community//build:installer_checked` is no selection: it states whether the build has assertions. The published names of
some products hold it, see `checked_name_suffix` of a plan. The build scripts fail when they give another name.

Without the flags, Bazel builds every platform and every step, but not the snap packages, and Apple notarizes nothing.
`run_build_target` passes both forms from the same arguments, and `buildDistributionsFromBazelDist` fails when they do not
agree.

The macros of `ide_installer_declarations.bzl` drop the unselected inputs with `select`. A rule that only leaves a file out of its
runfiles is not enough: Bazel still builds the `_validation` outputs of each dependency, and an archive is an input of its
validation.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo", "bool_flag", "string_flag", "string_list_flag")
load(":host_platforms.bzl", "HOST_PLATFORMS")

_OS_PREFIXES = {
    "all": "",
    "linux": "linux_",
    "mac": "darwin_",
    "windows": "windows_",
}

# The condition of each part whose inputs only Bazel makes: the name of the `config_setting` and the ids of its steps.
_STEP_CONDITIONS = {
    "installer_generated_shared_indexes": ["prebuild_shared_indexes"],
    "installer_mac_zip": ["mac_artifacts"],
    "installer_maven_artifacts": ["maven_artifacts"],
    "installer_published_plugin_problems": ["non_bundled_plugins", "validatePluginsToBePublished"],
    "installer_published_plugins": ["non_bundled_plugins"],
    "installer_pydevd_package": ["pydevd_package"],
    "installer_ruby_test_framework": ["ruby_test_framework_dist"],
    "installer_searchable_options": ["search_index"],
    "installer_sources_archive": ["sources_archive"],
    "installer_standalone_jps": ["standalone_jps_dist"],
    "installer_windows_exe": ["windows_exe_installer"],
}

_PLATFORM_CONDITION = "installer_platform_"

# The prefix of the condition of a macOS platform whose archives the build packs.
MAC_ARCHIVE_PLATFORM_CONDITION = "installer_mac_archive_platform_"

def is_installer_platform_selected(platform, target_os, target_arch):
    """Whether a build with the values `target_os` and `target_arch` of the flags publishes the installers of `platform`."""
    if target_os not in _OS_PREFIXES:
        return False
    return platform.startswith(_OS_PREFIXES[target_os]) and (not target_arch or platform.endswith("_" + target_arch))

def _installer_condition_impl(ctx):
    target_os = ctx.attr._target_os[BuildSettingInfo].value
    target_arch = ctx.attr._target_arch[BuildSettingInfo].value
    skipped = ctx.attr._skip_steps[BuildSettingInfo].value
    met = all([is_installer_platform_selected(platform, target_os, target_arch) for platform in ctx.attr.platforms])
    met = met and not [step for step in ctx.attr.steps if step in skipped]
    return [config_common.FeatureFlagInfo(value = "true" if met else "false")]

_installer_condition = rule(
    doc = "`true` when the build selects each platform of `platforms` and skips no step of `steps`, a flag value for a `config_setting`.",
    implementation = _installer_condition_impl,
    attrs = {
        "platforms": attr.string_list(),
        "steps": attr.string_list(),
        "_skip_steps": attr.label(default = Label("//build:installer_skip_steps"), providers = [BuildSettingInfo]),
        "_target_arch": attr.label(default = Label("//build:installer_target_arch"), providers = [BuildSettingInfo]),
        "_target_os": attr.label(default = Label("//build:installer_target_os"), providers = [BuildSettingInfo]),
    },
)

def _condition(name, platforms = [], steps = []):
    _installer_condition(name = name + "_value", platforms = platforms, steps = steps, tags = ["manual"])
    native.config_setting(
        name = name,
        flag_values = {":%s_value" % name: "true"},
        visibility = ["//visibility:public"],
    )

def installer_selection_settings():
    """Declares in `//build` the flags of the file doc and a `config_setting` for each choice that they make."""
    string_flag(
        name = "installer_target_os",
        build_setting_default = "all",
        values = sorted(_OS_PREFIXES) + ["none"],
        visibility = ["//visibility:public"],
    )
    string_flag(
        name = "installer_target_arch",
        build_setting_default = "",
        values = ["", "aarch64", "x64"],
        visibility = ["//visibility:public"],
    )
    string_list_flag(
        name = "installer_skip_steps",
        build_setting_default = [],
        visibility = ["//visibility:public"],
    )
    bool_flag(
        name = "installer_mac_notarize",
        build_setting_default = False,
        visibility = ["//visibility:public"],
    )
    bool_flag(
        name = "installer_snaps",
        build_setting_default = False,
        visibility = ["//visibility:public"],
    )
    bool_flag(
        name = "installer_checked",
        build_setting_default = True,
        visibility = ["//visibility:public"],
    )
    native.config_setting(
        name = "installer_checked_build",
        flag_values = {":installer_checked": "True"},
        visibility = ["//visibility:public"],
    )
    native.config_setting(
        name = "installer_linux_snaps",
        flag_values = {":installer_snaps": "True"},
        visibility = ["//visibility:public"],
    )
    native.config_setting(
        name = "installer_no_platform",
        flag_values = {":installer_target_os": "none"},
        visibility = ["//visibility:public"],
    )
    for platform in HOST_PLATFORMS:
        _condition(_PLATFORM_CONDITION + platform, platforms = [platform])
        if platform.startswith("darwin_"):
            _condition(MAC_ARCHIVE_PLATFORM_CONDITION + platform, platforms = [platform], steps = ["mac_artifacts"])
    for name, steps in _STEP_CONDITIONS.items():
        _condition(name, steps = steps)

    # The cross-platform zip holds the files of every platform.
    _condition("installer_cross_platform_zip", platforms = list(HOST_PLATFORMS), steps = ["cross_platform_dist"])

def selected_by_platform(platform_values, empty, condition = _PLATFORM_CONDITION):
    """Joins the value of each selected platform.

    Args:
        platform_values: a dict from a platform of the installers to its value, a list or a dict.
        empty: the value of a platform that the build does not select, `[]` or `{}`.
        condition: the prefix of the `config_setting` of a platform, such as `MAC_ARCHIVE_PLATFORM_CONDITION`.
    """
    result = empty
    for platform, value in platform_values.items():
        chosen = select({
            Label("//build:" + condition + platform): value,
            "//conditions:default": empty,
        })
        result = result + chosen if type(empty) == "list" else result | chosen
    return result

def selected_by_step(condition, value, empty = None):
    """`value` when the build meets the `config_setting` `//build:<condition>` of a step or of the snap packages, else `empty`."""
    return select({
        Label("//build:" + condition): value,
        "//conditions:default": empty,
    })
