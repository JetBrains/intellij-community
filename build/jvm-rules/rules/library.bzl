load("@rules_java//java:defs.bzl", _JavaInfo = "JavaInfo")
load("@rules_kotlin//kotlin:jvm.bzl", _kt_jvm_library = "kt_jvm_library")
load("@rules_kotlin//kotlin/internal:defs.bzl", "KtPluginConfiguration", _KtCompilerPluginInfo = "KtCompilerPluginInfo", _KtJvmInfo = "KtJvmInfo")
load("//:rules/common-attrs.bzl", "USE_RULES_KOTLIN_BACKEND", "add_dicts", "common_attr", "common_outputs", "common_toolchains")
load("//:rules/impl/compile.bzl", "kt_jvm_produce_jar_actions")
load("//:rules/impl/transitions.bzl", "jvm_platform_transition")
load("//:rules/resource.bzl", "ResourceGroupInfo")

visibility("public")

def _jvm_library(ctx):
    if ctx.attr.neverlink and ctx.attr.runtime_deps:
        fail("runtime_deps and neverlink is nonsensical.", attr = "runtime_deps")

    providers = kt_jvm_produce_jar_actions(ctx, False)
    files = [ctx.outputs.jar]
    kotlin_cri_storage_file = providers.kt.outputs.kotlin_cri_storage_file
    if kotlin_cri_storage_file:
        files.append(kotlin_cri_storage_file)

    return [
        providers.java,
        providers.kt,
        DefaultInfo(
            files = depset(files),
            runfiles = ctx.runfiles(
                # explicitly include data files, otherwise they appear to be missing
                files = ctx.files.data,
                transitive_files = depset(order = "default"),
                # continue to use collect_default until proper transitive data collecting is implemented.
                collect_default = True,
            ),
        ),
    ]

_jvm_library_jps = rule(
    doc = """JPS-based implementation: compiles and links Kotlin and Java sources into a .jar file.""",
    attrs = add_dicts(common_attr, {
        "srcs": attr.label_list(
            doc = """The list of source files that are processed to create the target, this can contain both Java and Kotlin
                     files. Java analysis occurs first so Kotlin classes may depend on Java classes in the same compilation unit.""",
            default = [],
            allow_files = [".kt", ".java", ".srcjar", ".form"],
            mandatory = True,
        ),
        "resources": attr.label_list(
            doc = """The list of resource files.""",
            default = [],
            allow_files = True,
        ),
        "strip_prefix": attr.label(
            doc = """The path prefix to remove from Java resources""",
            allow_single_file = True,
        ),
        "resource_strip_prefix": attr.string(
            doc = """\
                Equivalent of `strip_prefix`, but includes the package path as a prefix.
                Its name and value follow the standard Bazel convention and are properly recognized by the Bazel plugin.
                It's only added to satisfy the plugin. Monorepo rules use `strip_prefix` value instead.
                """,
            default = "",
        ),
        "resource_jars": attr.label_list(
            doc = """The remaining resource groups passed as resource jars.""",
            default = [],
            providers = [ResourceGroupInfo],
        ),
        "exported_compiler_plugins": attr.label_list(
            doc = """\
    Exported compiler plugins.

    Compiler plugins listed here will be treated as if they were added in the plugins attribute
    of any targets that directly depend on this target. Unlike `java_plugin`s exported_plugins,
    this is not transitive. The plugins resolve in the execution configuration, like `plugins`, so a
    plugin that also reaches a dependent through its own `kt_plugin_cfg` is one configured target.""",
            default = [],
            cfg = "exec",
            providers = [[_KtCompilerPluginInfo]],
        ),
        "exports": attr.label_list(
            doc = """\
            Exported libraries.

            Deps listed here will be made available to other rules, as if the parents explicitly depended on
            these deps. This is not true for regular (non-exported) deps.""",
            default = [],
            providers = [_JavaInfo],
        ),
        "neverlink": attr.bool(
            doc = """If true only use this library for compilation and not at runtime.""",
            default = False,
        ),
        "_empty_jar": attr.label(
            doc = """Empty jar for exporting JavaInfos.""",
            allow_single_file = True,
            cfg = "target",
            default = Label("@rules_kotlin//third_party:empty.jar"),
        ),
    }),
    outputs = common_outputs,
    toolchains = common_toolchains,
    fragments = ["java"],  # required fragments of the target configuration
    host_fragments = ["java"],  # required fragments of the host configuration
    implementation = _jvm_library,
    provides = [_JavaInfo, _KtJvmInfo],
    cfg = jvm_platform_transition,
)

