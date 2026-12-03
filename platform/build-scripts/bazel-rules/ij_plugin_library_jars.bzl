"""The JARs of a library target, for `ij_plugin_module` and `ij_plugin_library_entries`."""

load("@rules_java//java:defs.bzl", "JavaInfo")

def library_jars(dep):
    """Returns the JARs of a library target."""
    java_info = dep[JavaInfo]
    if hasattr(java_info, "output_jar"):  # from jvm_import rule
        return [java_info.output_jar]
    if hasattr(java_info, "transitive_runtime_jars"):  # from jvm_library rule for multi-JAR library
        return java_info.transitive_runtime_jars.to_list()
    fail(
        "JavaInfo has neither output_jar not transitive_runtime_jars fields; available fields: %s" %
        ", ".join(dir(java_info)),
    )

def select_library_jar(jar_name, jars, label, attr):
    """Returns the JAR of `label` whose file name, with or without the version, is `jar_name`.

    Args:
        jar_name: The file name of the JAR, for example `asm-tree-9.10.1.jar` or `asm-tree.jar`.
        jars: The JARs of `label`.
        label: The library target.
        attr: The attribute that the failure names.

    Returns:
        The JAR.
    """
    matching = [jar for jar in jars if jar_name in (jar.basename, remove_version(jar.basename))]
    if len(matching) != 1:
        fail(
            "%s of %s specifies the JAR '%s', which matches %s JARs of the label: %s" %
            (attr, label, jar_name, len(matching), ", ".join([jar.basename for jar in jars])),
            attr = attr,
        )
    return matching[0]

def remove_version(file_name):
    """Removes the version from a JAR file name, for example `asm-tree-9.10.1.jar` gives `asm-tree.jar`.

    The rule is the same as in `removeVersionFromJar` in `IjPluginPackager.kt`.
    """
    if not file_name.endswith(".jar"):
        return file_name
    parts = file_name[:-len(".jar")].rsplit("-", 1)
    if len(parts) == 2 and all([part.isdigit() for part in parts[1].split(".")]):
        return parts[0] + ".jar"
    return file_name
