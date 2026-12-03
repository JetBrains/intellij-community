IdeBuildNumberProvider = provider(fields = ["build_number"])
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
    if build_number:
        for component in build_number.split("."):
            if not component.isdigit():
                fail("build_number must contain only numbers separated by dots, got %r" % build_number)

    return [IdeBuildNumberProvider(build_number = build_number)]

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
