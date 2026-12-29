"""The version and the since and until range that a published plugin zip and an installer give a plugin.

The descriptor leaf states the version of `build.txt` and no range. A step that depends on the installer stamps computes them from the build number, from
the `DistPluginStampsInfo` of the plugin and from the default range of the build.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")

_SETTINGS = "//platform/build-scripts/bazel-rules/ij-ide-build-settings:"

PLUGIN_STAMP_ATTRS = {
    "_build_number": attr.label(
        default = Label(_SETTINGS + "ide_build_number_file"),
        allow_single_file = True,
    ),
    "_force_exact_build_compatibility": attr.label(
        default = Label(_SETTINGS + "ij_plugin_force_exact_build_compatibility"),
        providers = [BuildSettingInfo],
    ),
}

def default_compatible_build_range(ctx):
    """The range of a plugin that states none. The rule of `ctx` declares `PLUGIN_STAMP_ATTRS`.

    An installer build sets the flag, as `isIncludePluginsInBuiltinCustomRepository` of `patchPluginXml` does for a build
    with an artifacts server.
    """
    return "EXACT" if ctx.attr._force_exact_build_compatibility[BuildSettingInfo].value else "NEWER_WITH_SAME_BASELINE"

def add_plugin_stamp_args(ctx, args, plugin_stamps):
    """Adds the arguments of `dist-installer` that give the stamp of each plugin, and returns their input files.

    Args:
        ctx: the rule context. The rule declares `PLUGIN_STAMP_ATTRS`.
        args: the `Args` of the action.
        plugin_stamps: the stamps table, `plugin_stamps` of `IntellijDistInfo`.
    """
    args.add(plugin_stamps, format = "--plugin-stamps=%s")
    args.add(ctx.file._build_number, format = "--build-number-file=%s")
    args.add(default_compatible_build_range(ctx), format = "--compatible-build-range=%s")
    return [plugin_stamps, ctx.file._build_number]
