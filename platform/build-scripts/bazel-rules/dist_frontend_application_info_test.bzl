"""Analysis tests of `dist_frontend_application_info`: the same action in a dev build, the stamps in an installer build."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load(":dist_frontend_application_info.bzl", "dist_frontend_application_info", "dist_frontend_application_info_target_name")

_BUILD_SETTINGS = "//platform/build-scripts/bazel-rules/ij-ide-build-settings:"

_STAMP_OPTIONS = ["--build-number", "--build-date-seconds"]

def _fixture_file_impl(ctx):
    file = ctx.actions.declare_file(ctx.label.name + ".xml")
    ctx.actions.write(file, "")
    return [DefaultInfo(files = depset([file]))]

_fixture_file = rule(implementation = _fixture_file_impl)

def _stamp_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "DistFrontendApplicationInfo"]
    asserts.equals(env, 1, len(actions), "one action produces the frontend application info")
    if actions:
        action = actions[0]
        stamped = [argument.split("=")[0] for argument in action.argv if argument.split("=")[0] in _STAMP_OPTIONS]
        asserts.equals(env, ctx.attr.expected_options, stamped)
        dates = [argument for argument in action.argv if argument.startswith("--build-date-seconds=")]
        asserts.equals(env, ctx.attr.expected_dates, dates)
        build_numbers = [file for file in action.inputs.to_list() if file.basename == "build.txt"]
        asserts.equals(env, ctx.attr.expected_build_number_inputs, len(build_numbers))
    return analysistest.end(env)

_STAMP_ATTRS = {
    "expected_options": attr.string_list(),
    "expected_dates": attr.string_list(),
    "expected_build_number_inputs": attr.int(),
}

_dev_test = analysistest.make(_stamp_test_impl, attrs = _STAMP_ATTRS)

_installer_test = analysistest.make(
    _stamp_test_impl,
    attrs = _STAMP_ATTRS,
    config_settings = {
        str(Label(_BUILD_SETTINGS + "ide_build_number")): "271.4478",
        str(Label(_BUILD_SETTINGS + "ide_build_date_in_seconds")): "1796374740",
    },
)

_date_test = analysistest.make(
    _stamp_test_impl,
    attrs = _STAMP_ATTRS,
    config_settings = {str(Label(_BUILD_SETTINGS + "ide_build_date_in_seconds")): "1796374740"},
)

def dist_frontend_application_info_test_suite(name):
    """Declares the tests over one frontend application info target."""
    client = name + "_client"
    product = name + "_product"
    _fixture_file(name = client, tags = ["manual"])
    _fixture_file(name = product, tags = ["manual"])
    main_module = name + "_plugin"
    dist_frontend_application_info(
        main_module = main_module,
        client_application_info = ":" + client,
        product_application_info = ":" + product,
    )
    target = ":" + dist_frontend_application_info_target_name(main_module)
    _dev_test(name = name + "_dev", target_under_test = target, expected_build_number_inputs = 0)
    _installer_test(
        name = name + "_installer",
        target_under_test = target,
        expected_options = _STAMP_OPTIONS,
        expected_dates = ["--build-date-seconds=1796374740"],
        expected_build_number_inputs = 1,
    )
    _date_test(
        name = name + "_date",
        target_under_test = target,
        expected_options = ["--build-date-seconds"],
        expected_dates = ["--build-date-seconds=1796374740"],
        expected_build_number_inputs = 0,
    )
    native.test_suite(name = name, tests = [name + "_dev", name + "_installer", name + "_date"])
