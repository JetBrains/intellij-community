"""The Java binary that builds installers from the Bazel distribution exports. Each half has its own macro over it."""

load("@intellij_add_opens//:intellij_add_opens.bzl", "INTELLIJ_ADD_OPENS")
load("@rules_java//java:defs.bzl", "java_binary")

BAZEL_DIST_INSTALLER_TARGET_ATTRS = {
    "add_opens": attr.string_list(doc = "Additional Java packages to open."),
    "data": attr.label_list(doc = "Additional runtime data."),
    "inputs": attr.label(
        configurable = False,
        doc = "The `ide_installer_inputs` target of the product.",
        mandatory = True,
    ),
    "jvm_flags": attr.string_list(doc = "Additional JVM flags."),
}

def _or_empty(value):
    return [] if value == None else value

def declare_bazel_dist_installer_target(name, inputs, targets_json, half_data, **kwargs):
    """Declares the Java binary of an installer target.

    Args:
        name: the name of the binary.
        inputs: the `ide_installer_inputs` target of the product.
        targets_json: the label of the targets JSON of the half.
        half_data: the runtime data that each installer target of the half needs, before `data`.
        **kwargs: the other attributes of `BAZEL_DIST_INSTALLER_TARGET_ATTRS` and of `java_binary`.
    """
    args = {key: value for key, value in kwargs.items() if value != None}
    args["add_opens"] = INTELLIJ_ADD_OPENS + _or_empty(kwargs.get("add_opens"))
    args["data"] = [inputs, targets_json] + half_data + _or_empty(kwargs.get("data"))
    args["jvm_flags"] = [
        "-Xmx512m",
        "-Dintellij.build.bazel.targets.json.file=$(rlocationpath %s)" % targets_json,
        "-Dintellij.build.bazel.dist.inputs=$(rlocationpath %s)" % inputs,
    ] + _or_empty(kwargs.get("jvm_flags"))
    java_binary(name = name, **args)
