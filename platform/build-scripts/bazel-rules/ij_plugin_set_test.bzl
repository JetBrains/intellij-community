"""Analysis tests of `ij_plugin_set` and `ij_plugin_set_for_platforms`."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load("//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl", "IJ_TARGET_PLATFORMS", "ij_target_platform", "select_for_target_platform")
load(":ij_plugin.bzl", "ij_plugin")
load(":ij_plugin_set.bzl", "IjPluginSetInfo", "ij_plugin_set", "ij_plugin_set_for_platforms")

_EMPTY_JAR = "PK\005\006" + ("\000" * 18)

def _fixture_module_impl(ctx):
    jar = ctx.outputs.jar
    ctx.actions.write(jar, _EMPTY_JAR)
    return [
        DefaultInfo(files = depset([jar])),
        JavaInfo(output_jar = jar, compile_jar = jar),
        _KtJvmInfo(all_output_jars = [jar], module_name = ctx.attr.module_name),
    ]

# A module with the providers of a `jvm_library`, and no compilation.
_fixture_module = rule(
    implementation = _fixture_module_impl,
    attrs = {"module_name": attr.string(mandatory = True)},
    outputs = {"jar": "%{name}.jar"},
)

def _package_relative(path, package):
    if not path.startswith(package + "/"):
        fail("%s is not in the package %s" % (path, package))
    return path[len(package) + 1:]

def _short_path_in_package(file, package):
    path = file.short_path
    if path.startswith("../"):
        path = path.split("/", 2)[2]
    return _package_relative(path, package)

def _written_plugins(env, basename, package):
    """The `plugins` of the JSON file `basename`, with each `distDirectory` relative to `package`."""
    for action in analysistest.target_actions(env):
        if action.mnemonic != "FileWrite" or [file.basename for file in action.outputs.to_list()] != [basename]:
            continue
        asserts.equals(env, [], action.inputs.to_list(), "the action that writes %s must have no inputs" % basename)
        plugins = []
        for plugin in json.decode(action.content)["plugins"]:
            plugin = dict(plugin)
            if "distDirectory" in plugin:
                plugin["distDirectory"] = _package_relative(plugin["distDirectory"].partition("/")[2], package)
            plugins.append(plugin)
        return plugins
    fail("No action writes %s" % basename)

def _outputs_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    name = target.label.name
    package = target.label.package
    asserts.equals(env, [name + ".json"], [file.basename for file in target[DefaultInfo].files.to_list()])
    asserts.equals(env, json.decode(ctx.attr.expected), _written_plugins(env, name + ".json", package))
    asserts.equals(env, json.decode(ctx.attr.expected_distributions), _written_plugins(env, name + "_distributions.json", package))
    output_groups = target[OutputGroupInfo]
    asserts.equals(
        env,
        sorted([name + "_distributions.json"] + ctx.attr.expected_distribution_files),
        sorted([_short_path_in_package(file, package) for file in output_groups.plugin_distributions.to_list()]),
    )
    asserts.equals(env, [name + "_distributions.json"], [file.basename for file in output_groups.plugin_distributions_json.to_list()])
    return analysistest.end(env)

_OUTPUTS_TEST_ATTRS = {
    "expected": attr.string(doc = "The JSON of the `plugins` of `<name>.json`."),
    "expected_distributions": attr.string(doc = "The JSON of the `plugins` of `<name>_distributions.json`."),
    "expected_distribution_files": attr.string_list(doc = "The files of `plugin_distributions`, except the JSON file, relative to the package."),
}

_linux_x64_outputs_test = analysistest.make(
    _outputs_test_impl,
    attrs = _OUTPUTS_TEST_ATTRS,
    config_settings = {"//command_line_option:platforms": [str(ij_target_platform("linux_x64"))]},
)

_outputs_test = analysistest.make(_outputs_test_impl, attrs = _OUTPUTS_TEST_ATTRS)

def _entries_test_impl(ctx):
    env = analysistest.begin(ctx)
    entries = analysistest.target_under_test(env)[IjPluginSetInfo].entries
    asserts.equals(env, ctx.attr.expected_modules, [entry.plugin_descriptor_module for entry in entries])
    return analysistest.end(env)

_entries_test = analysistest.make(_entries_test_impl, attrs = {"expected_modules": attr.string_list()})

def _conflict_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, "give the plugin 'test.a'")
    return analysistest.end(env)

_conflict_test = analysistest.make(_conflict_test_impl, expect_failure = True)

def _dist_files(dist_directory, plugin_directory):
    return [dist_directory + "/" + basename for basename in [plugin_directory, "packed-modules.yaml", "file-attributes.txt"]]

def ij_plugin_set_test_suite(name):
    """Declares the fixtures and the tests of `ij_plugin_set` and `ij_plugin_set_for_platforms`.

    Args:
        name: The name of the test suite.
    """
    for module in ["a", "b", "c", "native"]:
        _fixture_module(name = "module_" + module, module_name = "test." + module, tags = ["manual"])
    ij_plugin(name = "plugin_a", descriptor_module = ":module_a", tags = ["manual"])
    ij_plugin(name = "plugin_c", descriptor_module = ":module_c", tags = ["manual"])
    ij_plugin(name = "plugin_native", descriptor_module = ":module_native", platform_specific = True, tags = ["manual"])

    ij_plugin_set(
        name = "inner",
        plugins = [":plugin_a", ":module_b"] + select_for_target_platform({"linux_x64": [":plugin_c"]}, default = []),
        tags = ["manual"],
    )
    ij_plugin_set(name = "outer", plugin_sets = [":inner"], plugins = [":plugin_native"], tags = ["manual"])
    ij_plugin_set_for_platforms(name = "outer_platforms", set = ":outer", tags = ["manual"])
    ij_plugin_set_for_platforms(name = "outer_linux_x64", set = ":outer", platforms = ["linux_x64"], tags = ["manual"])

    ij_plugin_set(name = "only_a", plugins = [":plugin_a"], tags = ["manual"])
    ij_plugin_set(name = "b_and_a", plugins = [":module_b", ":plugin_a"], tags = ["manual"])
    ij_plugin_set(name = "repeated", plugin_sets = [":b_and_a", ":only_a"], plugins = [":plugin_a"], tags = ["manual"])
    ij_plugin_set(name = "conflict", plugins = [":plugin_a", ":module_a"], tags = ["manual"])

    _linux_x64_outputs_test(
        name = name + "_one_platform",
        target_under_test = ":outer",
        expected = json.encode([
            {"pluginDescriptorModule": "test.a"},
            {"pluginDescriptorModule": "test.b"},
            {"pluginDescriptorModule": "test.c"},
            {"pluginDescriptorModule": "test.native", "platform": "linux_x64"},
        ]),
        expected_distributions = json.encode([
            {"pluginDescriptorModule": "test.a", "distDirectory": "plugin_a_dist"},
            {"pluginDescriptorModule": "test.b"},
            {"pluginDescriptorModule": "test.c", "distDirectory": "plugin_c_dist"},
            {"pluginDescriptorModule": "test.native", "platform": "linux_x64", "distDirectory": "plugin_native_dist"},
        ]),
        expected_distribution_files = (
            _dist_files("plugin_a_dist", "test-a") +
            _dist_files("plugin_c_dist", "test-c") +
            _dist_files("plugin_native_dist", "test-native")
        ),
    )

    native_dist_directories = {"jvm": "plugin_native_dist"}
    native_dist_directories.update({platform: "outer_platforms_%s/test.native" % platform for platform in IJ_TARGET_PLATFORMS})
    _outputs_test(
        name = name + "_all_platforms",
        target_under_test = ":outer_platforms",
        expected = json.encode(
            [{"pluginDescriptorModule": "test.a"}, {"pluginDescriptorModule": "test.b"}] +
            [{"pluginDescriptorModule": "test.native", "platform": platform} for platform in native_dist_directories] +
            [{"pluginDescriptorModule": "test.c", "platform": "linux_x64"}],
        ),
        expected_distributions = json.encode(
            [{"pluginDescriptorModule": "test.a", "distDirectory": "plugin_a_dist"}, {"pluginDescriptorModule": "test.b"}] +
            [
                {"pluginDescriptorModule": "test.native", "platform": platform, "distDirectory": directory}
                for platform, directory in native_dist_directories.items()
            ] +
            [{"pluginDescriptorModule": "test.c", "platform": "linux_x64", "distDirectory": "plugin_c_dist"}],
        ),
        expected_distribution_files = (
            _dist_files("plugin_a_dist", "test-a") +
            _dist_files("plugin_c_dist", "test-c") +
            [file for directory in native_dist_directories.values() for file in _dist_files(directory, "test-native")]
        ),
    )

    _outputs_test(
        name = name + "_some_platforms",
        target_under_test = ":outer_linux_x64",
        expected = json.encode([
            {"pluginDescriptorModule": "test.a"},
            {"pluginDescriptorModule": "test.b"},
            {"pluginDescriptorModule": "test.native", "platform": "jvm"},
            {"pluginDescriptorModule": "test.native", "platform": "linux_x64"},
            {"pluginDescriptorModule": "test.c", "platform": "linux_x64"},
        ]),
        expected_distributions = json.encode([
            {"pluginDescriptorModule": "test.a", "distDirectory": "plugin_a_dist"},
            {"pluginDescriptorModule": "test.b"},
            {"pluginDescriptorModule": "test.native", "platform": "jvm", "distDirectory": "plugin_native_dist"},
            {"pluginDescriptorModule": "test.native", "platform": "linux_x64", "distDirectory": "outer_linux_x64_linux_x64/test.native"},
            {"pluginDescriptorModule": "test.c", "platform": "linux_x64", "distDirectory": "plugin_c_dist"},
        ]),
        expected_distribution_files = (
            _dist_files("plugin_a_dist", "test-a") +
            _dist_files("plugin_c_dist", "test-c") +
            _dist_files("plugin_native_dist", "test-native") +
            _dist_files("outer_linux_x64_linux_x64/test.native", "test-native")
        ),
    )

    _entries_test(name = name + "_repeated", target_under_test = ":repeated", expected_modules = ["test.b", "test.a"])
    _conflict_test(name = name + "_conflict", target_under_test = ":conflict")

    native.test_suite(
        name = name,
        tests = [
            name + "_one_platform",
            name + "_all_platforms",
            name + "_some_platforms",
            name + "_repeated",
            name + "_conflict",
        ],
    )