def _prefix_path(prefix):
    if prefix == None:
        return ""
    path = prefix if type(prefix) == "string" else prefix.path
    return path.strip("/")

def _tree_resource_entry(file):
    return "%s:%s" % (file.path, file.tree_relative_path)

def _pack_resource_jar(ctx, jar, groups, source_jars):
    """Registers the action that packs the files of `groups` by path, and the `source_jars` whole, into `jar`."""
    entries = []
    trees = []
    inputs = list(source_jars)
    for group in groups:
        strip_prefix = _prefix_path(group.strip_prefix)
        add_prefix = group.add_prefix.strip("/")
        for file in group.files:
            inputs.append(file)
            if file.is_directory:
                if strip_prefix != file.path or add_prefix:
                    fail("%s: a resource directory must be its own strip prefix and have no add prefix" % file.path)
                trees.append(file)
                continue
            path = file.path
            if strip_prefix:
                if not path.startswith(strip_prefix + "/"):
                    # The module jar also skips a file outside the strip prefix.
                    continue
                path = path[len(strip_prefix) + 1:]
            if add_prefix:
                path = add_prefix + "/" + path
            entries.append("%s:%s" % (file.path, path))

    args = ctx.actions.args()
    args.use_param_file("@%s")

    # A resource file name can hold a space, so the param file quotes each argument.
    args.set_param_file_format("shell")
    args.add("--output", jar)
    args.add("--normalize")
    args.add("--exclude_build_data")
    args.add("--compression")
    if source_jars:
        args.add_all("--sources", source_jars)
    if entries or trees:
        args.add("--resources")
        args.add_all(entries)
        args.add_all(trees, map_each = _tree_resource_entry)
    ctx.actions.run(
        executable = ctx.executable._singlejar,
        arguments = [args],
        inputs = inputs,
        outputs = [jar],
        mnemonic = "JvmResourceJar",
        progress_message = "Packing the resources of %{label}",
    )

def _jvm_resource_jar_impl(ctx):
    groups = []
    source_jars = []
    if ctx.files.resources:
        groups.append(struct(files = ctx.files.resources, strip_prefix = ctx.file.strip_prefix, add_prefix = ""))
    for target in ctx.attr.resource_jars:
        if ResourceGroupInfo in target:
            groups.append(target[ResourceGroupInfo])
        else:
            source_jars.extend(target[_JavaInfo].runtime_output_jars)

    jar = ctx.actions.declare_file(ctx.label.name + ".jar")
    _pack_resource_jar(ctx, jar, groups, source_jars)
    return [DefaultInfo(files = depset([jar]))]

_jvm_resource_jar = rule(
    doc = """Packs the resources of a `jvm_library` into a jar without classes. The entry names are the same as in the module jar.""",
    implementation = _jvm_resource_jar_impl,
    attrs = {
        "resources": attr.label_list(
            doc = "The resource files of the module jar.",
            allow_files = True,
        ),
        "strip_prefix": attr.label(
            doc = "The directory that the entry names of `resources` are relative to.",
            allow_single_file = True,
        ),
        "resource_jars": attr.label_list(
            doc = "The other resource groups. The rule repacks a `ResourceGroupInfo` group by path. It merges a plain `JavaInfo` resource jar whole.",
            providers = [[ResourceGroupInfo], [_JavaInfo]],
        ),
        "_singlejar": attr.label(
            default = Label("@rules_java//toolchains:singlejar"),
            cfg = "exec",
            allow_single_file = True,
            executable = True,
        ),
    },
    cfg = jvm_platform_transition,
)

