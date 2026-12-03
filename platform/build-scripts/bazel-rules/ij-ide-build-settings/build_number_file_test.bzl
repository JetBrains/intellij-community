"""Analysis tests of `ide_build_number_file` and `ide_build_marker`: the checked-in file or no file without the flag,
a written file with it."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")

_IDE_BUILD_NUMBER = str(Label(":ide_build_number"))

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

def build_number_file_test_suite(name):
    _without_flag_test(name = name + "_without_flag", target_under_test = ":ide_build_number_file")
    _with_flag_test(name = name + "_with_flag", target_under_test = ":ide_build_number_file")
    _marker_without_flag_test(name = name + "_marker_without_flag", target_under_test = ":test_build_marker")
    _marker_with_flag_test(name = name + "_marker_with_flag", target_under_test = ":test_build_marker")
    native.test_suite(
        name = name,
        tests = [name + "_without_flag", name + "_with_flag", name + "_marker_without_flag", name + "_marker_with_flag"],
    )
