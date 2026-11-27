"""The target platforms of the IDE: the OS and CPU constraints of each `IJ_TARGET_PLATFORMS` entry, and a `select()` on them."""

load("@community//build:host_platforms.bzl", "HOST_PLATFORMS")
load("@platforms//host:constraints.bzl", "HOST_CONSTRAINTS")

# The OS and CPU pairs that the IDE distributions are built for, for example `linux_x64`.
# The entries are the same as the entries of `HOST_PLATFORMS`. Here they name a target platform, not the platform of a build machine.
IJ_TARGET_PLATFORMS = HOST_PLATFORMS

# The OS and CPU constraints of each `IJ_TARGET_PLATFORMS` entry.
IJ_TARGET_PLATFORM_CONSTRAINTS = {
    "darwin_aarch64": ["@platforms//os:macos", "@platforms//cpu:arm64"],
    "darwin_x64": ["@platforms//os:macos", "@platforms//cpu:x86_64"],
    "linux_aarch64": ["@platforms//os:linux", "@platforms//cpu:arm64"],
    "linux_x64": ["@platforms//os:linux", "@platforms//cpu:x86_64"],
    "windows_aarch64": ["@platforms//os:windows", "@platforms//cpu:arm64"],
    "windows_x64": ["@platforms//os:windows", "@platforms//cpu:x86_64"],
}

def _host_platform():
    for platform, constraints in IJ_TARGET_PLATFORM_CONSTRAINTS.items():
        if all([constraint in HOST_CONSTRAINTS for constraint in constraints]):
            return platform
    return None

# The `IJ_TARGET_PLATFORMS` entry of the OS and CPU of the machine that runs Bazel, or `None` for another machine.
IJ_TARGET_HOST_PLATFORM = _host_platform()

def ij_target_platform(platform):
    """Gives the label of the `ij_target_<platform>` platform.

    Args:
        platform: An entry of `IJ_TARGET_PLATFORMS`.

    Returns:
        The label of the platform.
    """
    if platform not in IJ_TARGET_PLATFORMS:
        fail("'%s' is not one of %s" % (platform, IJ_TARGET_PLATFORMS))
    return Label("//platform/build-scripts/bazel-rules/ij-target-platforms:ij_target_" + platform)

def select_for_target_platform(values, default):
    """Gives a `select()` on the OS and CPU of the target platform.

    Args:
        values: A dict with `IJ_TARGET_PLATFORMS` entries as keys. A platform that is not in the dict gets `default`.
        default: The value for another target platform, for example the `jvm` platform of a cross-platform build.

    Returns:
        The `select()`.
    """
    for platform in values:
        if platform not in IJ_TARGET_PLATFORMS:
            fail("'%s' is not one of %s" % (platform, IJ_TARGET_PLATFORMS))
    branches = {
        Label("//platform/build-scripts/bazel-rules/ij-target-platforms:" + platform): value
        for platform, value in values.items()
    }
    branches["//conditions:default"] = default
    return select(branches)

IjTargetPlatformInfo = provider(
    doc = "The target platform of the configuration.",
    fields = {
        "platform": "The `IJ_TARGET_PLATFORMS` entry of the target platform, or an empty string for another platform, for example `jvm`.",
    },
)

def _ij_target_platform_info_impl(ctx):
    return [IjTargetPlatformInfo(platform = ctx.attr.platform)]

# Gives `IjTargetPlatformInfo`. The `:target_platform` target in this package sets `platform` with `select_for_target_platform`.
ij_target_platform_info = rule(
    implementation = _ij_target_platform_info_impl,
    attrs = {
        "platform": attr.string(doc = "The `IJ_TARGET_PLATFORMS` entry of the target platform, or an empty string."),
    },
)
