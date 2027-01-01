"""The source files of a module target and their places in an archive of sources.

An aspect reads them with `module_sources`, and its rule states them with `add_module_sources` in the file that the
crate `modulesources` of `dist-tools` reads. A source file lies below the directory of its package, which the file
itself states. A resource lies at its path in the module jar. So no reader needs the `.iml` file of the module.
"""

load("@rules_jvm//:jvm.bzl", "ResourceGroupInfo")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")

visibility(["//build"])

def module_name(target):
    """The name of the module that `target` compiles, or an empty text for a target that is no module."""
    return (getattr(target[_KtJvmInfo], "module_name", "") or "") if _KtJvmInfo in target else ""

def _resource_group(files, strip_prefix, add_prefix):
    files = [file for file in files if file.is_source]
    if not files:
        return []
    return [struct(root = strip_prefix.path if strip_prefix else "", prefix = add_prefix.strip("/"), files = tuple(files))]

def module_sources(ctx):
    """Reads the sources of a module target in an aspect.

    Args:
        ctx: the context of an aspect on a module target.

    Returns:
        A struct with `sources`, the Java, Kotlin and form files, and `resources`, the groups of the resource files. A
        group has `root`, the directory that the jar leaves out, `prefix`, the directory in the jar, and `files`. A
        generated file is in neither, because it is in no source root of the module.
    """
    resources = _resource_group(getattr(ctx.rule.files, "resources", []), getattr(ctx.rule.file, "strip_prefix", None), "")
    for group in getattr(ctx.rule.attr, "resource_jars", []):
        if ResourceGroupInfo in group:
            info = group[ResourceGroupInfo]
            resources += _resource_group(info.files, info.strip_prefix, info.add_prefix)
    return struct(
        sources = tuple([file for file in getattr(ctx.rule.files, "srcs", []) if file.is_source]),
        resources = tuple(resources),
    )

def add_module_sources(args, sources):
    """Adds the lines of `sources`, a result of `module_sources`, and returns the files that the lines name."""
    args.add_all(sources.sources, format_each = "source=%s", expand_directories = False)
    files = list(sources.sources)
    for group in sources.resources:
        args.add("resources=%s:%s" % (group.root, group.prefix))
        args.add_all(group.files, format_each = "resource=%s", expand_directories = False)
        files.extend(group.files)
    return files
