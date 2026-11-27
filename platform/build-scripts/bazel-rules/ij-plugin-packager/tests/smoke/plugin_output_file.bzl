"""Gives one file of the output of an `ij_plugin` target its own label, so that a test can name it in `$(rlocationpath)`."""

load("//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl", "ij_target_platform")

def _plugin_platform_transition_impl(settings, attr):
    if not attr.platform:
        return {"//command_line_option:platforms": settings["//command_line_option:platforms"]}
    if attr.platform == "jvm":
        return {"//command_line_option:platforms": [Label("@rules_jvm//rules/impl/platforms:jvm")]}
    return {"//command_line_option:platforms": [ij_target_platform(attr.platform)]}

_plugin_platform_transition = transition(
    implementation = _plugin_platform_transition_impl,
    inputs = ["//command_line_option:platforms"],
    outputs = ["//command_line_option:platforms"],
)

def _plugin_output_file_impl(ctx):
    plugin = ctx.attr.plugin[0]
    files = [file for file in plugin[DefaultInfo].files.to_list() if file.basename == ctx.attr.basename]
    if len(files) != 1:
        fail("Expected exactly one file named '%s' in the output of %s, got %s" % (ctx.attr.basename, plugin.label, files))
    if ctx.attr.platform:
        # The variants of a plugin have the same runfiles path, so each variant gets its own path, after the name of this target.
        source = files[0]
        link = ctx.actions.declare_directory(ctx.label.name) if source.is_directory else ctx.actions.declare_file(ctx.label.name)
        ctx.actions.symlink(output = link, target_file = source)
        files = [link]
    return [DefaultInfo(files = depset(files), runfiles = ctx.runfiles(files))]

plugin_output_file = rule(
    implementation = _plugin_output_file_impl,
    attrs = {
        "basename": attr.string(mandatory = True),
        "platform": attr.string(
            doc = """\
An entry of `IJ_TARGET_PLATFORMS`, or `jvm`. The rule builds the plugin for the `ij_target_<platform>` platform or for the `jvm`
platform, as a consuming target does. Without a value, the rule keeps the platform of the configuration.""",
        ),
        "plugin": attr.label(mandatory = True, cfg = _plugin_platform_transition),
    },
)