def _jvm_resource_group_jar_impl(ctx):
    target = ctx.attr.resource_jar
    group = target[ResourceGroupInfo]
    files = target[DefaultInfo].files.to_list()
    gives_jars = len(files) > 0 and all([file.extension == "jar" for file in files])
    if not gives_jars:
        jar = ctx.actions.declare_file(ctx.label.name + ".jar")
        _pack_resource_jar(ctx, jar, [group], [])
        files = [jar]
    return [DefaultInfo(files = depset(files)), group]

_jvm_resource_group_jar = rule(
    doc = """Gives one resource group of a `jvm_library` as jars. The rules_kotlin backend merges the `resource_jars` as jar files.
    The target returns the `ResourceGroupInfo` of the group too, so a reader of the module finds the group on both backends.""",
    implementation = _jvm_resource_group_jar_impl,
    attrs = {
        "resource_jar": attr.label(
            doc = """The resource group, one target of `resource_jars`. The rule packs the group by path when its default outputs are
            not jars.""",
            mandatory = True,
            providers = [ResourceGroupInfo],
        ),
        "_singlejar": attr.label(
            default = Label("@rules_java//toolchains:singlejar"),
            cfg = "exec",
            allow_single_file = True,
            executable = True,
        ),
    },
)

def _kt_jvm_library_impl(ctx):
    return ctx.super()

kt_jvm_library = rule(
    doc = """rules_kotlin-based implementation: a child rule of the `kt_jvm_library` of rules_kotlin with the jvm platform
    transition. A module is then on the jvm platform for each dependent, as on the JPS backend.
    The rule has the name of its parent, so the rule kind of a module stays `kt_jvm_library` for a tool that reads it.""",
    implementation = _kt_jvm_library_impl,
    parent = _kt_jvm_library,
    cfg = jvm_platform_transition,
)

