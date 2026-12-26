"""Analysis tests of `ide_build_number_file` and `ide_build_marker`: the checked-in file or no file without the flag,
a written file with it. The tests of `installer_stamps_execution_requirements`: `no-remote-cache` with each flag of an
installer build, and the given requirements without one. For `ide_run_execution_requirements`, only the build number and the
build date count."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load(":defs.bzl", "INSTALLER_STAMPS_ATTRS", "IdeBuildNumberProvider", "ide_run_execution_requirements", "installer_stamps_execution_requirements")

_IDE_BUILD_NUMBER = str(Label(":ide_build_number"))

_RequirementsInfo = provider(doc = "The execution requirements that the probe computes.", fields = ["ide_run", "requirements"])

def _requirements_probe_impl(ctx):
    given = {"block-network": "1"}
    return [_RequirementsInfo(
        ide_run = ide_run_execution_requirements(ctx, given),
        requirements = installer_stamps_execution_requirements(ctx, given),
    )]

_requirements_probe = rule(implementation = _requirements_probe_impl, attrs = INSTALLER_STAMPS_ATTRS)

def _requirements_test_impl(ctx):
    env = analysistest.begin(ctx)
    info = analysistest.target_under_test(env)[_RequirementsInfo]
    asserts.equals(env, ctx.attr.expected, info.requirements)
    asserts.equals(env, ctx.attr.expected_ide_run, info.ide_run, "requirements of an IDE run")
    return analysistest.end(env)

_UNSTAMPED = {"block-network": "1"}
_STAMPED = _UNSTAMPED | {"no-remote-cache": "1"}

def _requirements_test(flag):
    settings = {str(Label(":" + flag)): "1796374740" if flag == "ide_build_date_in_seconds" else "271.4478"} if flag else {}
    return analysistest.make(_requirements_test_impl, attrs = {"expected": attr.string_dict(), "expected_ide_run": attr.string_dict()}, config_settings = settings)

_requirements_without_flag_test = _requirements_test(None)
_requirements_build_number_test = _requirements_test("ide_build_number")
_requirements_build_date_test = _requirements_test("ide_build_date_in_seconds")
_requirements_git_revision_test = _requirements_test("ide_git_revision")
_requirements_artifacts_url_test = _requirements_test("ide_plugin_repository_artifacts_url")

def _single_file(env):
    files = analysistest.target_under_test(env)[DefaultInfo].files.to_list()
    asserts.equals(env, 1, len(files))
    return files[0]

def _without_flag_test_impl(ctx):
    env = analysistest.begin(ctx)
    file = _single_file(env)
    asserts.true(env, file.is_source, "without the flag, the file is the checked-in build.txt, not a copy")
    asserts.equals(env, "build.txt", file.basename)
    asserts.equals(env, [], analysistest.target_actions(env))
    return analysistest.end(env)

_without_flag_test = analysistest.make(_without_flag_test_impl)

def _with_flag_test_impl(ctx):
    env = analysistest.begin(ctx)
    file = _single_file(env)
    asserts.false(env, file.is_source)
    asserts.equals(env, "build.txt", file.basename)
    actions = analysistest.target_actions(env)
    asserts.equals(env, 1, len(actions))
    asserts.equals(env, "FileWrite", actions[0].mnemonic)
    asserts.equals(env, "263.1", actions[0].content)
    return analysistest.end(env)

_with_flag_test = analysistest.make(_with_flag_test_impl, config_settings = {_IDE_BUILD_NUMBER: "263.1"})

def _marker_without_flag_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.equals(env, [], analysistest.target_under_test(env)[DefaultInfo].files.to_list())
    asserts.equals(env, [], analysistest.target_actions(env))
    return analysistest.end(env)

_marker_without_flag_test = analysistest.make(_marker_without_flag_test_impl)

def _marker_with_flag_test_impl(ctx):
    env = analysistest.begin(ctx)
    file = _single_file(env)
    asserts.equals(env, "build-marker-JB-263.1", file.basename)
    actions = analysistest.target_actions(env)
    asserts.equals(env, 1, len(actions))
    asserts.equals(env, "JB-263.1", actions[0].content)
    return analysistest.end(env)

_marker_with_flag_test = analysistest.make(_marker_with_flag_test_impl, config_settings = {_IDE_BUILD_NUMBER: "263.1"})

def _snapshot_flag_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.equals(env, "271.SNAPSHOT", analysistest.target_actions(env)[0].content)
    return analysistest.end(env)

_snapshot_flag_test = analysistest.make(_snapshot_flag_test_impl, config_settings = {_IDE_BUILD_NUMBER: "271.SNAPSHOT"})

def _build_number_test_impl(ctx):
    env = analysistest.begin(ctx)
    info = analysistest.target_under_test(env)[IdeBuildNumberProvider]
    asserts.equals(env, ctx.attr.build_number, info.build_number)
    asserts.equals(env, ctx.attr.snapshot, info.snapshot)
    return analysistest.end(env)

def _build_number_test(build_number):
    return analysistest.make(
        _build_number_test_impl,
        attrs = {"build_number": attr.string(), "snapshot": attr.bool()},
        config_settings = {_IDE_BUILD_NUMBER: build_number},
    )

_no_build_number_test = _build_number_test("")
_fixed_build_number_test = _build_number_test("271.4478")
_snapshot_build_number_test = _build_number_test("271.SNAPSHOT")

def _invalid_build_number_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, "build_number must contain only numbers")
    return analysistest.end(env)

_invalid_build_number_test = analysistest.make(
    _invalid_build_number_test_impl,
    expect_failure = True,
    config_settings = {_IDE_BUILD_NUMBER: "SNAPSHOT.271"},
)

def build_number_file_test_suite(name):
    _without_flag_test(name = name + "_without_flag", target_under_test = ":ide_build_number_file")
    _with_flag_test(name = name + "_with_flag", target_under_test = ":ide_build_number_file")
    _marker_without_flag_test(name = name + "_marker_without_flag", target_under_test = ":test_build_marker")
    _marker_with_flag_test(name = name + "_marker_with_flag", target_under_test = ":test_build_marker")
    _snapshot_flag_test(name = name + "_snapshot_flag", target_under_test = ":ide_build_number_file")
    build_number_tests = {
        "_no_build_number": (_no_build_number_test, "", True),
        "_fixed_build_number": (_fixed_build_number_test, "271.4478", False),
        "_snapshot_build_number": (_snapshot_build_number_test, "271.SNAPSHOT", True),
    }
    for suffix, (test, build_number, snapshot) in build_number_tests.items():
        test(name = name + suffix, target_under_test = ":ide_build_number", build_number = build_number, snapshot = snapshot)
    _invalid_build_number_test(name = name + "_invalid_build_number", target_under_test = ":ide_build_number")
    probe = name + "_requirements_probe"
    _requirements_probe(name = probe, tags = ["manual"])
    requirement_tests = {
        "_requirements_without_flag": (_requirements_without_flag_test, _UNSTAMPED, _UNSTAMPED),
        "_requirements_build_number": (_requirements_build_number_test, _STAMPED, _STAMPED),
        "_requirements_build_date": (_requirements_build_date_test, _STAMPED, _STAMPED),
        "_requirements_git_revision": (_requirements_git_revision_test, _STAMPED, _UNSTAMPED),
        "_requirements_artifacts_url": (_requirements_artifacts_url_test, _STAMPED, _UNSTAMPED),
    }
    for suffix, (test, expected, expected_ide_run) in requirement_tests.items():
        test(name = name + suffix, target_under_test = ":" + probe, expected = expected, expected_ide_run = expected_ide_run)
    native.test_suite(
        name = name,
        tests = [name + "_without_flag", name + "_with_flag", name + "_marker_without_flag", name + "_marker_with_flag", name + "_snapshot_flag", name + "_invalid_build_number"] +
                [name + suffix for suffix in build_number_tests] +
                [name + suffix for suffix in requirement_tests],
    )
