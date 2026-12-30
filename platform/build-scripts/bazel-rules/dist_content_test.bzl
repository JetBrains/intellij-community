"""Analysis tests for direct distribution packaging."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts", "unittest")
load("@rules_java//java:defs.bzl", "JavaInfo", "java_common")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load(":content_module_jar.bzl", "ContentModuleJarInfo", "DistPlatformJarInfo")
load(":content_module_jar_test.bzl", "content_module_jar_test_suite")
load(":dist_content.bzl", "DistContentInfo", "DistPlatformPayloadInfo", "dist_platform_payload", "dist_plugin_content")
load(":dist_plugin.bzl", "dist_plugin", "resolve_module_labels")
load(":dist_plugin_descriptor.bzl", "DistPluginStampsInfo", "dist_plugin_descriptor_target_name")
load(":dist_runtime_module_repository.bzl", "dist_runtime_module_repository")
load(
    ":intellij_dist.bzl",
    "DistPlacementInfo",
    "IntellijDevComponentInfo",
    "IntellijDistInfo",
    "dist_home_path",
    "intellij_components_dist",
    "intellij_packed_jars_component",
)
load(":test_fixtures.bzl", "EMPTY_JAR", "ZIPPER", "fixture_file", _empty_tree = "empty_tree")

# The fixture of an unpacked archive, with the files `bin/tool`, `lib/helper` and `lib/sub/data.txt`.
_UNPACKED_ARCHIVE = Label("//platform/build-scripts/bazel-rules/testdata/unpacked_archive:files")
_UNPACKED_ARCHIVE_EXECUTABLE_LIST = Label("//platform/build-scripts/bazel-rules/testdata/unpacked_archive:executables.json")

_TRACE_SPANS = str(Label("//platform/build-scripts/bazel-rules:trace_spans"))

def _fake_module_impl(ctx):
    jar = ctx.actions.declare_file(ctx.label.name + ".jar")
    ctx.actions.write(jar, EMPTY_JAR)
    return [
        DefaultInfo(files = depset([jar])),
        _KtJvmInfo(all_output_jars = [jar], module_name = ctx.attr.module_name),
    ]

_fake_module = rule(
    implementation = _fake_module_impl,
    attrs = {"module_name": attr.string(mandatory = True)},
)

def _fake_library_impl(ctx):
    jars = []
    infos = []
    for index in range(ctx.attr.jar_count):
        jar = ctx.actions.declare_file("%s-%d.jar" % (ctx.label.name, index))
        ctx.actions.write(jar, ctx.label.name)
        jars.append(jar)
        infos.append(JavaInfo(output_jar = jar, compile_jar = jar))
    return [
        DefaultInfo(files = depset(jars)),
        java_common.merge(infos),
    ]

_fake_library = rule(
    implementation = _fake_library_impl,
    attrs = {"jar_count": attr.int(default = 1)},
)

def _fake_packed_impl(ctx):
    jar = ctx.actions.declare_file(ctx.label.name + ".jar")
    metadata = ctx.actions.declare_file(ctx.label.name + ".metadata.json")
    ctx.actions.write(jar, EMPTY_JAR)
    ctx.actions.write(metadata, "{}")
    member = ctx.attr.member[_KtJvmInfo]
    libraries = []
    if ctx.attr.library:
        libraries.append(struct(
            label = str(ctx.attr.library.label),
            jars = tuple(ctx.attr.library[JavaInfo].transitive_runtime_jars.to_list()),
            maven = (),
        ))

    # A jar with natives has a tree per platform, each with the metadata of its own action. Two platforms are enough to
    # show that the payload takes the tree of its own one.
    native_trees = {}
    if ctx.attr.native_lib_dir:
        for platform in _FAKE_NATIVE_PLATFORMS:
            tree = ctx.actions.declare_directory(ctx.label.name + ".native_" + platform + "/native")
            _empty_tree(ctx, tree, "DistContentTestEmptyTree")
            tree_metadata = ctx.actions.declare_file(ctx.label.name + ".native_" + platform + ".metadata.json")
            ctx.actions.write(tree_metadata, "{}")
            native_trees[platform] = struct(tree = tree, metadata = tree_metadata)
    return [
        DefaultInfo(files = depset([jar])),
        ContentModuleJarInfo(
            jar = jar,
            metadata = metadata,
            module_name = member.module_name,
            relative_path = jar.basename,
            member_jars = tuple(member.all_output_jars),
            member_modules = (member.module_name,),
            library_jars = tuple(libraries),
            native_lib_dir = ctx.attr.native_lib_dir,
            native_trees = native_trees,
            runtime_facts = struct(
                modules = {member.module_name: {"dependencies": [{"library": library.label} for library in libraries]} if libraries else {}},
                libraries = {library.label: [jar.basename for jar in library.jars] for library in libraries},
            ),
        ),
    ]

_FAKE_NATIVE_PLATFORMS = ["darwin_aarch64", "linux_x64"]

_fake_packed = rule(
    implementation = _fake_packed_impl,
    attrs = {
        "library": attr.label(providers = [JavaInfo]),
        "member": attr.label(mandatory = True, providers = [_KtJvmInfo]),
        "native_lib_dir": attr.string(),
        "_zipper": ZIPPER,
    },
)

# A platform jar that names a subdirectory of `lib/`. A content module jar does not.
def _fake_platform_jar_impl(ctx):
    jar = ctx.actions.declare_file(ctx.label.name + ".jar")
    metadata = ctx.actions.declare_file(ctx.label.name + ".metadata.json")
    ctx.actions.write(jar, EMPTY_JAR)
    ctx.actions.write(metadata, "{}")
    return [
        DefaultInfo(files = depset([jar])),
        DistPlatformJarInfo(
            jar = jar,
            metadata = metadata,
            relative_path = ctx.attr.destination,
            member_jars = (),
            member_modules = (),
            library_jars = (),
            runtime_facts = struct(modules = {}, libraries = {}),
        ),
    ]

_fake_platform_jar = rule(
    implementation = _fake_platform_jar_impl,
    attrs = {"destination": attr.string(mandatory = True)},
)

# A plugin component as `dist_plugin_content` sees it: the raw module jars of its members and one library container.
def _fake_content_impl(ctx):
    jars = []
    for module in ctx.attr.modules:
        jars.extend(module[_KtJvmInfo].all_output_jars)
    libraries = []
    if ctx.attr.library:
        libraries.append(struct(
            label = str(ctx.attr.library.label),
            jars = tuple(ctx.attr.library[JavaInfo].transitive_runtime_jars.to_list()),
            maven = (),
        ))
    return [
        DefaultInfo(files = depset()),
        DistContentInfo(module_jars = depset(jars), library_jars = depset(libraries)),
    ]

_fake_content = rule(
    implementation = _fake_content_impl,
    attrs = {
        "modules": attr.label_list(providers = [_KtJvmInfo]),
        "library": attr.label(providers = [JavaInfo]),
    },
)

def _plugin_content_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    content = target[DistContentInfo]

    # By short path, as sets: `plugins` are configured for the product and the test's own attributes are not, so one
    # jar arrives as two `File` objects, and a jar two plugins share is one entry or two by configuration alone.
    expected_jars = {}
    expected_libraries = {}
    for plugin in ctx.attr.plugins:
        plugin_content = plugin[DistContentInfo]
        for jar in plugin_content.module_jars.to_list():
            expected_jars[jar.short_path] = True
        for entry in plugin_content.library_jars.to_list():
            expected_libraries[entry.label] = True
    asserts.equals(env, sorted(expected_jars.keys()), sorted({jar.short_path: True for jar in content.module_jars.to_list()}.keys()))
    asserts.equals(env, sorted(expected_libraries.keys()), sorted({entry.label: True for entry in content.library_jars.to_list()}.keys()))
    asserts.equals(env, [], target[DefaultInfo].files.to_list())
    asserts.equals(env, [], analysistest.target_actions(env))
    return analysistest.end(env)

_plugin_content_test = analysistest.make(
    _plugin_content_test_impl,
    attrs = {
        "plugins": attr.label_list(mandatory = True, providers = [DistContentInfo], doc = "Every content target the union is expected to cover."),
    },
)

def _expected_failure_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, ctx.attr.expected_message)
    return analysistest.end(env)

_expected_failure_test = analysistest.make(
    _expected_failure_test_impl,
    expect_failure = True,
    attrs = {"expected_message": attr.string(mandatory = True)},
)

def _platform_payload_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    payload = target[DistPlatformPayloadInfo]
    packed = ctx.attr.packed[ContentModuleJarInfo]
    nested = ctx.attr.nested[DistPlatformJarInfo]
    natives = ctx.attr.natives[ContentModuleJarInfo]
    native = natives.native_trees[_PAYLOAD_PLATFORM]

    # Jars only. The native tree of the payload's platform travels in the jar's
    # record, with its own metadata. A jar without one says so with `None` and an empty directory.
    asserts.equals(env, [packed.jar, nested.jar, natives.jar], payload.packed_jars.to_list())

    # The core classpath: a direct child of `lib/` that the module system does not load. The module system loads the
    # jar with natives, and the nested jar is never on it.
    records = {record.jar: record for record in payload.packed_metadata.to_list()}
    asserts.equals(
        env,
        struct(jar = packed.jar, metadata = packed.metadata, relative_path = packed.relative_path, native_tree = None, native_metadata = None, native_lib_dir = "", core_classpath = True),
        records[packed.jar],
    )
    asserts.equals(
        env,
        struct(jar = nested.jar, metadata = nested.metadata, relative_path = nested.relative_path, native_tree = None, native_metadata = None, native_lib_dir = "", core_classpath = False),
        records[nested.jar],
    )
    asserts.equals(
        env,
        struct(jar = natives.jar, metadata = natives.metadata, relative_path = natives.relative_path, native_tree = native.tree, native_metadata = native.metadata, native_lib_dir = natives.native_lib_dir, core_classpath = False),
        records[natives.jar],
    )
    asserts.equals(env, [packed.relative_path], payload.core_classpath_jar_names)

    # What each packed jar merges and the facts of its modules, sorted by destination. The runtime module repository
    # orders it by the platform jar rule.
    asserts.equals(
        env,
        sorted([
            struct(destination = info.relative_path, member_modules = info.member_modules, library_jars = info.library_jars, runtime_facts = info.runtime_facts)
            for info in [packed, nested, natives]
        ], key = lambda entry: entry.destination),
        payload.layout,
    )

    # The raw jars that the packed jars merge, for `library_metadata`.
    infos = [packed, nested, natives]
    content = target[DistContentInfo]
    asserts.equals(env, [jar for info in infos for jar in info.member_jars], content.module_jars.to_list())
    asserts.equals(env, [library for info in infos for library in info.library_jars], content.library_jars.to_list())
    return analysistest.end(env)

_platform_payload_test = analysistest.make(
    _platform_payload_test_impl,
    attrs = {
        "packed": attr.label(mandatory = True, providers = [ContentModuleJarInfo]),
        "nested": attr.label(mandatory = True, providers = [DistPlatformJarInfo]),
        "natives": attr.label(mandatory = True, providers = [ContentModuleJarInfo]),
    },
)

# The platform the test payloads are for.
_PAYLOAD_PLATFORM = "linux_x64"

def _tool_fixture_impl(ctx):
    executable = ctx.actions.declare_file(ctx.label.name + ".sh")
    ctx.actions.write(executable, "#!/bin/sh\nexit 0\n", is_executable = True)
    ctx.actions.write(ctx.outputs.data, "fixture")
    return [DefaultInfo(files = depset([executable, ctx.outputs.data]), executable = executable)]

_tool_fixture = rule(
    implementation = _tool_fixture_impl,
    executable = True,
    outputs = {"data": "%{name}.data"},
)

def _runtime_module_repository_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    actions = analysistest.target_actions(env)
    payload = ctx.attr.payload[DistPlatformPayloadInfo]

    # The core plugin part, written at analysis from the payload: every packed jar under `lib/`, in the platform jar order.
    # The jars with a module sort by their smallest member. The library-only `ext/nested.jar` is in `last_jars`.
    parts = [action for action in actions if action.mnemonic == "FileWrite" and action.outputs.to_list()[0].basename.endswith(".platform.runtime-layout.json")]
    asserts.equals(env, 1, len(parts))
    part = json.decode(parts[0].content)
    asserts.equals(env, ["test.core", "", "layout"], [part[key] for key in ["descriptorModule", "directory", "order"]])
    asserts.false(env, "jarOrder" in part)
    by_module = {entry.member_modules[0]: "lib/" + entry.destination for entry in payload.layout if entry.member_modules}
    asserts.equals(env, [by_module["test.natives"], by_module["test.packed"], "lib/ext/nested.jar"], [jar["destination"] for jar in part["jars"]])
    asserts.equals(env, [{"module": "test.packed"}], [member for member in part["jars"][1]["members"] if "module" in member])

    # The facts of the part, written at analysis from the payload: the facts of every member module.
    facts = [action for action in actions if action.mnemonic == "FileWrite" and action.outputs.to_list()[0].basename.endswith(".platform.runtime-facts.json")]
    asserts.equals(env, 1, len(facts))
    facts_content = json.decode(facts[0].content) if facts else {"modules": {}}
    asserts.equals(env, ["test.natives", "test.packed"], sorted(facts_content["modules"]))

    # The assembly reads the part and its facts, and writes the layout and the selected facts. The generator reads the
    # layout, the selected facts and the core descriptor, and writes the two predeclared files.
    assemblies = [action for action in actions if action.mnemonic == "DistRuntimeLayout"]
    asserts.equals(env, 1, len(assemblies))
    layout = target[OutputGroupInfo].runtime_module_repository_layout.to_list()
    asserts.equals(env, 2, len(layout))
    if assemblies:
        asserts.true(env, "--part=" + parts[0].outputs.to_list()[0].path in assemblies[0].argv)
        if facts:
            facts_file = facts[0].outputs.to_list()[0]
            asserts.true(env, "--facts=" + facts_file.path in assemblies[0].argv)
            asserts.true(env, facts_file in assemblies[0].inputs.to_list())
        asserts.equals(env, layout, assemblies[0].outputs.to_list())
    generators = [action for action in actions if action.mnemonic == "DistRuntimeModuleRepository"]
    asserts.equals(env, 1, len(generators))
    if generators:
        asserts.equals(env, ["module-descriptors.dat", "module-descriptors.jar"], [file.basename for file in generators[0].outputs.to_list()])
        generator_inputs = generators[0].inputs.to_list()
        for file in layout + [ctx.file.core_descriptor]:
            asserts.true(env, file in generator_inputs, file.path)
        for action in facts:
            asserts.false(env, action.outputs.to_list()[0] in generator_inputs, "the generator reads only the selected facts")
        asserts.equals(env, [], [file.path for file in generator_inputs if file.is_directory])
        asserts.equals(env, generators[0].outputs.to_list(), target[DefaultInfo].files.to_list())
    return analysistest.end(env)

_runtime_module_repository_test = analysistest.make(
    _runtime_module_repository_test_impl,
    attrs = {
        "payload": attr.label(mandatory = True, providers = [DistPlatformPayloadInfo]),
        "core_descriptor": attr.label(mandatory = True, allow_single_file = True),
    },
)

def _fake_component_impl(ctx):
    manifest = ctx.actions.declare_file(ctx.label.name + ".component.json")
    payload = ctx.actions.declare_file(ctx.label.name + ".payload")
    plugin_output = ctx.actions.declare_file(ctx.label.name + ".plugin-output")
    ctx.actions.write(manifest, "{}")
    ctx.actions.write(payload, ctx.label.name)
    ctx.actions.write(plugin_output, ctx.label.name)
    return [
        DefaultInfo(files = depset([manifest, plugin_output]), runfiles = ctx.runfiles(files = [payload])),
        OutputGroupInfo(dist_plugin_outputs = depset([plugin_output])),
        IntellijDevComponentInfo(
            name = ctx.attr.component_name,
            payload = depset([payload]),
            manifest = manifest,
            plugin_classpath_part = None,
            plugin_classpath_prefix = None,
        ),
    ] + ([DistPluginStampsInfo(
        version_suffix = ctx.attr.version_suffix,
        compatible_build_range = ctx.attr.compatible_build_range,
    )] if ctx.attr.stamped else [])

_fake_component = rule(
    implementation = _fake_component_impl,
    attrs = {
        "compatible_build_range": attr.string(),
        "component_name": attr.string(mandatory = True),
        "stamped": attr.bool(doc = "Whether the component returns `DistPluginStampsInfo`."),
        "version_suffix": attr.string(),
    },
)

def _plugin_stamps_test_impl(ctx):
    env = analysistest.begin(ctx)
    table = analysistest.target_under_test(env)[IntellijDistInfo].plugin_stamps
    writes = [action for action in analysistest.target_actions(env) if table in action.outputs.to_list()]
    asserts.equals(env, 1, len(writes), "one action writes the stamps table")
    if writes:
        asserts.equals(env, ctx.attr.expected, writes[0].content)
    return analysistest.end(env)

_plugin_stamps_test = analysistest.make(
    _plugin_stamps_test_impl,
    attrs = {"expected": attr.string(doc = "The text of the stamps table.")},
    # The table holds no build number, so the text is the same in an installer build.
    config_settings = {str(Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number")): "271.12"},
)

def _distribution_groups_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    groups = target[OutputGroupInfo]
    expected_production = [component[OutputGroupInfo].dist_plugin_outputs.to_list()[0] for component in ctx.attr.production]
    asserts.equals(env, sorted(expected_production), sorted(groups.dist_plugin_outputs.to_list()))
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "IntellijDistCompose"]
    asserts.equals(env, 1, len(actions))
    return analysistest.end(env)

_distribution_groups_test = analysistest.make(
    _distribution_groups_test_impl,
    attrs = {
        "production": attr.label_list(mandatory = True, providers = [IntellijDevComponentInfo]),
    },
    config_settings = {_TRACE_SPANS: False},
)

def _sibling_vm_options_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    info = target[IntellijDistInfo]
    file = info.sibling_vm_options
    asserts.true(env, file != None, "the export has a sibling vmoptions file")
    if file == None:
        return analysistest.end(env)
    asserts.equals(env, target.label.name + ".dist.vmoptions", file.basename)
    asserts.true(env, file in target[DefaultInfo].files.to_list(), "the target builds the file")
    asserts.false(env, file in target[DefaultInfo].default_runfiles.files.to_list(), "the file is no runfile")
    writes = [action for action in analysistest.target_actions(env) if file in action.outputs.to_list()]
    asserts.equals(env, 1, len(writes), "one action writes the file")
    if writes:
        # `${EXPORT}` resolves to the absolute path of the home of the export below the execution root.
        export = "/output-base/execroot/%s/%s" % (ctx.workspace_name, info.home.path)
        if ctx.attr.home_prefix:
            export += "/" + ctx.attr.home_prefix
        asserts.equals(env, "/output-base/execroot/%s/%s" % (ctx.workspace_name, dist_home_path(info)), export)
        asserts.equals(env, "-Da=1\n-Dexport=%s/x\n" % export, writes[0].content)

    # The provider and the composer get the home prefix. The composer gets no option for the output itself.
    asserts.equals(env, ctx.attr.home_prefix, info.home_prefix)
    composes = [action for action in analysistest.target_actions(env) if action.mnemonic == "IntellijDistCompose"]
    asserts.equals(env, 1, len(composes), "one action composes the export")
    if composes:
        prefixes = [argument for argument in composes[0].argv if argument.startswith("--home-prefix")]
        asserts.equals(env, ["--home-prefix=" + ctx.attr.home_prefix] if ctx.attr.home_prefix else [], prefixes)
    return analysistest.end(env)

_sibling_vm_options_test = analysistest.make(
    _sibling_vm_options_test_impl,
    attrs = {"home_prefix": attr.string(doc = "The home prefix of the export under test.")},
    config_settings = {_TRACE_SPANS: False},
)

def _fake_tree_impl(ctx):
    tree = ctx.actions.declare_directory(ctx.label.name)
    _empty_tree(ctx, tree, "DistContentTestEmptyTree")
    return [DefaultInfo(files = depset([tree]))]

_fake_tree = rule(
    implementation = _fake_tree_impl,
    attrs = {"_zipper": ZIPPER},
)

def _replacements_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = analysistest.target_actions(env)
    file = ctx.file.replacement
    tree = ctx.file.tree

    # The composer reads the replacement file and tree, so a change of them composes the export again.
    composes = [action for action in actions if action.mnemonic == "IntellijDistCompose"]
    asserts.equals(env, 1, len(composes), "one action composes the export")
    if composes:
        inputs = composes[0].inputs.to_list()
        asserts.true(env, file in inputs, "the composer reads the replacement file")
        asserts.true(env, tree in inputs, "the composer reads the replacement tree")

    # The spec names the destination of the file below the home and the place of each file and tree.
    specs = [action for action in actions if [output for output in action.outputs.to_list() if output.basename.endswith(".composition.json")]]
    asserts.equals(env, 1, len(specs), "one action writes the composition spec")
    if specs:
        spec = json.decode(specs[0].content)
        asserts.equals(env, [{"destination": ctx.attr.destination, "source": file.path}], spec["replacements"])
        asserts.equals(env, [tree.path], spec["replacementTrees"])
    return analysistest.end(env)

_replacements_test = analysistest.make(
    _replacements_test_impl,
    attrs = {
        "destination": attr.string(mandatory = True, doc = "The destination of the replacement file below the home."),
        "replacement": attr.label(mandatory = True, allow_single_file = True, doc = "The replacement file."),
        "tree": attr.label(mandatory = True, allow_single_file = True, doc = "The replacement tree."),
    },
    config_settings = {_TRACE_SPANS: False},
)

def _packed_component_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    component = target[IntellijDevComponentInfo]
    payload = component.payload.to_list()
    natives = ctx.attr.natives[ContentModuleJarInfo]
    native = natives.native_trees[_PAYLOAD_PLATFORM]
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "IntellijDevPackedJars"]
    asserts.equals(env, 1, len(actions))
    if actions:
        for file in payload:
            asserts.false(env, file in actions[0].inputs.to_list())
    asserts.equals(env, sorted([component.manifest] + payload), sorted(target[DefaultInfo].files.to_list()))

    # The tree is in the payload beside its jar, so the composer places it. Both files the collector reads name it as a
    # `tree`: the destinations under `lib/<native_lib_dir>/`, the catalogue under the tree's own name and with the
    # metadata of the tree action. A jar entry has no `tree` key. Both files are sorted by source. The tree of the other
    # platform stays out.
    asserts.true(env, native.tree in payload)
    asserts.false(env, [file for file in payload if file.path.endswith(".native_darwin_aarch64/native")])
    written = {
        action.outputs.to_list()[0].basename: json.decode(action.content)
        for action in analysistest.target_actions(env)
        if action.mnemonic == "FileWrite"
    }
    destinations = written[target.label.name + ".jars.json"]
    catalogue = written[target.label.name + ".metadata-catalogue.json"]

    # The manifest marks the jars that the payload puts on the core classpath, and no other jar.
    packed = ctx.attr.packed[ContentModuleJarInfo]
    nested = ctx.attr.nested[DistPlatformJarInfo]
    asserts.true(env, {"source": packed.jar.path, "relativePath": packed.relative_path, "coreClassPath": True} in destinations)
    asserts.true(env, {"source": nested.jar.path, "relativePath": nested.relative_path} in destinations)
    asserts.true(env, {"source": natives.jar.path, "relativePath": natives.relative_path} in destinations)
    asserts.true(env, {"source": native.tree.path, "relativePath": natives.native_lib_dir, "tree": True} in destinations)
    asserts.true(env, {"source": natives.jar.path, "metadata": natives.metadata.path, "relativePath": natives.jar.basename} in catalogue)
    asserts.true(env, {"source": native.tree.path, "metadata": native.metadata.path, "relativePath": "native", "tree": True} in catalogue)
    asserts.true(env, native.metadata in actions[0].inputs.to_list())
    for entries in [destinations, catalogue]:
        asserts.equals(env, len(payload), len(entries))
        asserts.equals(env, sorted([entry["source"] for entry in entries]), [entry["source"] for entry in entries])
    return analysistest.end(env)

_packed_component_test = analysistest.make(
    _packed_component_test_impl,
    attrs = {
        "packed": attr.label(mandatory = True, providers = [ContentModuleJarInfo]),
        "nested": attr.label(mandatory = True, providers = [DistPlatformJarInfo]),
        "natives": attr.label(mandatory = True, providers = [ContentModuleJarInfo]),
    },
    config_settings = {_TRACE_SPANS: False},
)

def _files_component_test_impl(ctx):
    env = analysistest.begin(ctx)
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "IntellijDevFiles"]
    asserts.equals(env, 1, len(actions))

    # The `platform_resources` component declares the IDE main class of the launch model. Another component declares none.
    main_class = [argument for argument in actions[0].argv if argument.startswith("--main-class=")] if actions else []
    asserts.equals(env, ["--main-class=" + ctx.attr.main_class] if ctx.attr.main_class else [], main_class)
    return analysistest.end(env)

_files_component_test = analysistest.make(
    _files_component_test_impl,
    attrs = {"main_class": attr.string()},
    config_settings = {_TRACE_SPANS: False},
)

def _unpacked_archive_component_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)

    # Each file of the archive goes below its directory at its path in the archive, beside an explicit file. A directory
    # value names only the files directly in it, so `lib/sub/data.txt` keeps no executable bit.
    placement = target[DistPlacementInfo]
    asserts.equals(env, ["build.txt", "runtime/bin/tool", "runtime/lib/helper", "runtime/lib/sub/data.txt"], sorted(placement.files.keys()))

    # The source is the archive file of the fixture package. Its short path starts with `../community+/` when the test
    # runs from the ultimate workspace, so the test compares the owner package and the archive-relative tail only.
    for path in ["bin/tool", "lib/helper", "lib/sub/data.txt"]:
        source = placement.files.get("runtime/" + path)
        asserts.equals(env, _UNPACKED_ARCHIVE.package, source.owner.package if source else None)
        asserts.true(env, source != None and source.short_path.endswith("/" + path), "runtime/%s comes from %s" % (path, source.short_path if source else None))
    asserts.equals(env, {}, placement.trees)
    asserts.equals(env, ["runtime/bin/tool", "runtime/lib/helper"], sorted(placement.executables))

    # The collector reads the same destinations. With an executable list, an archive file names the list and its path in
    # the archive, and the list is an input of the collector. Without a list, the record states neither.
    collector = [action for action in analysistest.target_actions(env) if action.mnemonic == "IntellijDevFiles"]
    asserts.equals(env, 1, len(collector))
    executable_list = [file for file in collector[0].inputs.to_list() if file.basename == "executables.json"] if collector else []
    asserts.equals(env, 1 if ctx.attr.executable_list else 0, len(executable_list))
    written = [
        json.decode(action.content)
        for action in analysistest.target_actions(env)
        if action.mnemonic == "FileWrite" and action.outputs.to_list()[0].basename == target.label.name + ".files.json"
    ]
    asserts.equals(env, 1, len(written))
    records = {record["relativePath"]: record for record in written[0]} if written else {}
    asserts.equals(env, sorted(placement.files.keys()), sorted(records.keys()))
    asserts.equals(env, ["executable", "relativePath", "source"], sorted(records["build.txt"].keys()) if records else None)
    for destination in ["runtime/bin/tool", "runtime/lib/helper", "runtime/lib/sub/data.txt"]:
        record = records.get(destination, {})
        asserts.equals(env, placement.files[destination].path, record.get("source"))
        asserts.equals(env, destination in placement.executables, record.get("executable"))
        asserts.equals(env, executable_list[0].path if executable_list else None, record.get("executableList"))
        asserts.equals(env, destination.removeprefix("runtime/") if ctx.attr.executable_list else None, record.get("archivePath"))
    return analysistest.end(env)

_unpacked_archive_component_test = analysistest.make(
    _unpacked_archive_component_test_impl,
    attrs = {"executable_list": attr.bool(mandatory = True)},
    config_settings = {_TRACE_SPANS: False},
)

def _unpacked_archive_excludes_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    placement = target[DistPlacementInfo]
    asserts.equals(env, ["runtime/bin/tool", "runtime/lib/sub/data.txt"], sorted(placement.files.keys()))
    asserts.equals(env, ["runtime/bin/tool"], sorted(placement.executables))
    records = [
        json.decode(action.content)
        for action in analysistest.target_actions(env)
        if action.mnemonic == "FileWrite" and action.outputs.to_list()[0].basename == target.label.name + ".files.json"
    ]
    asserts.equals(env, [sorted(placement.files.keys())], [sorted([record["relativePath"] for record in written]) for written in records])
    return analysistest.end(env)

_unpacked_archive_excludes_test = analysistest.make(
    _unpacked_archive_excludes_test_impl,
    config_settings = {_TRACE_SPANS: False},
)

def _declaration_test_impl(ctx):
    env = unittest.begin(ctx)
    asserts.equals(env, json.decode(ctx.attr.expected), json.decode(ctx.attr.actual))
    return unittest.end(env)

_declaration_test = unittest.make(
    _declaration_test_impl,
    attrs = {
        "actual": attr.string(mandatory = True),
        "expected": attr.string(mandatory = True),
    },
)

def _fake_descriptor_impl(ctx):
    descriptor = ctx.actions.declare_file(ctx.label.name + ".xml")
    ctx.actions.write(descriptor, "<idea-plugin/>")
    return [DefaultInfo(files = depset([descriptor]))]

_fake_descriptor = rule(implementation = _fake_descriptor_impl)

def _fake_file_impl(ctx):
    file = ctx.actions.declare_file(ctx.attr.out)
    ctx.actions.write(file, "<module/>")
    return [DefaultInfo(files = depset([file]))]

_fake_file = rule(
    implementation = _fake_file_impl,
    attrs = {"out": attr.string(mandatory = True)},
)

def _derived_rows_test_impl(ctx):
    env = analysistest.begin(ctx)
    writes = [
        action
        for action in analysistest.target_actions(env)
        if action.mnemonic == "FileWrite" and action.outputs.to_list()[0].basename.endswith(".declaration.json")
    ]
    asserts.equals(env, 1, len(writes))
    if writes:
        declaration = json.decode(writes[0].content)
        rows = [
            [source["load_path"], [file["basename"] for file in source["files"]]]
            for source in declaration["sources"]
            if source["attribute"] == "descriptors"
        ]
        asserts.equals(env, json.decode(ctx.attr.expected_rows), rows)
        inputs = [file["basename"] for action in declaration["actions"] for file in action["declared_inputs"]]
        asserts.equals(env, [], [name for name in inputs if name.endswith(".iml")])
    return analysistest.end(env)

_derived_rows_test = analysistest.make(
    _derived_rows_test_impl,
    attrs = {"expected_rows": attr.string(mandatory = True, doc = "The JSON list of `[load path, [file names]]` rows.")},
)

def _derived_rows_tests(name):
    """The leaf takes the descriptor of each module of the call from its `<module>_model_files` group.

    `test.derived.member` gets a derived row. A stated row at the load path of `test.derived.stated` wins over the file
    of its group. The group of `test.derived.empty` has no `<module>.xml`, so it gives no row. No `.iml` file goes into
    the action.
    """
    modules = ["test.derived", "test.derived.member", "test.derived.stated", "test.derived.empty"]
    for module in modules:
        _fake_module(name = name + "_derived_module_" + module, module_name = module)
        _fake_file(name = name + "_derived_iml_" + module, out = name + "_derived/" + module + ".iml")
        srcs = [":" + name + "_derived_iml_" + module]
        if module != "test.derived.empty":
            _fake_file(name = name + "_derived_xml_" + module, out = name + "_derived/" + module + ".xml")
            srcs.append(":" + name + "_derived_xml_" + module)
        native.filegroup(name = module + "_model_files", srcs = srcs)
    source = name + "_derived_descriptor"
    stated = name + "_derived_stated_xml"
    _fake_descriptor(name = source)
    _fake_descriptor(name = stated)
    dist_plugin(
        main_module = "test.derived",
        module_labels = {"test.derived": ":" + name + "_derived_module_test.derived"},
        content_modules = {module: ":" + name + "_derived_module_" + module for module in modules[1:]},
        descriptor = source,
        descriptors = {":" + stated: "test.derived.stated.xml"},
    )
    test = name + "_derived_rows_test"
    _derived_rows_test(
        name = test,
        target_under_test = ":" + dist_plugin_descriptor_target_name("test.derived"),
        # The rows in the order of their canonical labels.
        expected_rows = json.encode([
            ["test.derived.stated.xml", [stated + ".xml"]],
            ["test.derived.xml", ["test.derived.xml"]],
            ["test.derived.member.xml", ["test.derived.member.xml"]],
        ]),
    )
    return [test]

def _resolve_module_labels_test_impl(ctx):
    env = unittest.begin(ctx)
    names = ["test.plugin", "test.member", "test.member"]
    resolved = resolve_module_labels("test.plugin", names, {"test.member": "//m:m", "test.plugin": "//p:p"})
    asserts.equals(env, {"test.member": "//m:m", "test.plugin": "//p:p"}, resolved.labels)
    asserts.equals(env, [], resolved.stale)
    asserts.equals(env, [], resolved.messages)

    # A label without a target name names the target of the last package segment.
    resolved = resolve_module_labels("test.plugin", names, {"test.member": "@community//java/m", "test.plugin": "//plugins/p"})
    asserts.equals(env, {"test.member": "@community//java/m:m", "test.plugin": "//plugins/p:p"}, resolved.labels)
    asserts.equals(env, [], resolved.stale)

    # A missing and a malformed label make the name stale, and an extra label gets its own warning.
    resolved = resolve_module_labels("test.plugin", names + ["test.other"], {"test.member": "//", "test.plugin": "//p:p", "test.stranger": "//s:s"})
    asserts.equals(env, {"test.plugin": "//p:p"}, resolved.labels)
    asserts.equals(env, ["test.member", "test.other"], resolved.stale)
    asserts.equals(
        env,
        [
            "WARN: dist_plugin 'test.plugin' omits modules without a label: test.member, test.other. Regenerate the dev sections.",
            "WARN: dist_plugin 'test.plugin' states labels of modules that it does not name: test.stranger. Regenerate the dev sections.",
        ],
        resolved.messages,
    )
    return unittest.end(env)

# A short label, a missing, a malformed and an extra label. The function is the one place that tells them apart.
_resolve_module_labels_test = unittest.make(_resolve_module_labels_test_impl)

def _plugin_macro_tests(name):
    owner = name + "_macro_owner"
    member = name + "_macro_member"
    source = name + "_macro_descriptor"
    _fake_module(name = owner, module_name = "test.plugin")
    _fake_module(name = member, module_name = "test.member")
    _fake_descriptor(name = source)
    dist_plugin(
        main_module = "test.plugin",
        module_labels = {"test.plugin": ":" + owner},
        content_modules = {"test.member": ":" + member},
        descriptor = source,
    )
    descriptor = native.existing_rule(dist_plugin_descriptor_target_name("test.plugin"))
    test = name + "_plugin_macro_test"
    _declaration_test(
        name = test,
        actual = json.encode([
            descriptor["main_module"],
            descriptor["descriptor"],
        ]),
        expected = json.encode([
            "test.plugin",
            ":" + source,
        ]),
    )

    # The descriptor leaf takes the rows that the call states, the conventional rows included. A label of
    # `module_descriptors` answers the base name of its file.
    indexed = {
        role: name + "_macro_indexed_" + role
        for role in ["owner", "first", "second", "source", "main_xml", "explicit_xml"]
    }
    indexed["first_xml"] = name + "_macro_indexed/test.indexed.first.xml"
    _fake_module(name = indexed["owner"], module_name = "test.indexed")
    _fake_module(name = indexed["first"], module_name = "test.indexed.first")
    _fake_module(name = indexed["second"], module_name = "test.indexed.second")
    for role in ["source", "main_xml", "first_xml", "explicit_xml"]:
        _fake_descriptor(name = indexed[role])
    dist_plugin(
        main_module = "test.indexed",
        module_labels = {"test.indexed": ":" + indexed["owner"]},
        content_modules = {
            "test.indexed.first": ":" + indexed["first"],
            "test.indexed.second": ":" + indexed["second"],
        },
        descriptor = indexed["source"],
        descriptors = {
            ":" + indexed["main_xml"]: "test.indexed.xml",
            ":" + indexed["explicit_xml"]: "test.indexed.second.xml",
        },
        module_descriptors = [":" + indexed["first_xml"]],
    )
    indexed_descriptors = native.existing_rule(dist_plugin_descriptor_target_name("test.indexed"))["descriptors"]
    indexed_test = name + "_plugin_macro_indexed_test"
    _declaration_test(
        name = indexed_test,
        # The target names only: `existing_rule` returns a label key in its canonical form. The leaf owns the order.
        actual = json.encode(sorted([[str(label).rpartition(":")[2], path] for label, path in indexed_descriptors.items()])),
        expected = json.encode(sorted([
            [indexed["main_xml"], "test.indexed.xml"],
            [indexed["first_xml"], "test.indexed.first.xml"],
            [indexed["explicit_xml"], "test.indexed.second.xml"],
        ])),
    )

    # A plugin that states `jars` also declares a packed component: the main module and the merged modules go in as
    # `modules`, a content module no jar merges is reused from its own packing target, and the library token passes
    # through unchanged.
    packed_owner = name + "_macro_packed_owner"
    packed_split = name + "_macro_packed_split"
    packed_member = name + "_macro_packed_member"
    packed_source = name + "_macro_packed_descriptor"
    _fake_module(name = packed_owner, module_name = "intellij.test.packed")
    _fake_module(name = packed_split, module_name = "intellij.test.packed.split")
    _fake_module(name = packed_member, module_name = "intellij.test.packed.member")
    _fake_descriptor(name = packed_source)
    dist_plugin(
        main_module = "intellij.test.packed",
        module_labels = {"intellij.test.packed": ":" + packed_owner},
        content_modules = {
            "intellij.test.packed.split": ":" + packed_split,
            "intellij.test.packed.member": ":" + packed_member,
        },
        descriptor = packed_source,
        jars = {
            "lib/test-packed.jar": ["@lib//:fake", "intellij.test.packed", "intellij.test.packed.split"],
        },
        classpath_jars = ["lib/modules/intellij.test.packed.member.jar", "lib/test-packed.jar"],
    )
    component = native.existing_rule("intellij.test.packed_dev_plugin")
    inputs = native.existing_rule("intellij.test.packed_dev_plugin_inputs")
    packed_test = name + "_plugin_macro_packed_test"
    _declaration_test(
        name = packed_test,
        actual = json.encode([
            component["main_module"],
            component["plugin_directory"],
            component["descriptor"],
            component["inputs"],
            component["jars"],
            component["classpath_jars"],
            sorted(component["tags"]),
            sorted(inputs["modules"].items()),
            # The values only: `existing_rule` returns a label key in its canonical form.
            sorted(inputs["libraries"].values()),
            inputs["content_module_jars"],
        ]),
        expected = json.encode([
            "intellij.test.packed",
            "plugins/test-packed",
            ":" + dist_plugin_descriptor_target_name("intellij.test.packed"),
            ":intellij.test.packed_dev_plugin_inputs",
            {"lib/test-packed.jar": ["@lib//:fake", "intellij.test.packed", "intellij.test.packed.split"]},
            ["lib/modules/intellij.test.packed.member.jar", "lib/test-packed.jar"],
            ["manual"],
            sorted([[":" + packed_owner, "intellij.test.packed"], [":" + packed_split, "intellij.test.packed.split"]]),
            ["@lib//:fake"],
            [":" + packed_member],
        ]),
    )

    # A reused content module whose call is relocated takes the label `content_module_jar_labels` states. Any other
    # reused module takes the label of its own package. The call has the form of an older section: a list of content
    # modules, and `module_labels` states the label of each one.
    relocated_owner = name + "_macro_relocated_owner"
    relocated_member = name + "_macro_relocated_member"
    relocated_kept = name + "_macro_relocated_kept"
    relocated_source = name + "_macro_relocated_descriptor"
    relocated_jar = name + "_macro_relocated_jar"
    _fake_module(name = relocated_jar, module_name = "intellij.test.relocated.member")
    _fake_module(name = relocated_owner, module_name = "intellij.test.relocated")
    _fake_module(name = relocated_member, module_name = "intellij.test.relocated.member")
    _fake_module(name = relocated_kept, module_name = "intellij.test.relocated.kept")
    _fake_descriptor(name = relocated_source)
    dist_plugin(
        main_module = "intellij.test.relocated",
        module_labels = {
            "intellij.test.relocated": ":" + relocated_owner,
            "intellij.test.relocated.kept": ":" + relocated_kept,
            "intellij.test.relocated.member": ":" + relocated_member,
        },
        content_modules = ["intellij.test.relocated.member", "intellij.test.relocated.kept"],
        content_module_jar_labels = {"intellij.test.relocated.member": ":" + relocated_jar},
        descriptor = relocated_source,
        jars = {"lib/test-relocated.jar": ["intellij.test.relocated"]},
    )
    relocated_test = name + "_plugin_macro_relocated_test"
    _declaration_test(
        name = relocated_test,
        actual = json.encode(native.existing_rule("intellij.test.relocated_dev_plugin_inputs")["content_module_jars"]),
        expected = json.encode([
            ":" + relocated_jar,
            ":" + relocated_kept,
        ]),
    )

    # The stale-module case of the macro lives in `dev_plugin_test.bzl`: its warning must not print in a dist analysis,
    # and every dist loads this package for `:trace_spans`.
    return [test, indexed_test, packed_test, relocated_test]

def _platform_payload_aspect_test_impl(ctx):
    env = analysistest.begin(ctx)
    payload = analysistest.target_under_test(env)[DistPlatformPayloadInfo]
    destinations = [entry.destination for entry in payload.layout]
    asserts.equals(env, [ctx.attr.packed_name + ".jar", "test.raw.jar"], destinations)
    asserts.equals(env, [ctx.attr.packed_name + ".jar"], payload.core_classpath_jar_names)
    return analysistest.end(env)

_platform_payload_aspect_test = analysistest.make(
    _platform_payload_aspect_test_impl,
    attrs = {"packed_name": attr.string(mandatory = True)},
)

def dist_content_test_suite(name):
    library = name + "_library"
    _fake_library(name = library, jar_count = 2)
    tests = []

    packed_owner = name + "_packed_owner"
    raw_owner = name + "_raw_owner"
    packed = name + "_packed"
    _fake_module(name = packed_owner, module_name = "test.packed")
    _fake_module(name = raw_owner, module_name = "test.raw")
    _fake_packed(name = packed, member = ":" + packed_owner, library = ":" + library)
    nested = name + "_nested"
    _fake_platform_jar(name = nested, destination = "ext/nested.jar")
    natives_owner = name + "_natives_owner"
    _fake_module(name = natives_owner, module_name = "test.natives")
    natives = name + "_natives"
    _fake_packed(name = natives, member = ":" + natives_owner, native_lib_dir = "jna")
    payload = name + "_payload"
    dist_platform_payload(
        name = payload,
        packed = [":" + packed, ":" + nested, ":" + natives],
        module_system_loaded = [":" + natives],
        native_platform = _PAYLOAD_PLATFORM,
    )
    tests.append(name + "_platform_payload_test")
    _platform_payload_test(
        name = tests[-1],
        target_under_test = ":" + payload,
        packed = ":" + packed,
        nested = ":" + nested,
        natives = ":" + natives,
    )

    # A bare module target in `packed` and `module_system_loaded` is packed by `content_module_jar_aspect`.
    aspect_payload = name + "_aspect_payload"
    dist_platform_payload(
        name = aspect_payload,
        packed = [":" + raw_owner, ":" + packed],
        module_system_loaded = [":" + raw_owner],
        tags = ["manual"],
    )
    tests.append(aspect_payload + "_test")
    _platform_payload_aspect_test(
        name = tests[-1],
        target_under_test = ":" + aspect_payload,
        packed_name = packed,
    )

    # One owner per `lib/<dir>/`: two trees in one directory are refused where both jars are still named.
    duplicate_natives = [name + "_duplicate_natives_first", name + "_duplicate_natives_second"]
    for duplicate in duplicate_natives:
        _fake_packed(name = duplicate, member = ":" + natives_owner, native_lib_dir = "shared")

    # A payload with natives needs its platform, and a jar needs a tree of that platform. The module system can load
    # only a jar that the payload packs.
    for case, packed_jars, module_system_loaded, native_platform, expected_message in [
        ("duplicate_natives", duplicate_natives, [], _PAYLOAD_PLATFORM, "lib/shared/ receives the native tree of both"),
        ("no_platform", [natives], [], "", "so the payload needs native_platform"),
        ("unknown_platform", [natives], [], "windows_x64", "has no native tree for 'windows_x64'"),
        ("unpacked_module_system_loaded", [packed], [natives], _PAYLOAD_PLATFORM, "module_system_loaded names jars that packed does not name"),
    ]:
        failing_payload = name + "_" + case + "_payload"
        dist_platform_payload(
            name = failing_payload,
            packed = [":" + jar for jar in packed_jars],
            module_system_loaded = [":" + jar for jar in module_system_loaded],
            native_platform = native_platform,
            tags = ["manual"],
        )
        tests.append(failing_payload + "_test")
        _expected_failure_test(
            name = tests[-1],
            target_under_test = ":" + failing_payload,
            expected_message = expected_message,
        )

    # The union of the bundled plugins' raw content. `plugins` go through the stamp class transition, `deps` come as they
    # are, and both land in one provider. A target without `DistContentInfo` is refused at the attribute.
    second_library = name + "_second_library"
    _fake_library(name = second_library)
    plugin_contents = [name + "_plugin_content_first", name + "_plugin_content_second", name + "_plugin_content_frontend"]
    _fake_content(name = plugin_contents[0], modules = [":" + packed_owner], library = ":" + library)
    _fake_content(name = plugin_contents[1], modules = [":" + packed_owner, ":" + raw_owner], library = ":" + second_library)
    _fake_content(name = plugin_contents[2], modules = [":" + raw_owner])
    plugin_content = name + "_plugin_content"
    dist_plugin_content(
        name = plugin_content,
        plugins = [":" + plugin_contents[0], ":" + plugin_contents[1]],
        deps = [":" + plugin_contents[2]],
        stamp_class = "",
    )
    tests.append(plugin_content + "_test")
    _plugin_content_test(
        name = tests[-1],
        target_under_test = ":" + plugin_content,
        plugins = [":" + content for content in plugin_contents],
    )
    refused_plugin_content = name + "_refused_plugin_content"
    dist_plugin_content(
        name = refused_plugin_content,
        plugins = [":" + raw_owner],
        stamp_class = "",
        tags = ["manual"],
    )
    tests.append(refused_plugin_content + "_test")
    _expected_failure_test(
        name = tests[-1],
        target_under_test = ":" + refused_plugin_content,
        expected_message = "does not have mandatory providers",
    )

    fixture = name + "_tool"
    _tool_fixture(name = fixture, tags = ["manual"])
    repository_files = [name + "_repository_core.xml"]
    for file in repository_files:
        fixture_file(name = file + "_file", out = file, content = "{}\n", tags = ["manual"])
    repository = name + "_runtime_module_repository"
    dist_runtime_module_repository(
        name = repository,
        platform_payload = ":" + payload,
        core_module = "test.core",
        core_descriptor = ":" + repository_files[0],
        first_jars = [],
        last_jars = ["ext/nested.jar"],
        tags = ["manual"],
    )
    tests.append(repository + "_test")
    _runtime_module_repository_test(
        name = tests[-1],
        target_under_test = ":" + repository,
        payload = ":" + payload,
        core_descriptor = ":" + repository_files[0],
    )

    # The platform jar rule refuses a named jar that the payload does not pack, and a library-only jar outside `last_jars`.
    for case, first_jars, last_jars, expected_message in [
        ("unknown_jar", ["missing.jar"], ["ext/nested.jar"], "the platform jar order names missing.jar, but the payload does not pack it"),
        ("unplaced_library_jar", [], [], "ext/nested.jar has no module and so no sort key, but the platform jar order does not name it in last"),
    ]:
        failing_repository = repository + "_" + case
        dist_runtime_module_repository(
            name = failing_repository,
            platform_payload = ":" + payload,
            core_module = "test.core",
            core_descriptor = ":" + repository_files[0],
            first_jars = first_jars,
            last_jars = last_jars,
            tags = ["manual"],
        )
        tests.append(failing_repository + "_test")
        _expected_failure_test(
            name = tests[-1],
            target_under_test = ":" + failing_repository,
            expected_message = expected_message,
        )

    production = [name + "_component_first", name + "_component_second"]
    for component in production:
        _fake_component(name = component, component_name = component)
    distribution = name + "_distribution"
    intellij_components_dist(
        name = distribution,
        composer = ":" + fixture,
        components = [":" + component for component in production],
        platform_prefix = "idea",
        expect_components = production,
        tags = ["manual"],
    )
    tests.append(distribution + "_test")
    _distribution_groups_test(
        name = tests[-1],
        target_under_test = ":" + distribution,
        production = [":" + component for component in production],
    )

    # The stamps table has a line for each component with `DistPluginStampsInfo`, in module order.
    stamped = {
        name + "_stamped_z": {"compatible_build_range": "EXACT", "version_suffix": "-IJ"},
        name + "_stamped_a": {"version_suffix": "-mac-arm64"},
    }
    for component, facts in stamped.items():
        _fake_component(name = component, component_name = component, stamped = True, **facts)
    stamped_distribution = name + "_stamped_distribution"
    intellij_components_dist(
        name = stamped_distribution,
        composer = ":" + fixture,
        components = [":" + component for component in list(stamped) + production],
        platform_prefix = "idea",
        expect_components = list(stamped) + production,
        tags = ["manual"],
    )
    tests.append(stamped_distribution + "_test")
    _plugin_stamps_test(
        name = tests[-1],
        target_under_test = ":" + stamped_distribution,
        expected = "%s_stamped_a\t-mac-arm64\t\n%s_stamped_z\t-IJ\tEXACT\n" % (name, name),
    )

    # The sibling vmoptions file of an export, flat and with the home in `Contents`, and the lines and the distributions
    # that the rule refuses.
    for suffix, prefix in [("", ""), ("_contents", "Contents")]:
        sibling = name + "_sibling_distribution" + suffix
        intellij_components_dist(
            name = sibling,
            composer = ":" + fixture,
            components = [":" + component for component in production],
            platform_prefix = "idea",
            expect_components = production,
            sibling_vm_options = ["-Da=1", "-Dexport=${EXPORT}/x"],
            output_base = "/output-base",
            home_prefix = prefix,
            tags = ["manual"],
        )
        tests.append(sibling + "_test")
        _sibling_vm_options_test(name = tests[-1], target_under_test = ":" + sibling, home_prefix = prefix)
    for suffix, local_launch, lines, output_base, expected_message in [
        ("local_launch", True, ["-Da=1"], "", "a local launch has no export, so it takes no sibling_vm_options"),
        ("line_break", False, ["-Da=1\n-Db=2"], "", "a sibling vmoptions line must be one JVM option"),
        ("empty_line", False, [""], "", "a sibling vmoptions line must be one JVM option"),
        ("no_output_base", False, ["-Dexport=${EXPORT}"], "", "names ${EXPORT}, so output_base is required"),
    ]:
        refused = "%s_sibling_%s" % (name, suffix)
        intellij_components_dist(
            name = refused,
            composer = ":" + fixture,
            components = [":" + component for component in production],
            platform_prefix = "idea",
            expect_components = production,
            local_launch = local_launch,
            sibling_vm_options = lines,
            output_base = output_base,
            tags = ["manual"],
        )
        tests.append(refused + "_test")
        _expected_failure_test(name = tests[-1], target_under_test = ":" + refused, expected_message = expected_message)

    # The replacement files and trees of an export, and the replacements that the rule refuses.
    replacement_tree = name + "_replacement_tree"
    _fake_tree(name = replacement_tree, tags = ["manual"])
    replaced = name + "_replaced_distribution"
    intellij_components_dist(
        name = replaced,
        composer = ":" + fixture,
        components = [":" + component for component in production],
        platform_prefix = "idea",
        expect_components = production,
        replacement_files = {"lib/a.txt": ":" + fixture + ".data"},
        replacement_trees = [":" + replacement_tree],
        tags = ["manual"],
    )
    tests.append(replaced + "_test")
    _replacements_test(
        name = tests[-1],
        target_under_test = ":" + replaced,
        destination = "lib/a.txt",
        replacement = ":" + fixture + ".data",
        tree = ":" + replacement_tree,
    )
    for suffix, local_launch, files, trees, expected_message in [
        ("local_launch", True, {"lib/a.txt": ":" + fixture + ".data"}, [], "a local launch copies no component file, so it takes no replacement"),
        ("two_files", False, {"lib/a.txt": ":" + production[0]}, [], "the replacement of 'lib/a.txt' must be exactly one file"),
        ("file_tree", False, {}, [":" + fixture + ".data"], "must give exactly one directory"),
    ]:
        refused = "%s_replacement_%s" % (name, suffix)
        intellij_components_dist(
            name = refused,
            composer = ":" + fixture,
            components = [":" + component for component in production],
            platform_prefix = "idea",
            expect_components = production,
            local_launch = local_launch,
            replacement_files = files,
            replacement_trees = trees,
            tags = ["manual"],
        )
        tests.append(refused + "_test")
        _expected_failure_test(name = tests[-1], target_under_test = ":" + refused, expected_message = expected_message)

    packed_component = name + "_packed_component"
    intellij_packed_jars_component(
        name = packed_component,
        collector = ":" + fixture,
        component_name = "platform",
        platform_prefix = "idea",
        target_platform = "linux_x64",
        platform_payload = ":" + payload,
        tags = ["manual"],
    )
    tests.append(packed_component + "_test")
    _packed_component_test(
        name = tests[-1],
        target_under_test = ":" + packed_component,
        packed = ":" + packed,
        nested = ":" + nested,
        natives = ":" + natives,
    )

    build_txt = name + "_build_txt"
    fixture_file(name = build_txt, out = build_txt + ".txt", content = "IU\n", tags = ["manual"])
    for case, main_class in [("resources", "com.intellij.idea.Main"), ("files", "")]:
        files_component = name + "_" + case + "_component"
        intellij_packed_jars_component(
            name = files_component,
            collector = ":" + fixture,
            component_name = "platform_" + case,
            platform_prefix = "idea",
            target_platform = "linux_x64",
            files = {"build.txt": ":" + build_txt},
            main_class = main_class,
            tags = ["manual"],
        )
        tests.append(files_component + "_test")
        _files_component_test(name = tests[-1], target_under_test = ":" + files_component, main_class = main_class)

    # An unpacked archive below one directory, beside an explicit file, with and without an executable list. Then the
    # inputs that the rule refuses: a destination that both an explicit file and the archive place, an executable value
    # that names no archive file, and an executable list that names no directory of an archive.
    runtime_list = {"runtime": _UNPACKED_ARCHIVE_EXECUTABLE_LIST}
    for suffix, lists in [("", runtime_list), ("_without_executable_list", {})]:
        archive_component = name + "_unpacked_archive_component" + suffix
        intellij_packed_jars_component(
            name = archive_component,
            collector = ":" + fixture,
            component_name = "platform_assets",
            platform_prefix = "idea",
            target_platform = "linux_x64",
            files = {"build.txt": ":" + build_txt},
            unpacked_archives = {_UNPACKED_ARCHIVE: "runtime"},
            unpacked_archive_executables = ["runtime/bin/tool", "runtime/lib/"],
            unpacked_archive_executable_lists = lists,
            tags = ["manual"],
        )
        tests.append(archive_component + "_test")
        _unpacked_archive_component_test(name = tests[-1], target_under_test = ":" + archive_component, executable_list = bool(lists))

    # The component leaves an excluded file out, also a file that the executable values and the executable list name. A path
    # that the archive does not have has no effect.
    excludes_component = name + "_unpacked_archive_excludes_component"
    intellij_packed_jars_component(
        name = excludes_component,
        collector = ":" + fixture,
        component_name = "platform_assets",
        platform_prefix = "idea",
        target_platform = "linux_x64",
        unpacked_archives = {_UNPACKED_ARCHIVE: "runtime"},
        unpacked_archive_excludes = ["runtime/lib/helper", "runtime/lib/absent"],
        unpacked_archive_executables = ["runtime/bin/tool", "runtime/lib/helper"],
        unpacked_archive_executable_lists = runtime_list,
        tags = ["manual"],
    )
    tests.append(excludes_component + "_test")
    _unpacked_archive_excludes_test(name = tests[-1], target_under_test = ":" + excludes_component)
    foreign_exclude = name + "_unpacked_archive_foreign_exclude"
    intellij_packed_jars_component(
        name = foreign_exclude,
        collector = ":" + fixture,
        component_name = "platform_assets",
        platform_prefix = "idea",
        target_platform = "linux_x64",
        unpacked_archives = {_UNPACKED_ARCHIVE: "runtime"},
        unpacked_archive_excludes = ["lib/helper"],
        tags = ["manual"],
    )
    tests.append(foreign_exclude + "_test")
    _expected_failure_test(
        name = tests[-1],
        target_under_test = ":" + foreign_exclude,
        expected_message = "unpacked_archive_excludes names 'lib/helper', which is below no directory of unpacked_archives",
    )
    for case, files, executables, lists, message in [
        ("duplicate", {"runtime/bin/tool": ":" + build_txt}, [], runtime_list, "duplicate destination: runtime/bin/tool"),
        ("unknown_executable", {}, ["runtime/lib/sub"], runtime_list, "unpacked_archive_executables names 'runtime/lib/sub', which matches no file of unpacked_archives"),
        ("unknown_executable_directory", {}, ["runtime/bin/sub/"], runtime_list, "unpacked_archive_executables names 'runtime/bin/sub/', which matches no file of unpacked_archives"),
        (
            "unknown_executable_list",
            {},
            [],
            runtime_list | {"other": _UNPACKED_ARCHIVE_EXECUTABLE_LIST},
            "unpacked_archive_executable_lists names 'other', which is no directory of unpacked_archives",
        ),
    ]:
        refused = "%s_unpacked_archive_%s" % (name, case)
        intellij_packed_jars_component(
            name = refused,
            collector = ":" + fixture,
            component_name = "platform_assets",
            platform_prefix = "idea",
            target_platform = "linux_x64",
            files = files,
            unpacked_archives = {_UNPACKED_ARCHIVE: "runtime"},
            unpacked_archive_executables = executables,
            unpacked_archive_executable_lists = lists,
            tags = ["manual"],
        )
        tests.append(refused + "_test")
        _expected_failure_test(name = tests[-1], target_under_test = ":" + refused, expected_message = message)

    tests.extend(_plugin_macro_tests(name))
    tests.extend(_derived_rows_tests(name))
    _resolve_module_labels_test(name = name + "_resolve_module_labels_test")
    tests.append(name + "_resolve_module_labels_test")
    content_module_jar_test_suite(name = name + "_production")
    tests.append(name + "_production")
    native.test_suite(name = name, tests = tests)
