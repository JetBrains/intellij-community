"""The archive of the open sources that an installer build publishes."""

load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load("//platform/build-scripts/bazel-rules:dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS")
load(":ide_installer_rules.bzl", "IdeInstallerPlatformInfo")

_ModuleSourcesInfo = provider(
    doc = "The sources of the modules that one target leads to.",
    fields = {
        "compile_libraries": "depset of File: the source jars of the libraries on the compile classpath of a module target.",
        "exported_libraries": "depset of File: the source jars of the libraries that a module or library target exports.",
        "module": "The module name of a module target, else empty.",
        "records": "depset of struct(name, sources, libraries): the modules of a group of `jps_module` records.",
        "sources": "tuple of File: the source files of a module target.",
    },
)

def _dependencies(ctx, attribute):
    value = getattr(ctx.rule.attr, attribute, None)
    return [target for target in value if type(target) == "Target" and _ModuleSourcesInfo in target] if type(value) == "list" else []

def _module_sources_aspect_impl(target, ctx):
    records = [dependency[_ModuleSourcesInfo].records for dependency in _dependencies(ctx, "srcs")]
    module_target = getattr(ctx.rule.attr, "target", None)
    if type(module_target) == "Target" and _ModuleSourcesInfo in module_target:
        info = module_target[_ModuleSourcesInfo]
        record = struct(name = info.module, sources = info.sources, libraries = info.compile_libraries)
        return [_ModuleSourcesInfo(module = "", sources = (), compile_libraries = depset(), exported_libraries = depset(), records = depset([record]))]
    if JavaInfo not in target:
        return [_ModuleSourcesInfo(module = "", sources = (), compile_libraries = depset(), exported_libraries = depset(), records = depset(transitive = records))]

    module = getattr(target[_KtJvmInfo], "module_name", "") if _KtJvmInfo in target else ""
    exported = depset(
        [] if module else target[JavaInfo].source_jars,
        transitive = [dependency[_ModuleSourcesInfo].exported_libraries for dependency in _dependencies(ctx, "exports")],
    )
    return [_ModuleSourcesInfo(
        module = module or "",
        # A generated source file is in no source root of the module.
        sources = tuple([file for attribute in ["srcs", "resources"] for file in getattr(ctx.rule.files, attribute, []) if file.is_source]) if module else (),
        compile_libraries = depset(transitive = [exported] + [
            dependency[_ModuleSourcesInfo].exported_libraries
            for dependency in _dependencies(ctx, "deps")
        ]),
        exported_libraries = exported,
        records = depset(),
    )]

_module_sources_aspect = aspect(
    doc = "Reads the source files and the source jars of the libraries of each module that a group of `jps_module` records names.",
    implementation = _module_sources_aspect_impl,
    attr_aspects = ["srcs", "target", "deps", "exports"],
)

def select_open_modules(community, others, open_source_api_modules):
    """Selects the modules whose sources the archive holds.

    Args:
        community: the records of the community half, each a struct with `name`, `sources` and `libraries`.
        others: the records of the whole project. They can repeat a record of `community`.
        open_source_api_modules: the names of the modules of `others` with open sources.

    Returns:
        The records by module name, and the names of `open_source_api_modules` without a record. A record has `libraries`
        only when a developer of a plugin needs their sources: for a module of a Compose library, and for the API part of
        a platform module.
    """
    all_names = {record.name: True for record in community + others}
    open_names = {name: True for name in open_source_api_modules}
    selected = {}
    for record in community + [record for record in others if record.name in open_names]:
        has_library_sources = record.name.startswith("intellij.libraries.compose.") or (
            record.name.startswith("intellij.platform.") and record.name + ".impl" in all_names
        )
        selected[record.name] = struct(
            name = record.name,
            sources = record.sources,
            libraries = record.libraries if has_library_sources else None,
        )
    return selected, [name for name in open_source_api_modules if name not in all_names]

