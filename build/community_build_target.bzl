"""Macros for IntelliJ community build targets."""

load("@intellij_add_opens//:intellij_add_opens.bzl", "INTELLIJ_ADD_OPENS")
load("@rules_java//java:defs.bzl", "java_binary")
load("@rules_java//java/bazel/rules:bazel_java_binary.bzl", java_binary_rule = "java_binary")
load("//build:bazel_dist_installer_target.bzl", "BAZEL_DIST_INSTALLER_TARGET_ATTRS", "declare_bazel_dist_installer_target")
load("//build:bazel_targets_json.bzl", "BAZEL_TARGETS_JSON_COMMUNITY")

def _or_empty(value):
    return [] if value == None else value

def _plugin_set_data(name, plugin_set):
    """Declares the filegroups of the output groups of `plugin_set`, and gives the data and the JVM flags for them."""
    if plugin_set == None:
        return struct(data = [], jvm_flags = [])
    native.filegroup(name = name + "_plugin_distributions", srcs = [plugin_set], output_group = "plugin_distributions")
    native.filegroup(name = name + "_plugin_set_json", srcs = [plugin_set], output_group = "plugin_distributions_json")
    return struct(
        data = [":%s_plugin_distributions" % name, ":%s_plugin_set_json" % name],
        jvm_flags = ["-Dintellij.build.plugin.set.json.file=$(rlocationpath :%s_plugin_set_json)" % name],
    )

def _community_build_target_impl(name, plugin_set, **kwargs):
    args = {key: value for key, value in kwargs.items() if value != None}
    args["add_opens"] = INTELLIJ_ADD_OPENS + _or_empty(kwargs.get("add_opens"))
    plugin_set_data = _plugin_set_data(name, plugin_set)
    args["data"] = ["@community//build:all_community_targets", BAZEL_TARGETS_JSON_COMMUNITY] + plugin_set_data.data + _or_empty(kwargs.get("data"))
    args["jvm_flags"] = [
        "-Xmx512m",
        "-Dintellij.build.bazel.targets.json.file=$(rlocationpath %s)" % BAZEL_TARGETS_JSON_COMMUNITY,
    ] + plugin_set_data.jvm_flags + _or_empty(kwargs.get("jvm_flags"))
    java_binary(name = name, **args)

# Keep in sync with `ultimate_build_target` in `build/ultimate_build_target.bzl` of the ultimate repository.
# The two macros differ only in the targets data.
community_build_target = macro(
    doc = "A Java binary with the shared community build target defaults.",
    implementation = _community_build_target_impl,
    inherit_attrs = java_binary_rule,
    attrs = {
        "add_opens": attr.string_list(doc = "Additional Java packages to open."),
        "data": attr.label_list(doc = "Additional runtime data."),
        "jvm_flags": attr.string_list(doc = "Additional JVM flags."),
        "plugin_set": attr.label(
            configurable = False,
            doc = """An `ij_plugin_set` or `ij_plugin_set_for_platforms` target.
            The binary gets its distributions and their JSON file in `data`, and the `intellij.build.plugin.set.json.file` property
            gives the rlocation path of the JSON file. Without this attribute, Bazel builds no plugin distribution for the binary.""",
        ),
    },
)

def _community_bazel_dist_installer_target_impl(name, inputs, **kwargs):
    # The build scripts still compile the modules of the Maven artifacts, of the sources archive and of standalone JPS.
    declare_bazel_dist_installer_target(
        name = name,
        half_data = ["@community//build:all_community_targets"],
        inputs = inputs,
        targets_json = BAZEL_TARGETS_JSON_COMMUNITY,
        **kwargs
    )

# The twin of `bazel_dist_installer_target` in `build/ultimate_build_target.bzl` of the ultimate repository.
community_bazel_dist_installer_target = macro(
    doc = """A Java binary that builds installers from Bazel distribution exports.

    The target gets the export of `inputs` in its data, and `intellij.build.bazel.dist.inputs` names the manifest of it.
    """,
    implementation = _community_bazel_dist_installer_target_impl,
    inherit_attrs = java_binary_rule,
    attrs = BAZEL_DIST_INSTALLER_TARGET_ATTRS,
)
