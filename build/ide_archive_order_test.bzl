"""Checks that the archives of the other platforms wait for the macOS archives that go to Apple.

`ide_linux_snap_test.bzl` checks the same for a snap.
"""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load(":ide_archive_testing.bzl", "dist_fixture", "mac_archive_fixture")
load(":ide_installer_rules.bzl", "IdeInstallerPlatformInfo", "ide_cross_platform_zip", "ide_linux_archive", "ide_windows_installer", "ide_zip_archive")
load(":ide_mac_archive_rules.bzl", "MacSitInfo")

# Any source file: the tests read only the declared actions.
_FILE = "ide_installer_rules.bzl"

def _platform_fixture_impl(ctx):
    return [IdeInstallerPlatformInfo(
        mac_sit = None,
        mac_sit_without_runtime = ctx.attr.mac_sit[MacSitInfo],
        product_info_without_runtime = ctx.file.file,
        resolved_files = depset(),
        resolved_layout = ctx.file.file,
    )]

_platform_fixture = rule(
    doc = "A macOS platform that has only the archive without the runtime.",
    implementation = _platform_fixture_impl,
    attrs = {
        "file": attr.label(allow_single_file = True, mandatory = True),
        "mac_sit": attr.label(mandatory = True, providers = [MacSitInfo]),
    },
)

def _order_test_impl(ctx):
    env = analysistest.begin(ctx)
    waiting = {}
    for action in analysistest.target_actions(env):
        zips = [file.basename for file in action.inputs.to_list() if file.basename.endswith(".mac.zip")]
        if zips:
            waiting[action.mnemonic] = zips
            asserts.false(env, [argument for argument in action.argv if ".mac.zip" in argument], "The archives must give only the order.")
    asserts.equals(env, {ctx.attr.mnemonic: ctx.attr.waits_for} if ctx.attr.waits_for else {}, waiting, "macOS archives of each action")
    asserts.true(
        env,
        ctx.attr.mnemonic in [action.mnemonic for action in analysistest.target_actions(env)],
        "The target must have the action %s." % ctx.attr.mnemonic,
    )
    return analysistest.end(env)

_order_test = analysistest.make(
    _order_test_impl,
    attrs = {"mnemonic": attr.string(mandatory = True), "waits_for": attr.string_list()},
)

def ide_archive_order_test_suite(name):
    """Registers the tests of the order of the installer archives."""
    dist = name + "_dist"
    dist_fixture(name = dist, files = [_FILE], tags = ["manual"])

    # The rule takes the root of the repository from a file of NSIS. A source file of the main repository has no such root.
    nsis = name + "_nsis"
    native.genrule(name = nsis, outs = [nsis + ".txt"], cmd = "touch $@", tags = ["manual"])
    tests = []
    for suffix, notarized in [("_notarized", True), ("_not_notarized", False)]:
        prefix = name + suffix
        mac = prefix + "_mac"
        mac_archive_fixture(name = mac, notarized = notarized, signed = True, tags = ["manual"])
        ide_linux_archive(
            name = prefix + "_linux_archive",
            dist = dist,
            mac_archives = [mac],
            root_directory = "ide",
            tags = ["manual"],
        )
        ide_zip_archive(
            name = prefix + "_windows_zip",
            dist = dist,
            mac_archives = [mac],
            tags = ["manual"],
        )
        ide_windows_installer(
            name = prefix + "_windows_installer",
            application_info = _FILE,
            arch = "x64",
            dist = dist,
            images = _FILE,
            launch_model = "dev-build.json",
            mac_archives = [mac],
            nsis = nsis,
            tags = ["manual"],
        )
        _platform_fixture(name = prefix + "_platform", file = _FILE, mac_sit = mac, tags = ["manual"])
        ide_cross_platform_zip(
            name = prefix + "_cross_platform_zip",
            dependencies = ["dependencies/dependencies.properties"],
            launch_model = "dev-build.json",
            platforms = {"darwin_x64": prefix + "_platform"},
            tags = ["manual"],
        )
        for target, mnemonic in {
            "_cross_platform_zip": "DistCrossPlatformZip",
            "_linux_archive": "DistLinuxArchive",
            "_windows_installer": "DistWindowsInstaller",
            "_windows_zip": "DistZipArchive",
        }.items():
            test = prefix + target + "_test"
            _order_test(
                name = test,
                size = "small",
                mnemonic = mnemonic,
                target_under_test = prefix + target,
                waits_for = [mac + ".mac.zip"] if notarized else [],
            )
            tests.append(test)
    native.test_suite(name = name, tests = tests)
