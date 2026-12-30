"""Checks the actions of `ide_linux_snap`. `installer_selection_test.bzl` checks when the installers have a snap."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("//platform/build-scripts/bazel-rules:intellij_dist.bzl", "IntellijDistInfo")
load(":ide_linux_snap_rules.bzl", "ide_linux_snap")
load(":ide_mac_archive_rules.bzl", "MacSitInfo")

def _dist_fixture_impl(ctx):
    layout = ctx.actions.declare_file(ctx.label.name + ".resolved-layout.json")
    ctx.actions.write(layout, "")
    return [IntellijDistInfo(home_prefix = "", resolved_files = depset(ctx.files.files), resolved_layout = layout)]

_dist_fixture = rule(
    implementation = _dist_fixture_impl,
    attrs = {"files": attr.label_list(allow_files = True)},
)

def _mac_archive_fixture_impl(ctx):
    sit = ctx.actions.declare_file(ctx.label.name + ".sit")
    log = ctx.actions.declare_file(ctx.label.name + ".log")
    for file in [sit, log]:
        ctx.actions.write(file, "")
    return [MacSitInfo(sit = sit if ctx.attr.signed else None, notarization_log = log if ctx.attr.notarized else None)]

_mac_archive_fixture = rule(
    implementation = _mac_archive_fixture_impl,
    attrs = {"notarized": attr.bool(), "signed": attr.bool()},
)

def _snap_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = {action.mnemonic: action for action in analysistest.target_actions(env)}
    asserts.equals(env, ["DistLinuxSnap", "DistLinuxSnapCheck"], sorted(actions), "actions")
    for action in actions.values():
        for argument in ["--arch=arm64", "--base-file-name=ide", "--description=The IDE", "--name=the-ide"]:
            asserts.true(env, argument in action.argv, "%s has no argument %s: %s" % (action.mnemonic, argument, action.argv))
    action = actions["DistLinuxSnap"]
    inputs = [file.basename for file in action.inputs.to_list()]
    asserts.true(env, "ide_linux_snap_rules.bzl" in inputs, "The files of the layout must be inputs: %s" % inputs)
    asserts.equals(env, ctx.attr.waits_for, [name for name in inputs if name.endswith(".sit")], "macOS archives")
    asserts.false(env, [argument for argument in action.argv if ".sit" in argument], "The archives must give only the order.")
    return analysistest.end(env)

_snap_test = analysistest.make(_snap_test_impl, attrs = {"waits_for": attr.string_list()})

def ide_linux_snap_test_suite(name):
    """Registers the tests of `ide_linux_snap`."""
    _dist_fixture(name = name + "_dist", files = ["ide_linux_snap_rules.bzl"], tags = ["manual"])
    tests = []
    for suffix, signed, notarized in [("_notarized", True, True), ("_not_notarized", True, False), ("_unsigned", False, False)]:
        test = name + suffix
        _mac_archive_fixture(name = test + "_mac", notarized = notarized, signed = signed, tags = ["manual"])
        ide_linux_snap(
            name = test + "_snap",
            application_info = "ide_linux_snap_rules.bzl",
            base_file_name = "ide",
            description = "The IDE",
            dist = ":%s_dist" % name,
            mac_archives = [":%s_mac" % test],
            platform = "linux_aarch64",
            snap_name = "the-ide",
            tags = ["manual"],
        )
        _snap_test(
            name = test,
            size = "small",
            target_under_test = ":%s_snap" % test,
            waits_for = [test + "_mac.sit"] if notarized else [],
        )
        tests.append(test)
    native.test_suite(name = name, tests = tests)
