"""Analysis tests of `dist_product_application_info`: the source itself in a dev build, a stamp in an installer build."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load(":dist_product_descriptor.bzl", "dist_product_application_info")

_BUILD_SETTINGS = "//platform/build-scripts/bazel-rules/ij-ide-build-settings:"

def _fixture_file_impl(ctx):
    file = ctx.actions.declare_file(ctx.label.name + ".xml")
    ctx.actions.write(file, "")
    return [DefaultInfo(files = depset([file]))]

_fixture_file = rule(implementation = _fixture_file_impl)

def _source_test_impl(ctx):
    env = analysistest.begin(ctx)
    files = analysistest.target_under_test(env)[DefaultInfo].files.to_list()
    asserts.equals(env, ctx.attr.source[DefaultInfo].files.to_list(), files, "the target gives the source itself")
    asserts.equals(env, [], analysistest.target_actions(env))
    return analysistest.end(env)

_source_test = analysistest.make(_source_test_impl, attrs = {"source": attr.label(mandatory = True)})

def _stamp_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "DistProductApplicationInfo"]
    asserts.equals(env, 1, len(actions), "one action stamps the application info")
    if actions:
        arguments = actions[0].argv
        stamped = [argument for argument in arguments if argument.split("=")[0] in ["--product-code", "--build-date-seconds"]]
        asserts.equals(env, ctx.attr.expected, stamped)
        asserts.equals(env, ctx.attr.expected_build_number, len([argument for argument in arguments if argument.startswith("--build-number=")]))
    return analysistest.end(env)

_STAMP_ATTRS = {"expected": attr.string_list(), "expected_build_number": attr.int()}

_installer_stamp_test = analysistest.make(
    _stamp_test_impl,
    attrs = _STAMP_ATTRS,
    config_settings = {
        str(Label(_BUILD_SETTINGS + "ide_build_number")): "271.4375",
        str(Label(_BUILD_SETTINGS + "ide_build_date_in_seconds")): "1796267100",
    },
)

_date_stamp_test = analysistest.make(
    _stamp_test_impl,
    attrs = _STAMP_ATTRS,
    config_settings = {str(Label(_BUILD_SETTINGS + "ide_build_date_in_seconds")): "1796267100"},
)

def dist_product_application_info_test_suite(name):
    """Declares the tests over one application info target of a product without replacements."""
    source = name + "_source"
    _fixture_file(name = source, tags = ["manual"])
    target = name + "_application_info"
    dist_product_application_info(name = target, product_code = "JB", source = ":" + source)
    _source_test(name = name + "_dev", target_under_test = ":" + target, source = ":" + source)
    _installer_stamp_test(
        name = name + "_installer",
        target_under_test = ":" + target,
        expected = ["--product-code=JB", "--build-date-seconds=1796267100"],
        expected_build_number = 1,
    )
    _date_stamp_test(
        name = name + "_date",
        target_under_test = ":" + target,
        expected = ["--build-date-seconds=1796267100"],
        expected_build_number = 0,
    )
    native.test_suite(name = name, tests = [name + "_dev", name + "_installer", name + "_date"])
