"""Checks the actions of `ide_linux_snaps` and `ide_linux_snap`. `installer_selection_test.bzl` checks when the installers have a snap."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load(":ide_archive_testing.bzl", "dist_fixture", "mac_archive_fixture")
load(":ide_linux_snap_rules.bzl", "ide_linux_snap", "ide_linux_snaps")

_COMMON_ARGUMENTS = ["--base-file-name=ide"]

def _assert_arguments(env, action, expected):
    for argument in expected:
        asserts.true(env, argument in action.argv, "%s has no argument %s: %s" % (action.mnemonic, argument, action.argv))

def _snaps_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = analysistest.target_actions(env)
    asserts.equals(env, ["DistLinuxSnaps"], [action.mnemonic for action in actions], "One action must write every snap.")
    action = actions[0]
    _assert_arguments(env, action, _COMMON_ARGUMENTS + ["--description=the-ide=The IDE", "--description=the-ide-free=The free IDE"])
    snaps = [argument.removeprefix("--snap=").split("=")[:2] for argument in action.argv if argument.startswith("--snap=")]
    asserts.equals(
        env,
        [[arch, name] for arch in ["arm64", "amd64"] for name in ["the-ide", "the-ide-free"]],
        snaps,
        "snaps",
    )
    asserts.equals(env, len(snaps), len(action.outputs.to_list()), "outputs")
    inputs = [file.basename for file in action.inputs.to_list()]
    asserts.true(env, "ide_linux_snap_rules.bzl" in inputs, "The files of the layout must be inputs: %s" % inputs)
    asserts.equals(env, ctx.attr.waits_for, [name for name in inputs if name.endswith(".sit")], "macOS archives")
    asserts.false(env, [argument for argument in action.argv if ".sit" in argument], "The archives must give only the order.")
    return analysistest.end(env)

_snaps_test = analysistest.make(_snaps_test_impl, attrs = {"waits_for": attr.string_list()})

def _snap_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = analysistest.target_actions(env)
    asserts.equals(env, ["DistLinuxSnapCheck"], [action.mnemonic for action in actions], "actions")
    _assert_arguments(env, actions[0], _COMMON_ARGUMENTS + ["--arch=arm64", "--description=The free IDE", "--name=the-ide-free"])
    files = [file.basename for file in analysistest.target_under_test(env)[DefaultInfo].files.to_list()]
    asserts.equals(env, 1, len(files), "files")
    asserts.true(env, files[0].endswith(".the-ide-free_linux_aarch64.snap"), "The target must give its own snap: %s" % files)
    return analysistest.end(env)

_snap_test = analysistest.make(_snap_test_impl)

def ide_linux_snap_test_suite(name):
    """Registers the tests of `ide_linux_snaps` and `ide_linux_snap`."""
    dist_fixture(name = name + "_dist", files = ["ide_linux_snap_rules.bzl"], tags = ["manual"])
    tests = []
    for suffix, signed in [("_signed", True), ("_unsigned", False)]:
        test = name + suffix
        mac_archive_fixture(name = test + "_mac", signed = signed, tags = ["manual"])
        ide_linux_snaps(
            name = test + "_snaps",
            application_info = "ide_linux_snap_rules.bzl",
            base_file_name = "ide",
            dists = {platform: ":%s_dist" % name for platform in ["linux_aarch64", "linux_x64"]},
            mac_archives = [":%s_mac" % test],
            snaps = {"the-ide": "The IDE", "the-ide-free": "The free IDE"},
            tags = ["manual"],
        )
        _snaps_test(
            name = test,
            size = "small",
            target_under_test = ":%s_snaps" % test,
            waits_for = [test + "_mac.sit"] if signed else [],
        )
        tests.append(test)
    ide_linux_snap(
        name = name + "_snap",
        platform = "linux_aarch64",
        snap_name = "the-ide-free",
        snaps = ":%s_signed_snaps" % name,
        tags = ["manual"],
    )
    _snap_test(name = name + "_one", size = "small", target_under_test = ":%s_snap" % name)
    native.test_suite(name = name, tests = tests + [name + "_one"])