def _sources_archive_resources(_os, _inputs):
    return {"cpu": 8, "memory": 512}

def _sources_archive_impl(ctx):
    records, missing = select_open_modules(
        community = ctx.attr._community_modules[_ModuleSourcesInfo].records.to_list(),
        others = [record for target in ctx.attr.modules for record in target[_ModuleSourcesInfo].records.to_list()],
        open_source_api_modules = ctx.attr.open_source_api_modules,
    )
    if missing:
        fail("%s: the project has no modules %s" % (ctx.label, missing), attr = "open_source_api_modules")
    imls = {file.basename: file for file in ctx.files._community_model_files + ctx.files.model_files if file.basename.endswith(".iml")}

    modules = ctx.actions.args()
    modules.set_param_file_format("multiline")
    modules.use_param_file("--modules=%s", use_always = True)
    inputs = []
    for name in sorted(records):
        record = records[name]
        if not record.sources and not record.libraries:
            continue
        iml = imls.get(name + ".iml")
        if not iml:
            fail("%s: no model file of the module %s" % (ctx.label, name), attr = "model_files")
        modules.add(name, format = "module=%s")
        modules.add(iml, format = "iml=%s")
        modules.add_all(record.sources, format_each = "source=%s", expand_directories = False)
        inputs.append(depset([iml] + list(record.sources)))
        if record.libraries:
            modules.add_all(record.libraries, format_each = "library=%s")
            inputs.append(record.libraries)

    layouts = [target[IdeInstallerPlatformInfo].content for target in ctx.attr.platforms.values()]
    out = ctx.actions.declare_file(ctx.label.name + ".zip")
    arguments = ctx.actions.args()
    arguments.add_all(layouts, format_each = "--layout=%s")
    arguments.add(DIST_PINNED_BUILD_DATE_IN_SECONDS, format = "--mtime=%s")
    arguments.add(out, format = "--out=%s")
    ctx.actions.run(
        executable = ctx.executable._sources_archive,
        arguments = [arguments, modules],
        inputs = depset(layouts, transitive = inputs),
        outputs = [out],
        # Most changes of the repository change the archive, and only the installer build reads it. A sandbox would link 70,000 files.
        execution_requirements = {"no-cache": "1", "no-remote-exec": "1", "no-sandbox": "1"},
        resource_set = _sources_archive_resources,
        mnemonic = "DistSourcesArchive",
        progress_message = "Writing the sources archive %{label}",
    )
    return [DefaultInfo(files = depset([out]))]

sources_archive = rule(
    doc = """The `.zip` of the open sources of the installers of `platforms`.

It holds the source files of each open module of their layouts. A module is open in the community half, or when
`open_source_api_modules` names it. A file lies below the package prefix of its source root, which the `.iml` file states.
The archive also holds the sources of the libraries that `select_open_modules` keeps. When two files have one name, the first stays.""",
    implementation = _sources_archive_impl,
    attrs = {
        "model_files": attr.label_list(doc = "The groups of the `.iml` files of `modules`.", allow_files = True),
        "modules": attr.label_list(
            doc = "The groups of the `jps_module` records that hold `open_source_api_modules`.",
            aspects = [_module_sources_aspect],
        ),
        "open_source_api_modules": attr.string_list(doc = "The modules of `modules` whose sources the build publishes too."),
        "platforms": attr.string_keyed_label_dict(
            doc = "The `ide_installer_platform` targets of the installers, keyed by platform.",
            mandatory = True,
            providers = [IdeInstallerPlatformInfo],
        ),
        "_community_model_files": attr.label(default = Label("@jps_modules_community//:model_files"), allow_files = True),
        "_community_modules": attr.label(
            default = Label("@jps_modules_community//:production_jars"),
            aspects = [_module_sources_aspect],
        ),
        "_sources_archive": attr.label(
            default = Label("//build/dist-tools/bins/sources-archive:sources-archive_opt"),
            executable = True,
            cfg = "exec",
        ),
    },
)
