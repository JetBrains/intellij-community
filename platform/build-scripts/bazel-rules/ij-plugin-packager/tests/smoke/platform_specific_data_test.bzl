"""Tests for the platform-specific data of `ij_plugin`."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("@rules_pkg//pkg:mappings.bzl", "pkg_files")
load("//platform/build-scripts/bazel-rules:ij_plugin.bzl", "ij_plugin")
load("//platform/build-scripts/bazel-rules:ij_plugin_module.bzl", "ij_plugin_module")
load(
    "//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl",
    "IJ_TARGET_HOST_PLATFORM",
    "ij_target_platform",
    "select_for_target_platform",
)
load(":plugin_output_file.bzl", "plugin_output_file")

_JVM_PLATFORM = Label("@rules_jvm//rules/impl/platforms:jvm")

def _analysis_failure_impl(ctx):
    fail("%s must not be analyzed" % ctx.label)

# Data that fails at analysis. A variant without this data must not analyze it.
_analysis_failure = rule(implementation = _analysis_failure_impl)

def _packaging_inputs(env):
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "IjPluginPackaging"]
    asserts.equals(env, 1, len(actions))
    return actions[0].inputs.to_list()

def _variant_test_impl(ctx):
    env = analysistest.begin(ctx)
    target_under_test = analysistest.target_under_test(env)
    inputs = _packaging_inputs(env)
    input_names = [file.basename for file in inputs]
    for name in ctx.attr.expected_inputs:
        asserts.true(env, name in input_names, "the packaging action must read %s, but its inputs are %s" % (name, input_names))
    for name in ctx.attr.unexpected_inputs:
        asserts.false(env, name in input_names, "the packaging action must not read %s" % name)

    # The transition of `analysistest` adds an `-ST-<hash>` suffix to the output directory of a configuration.
    # The packager is a tool, so it is in an `-exec` directory.
    for file in inputs:
        if file.extension == "jar" and not file.is_source and "-exec/" not in file.path:
            asserts.true(env, file.path.startswith("bazel-out/jvm-fastbuild"), "%s must be compiled for the jvm platform" % file.path)
    for file in target_under_test[DefaultInfo].files.to_list():
        asserts.true(
            env,
            file.path.startswith("bazel-out/%s-fastbuild" % ctx.attr.expected_output_directory),
            "%s must be in the %s-fastbuild output directory" % (file.path, ctx.attr.expected_output_directory),
        )
    return analysistest.end(env)

def _make_variant_test(platform):
    if platform == "jvm":
        config_settings = {"//command_line_option:platforms": [str(_JVM_PLATFORM)]}
    elif platform:
        config_settings = {"//command_line_option:platforms": [str(ij_target_platform(platform))]}
    else:
        config_settings = {}
    return analysistest.make(
        _variant_test_impl,
        attrs = {
            "expected_inputs": attr.string_list(),
            "expected_output_directory": attr.string(mandatory = True),
            "unexpected_inputs": attr.string_list(),
        },
        config_settings = config_settings,
    )

_cross_platform_variant_test = _make_variant_test("jvm")
_host_variant_test = _make_variant_test(None)
_linux_x64_variant_test = _make_variant_test("linux_x64")
_windows_x64_variant_test = _make_variant_test("windows_x64")

def _missing_attribute_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, "has platform-specific data, so the plugin must have `platform_specific = True`")
    return analysistest.end(env)

_missing_attribute_test = analysistest.make(_missing_attribute_test_impl, expect_failure = True)

def platform_specific_data_tests(name, plain_descriptor_module):
    """Checks the data of each variant of a platform-specific plugin, and that a variant does not analyze the data of another platform.

    Args:
        name: The name of the test suite. The fixtures have this prefix too.
        plain_descriptor_module: A descriptor module without platform-specific data.
    """
    pkg_files(
        name = name + "-common-data",
        srcs = ["platform-specific/data/common.txt"],
    )
    pkg_files(
        name = name + "-linux-data",
        srcs = ["platform-specific/data/linux/linux.txt"],
        prefix = "native",
    )
    _analysis_failure(
        name = name + "-windows-arm-failure",
        tags = ["manual"],
    )
    ij_plugin_module(
        name = name + "-descriptor",
        module_name = "intellij.ijPluginPackagerSmoke.platformSpecific",
        non_classpath_data = [":" + name + "-common-data"] + select_for_target_platform(
            {
                "linux_aarch64": [":" + name + "-linux-data"],
                "linux_x64": [":" + name + "-linux-data"],
            },
            default = [],
        ),
        resource_strip_prefix = "platform-specific/descriptor",
        resources = native.glob(["platform-specific/descriptor/**/*"]),
    )

    # Only a variant without the Windows data can build a plugin with this module.
    ij_plugin_module(
        name = name + "-unanalyzed-descriptor",
        module_name = "intellij.ijPluginPackagerSmoke.platformSpecific",
        non_classpath_data = select_for_target_platform(
            {
                "linux_x64": [":" + name + "-linux-data"],
                "windows_aarch64": [":" + name + "-windows-arm-failure"],
            },
            default = [],
        ),
        resource_strip_prefix = "platform-specific/descriptor",
        resources = native.glob(["platform-specific/descriptor/**/*"]),
        tags = ["manual"],
    )
    descriptor_module = ":" + name + "-descriptor_plugin_module"
    ij_plugin(
        name = name + "-plugin",
        descriptor_module = descriptor_module,
        platform_specific = True,
        visibility = ["//platform/build-scripts/bazel-rules/ij-plugin-packager/tests:__pkg__"],
    )
    ij_plugin(
        name = name + "-unanalyzed-plugin",
        descriptor_module = ":" + name + "-unanalyzed-descriptor_plugin_module",
        platform_specific = True,
        tags = ["manual"],
    )
    ij_plugin(
        name = name + "-plain-plugin",
        descriptor_module = plain_descriptor_module,
        tags = ["manual"],
    )
    ij_plugin(
        name = name + "-missing-attribute-plugin",
        descriptor_module = descriptor_module,
        tags = ["manual"],
    )

    for platform in ["jvm", "linux_x64"]:
        plugin_output_file(
            name = name + "-plugin-" + ("cross_platform" if platform == "jvm" else platform),
            testonly = True,
            basename = "ijPluginPackagerSmoke-platformSpecific",
            platform = platform,
            plugin = ":" + name + "-plugin",
            visibility = ["//platform/build-scripts/bazel-rules/ij-plugin-packager/tests:__pkg__"],
        )

    _cross_platform_variant_test(
        name = name + "-cross-platform-test",
        target_under_test = ":" + name + "-plugin",
        expected_inputs = ["common.txt"],
        unexpected_inputs = ["linux.txt"],
        expected_output_directory = "jvm",
    )
    if IJ_TARGET_HOST_PLATFORM:
        _host_variant_test(
            name = name + "-host-test",
            target_under_test = ":" + name + "-plugin",
            expected_inputs = ["common.txt"] + (["linux.txt"] if IJ_TARGET_HOST_PLATFORM.startswith("linux_") else []),
            unexpected_inputs = [] if IJ_TARGET_HOST_PLATFORM.startswith("linux_") else ["linux.txt"],
            expected_output_directory = "ij_target_" + IJ_TARGET_HOST_PLATFORM,
        )
    _linux_x64_variant_test(
        name = name + "-linux-x64-test",
        target_under_test = ":" + name + "-plugin",
        expected_inputs = ["common.txt", "linux.txt"],
        expected_output_directory = "ij_target_linux_x64",
    )
    _windows_x64_variant_test(
        name = name + "-windows-x64-test",
        target_under_test = ":" + name + "-plugin",
        expected_inputs = ["common.txt"],
        unexpected_inputs = ["linux.txt"],
        expected_output_directory = "ij_target_windows_x64",
    )
    _linux_x64_variant_test(
        name = name + "-unanalyzed-test",
        target_under_test = ":" + name + "-unanalyzed-plugin",
        expected_inputs = ["linux.txt"],
        expected_output_directory = "ij_target_linux_x64",
    )
    _linux_x64_variant_test(
        name = name + "-plain-test",
        target_under_test = ":" + name + "-plain-plugin",
        expected_output_directory = "jvm",
    )
    _missing_attribute_test(
        name = name + "-missing-attribute-test",
        target_under_test = ":" + name + "-missing-attribute-plugin",
    )
    native.test_suite(
        name = name,
        tests = [
            ":" + name + "-cross-platform-test",
        ] + ([":" + name + "-host-test"] if IJ_TARGET_HOST_PLATFORM else []) + [
            ":" + name + "-linux-x64-test",
            ":" + name + "-missing-attribute-test",
            ":" + name + "-plain-test",
            ":" + name + "-unanalyzed-test",
            ":" + name + "-windows-x64-test",
        ],
    )