def jvm_library(
        name,
        srcs = [],
        deps = [],
        exports = [],
        runtime_deps = [],
        resources = [],
        resource_strip_prefix = None,
        resource_jars = [],
        neverlink = False,
        plugins = [],
        module_name = None,
        kotlinc_opts = None,
        javac_opts = None,
        manifest_lines = [],
        exported_compiler_plugins = [],
        associates = [],
        data = [],
        visibility = None,
        tags = [],
        use_rules_kotlin_backend = USE_RULES_KOTLIN_BACKEND,
        **kwargs):
    """Macro that creates jvm_library using the configured backend.

    The macro also declares `<name>_resource_jar`. Its output `<name>_resource_jar.jar` holds the resource entries
    of the module jar and no classes. A target without resources gets a jar with only a manifest.

    On the rules_kotlin backend, a target with `resource_jars` also gets `<name>_resource_group_jars_<index>` for each
    resource group. It gives the resource group as jars, because that backend merges jar files only.

    On both backends, `<name>` has the jvm platform transition. So a module is on the jvm platform for each dependent.

    Args:
        name: Target name
        srcs: Source files (.kt, .java)
        deps: Dependencies
        exports: Exported dependencies
        runtime_deps: Runtime-only dependencies
        resources: Resource files.
        resource_strip_prefix: Label for the path prefix to strip from resources.
        resource_jars: Remaining resource groups (ResourceGroupInfo targets).
        neverlink: If true, only use for compilation
        plugins: Compiler plugins
        module_name: Kotlin module name
        kotlinc_opts: Kotlin compiler options label
        javac_opts: Java compiler options label
        manifest_lines: `Name: value` lines of the module's own manifest, the main attributes of the
            `META-INF/MANIFEST.MF` in its resource root without `Manifest-Version` and `Created-By`. The JPS backend packs the
            resource file itself, so the lines reach the rules_kotlin backend only: it assembles the jar with
            singlejar, which drops the manifest of every input and writes its own from these lines.
        exported_compiler_plugins: Exported compiler plugins
        associates: Kotlin associate modules
        data: Data files
        visibility: Target visibility
        tags: Target tags
        **kwargs: Additional arguments passed to the selected backend
    """

    effective_kotlinc_opts = kotlinc_opts if kotlinc_opts != None else Label("//:default-kotlinc-opts")

    # A reader of resources takes this jar and does not need the compiled classes.
    # The target is always declared, so a reader can name it without a check of the resources.
    _jvm_resource_jar(
        name = name + "_resource_jar",
        resources = resources,
        strip_prefix = resource_strip_prefix,
        resource_jars = resource_jars,
        tags = ["manual"],
        testonly = kwargs.get("testonly", False),
        visibility = visibility,
    )

    # The threading model assertions of the Kotlin output come from the tmh-assertions kotlin plugin of rules_jvm on
    # both backends, under --@rules_jvm//:tmh_assertions_kotlin_plugin=true. The flag stays out of the exec
    # configuration, so a tool of the build compiles without the plugin. The Java output gets its assertions from the
    # jvm-inc-builder worker on the JPS backend, and from the javac plugin through the Bazel flag --plugin on the
    # rules_kotlin backend.
    effective_plugins = plugins + select({
        str(Label("//:tmh_assertions_kotlin_plugin_enabled")): [Label("//tmh-assertions-kotlin-plugin:plugin")],
        "//conditions:default": [],
    })

    if use_rules_kotlin_backend:
        # rules_kotlin's kt_jvm_library only accepts .kt/.java/.srcjar in srcs. IntelliJ GUI
        # Designer .form files are still allowed in srcs for compatibility with generated
        # BUILD files, but no backend compiles them, so filter them out here.
        kt_srcs = [s for s in srcs if not s.endswith(".form")] if type(srcs) == "list" else srcs

        # A sourceless module's plain dependencies are runtime-visible to dependents but not
        # compile-visible, both in IntelliJ/JPS (only exported dependencies of a sourceless
        # module reach dependents' compile classpath, which the generator emits as `exports`)
        # and in rules_kotlin (which rejects deps without srcs). Spell them as runtime_deps. They go
        # first, so the dependencies of the module keep the order of the JPS backend: deps, then runtime_deps.
        effective_deps = deps
        effective_runtime_deps = runtime_deps
        if type(kt_srcs) == "list" and not kt_srcs and deps:
            effective_runtime_deps = deps + [d for d in runtime_deps if d not in deps]
            effective_deps = []

        # rules_kotlin merges the files of `resource_jars` as jars, and a resource group can give a directory.
        # One target for each resource group gives the group as jars.
        effective_resource_jars = []
        for index, resource_jar in enumerate(resource_jars):
            group_jars = "%s_resource_group_jars_%d" % (name, index)
            _jvm_resource_group_jar(
                name = group_jars,
                resource_jar = resource_jar,
                tags = ["manual"],
                testonly = kwargs.get("testonly", False),
                visibility = ["//visibility:private"],
            )
            effective_resource_jars.append(":" + group_jars)

        kt_jvm_library(
            name = name,
            srcs = kt_srcs,
            deps = effective_deps,
            exports = exports,
            runtime_deps = effective_runtime_deps,
            resources = resources,
            resource_strip_prefix = resource_strip_prefix,
            resource_jars = effective_resource_jars,
            neverlink = neverlink,
            plugins = effective_plugins,
            module_name = module_name,
            kotlinc_opts = effective_kotlinc_opts,
            javac_opts = javac_opts,
            manifest_lines = manifest_lines,
            exported_compiler_plugins = exported_compiler_plugins,
            associates = associates,
            data = data,
            visibility = visibility,
            tags = tags,
            **kwargs
        )
    else:
        package_name = native.package_name()
        if package_name:
            package_name = package_name + "/"
        standard_resource_strip_prefix = ""
        if resource_strip_prefix:
            standard_resource_strip_prefix = package_name + resource_strip_prefix
        _jvm_library_jps(
            name = name,
            srcs = srcs,
            deps = deps,
            exports = exports,
            runtime_deps = runtime_deps,
            resources = resources,
            strip_prefix = resource_strip_prefix,
            resource_strip_prefix = standard_resource_strip_prefix,
            resource_jars = resource_jars,
            neverlink = neverlink,
            plugins = effective_plugins,
            module_name = module_name,
            kotlinc_opts = effective_kotlinc_opts,
            javac_opts = javac_opts,
            exported_compiler_plugins = exported_compiler_plugins,
            associates = associates,
            data = data,
            visibility = visibility,
            tags = tags,
            **kwargs
        )
