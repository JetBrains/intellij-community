"""The fixtures of the tests of the installer archives: a layout-only distribution and an archive of macOS."""

load("//platform/build-scripts/bazel-rules:intellij_dist.bzl", "IntellijDistInfo")
load(":ide_mac_archive_rules.bzl", "MacSitInfo")

def _dist_fixture_impl(ctx):
    layout = ctx.actions.declare_file(ctx.label.name + ".resolved-layout.json")
    ctx.actions.write(layout, "")
    return [IntellijDistInfo(home_prefix = "", resolved_files = depset(ctx.files.files), resolved_layout = layout)]

dist_fixture = rule(
    doc = "A layout-only distribution of `files`.",
    implementation = _dist_fixture_impl,
    attrs = {"files": attr.label_list(allow_files = True)},
)

def _mac_archive_fixture_impl(ctx):
    mac_zip = ctx.actions.declare_file(ctx.label.name + ".mac.zip")
    sit = ctx.actions.declare_file(ctx.label.name + ".sit")
    log = ctx.actions.declare_file(ctx.label.name + ".log")
    for file in [mac_zip, sit, log]:
        ctx.actions.write(file, "")
    return [MacSitInfo(
        mac_zip = mac_zip,
        notarization_log = log if ctx.attr.notarized else None,
        sit = sit if ctx.attr.signed else None,
    )]

mac_archive_fixture = rule(
    doc = "The archive of a macOS platform, as `ide_mac_sit` gives it.",
    implementation = _mac_archive_fixture_impl,
    attrs = {"notarized": attr.bool(), "signed": attr.bool()},
)
