"""Tests for attributes in non-classpath data mappings, for archive data and for library entries."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("@rules_pkg//pkg:mappings.bzl", "pkg_attributes", "pkg_filegroup", "pkg_files")
load("//platform/build-scripts/bazel-rules:ij_plugin_module.bzl", "PluginModuleInfo", "ij_plugin_module")
load("//platform/build-scripts/bazel-rules:ij_plugin_non_classpath_data.bzl", "ij_plugin_archive_data", "ij_plugin_library_entries")

def _attribute_test_impl(ctx):
    env = analysistest.begin(ctx)
    if ctx.attr.expected_failure:
        asserts.expect_failure(env, ctx.attr.expected_failure)
    else:
        asserts.true(env, PluginModuleInfo in analysistest.target_under_test(env))
    return analysistest.end(env)

_attribute_test = analysistest.make(
    _attribute_test_impl,
    expect_failure = True,
    attrs = {"expected_failure": attr.string()},
)

def _mode_test_impl(ctx):
    env = analysistest.begin(ctx)
    data = analysistest.target_under_test(env)[PluginModuleInfo].non_classpath_data
    asserts.equals(env, [ctx.attr.expected_mode], [entry.mode for entry in data])
    return analysistest.end(env)

_mode_test = analysistest.make(
    _mode_test_impl,
    attrs = {"expected_mode": attr.string(mandatory = True)},
)

def _archive_test_impl(ctx):
    env = analysistest.begin(ctx)
    data = analysistest.target_under_test(env)[PluginModuleInfo].non_classpath_data
    asserts.equals(
        env,
        [("descriptor-data-tar.tar.gz", ctx.attr.expected_relative_path, 3)],
        [(entry.archive.basename, entry.relative_path, entry.strip_components) for entry in data],
    )
    return analysistest.end(env)

_archive_test = analysistest.make(
    _archive_test_impl,
    attrs = {"expected_relative_path": attr.string(mandatory = True)},
)

def _archive_data_tests(name):
    """Checks the struct of an archive and rejects a bad destination."""
    tests = []
    cases = [
        ("archive-nested", "data/archive", "", "data/archive"),
        ("archive-root", "", "", "."),
        ("archive-absolute", "/data", "unsupported destination", ""),
        ("archive-trailing-slash", "data/", "unsupported destination", ""),
        ("archive-colon", "da:ta", "unsupported destination", ""),
    ]
    for case_name, destination, expected_failure, expected_relative_path in cases:
        prefix = name + "-" + case_name
        ij_plugin_archive_data(
            name = prefix + "-data",
            archive = ":descriptor-data-tar",
            destination = destination,
            strip_components = 3,
            tags = ["manual"],
        )
        ij_plugin_module(
            name = prefix + "-module",
            module_name = "intellij.test",
            non_classpath_data = [":" + prefix + "-data"],
            tags = ["manual"],
        )
        test_name = prefix + "-test"
        if expected_failure:
            _attribute_test(
                name = test_name,
                expected_failure = expected_failure,
                target_under_test = ":" + prefix + "-data",
            )
        else:
            _archive_test(
                name = test_name,
                expected_relative_path = expected_relative_path,
                target_under_test = ":" + prefix + "-module_plugin_module",
            )
        tests.append(":" + test_name)
    return tests

_LIBRARY = "@lib//:libraries-assertj-core-assert_j"

_LIBRARY_JAR = "assertj-core-4.0.0-M1.jar"

_LIBRARY_ENTRY = "META-INF/maven/org.assertj/assertj-core/pom.properties"

_LIBRARY_DIRECTORY = "META-INF/maven/org.assertj/assertj-core/"

def _library_entries_test_impl(ctx):
    env = analysistest.begin(ctx)
    data = analysistest.target_under_test(env)[PluginModuleInfo].non_classpath_data
    asserts.equals(
        env,
        [(ctx.attr.expected_basename, ctx.attr.expected_relative_path, "0644", ctx.attr.expected_directory)],
        [(entry.file.basename, entry.relative_path, entry.mode, entry.file.is_directory) for entry in data],
    )
    return analysistest.end(env)

_library_entries_test = analysistest.make(
    _library_entries_test_impl,
    attrs = {
        "expected_basename": attr.string(mandatory = True),
        "expected_relative_path": attr.string(mandatory = True),
        "expected_directory": attr.bool(mandatory = True),
    },
)

def _library_entries_tests(name):
    """Checks the struct of a file entry and of a directory entry, and rejects a bad mapping and an unknown JAR."""
    tests = []
    valid_cases = [
        ("valid", _LIBRARY_ENTRY, "maven/pom.properties", "pom.properties", False),
        ("valid-directory", _LIBRARY_DIRECTORY, "maven/assertj-core", "assertj-core", True),
    ]
    for case_name, entry, destination, expected_basename, expected_directory in valid_cases:
        prefix = name + "-library-entries-" + case_name
        ij_plugin_library_entries(
            name = prefix + "-data",
            entries = {entry: destination},
            jar_name = _LIBRARY_JAR,
            library = _LIBRARY,
            tags = ["manual"],
        )
        ij_plugin_module(
            name = prefix + "-module",
            module_name = "intellij.test",
            non_classpath_data = [":" + prefix + "-data"],
            tags = ["manual"],
        )
        _library_entries_test(
            name = prefix + "-test",
            expected_basename = expected_basename,
            expected_directory = expected_directory,
            expected_relative_path = destination,
            target_under_test = ":" + prefix + "-module_plugin_module",
        )
        tests.append(":" + prefix + "-test")

    unsupported_mapping = "unsupported mapping"
    cases = [
        ("empty", _LIBRARY_JAR, {}, "entries must not be empty"),
        ("root-directory-entry", _LIBRARY_JAR, {"/": "META-INF"}, unsupported_mapping),
        ("directory-trailing-slash-destination", _LIBRARY_JAR, {_LIBRARY_DIRECTORY: "maven/assertj-core/"}, unsupported_mapping),
        ("directory-other-name", _LIBRARY_JAR, {_LIBRARY_DIRECTORY: "maven/other"}, "must have the same name"),
        ("absolute-destination", _LIBRARY_JAR, {"a/b.txt": "/b.txt"}, unsupported_mapping),
        ("trailing-slash-destination", _LIBRARY_JAR, {"a/b.txt": "c/"}, unsupported_mapping),
        ("parent-destination", _LIBRARY_JAR, {"a/b.txt": "../b.txt"}, unsupported_mapping),
        ("other-file-name", _LIBRARY_JAR, {"a/b.txt": "c/d.txt"}, "must have the same name"),
        ("unknown-jar", "unknown.jar", {_LIBRARY_ENTRY: "pom.properties"}, "matches 0 JARs of the label"),
    ]
    for case_name, jar_name, entries, expected_failure in cases:
        prefix = name + "-library-entries-" + case_name
        ij_plugin_library_entries(
            name = prefix + "-data",
            entries = entries,
            jar_name = jar_name,
            library = _LIBRARY,
            tags = ["manual"],
        )
        _attribute_test(
            name = prefix + "-test",
            expected_failure = expected_failure,
            target_under_test = ":" + prefix + "-data",
        )
        tests.append(":" + prefix + "-test")
    return tests

def non_classpath_data_attribute_tests(name):
    """Checks the modes and rejects other attributes and bad modes in direct mappings and nested groups."""
    tests = []
    unsupported_mode = "specifies unsupported mode"
    cases = [
        ("default", {}, "", "0644"),
        ("explicit-default", {"mode": "0644"}, "", "0644"),
        ("mode", {"mode": "0755"}, "", "0755"),
        ("short-mode", {"mode": "600"}, "", "0600"),
        ("setuid-mode", {"mode": "4755"}, unsupported_mode, ""),
        ("non-octal-mode", {"mode": "0999"}, unsupported_mode, ""),
        ("symbolic-mode", {"mode": "rwx"}, unsupported_mode, ""),
        ("user", {"user": "root"}, "specifies unsupported attribute 'user'", ""),
        ("group", {"group": "root"}, "specifies unsupported attribute 'group'", ""),
        ("uid", {"uid": 0}, "specifies unsupported attribute 'uid'", ""),
        ("gid", {"gid": 0}, "specifies unsupported attribute 'gid'", ""),
        ("custom", {"custom": "value"}, "specifies unsupported attribute 'custom'", ""),
    ]
    for case_name, attributes, expected_failure, expected_mode in cases:
        for grouped in [False, True]:
            prefix = name + "-" + case_name + ("-group" if grouped else "-files")
            pkg_files(
                name = prefix + "-data",
                srcs = ["descriptor/data/first.txt"],
                attributes = pkg_attributes(**attributes),
                tags = ["manual"],
            )
            data_target = prefix + "-data"
            if grouped:
                for suffix in ["-inner-group", "-outer-group"]:
                    group_name = prefix + suffix
                    pkg_filegroup(
                        name = group_name,
                        srcs = [":" + data_target],
                        tags = ["manual"],
                    )
                    data_target = group_name
            ij_plugin_module(
                name = prefix + "-module",
                module_name = "intellij.test",
                non_classpath_data = [":" + data_target],
                tags = ["manual"],
            )
            test_name = prefix + "-test"
            _attribute_test(
                name = test_name,
                expected_failure = expected_failure,
                target_under_test = ":" + prefix + "-module_plugin_module",
            )
            tests.append(":" + test_name)
            if expected_mode:
                mode_test_name = prefix + "-mode-test"
                _mode_test(
                    name = mode_test_name,
                    expected_mode = expected_mode,
                    target_under_test = ":" + prefix + "-module_plugin_module",
                )
                tests.append(":" + mode_test_name)
    tests.extend(_archive_data_tests(name))
    tests.extend(_library_entries_tests(name))
    native.test_suite(
        name = name,
        tests = tests,
    )
