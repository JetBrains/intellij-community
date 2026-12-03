"""The build date that every action of the distribution pins, and the build date of an installer build."""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")

# Pinned so the components of one distribution agree and an assembly does not carry the wall clock into its outputs. It
# dates archive entries and the `.SNAPSHOT` plugin version suffix, and both would otherwise differ between components
# built minutes apart.
#
# Deliberately *not* the product build date. A distribution launched from Bazel stamps none, so the IDE resolves its build time at
# startup and no EAP expiration period can run out on a cached distribution. See `computeAppInfoXml`. A far-future date
# chosen to outrun that period makes every IDE of the distribution start expired, because a build date over a day ahead of the wall
# clock is expired too.
#
# The product files action and `dist_plugin_descriptor` pass the same date to their tools. A product without a
# `majorReleaseDate` takes it as its release date, also a release product.
DIST_PINNED_BUILD_DATE_IN_SECONDS = "1767225600"  # 2026-01-01T00:00:00Z

def ide_build_date_in_seconds(flag):
    """The value of the flag `ide_build_date_in_seconds`, or `None` when a build does not set it.

    `flag` is the target of the flag. A value that is not a number of seconds fails the analysis.
    """
    value = flag[BuildSettingInfo].value
    if not value:
        return None
    if not value.isdigit():
        fail("--ide_build_date_in_seconds must be a number of seconds since the epoch, not '%s'" % value)
    return value

# The attribute of a rule that reads the build date of an installer build.
IDE_BUILD_DATE_ATTR = attr.label(
    default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_date_in_seconds"),
    providers = [BuildSettingInfo],
)
