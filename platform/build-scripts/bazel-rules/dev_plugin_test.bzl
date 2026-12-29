"""Analysis tests for the directly packed plugin component of `dev_plugin.bzl`."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts", "unittest")
load("@rules_java//java:defs.bzl", "JavaInfo", "java_common", "java_import")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load(":content_module_jar.bzl", "ContentModuleJarInfo", "content_module_jar", "content_module_jar_target_name")
load(":dev_plugin.bzl", "DistRuntimeLayoutInfo", "dev_plugin", "dev_plugin_platforms")
load(":dist_content.bzl", "DistContentInfo")
load(":dist_plugin.bzl", "dist_plugin", "dist_plugin_component_target_name")
load(
    ":dist_plugin_descriptor.bzl",
    "DistPluginClasspathDescriptorInfo",
    "DistPluginDescriptorInfo",
    "DistPluginStampsInfo",
    "dist_plugin_descriptor",
    "dist_plugin_descriptor_group",
    "dist_plugin_descriptor_target_name",
)
load(":intellij_dist.bzl", "DistPlacementInfo", "IntellijDevComponentInfo")
load(":native_files_signing.bzl", "native_files_signing")
load(":test_fixtures.bzl", "fixture_file")

# The application info of the fixture product, an EAP product without a release date.

# The suite's package and name are fixed: a test rule's configuration names the product info target by label.
_PACKAGE = "//platform/build-scripts/bazel-rules/dev-plugin-tests"
_SUITE = "dev_plugin_tests"
_STAMP_CLASS_FLAG = str(Label("//build:dist_stamp_class"))
_TRACE_SPANS = str(Label("//platform/build-scripts/bazel-rules:trace_spans"))
_SIGNING = str(Label("//platform/build-scripts/bazel-rules:native_files_signing"))
_SIGNING_CREDENTIALS = str(Label("//platform/build-scripts/bazel-rules:native_files_signing_credentials"))

# The signing of the overlay test. `config_settings` takes a fixed label, so the suite declares the target under this name.
_SIGNING_FIXTURE = "dev_plugin_test_signing"
_EMPTY_JAR = "PK\005\006" + ("\000" * 18)
_MAIN_MODULE = "test.dev.plugin"
_SPLIT_MODULE = "test.dev.split"
_MEMBER_MODULE = "test.dev.member"
_MODE_MODULE = "test.dev.mode"
_TEST_MODULE = "test.dev.tests"

def _fixture_module_impl(ctx):
    jar = ctx.outputs.jar
    ctx.actions.write(jar, _EMPTY_JAR)
    return [
        DefaultInfo(files = depset([jar])),
        _KtJvmInfo(all_output_jars = [jar], module_name = ctx.attr.module_name),
    ]

_fixture_module = rule(
    implementation = _fixture_module_impl,
    attrs = {
        "deps": attr.label_list(),
        "module_name": attr.string(mandatory = True),
    },
    outputs = {"jar": "%{name}.jar"},
)

def _fixture_jar_impl(ctx):
    ctx.actions.write(ctx.outputs.jar, _EMPTY_JAR)
    return [DefaultInfo(files = depset([ctx.outputs.jar]))]

_fixture_jar = rule(implementation = _fixture_jar_impl, outputs = {"jar": "%{name}.jar"})

def _fixture_library_impl(ctx):
    jars = ctx.files.jars
    return [
        DefaultInfo(files = depset(jars)),
        java_common.merge([JavaInfo(output_jar = jar, compile_jar = jar) for jar in jars]),
    ]

_fixture_library = rule(
    implementation = _fixture_library_impl,
    attrs = {"jars": attr.label_list(allow_files = [".jar"])},
)

def _fixture_xml_impl(ctx):
    ctx.actions.write(ctx.outputs.xml, "<idea-plugin/>\n")
    return [DefaultInfo(files = depset([ctx.outputs.xml]))]

_fixture_xml = rule(implementation = _fixture_xml_impl, outputs = {"xml": "%{name}.xml"})

def _fixture_script_impl(ctx):
    ctx.actions.write(ctx.outputs.script, "#!/bin/sh\n")
    return [DefaultInfo(files = depset([ctx.outputs.script]))]

_fixture_script = rule(implementation = _fixture_script_impl, outputs = {"script": "%{name}.sh"})

def _fixture_resources_impl(ctx):
    """Two files below `<name>.source-root`, the directory a copy takes, and one outside it."""
    first = ctx.actions.declare_file(ctx.label.name + ".source-root/first.txt")
    second = ctx.actions.declare_file(ctx.label.name + ".source-root/nested/second.txt")
    outside = ctx.actions.declare_file(ctx.label.name + ".outside.txt")
    for output in [first, second, outside]:
        ctx.actions.write(output, output.basename + "\n")
    return [DefaultInfo(files = depset([first, second, outside]))]

_fixture_resources = rule(implementation = _fixture_resources_impl)

def _fixture_tree_impl(ctx):
    """`count` directory artifacts, as an action such as the Jupyter frontend writes one, and `extra_file` beside them."""

    # A Windows build agent has no bash, so each tree is an empty archive that the zipper extracts.
    archive = ctx.actions.declare_file(ctx.label.name + ".empty.zip")
    ctx.actions.write(archive, _EMPTY_JAR)
    outputs = []
    for index in range(ctx.attr.count):
        tree = ctx.actions.declare_directory(ctx.label.name + "/tree-%d" % index)
        ctx.actions.run(
            executable = ctx.executable._zipper,
            arguments = ["x", archive.path, "-d", tree.path],
            inputs = [archive],
            outputs = [tree],
            mnemonic = "FixtureTree",
        )
        outputs.append(tree)
    if ctx.attr.extra_file:
        extra = ctx.actions.declare_file(ctx.label.name + ".extra.txt")
        ctx.actions.write(extra, "")
        outputs.append(extra)
    return [DefaultInfo(files = depset(outputs))]

_fixture_tree = rule(
    implementation = _fixture_tree_impl,
    attrs = {
        "count": attr.int(default = 1),
        "extra_file": attr.bool(),
        "_zipper": attr.label(default = "@bazel_tools//tools/zip:zipper", executable = True, cfg = "exec"),
    },
)

def _with_short_path(argument, inputs):
    """A `library=` or `module=` flag with the file's short path, so two configurations of one jar compare equal."""
    if not argument.startswith("library=") and not argument.startswith("module="):
        return argument
    key, _, path = argument.partition("=")
    for file in inputs:
        if file.path == path:
            return key + "=" + file.short_path
    return argument

def _pack_action(actions, basename):
    matches = [action for action in actions if [file for file in action.outputs.to_list() if file.basename == basename]]
    if len(matches) != 1:
        fail("expected one action that writes %s, got %d" % (basename, len(matches)))
    return matches[0]

def _dev_plugin_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    component = target[IntellijDevComponentInfo]
    groups = target[OutputGroupInfo]
    actions = analysistest.target_actions(env)

    # The component packs no jar. The descriptor jars target packs the jar of the main module, see
    # `_dev_plugin_descriptor_jars_test`, and the inputs target packs the two other jars, see `_dev_plugin_inputs_test`.
    asserts.equals(env, [], [action for action in actions if action.mnemonic == "PackPluginJar"])
    collects = [action for action in actions if action.mnemonic == "CollectDevPluginComponent"]
    asserts.equals(env, 1, len(collects))

    # The component is neutral and states no product.
    collect = collects[0]
    asserts.true(env, "--platform-neutral" in collect.argv)
    asserts.false(env, [argument for argument in collect.argv if argument.startswith("--platform-prefix")])
    asserts.true(env, "--kind=" + _MAIN_MODULE in collect.argv)
    asserts.equals(env, [], [argument for argument in collect.argv if argument.startswith("--platform=")])
    asserts.equals(env, _MAIN_MODULE, component.name)
    asserts.equals(env, [component.plugin_classpath_part], groups.dist_plugin_classpath.to_list())
    asserts.equals(env, 4, len(groups.file_metadata.to_list()))
    asserts.equals(env, 4 if ctx.attr.spans else 0, len(groups.trace_spans.to_list()))

    # The payload holds the three packed jars, the reused content module jar, the copied script and the two files of the
    # copied directory. The file outside the prefix is not copied.
    # Files are compared by short path: the test's own attributes are configured with the test, and the component's
    # inputs with the reset, so the same jar arrives as two `File` objects.
    payload = component.payload.to_list()
    payload_paths = [file.short_path for file in payload]
    content = ctx.attr.content_jar[ContentModuleJarInfo]
    asserts.equals(env, 7, len(payload))
    asserts.true(env, content.jar.short_path in payload_paths)
    helper = ctx.file.helper
    asserts.true(env, helper.short_path in payload_paths)
    resources = {file.basename: file for file in ctx.attr.resources[DefaultInfo].files.to_list()}
    asserts.true(env, resources["first.txt"].short_path in payload_paths)
    asserts.true(env, resources["second.txt"].short_path in payload_paths)
    asserts.false(env, resources[ctx.attr.resources.label.name + ".outside.txt"].short_path in payload_paths)
    for file in payload:
        asserts.true(env, file in collect.inputs.to_list(), file.path)

    module_jars = [module[_KtJvmInfo].all_output_jars[0] for module in ctx.attr.modules]
    library_jars = ctx.attr.library[JavaInfo].transitive_runtime_jars.to_list()

    # The three jars are payload of the component, at the path the component would give them.
    for basename in ["dev-plugin.jar", "tests.jar", "foo.jar"]:
        placed = [file for file in payload if file.basename == basename]
        asserts.equals(env, 1, len(placed), basename)
        asserts.true(env, placed[0].short_path.endswith("/" + target.label.name + "/lib/" + basename), placed[0].short_path)

    # The component has no stamp class, so its incoming transition drops the product that the test sets. Its compiled
    # inputs, its descriptor and the component itself then share the neutral configuration, and no product packs it
    # again. The roots are compared, and not tested for `-ST-`: under an analysis test the neutral configuration still
    # carries the analysis-test marker and therefore a hash of its own.
    component_root = component.manifest.root.path
    for file in payload:
        if not file.is_source:
            asserts.equals(env, component_root, file.root.path, file.path)
    reused = [jar for jar in payload if jar.short_path == content.jar.short_path]
    asserts.equals(env, 1, len(reused))
    asserts.equals(env, component_root, reused[0].root.path, reused[0].path)
    copied_helper = [file for file in payload if file.short_path == helper.short_path]
    asserts.equals(env, 1, len(copied_helper))
    asserts.equals(env, component_root, copied_helper[0].root.path, copied_helper[0].path)

    # The collector spec names every jar with its destination and the ready classpath descriptor. The jars come in
    # `classpath_jars` order, which puts the reused jar first here.
    specs = [action for action in actions if [file for file in action.outputs.to_list() if file.basename.endswith(".packed.json")]]
    asserts.equals(env, 1, len(specs))
    spec = json.decode(specs[0].content)
    asserts.equals(env, 1, spec["version"])
    asserts.equals(env, "plugins/dev-plugin", spec["pluginDirectory"])
    asserts.true(env, spec["descriptor"].endswith(_MAIN_MODULE + ".plugin.classpath.xml"), spec["descriptor"])
    asserts.equals(env, ["lib/member.jar", "lib/dev-plugin.jar", "lib/foo.jar", "lib/tests.jar"], [jar["destination"] for jar in spec["jars"]])
    asserts.equals(env, reused[0].path, spec["jars"][0]["source"])

    # The metadata is compared by its repository-relative tail. From the ultimate root the community rules are an
    # external repository: its `short_path` starts with `../community+/`, while `path` holds `external/community+/`.
    metadata_tail = content.metadata.short_path.removeprefix("../")
    asserts.true(env, spec["jars"][0]["metadata"].endswith("/" + metadata_tail), spec["jars"][0]["metadata"])

    # The copies come sorted by destination. The directory copy expands to one record per file below the prefix. A copy
    # states no mode: the spec states `executables`, and the placement marks the placed files that a pattern matches,
    # in every copy kind. No action copies a byte: the source is the file itself.
    asserts.equals(env, ["bin/helper.sh", "helpers/first.txt", "helpers/nested/second.txt"], [copy["destination"] for copy in spec["files"]])
    asserts.equals(env, [["destination", "source"]] * 3, [sorted(copy.keys()) for copy in spec["files"]])
    asserts.equals(env, ["bin/*.sh", "helpers/{nested/**,none}"], spec["executables"])
    asserts.equals(
        env,
        ["plugins/dev-plugin/bin/helper.sh", "plugins/dev-plugin/helpers/nested/second.txt"],
        target[DistPlacementInfo].executables,
    )
    asserts.equals(env, copied_helper[0].path, spec["files"][0]["source"])
    asserts.true(env, spec["files"][1]["source"].endswith("/" + resources["first.txt"].short_path.removeprefix("../")), spec["files"][1]["source"])
    asserts.true(env, spec["files"][2]["source"].endswith("/" + resources["second.txt"].short_path.removeprefix("../")), spec["files"][2]["source"])
    asserts.equals(env, [], [action for action in actions if action.mnemonic not in ["PackPluginJar", "CollectDevPluginComponent", "FileWrite"]])

    # The layout part states the jars in `classpath_jars` order and keeps the merge order of their members. So the reused
    # jar comes first here, marked, with the members its own target merged.
    layout = target[DistRuntimeLayoutInfo]
    asserts.equals(env, spec["descriptor"], layout.descriptor.path)
    parts = [action for action in actions if layout.part in action.outputs.to_list()]
    asserts.equals(env, 1, len(parts))
    part = json.decode(parts[0].content)
    asserts.equals(env, [_MAIN_MODULE, "plugins/dev-plugin", "plugin", layout.descriptor.path], [part[key] for key in ["descriptorModule", "directory", "order", "descriptor"]])
    asserts.false(env, "version" in part)
    asserts.equals(env, ["lib/member.jar", "lib/dev-plugin.jar", "lib/foo.jar", "lib/tests.jar"], [jar["destination"] for jar in part["jars"]])
    asserts.equals(env, [True, False, False, False], [jar.get("reused", False) for jar in part["jars"]])
    main_members = part["jars"][1]["members"]
    asserts.equals(env, [None, _MAIN_MODULE, _SPLIT_MODULE], [member.get("module") for member in main_members])
    asserts.equals(env, _PACKAGE + ":" + ctx.attr.library.label.name, main_members[0]["library"])
    asserts.equals(env, len(library_jars), len(main_members[0]["jars"]))
    for jar, path in zip(library_jars, main_members[0]["jars"]):
        asserts.true(env, path.endswith("/" + jar.short_path.removeprefix("../")), path)
    single = part["jars"][2]["members"]
    asserts.equals(env, [_PACKAGE + ":foo-1.2.3.jar"], [member["library"] for member in single])
    asserts.true(env, single[0]["jars"][0].endswith("/" + ctx.file.single_jar.short_path.removeprefix("../")), single[0]["jars"])
    asserts.equals(env, [{"module": _TEST_MODULE}], part["jars"][3]["members"])
    asserts.equals(env, [{"module": module} for module in content.member_modules], part["jars"][0]["members"])

    # The raw content: every merged module jar, the members of the reused content module jar, and every library the
    # plugin names, the jar file token included. Neutral, like the packed inputs and the component itself.
    raw_content = target[DistContentInfo]
    asserts.equals(
        env,
        sorted([jar.short_path for jar in module_jars] + [ctx.file.test_jar.short_path] + [jar.short_path for jar in content.member_jars]),
        sorted([jar.short_path for jar in raw_content.module_jars.to_list()]),
    )
    raw_libraries = {entry.label: [jar.short_path for jar in entry.jars] for entry in raw_content.library_jars.to_list()}
    asserts.equals(env, sorted([str(ctx.attr.library.label), str(ctx.attr.single_jar.label)]), sorted(raw_libraries.keys()))
    asserts.equals(env, [jar.short_path for jar in library_jars], raw_libraries[str(ctx.attr.library.label)])
    asserts.equals(env, [ctx.file.single_jar.short_path], raw_libraries[str(ctx.attr.single_jar.label)])
    for file in raw_content.module_jars.to_list():
        asserts.equals(env, component_root, file.root.path, file.path)
    return analysistest.end(env)

def _dev_plugin_descriptor_jars_test_impl(ctx):
    """The descriptor jars target packs the jar of the main module with the patched descriptor.

    The flag file names the distribution name, the patch, the modules in order, then the library, as `JarPackager`
    orders the jar.
    """
    env = analysistest.begin(ctx)
    packs = [action for action in analysistest.target_actions(env) if action.mnemonic == "PackPluginJar"]
    asserts.equals(env, ["dev-plugin.jar"], [file.basename for action in packs for file in action.outputs.to_list() if file.extension == "jar"])
    main = _pack_action(packs, "dev-plugin.jar")
    module_jars = [module[_KtJvmInfo].all_output_jars[0] for module in ctx.attr.modules]
    library_jars = ctx.attr.library[JavaInfo].transitive_runtime_jars.to_list()
    main_argv = [_with_short_path(argument, main.inputs.to_list()) for argument in main.argv[1:]]
    asserts.true(env, main_argv[0].startswith("output=") and main_argv[0].endswith("/lib/dev-plugin.jar"), main_argv[0])
    asserts.true(env, main_argv[1].startswith("metadata-file=") and main_argv[1].endswith("/lib/dev-plugin.jar.json"), main_argv[1])
    rest = main_argv[2:]
    if ctx.attr.spans:
        asserts.true(env, rest[0].startswith("trace-file=") and rest[0].endswith("/lib/dev-plugin.spans.json"), rest[0])
        rest = rest[1:]
    asserts.equals(env, "merge-entities=true", rest[0])
    asserts.true(env, rest[1].startswith("patch=META-INF/plugin.xml=") and rest[1].endswith(_MAIN_MODULE + ".plugin.xml"), rest[1])
    rest = rest[2:]
    expected = ["module=" + jar.short_path for jar in module_jars] + ["library=" + jar.short_path for jar in library_jars]
    asserts.equals(env, expected, rest)

    return analysistest.end(env)

_DESCRIPTOR_JARS_ATTRS = {
    "library": attr.label(mandatory = True, providers = [JavaInfo]),
    "modules": attr.label_list(mandatory = True, providers = [_KtJvmInfo]),
    "spans": attr.bool(),
}

_dev_plugin_descriptor_jars_test = analysistest.make(
    _dev_plugin_descriptor_jars_test_impl,
    attrs = _DESCRIPTOR_JARS_ATTRS,
    config_settings = {_STAMP_CLASS_FLAG: "monolith"},
)

_dev_plugin_descriptor_jars_spans_test = analysistest.make(
    _dev_plugin_descriptor_jars_test_impl,
    attrs = _DESCRIPTOR_JARS_ATTRS,
    config_settings = {_STAMP_CLASS_FLAG: "monolith", _TRACE_SPANS: True},
)

def _dev_plugin_inputs_test_impl(ctx):
    """The inputs target packs every jar without the main module, in the neutral configuration.

    It declares each jar below the name of the component, so a jar keeps the path the component gave it before.
    """
    env = analysistest.begin(ctx)
    packs = [action for action in analysistest.target_actions(env) if action.mnemonic == "PackPluginJar"]
    asserts.equals(env, ["foo.jar", "tests.jar"], sorted([file.basename for action in packs for file in action.outputs.to_list() if file.extension == "jar"]))
    for action in packs:
        jar = [file for file in action.outputs.to_list() if file.extension == "jar"][0]
        asserts.true(env, jar.short_path.endswith("/" + ctx.attr.component_name + "/lib/" + jar.basename), jar.short_path)

    # A jar that merges a test-only module takes its test jar and the writer flags of every other jar. Its one source
    # is a module output, whose manifest survives without a flag. It has no directory entries.
    tests_pack = _pack_action(packs, "tests.jar")
    tests_argv = [_with_short_path(argument, tests_pack.inputs.to_list()) for argument in tests_pack.argv[1:]]
    tests_flags = [argument for argument in tests_argv if not argument.startswith(("output=", "metadata-file=", "trace-file=", "module="))]
    asserts.equals(env, ["merge-entities=true"], tests_flags)
    asserts.equals(env, ["module=" + ctx.file.test_jar.short_path], [argument for argument in tests_argv if argument.startswith("module=")])

    # A jar file token is one archive: the jar takes that file and nothing else.
    single = _pack_action(packs, "foo.jar")
    single_libraries = [argument for argument in single.argv if argument.startswith("library=")]
    asserts.equals(env, 1, len(single_libraries))
    asserts.true(env, single_libraries[0].endswith("/foo-1.2.3.jar"), single_libraries[0])
    asserts.equals(env, [], [argument for argument in single.argv if argument.startswith("module=") or argument.startswith("patch=")])

    return analysistest.end(env)

_dev_plugin_inputs_test = analysistest.make(
    _dev_plugin_inputs_test_impl,
    attrs = {
        "component_name": attr.string(mandatory = True),
        "test_jar": attr.label(mandatory = True, allow_single_file = [".jar"]),
    },
    config_settings = {_STAMP_CLASS_FLAG: "monolith"},
)

def _overlay_inputs_test_impl(ctx):
    """With signing on, an `overlay=` line follows the `library=` line of each library jar of a packed jar: a jar of a
    library container, signed by the aspect, and a jar file token, signed by the inputs target. The overlay is an input,
    and its check is a validation output."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    packs = [action for action in analysistest.target_actions(env) if action.mnemonic == "PackPluginJar"]
    asserts.equals(env, 1, len(packs))
    argv = packs[0].argv[1:]
    inputs = [file.path for file in packs[0].inputs.to_list()]
    libraries = [argument for argument in argv if argument.startswith("library=")]
    asserts.equals(env, 2, len(libraries))
    for library in libraries:
        jar = library[len("library="):]
        following = argv[argv.index(library) + 1]
        name = jar.split("/")[-1]
        asserts.true(env, following.startswith("overlay=") and following.endswith("/%s.zip" % name), str(argv))
        asserts.true(env, following[len("overlay="):] in inputs, "the overlay %s is not an input" % following)
    checks = [file for file in target[OutputGroupInfo]._validation.to_list() if file.basename.endswith(".signatures")]
    asserts.equals(env, 2, len(checks))
    return analysistest.end(env)

_overlay_inputs_test = analysistest.make(
    _overlay_inputs_test_impl,
    config_settings = {
        _STAMP_CLASS_FLAG: "monolith",
        _SIGNING: str(Label(_PACKAGE + ":" + _SIGNING_FIXTURE)),
        _SIGNING_CREDENTIALS: "/credentials",
    },
)

_DEV_PLUGIN_ATTRS = {
    "content_jar": attr.label(mandatory = True, providers = [ContentModuleJarInfo]),
    "library": attr.label(mandatory = True, providers = [JavaInfo]),
    "modules": attr.label_list(mandatory = True, providers = [_KtJvmInfo]),
    "helper": attr.label(mandatory = True, allow_single_file = True),
    "resources": attr.label(mandatory = True),
    "single_jar": attr.label(mandatory = True, allow_single_file = [".jar"]),
    "spans": attr.bool(),
    "test_jar": attr.label(mandatory = True, allow_single_file = [".jar"]),
}

# The product flag alone, so the reset of the inputs target lands in the default configuration. A flag set to its
# default value explicitly is not the same configuration as one that leaves it out.
_dev_plugin_test = analysistest.make(
    _dev_plugin_test_impl,
    attrs = _DEV_PLUGIN_ATTRS,
    config_settings = {_STAMP_CLASS_FLAG: "monolith"},
)

_dev_plugin_spans_test = analysistest.make(
    _dev_plugin_test_impl,
    attrs = _DEV_PLUGIN_ATTRS,
    config_settings = {_STAMP_CLASS_FLAG: "monolith", _TRACE_SPANS: True},
)

def _tree_test_impl(ctx):
    """A destination in `tree_files` copies the one directory artifact of its label, and the collector walks it.

    The spec names the directory with `tree` and no mode. The directory is an input of the collector and part of the
    payload. No action of the component copies or lists it.
    """
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    actions = analysistest.target_actions(env)
    specs = [action for action in actions if [file for file in action.outputs.to_list() if file.basename.endswith(".packed.json")]]
    asserts.equals(env, 1, len(specs))
    copies = json.decode(specs[0].content)["files"]
    tree = ctx.attr.tree[DefaultInfo].files.to_list()[0]
    asserts.equals(env, ["bin/helper.sh", "web"], [copy["destination"] for copy in copies])
    asserts.equals(env, {"destination": "web", "source": copies[1]["source"], "tree": True}, copies[1])
    asserts.true(env, copies[1]["source"].endswith("/" + tree.short_path.removeprefix("../")), copies[1]["source"])
    asserts.equals(env, ["destination", "source"], sorted(copies[0].keys()))
    collects = [action for action in actions if action.mnemonic == "CollectDevPluginComponent"]
    asserts.equals(env, 1, len(collects))
    directories = [file for file in collects[0].inputs.to_list() if file.is_directory]
    asserts.equals(env, [copies[1]["source"]], [file.path for file in directories])
    payload = target[IntellijDevComponentInfo].payload.to_list()
    asserts.equals(env, [copies[1]["source"]], [file.path for file in payload if file.is_directory])
    return analysistest.end(env)

_tree_test = analysistest.make(
    _tree_test_impl,
    attrs = {"tree": attr.label(mandatory = True)},
    config_settings = {_STAMP_CLASS_FLAG: "monolith"},
)

def _mode_test_impl(ctx):
    """Under a frontend product the distribution places no jar of a module the leaf refuses for that mode.

    A jar whose every module is refused is not packed, and a reused jar of a refused module is not placed. A jar that
    merges a refused module with a kept one is packed whole. A jar that merges only libraries is not packed when every
    module that depends on them is refused.
    """
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    actions = analysistest.target_actions(env)
    specs = [action for action in actions if [file for file in action.outputs.to_list() if file.basename.endswith(".packed.json")]]
    asserts.equals(env, 1, len(specs))
    destinations = sorted([jar["destination"] for jar in json.decode(specs[0].content)["jars"]])
    asserts.equals(env, sorted(ctx.attr.expected_destinations), destinations)

    # The leaf embeds every content module, so its bytes read no mode. The jar of the main module then packs without
    # the mode, in another configuration than the component of the frontend. A target of `extra_file_targets` also
    # builds without the mode, so a frontend product does not compile a native file again.
    payload = target[IntellijDevComponentInfo].payload.to_list()
    expected_files = [destination.split("/")[-1] for destination in ctx.attr.expected_destinations] + ctx.attr.expected_copies
    asserts.equals(env, sorted(expected_files), sorted([file.basename for file in payload]))
    component_root = target[IntellijDevComponentInfo].manifest.root.path
    for file in payload:
        asserts.false(env, component_root == file.root.path, file.path)
    return analysistest.end(env)

_mode_test = analysistest.make(
    _mode_test_impl,
    attrs = {
        "expected_copies": attr.string_list(mandatory = True),
        "expected_destinations": attr.string_list(mandatory = True),
    },
    config_settings = {_STAMP_CLASS_FLAG: "frontend"},
)

_BUILD_SETTINGS = "//platform/build-scripts/bazel-rules/ij-ide-build-settings:"

def _stamp_free_test_impl(ctx):
    """The leaf reads the checked-in `build.txt` and no installer stamp: no range, and no `no-remote-cache`."""
    env = analysistest.begin(ctx)
    declaration = analysistest.target_under_test(env)[DistPluginDescriptorInfo]._declaration
    action = declaration.actions[0]
    flags = [flag for flag, _ in action.parameters]
    for flag in ["--compatible-build-range", "--version-suffix", "--eap"]:
        asserts.false(env, flag in flags, "the leaf states %s" % flag)
    build_number_files = [value for flag, value in action.parameters if flag == "--build-number-file"]
    asserts.equals(env, ["build.txt"], [file.basename for file in build_number_files])
    asserts.equals(env, build_number_files, [file for file in action.inputs if file.basename == "build.txt"])
    asserts.true(env, build_number_files[0].is_source, "the leaf reads a file that the build number flag writes")
    asserts.equals(env, {}, action.execution_requirements)
    return analysistest.end(env)

_stamp_free_test = analysistest.make(_stamp_free_test_impl)

# Every flag of an installer build. The leaf keeps the action of a build without them.
_installer_stamp_free_test = analysistest.make(
    _stamp_free_test_impl,
    config_settings = {
        str(Label(_BUILD_SETTINGS + "ide_build_number")): "271.4478.5",
        str(Label(_BUILD_SETTINGS + "ide_build_date_in_seconds")): "1798761600",
        str(Label(_BUILD_SETTINGS + "ide_git_revision")): "0123456789abcdef0123456789abcdef01234567",
        str(Label(_BUILD_SETTINGS + "ide_plugin_repository_artifacts_url")): "https://example.invalid/repository",
        str(Label(_BUILD_SETTINGS + "ij_plugin_force_exact_build_compatibility")): True,
    },
)

def _plugin_stamps_test_impl(ctx):
    """The leaf gives the facts of the published zip: the stated suffix, and the stated range, else `EXACT` for an exact version.

    Its descriptor states the suffix too. The facts read no flag, so an installer build gives the same ones.
    """
    env = analysistest.begin(ctx)
    leaf = analysistest.target_under_test(env)[DistPluginDescriptorInfo]
    stamps = leaf.plugin_stamps
    suffixes = [value for flag, value in leaf._declaration.actions[0].parameters if flag == "--version-suffix"]
    asserts.equals(env, [stamps.version_suffix] if stamps.version_suffix else [], suffixes)
    asserts.equals(env, ctx.attr.expected_version_suffix, stamps.version_suffix)
    asserts.equals(env, ctx.attr.expected_range, stamps.compatible_build_range)
    return analysistest.end(env)

_PLUGIN_STAMPS_ATTRS = {
    "expected_range": attr.string(),
    "expected_version_suffix": attr.string(),
}

_plugin_stamps_test = analysistest.make(_plugin_stamps_test_impl, attrs = _PLUGIN_STAMPS_ATTRS)

_installer_plugin_stamps_test = analysistest.make(
    _plugin_stamps_test_impl,
    attrs = _PLUGIN_STAMPS_ATTRS,
    config_settings = {str(Label(_BUILD_SETTINGS + "ij_plugin_force_exact_build_compatibility")): True},
)

def _component_plugin_stamps_test_impl(ctx):
    """A plugin component returns the `DistPluginStampsInfo` of its leaf."""
    env = analysistest.begin(ctx)
    stamps = analysistest.target_under_test(env)[DistPluginStampsInfo]
    asserts.equals(env, ("", ""), (stamps.version_suffix, stamps.compatible_build_range))
    return analysistest.end(env)

_component_plugin_stamps_test = analysistest.make(_component_plugin_stamps_test_impl)

def _classpath_descriptor_test_impl(ctx):
    env = analysistest.begin(ctx)
    classpath = analysistest.target_under_test(env)[DistPluginClasspathDescriptorInfo]
    leaf = ctx.attr.leaf[DistPluginDescriptorInfo]
    group = ctx.attr.descriptor_group
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "DistPluginClasspathDescriptor"]
    asserts.equals(env, "", classpath.stamp_class)
    asserts.equals(env, classpath.descriptor.owner, leaf.classpath_descriptor.owner)
    asserts.equals(env, classpath.descriptor.basename, leaf.classpath_descriptor.basename)
    asserts.equals(env, 1, len(actions))
    asserts.equals(env, [classpath.descriptor], actions[0].outputs.to_list())
    asserts.equals(env, 2, len(group[OutputGroupInfo]._dist_descriptor_metadata.to_list()))
    asserts.equals(env, [leaf.descriptor.basename], [file.basename for file in group[DefaultInfo].files.to_list()])
    return analysistest.end(env)

_CLASSPATH_DESCRIPTOR_TEST_ATTRS = {
    "descriptor_group": attr.label(mandatory = True),
    "leaf": attr.label(mandatory = True, providers = [DistPluginDescriptorInfo]),
}

_classpath_descriptor_frontend_test = analysistest.make(
    _classpath_descriptor_test_impl,
    attrs = _CLASSPATH_DESCRIPTOR_TEST_ATTRS,
    config_settings = {_STAMP_CLASS_FLAG: "frontend"},
)

_classpath_descriptor_monolith_test = analysistest.make(
    _classpath_descriptor_test_impl,
    attrs = _CLASSPATH_DESCRIPTOR_TEST_ATTRS,
    config_settings = {_STAMP_CLASS_FLAG: "monolith"},
)

def _expected_failure_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, ctx.attr.expected_message)
    return analysistest.end(env)

_FAILURE_ATTRS = {"expected_message": attr.string(mandatory = True)}

_failure_test = analysistest.make(
    _expected_failure_test_impl,
    expect_failure = True,
    attrs = _FAILURE_ATTRS,
    config_settings = {_STAMP_CLASS_FLAG: "monolith"},
)

def _refusals_test_impl(ctx):
    env = analysistest.begin(ctx)
    info = analysistest.target_under_test(env)[DistPluginDescriptorInfo]
    asserts.equals(env, ctx.attr.expected_modes, info.stamp_class_modes)
    return analysistest.end(env)

_refusals_test = analysistest.make(_refusals_test_impl, attrs = {"expected_modes": attr.string_list()})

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

def _stale_macro_test(name):
    """A stale module name in `jars` warns and declares no component. The descriptor is still declared.

    The case lives in this package, and not beside the other macro tests in `dist_content_test.bzl`, because the
    warning must not print in a dist analysis. Every dist loads the `bazel-rules` package for `:trace_spans`.
    """
    stale_owner = name + "_stale_owner"
    stale_source = name + "_stale_descriptor"
    _fixture_module(name = stale_owner, module_name = "intellij.test.stale")
    _fixture_xml(name = stale_source)
    dist_plugin(
        main_module = "intellij.test.stale",
        module_labels = {"intellij.test.stale": ":" + stale_owner},
        descriptor = stale_source,
        jars = {"lib/test-stale.jar": ["intellij.test.stale", "intellij.test.gone"]},
    )
    test = name + "_stale_test"
    _declaration_test(
        name = test,
        actual = json.encode([
            native.existing_rule("intellij.test.stale_dev_plugin") == None,
            native.existing_rule(dist_plugin_descriptor_target_name("intellij.test.stale")) != None,
        ]),
        expected = json.encode([True, True]),
    )
    return test

def _copies_macro_test(name, helper_token, resources_token, resources_prefix, tree_token):
    """`dist_plugin` forwards `files`, `file_prefixes`, `executables` and `tree_files` to the component it declares."""
    main_module = "intellij.test.copied"
    copied_owner = name + "_copied_owner"
    copied_source = name + "_copied_descriptor"
    _fixture_module(name = copied_owner, module_name = main_module)
    _fixture_xml(name = copied_source)
    files = {"bin/helper.sh": helper_token, "helpers": resources_token, "web": tree_token}
    file_prefixes = {"helpers": resources_prefix}
    executables = ["bin/helper.sh"]
    tree_files = ["web"]
    dist_plugin(
        main_module = main_module,
        module_labels = {main_module: ":" + copied_owner},
        descriptor = copied_source,
        jars = {"lib/test-copied.jar": [main_module]},
        files = files,
        file_prefixes = file_prefixes,
        executables = executables,
        tree_files = tree_files,
    )
    component = native.existing_rule(dist_plugin_component_target_name(main_module))
    test = name + "_copies_macro_test"
    _declaration_test(
        name = test,
        actual = json.encode([component["files"], component["file_prefixes"], component["executables"], component["tree_files"]]),
        expected = json.encode([files, file_prefixes, executables, tree_files]),
    )
    return test

def _extended_component_test_impl(ctx):
    """Checks `file_modes`, `archive_trees`, and `native_tree_paths` on `dev_plugin`."""
    env = analysistest.begin(ctx)
    actions = analysistest.target_actions(env)
    extracts = [action for action in actions if action.mnemonic == "ExtractPluginArchiveTree"]
    asserts.equals(env, 1, len(extracts))
    spec_actions = [action for action in actions if [file for file in action.outputs.to_list() if file.basename.endswith(".packed.json")]]
    asserts.equals(env, 1, len(spec_actions))
    spec = json.decode(spec_actions[0].content)
    files_by_dest = {entry["destination"]: entry for entry in spec["files"]}
    asserts.equals(env, "0755", files_by_dest["bin/run.sh"].get("mode"))
    placement = analysistest.target_under_test(env)[DistPlacementInfo]
    asserts.true(env, "plugins/dev-plugin/bin/run.sh" in placement.executables, "expected bin/run.sh in %s" % (placement.executables,))
    trees_by_dest = {entry["destination"]: entry for entry in spec["metadataTrees"]}
    asserts.equals(env, "tree", trees_by_dest["unpacked"]["root"])
    asserts.equals(env, False, trees_by_dest["unpacked"]["skipIfEmpty"])
    asserts.equals(env, "native", trees_by_dest["lib/native"]["root"])
    asserts.equals(env, True, trees_by_dest["lib/native"]["skipIfEmpty"])

    # An optional source tree without a file places nothing. A launch home cannot hold an empty directory.
    asserts.equals(env, [], [value for value in spec.values() if "absent" in json.encode(value)])
    return analysistest.end(env)

_extended_component_test = analysistest.make(_extended_component_test_impl)

def _platforms_test_impl(ctx):
    """Checks that `dev_plugin_platforms` passes `--platform=<platform>` to the collector."""
    env = analysistest.begin(ctx)
    actions = analysistest.target_actions(env)
    collect = [action for action in actions if action.mnemonic == "CollectDevPluginComponent"]
    asserts.equals(env, 1, len(collect))
    asserts.true(env, "--platform=" + ctx.attr.expected_platform in collect[0].argv, "expected --platform=%s in %s" % (ctx.attr.expected_platform, collect[0].argv))
    if ctx.attr.expected_jars:
        spec_actions = [action for action in actions if [file for file in action.outputs.to_list() if file.basename.endswith(".packed.json")]]
        asserts.equals(env, 1, len(spec_actions))
        spec = json.decode(spec_actions[0].content)
        jar_dests = sorted([entry["destination"] for entry in spec["jars"]])
        asserts.equals(env, sorted(ctx.attr.expected_jars), jar_dests)
    return analysistest.end(env)

_platforms_test = analysistest.make(
    _platforms_test_impl,
    attrs = {
        "expected_platform": attr.string(default = "linux_x64"),
        "expected_jars": attr.string_list(default = []),
    },
)

def _aspect_content_module_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    content = target[DistContentInfo]
    jar_basenames = [file.basename for file in content.module_jars.to_list()]
    asserts.true(env, ctx.attr.expected_jar in jar_basenames, "expected %s in %s" % (ctx.attr.expected_jar, jar_basenames))
    return analysistest.end(env)

_aspect_content_module_test = analysistest.make(
    _aspect_content_module_test_impl,
    attrs = {"expected_jar": attr.string(mandatory = True)},
)

def dev_plugin_test_suite(name):
    """Declares the packed plugin component tests.

    Args:
        name: the suite's name. It must be `dev_plugin_tests`, because the tests name targets of its package.
    """
    if name != _SUITE or native.package_name() != _PACKAGE.lstrip("/"):
        fail("dev_plugin_test_suite must be declared as '%s' in package '%s'" % (_SUITE, _PACKAGE))

    owner = name + "_owner"
    split = name + "_split"
    member = name + "_member"
    _fixture_module(name = owner, module_name = _MAIN_MODULE)
    _fixture_module(name = split, module_name = _SPLIT_MODULE)
    _fixture_module(name = member, module_name = _MEMBER_MODULE)

    # A test-only module, as the converter declares one: the component names its `.jar` output and stays not `testonly`.
    tests_lib = name + "_tests_test_lib"
    _fixture_module(name = tests_lib, module_name = _TEST_MODULE, testonly = True)
    test_module_jars = {":" + tests_lib + ".jar": _TEST_MODULE}
    content_module_jar(module = ":" + member)
    content_jar = content_module_jar_target_name(member)

    library = name + "_library"

    # A container token expands to every jar of the library. A jar file token names one archive.
    for jar in ["foo-1.2.3", "bar-2.0", "baz-1.0"]:
        _fixture_jar(name = jar)
    _fixture_library(name = library, jars = [":bar-2.0", ":baz-1.0"])
    library_token = _PACKAGE + ":" + library
    single_token = _PACKAGE + ":foo-1.2.3.jar"

    source = name + "_descriptor_source"
    _fixture_xml(name = source)
    dist_plugin_descriptor(
        main_module = _MAIN_MODULE,
        descriptor = ":" + source,
    )
    descriptor = ":" + dist_plugin_descriptor_target_name(_MAIN_MODULE)
    modules = {":" + owner: _MAIN_MODULE, ":" + split: _SPLIT_MODULE}

    # A published plugin with a suffix and an exact version, and one whose stated range wins over its exact version.
    exact_main_module = "test.dev.plugin.exact"
    dist_plugin_descriptor(
        main_module = exact_main_module,
        descriptor = ":" + source,
        version_suffix = "-IJ",
        exact_version = True,
    )
    stated_main_module = "test.dev.plugin.stated"
    dist_plugin_descriptor(
        main_module = stated_main_module,
        descriptor = ":" + source,
        compatible_build_range = "NEWER_WITH_SAME_BASELINE",
        exact_version = True,
    )

    classpath_main_module = "test.dev.plugin.classpath"
    dist_plugin_descriptor(
        main_module = classpath_main_module,
        descriptor = ":" + source,
        embed_content_modules = False,
        mode_refused_content_modules = {"frontend": [_MAIN_MODULE]},
    )
    classpath_leaf = ":" + dist_plugin_descriptor_target_name(classpath_main_module)
    classpath_target = classpath_leaf + "_classpath"
    classpath_groups = {}

    # These groups are only for analysis tests, because a frontend build embeds a module absent from this fixture XML.
    for mode in ["frontend", "monolith"]:
        group_name = name + "_classpath_" + mode + "_group"
        classpath_groups[mode] = ":" + group_name
        dist_plugin_descriptor_group(
            name = group_name,
            descriptors = [classpath_leaf],
            stamp_class = mode,
            tags = ["manual"],
        )

    # A single file copy and a directory copy. The filegroup stands for the package's `:dist_resources`, and the
    # prefix is the repository-relative directory the copy takes, as `source_tree_prefixes` of the chain states it.
    helper = name + "_helper"
    _fixture_script(name = helper)
    helper_token = _PACKAGE + ":" + helper + ".sh"
    resource_files = name + "_resource_files"
    _fixture_resources(name = resource_files)
    resources = name + "_resources"
    native.filegroup(name = resources, srcs = [":" + resource_files])
    resources_token = _PACKAGE + ":" + resources
    resources_prefix = native.package_name() + "/" + resource_files + ".source-root"

    # One directory artifact, two of them, and one with a regular file beside it.
    tree = name + "_tree"
    _fixture_tree(name = tree)
    tree_token = _PACKAGE + ":" + tree
    two_trees = name + "_two_trees"
    _fixture_tree(name = two_trees, count = 2)
    mixed_tree = name + "_mixed_tree"
    _fixture_tree(name = mixed_tree, extra_file = True)

    component = name + "_component"
    dev_plugin(
        name = component,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/dev-plugin",
        modules = modules,
        test_module_jars = test_module_jars,
        libraries = [library_token, single_token],
        content_module_jars = [":" + content_jar],
        jars = {
            "lib/dev-plugin.jar": [library_token, _MAIN_MODULE, _SPLIT_MODULE],
            "lib/foo.jar": [single_token],
            "lib/tests.jar": [_TEST_MODULE],
        },
        module_jar_paths = {_MEMBER_MODULE: "lib/member.jar"},
        classpath_jars = ["lib/member.jar", "lib/dev-plugin.jar", "lib/foo.jar", "lib/tests.jar"],
        files = {
            "bin/helper.sh": helper_token,
            "helpers": resources_token,
        },
        file_prefixes = {"helpers": resources_prefix},
        executables = ["bin/*.sh", "helpers/{nested/**,none}"],
    )
    tests = []
    tests.append(name + "_stamp_free_test")
    _stamp_free_test(name = tests[-1], target_under_test = descriptor)
    tests.append(name + "_installer_stamp_free_test")
    _installer_stamp_free_test(name = tests[-1], target_under_test = descriptor)
    for test_name, target, suffix, expected_range in [
        ("plain", descriptor, "", ""),
        ("exact", ":" + dist_plugin_descriptor_target_name(exact_main_module), "-IJ", "EXACT"),
        ("stated", ":" + dist_plugin_descriptor_target_name(stated_main_module), "", "NEWER_WITH_SAME_BASELINE"),
    ]:
        for prefix, test_rule in [("", _plugin_stamps_test), ("installer_", _installer_plugin_stamps_test)]:
            tests.append("%s_%s%s_plugin_stamps_test" % (name, prefix, test_name))
            test_rule(name = tests[-1], target_under_test = target, expected_version_suffix = suffix, expected_range = expected_range)
    tests.append(name + "_component_plugin_stamps_test")
    _component_plugin_stamps_test(name = tests[-1], target_under_test = ":" + component)
    for mode, test_rule in [
        ("frontend", _classpath_descriptor_frontend_test),
        ("monolith", _classpath_descriptor_monolith_test),
    ]:
        test = name + "_classpath_" + mode + "_test"
        tests.append(test)
        test_rule(
            name = test,
            target_under_test = classpath_target,
            descriptor_group = classpath_groups[mode],
            leaf = classpath_leaf,
        )
    for suffix, test_rule, spans in [("_test", _dev_plugin_test, False), ("_spans_test", _dev_plugin_spans_test, True)]:
        tests.append(component + suffix)
        test_rule(
            name = tests[-1],
            target_under_test = ":" + component,
            content_jar = ":" + content_jar,
            library = ":" + library,
            modules = [":" + owner, ":" + split],
            helper = ":" + helper + ".sh",
            resources = ":" + resource_files,
            single_jar = ":foo-1.2.3.jar",
            spans = spans,
            test_jar = ":" + tests_lib + ".jar",
        )
    for suffix, test_rule, spans in [("_test", _dev_plugin_descriptor_jars_test, False), ("_spans_test", _dev_plugin_descriptor_jars_spans_test, True)]:
        tests.append(component + "_descriptor_jars" + suffix)
        test_rule(
            name = tests[-1],
            target_under_test = ":" + component + "_descriptor_jars",
            library = ":" + library,
            modules = [":" + owner, ":" + split],
            spans = spans,
        )

    # With signing on, each library jar of a packed jar takes the overlay of its signed native entries.
    fixture_file(name = _SIGNING_FIXTURE + "_client", out = _SIGNING_FIXTURE + "/codesign-client", content = "", tags = ["manual"])
    native_files_signing(
        name = _SIGNING_FIXTURE,
        client = ":" + _SIGNING_FIXTURE + "/codesign-client",
        client_version = "1",
        mac_certificate = "00",
        mac_certificate_property = "mac",
        mac_identity = "identity",
        windows_certificate = "00",
        windows_certificate_property = "windows",
        tags = ["manual"],
    )
    overlay_import = name + "_overlay_import"
    java_import(name = overlay_import, jars = [":bar-2.0.jar"], tags = ["manual"])
    overlay_component = name + "_overlay_component"
    dev_plugin(
        name = overlay_component,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/overlay-plugin",
        modules = modules,
        libraries = [_PACKAGE + ":" + overlay_import, single_token],
        jars = {
            "lib/overlay-plugin.jar": [_MAIN_MODULE, _SPLIT_MODULE],
            "lib/libraries.jar": [_PACKAGE + ":" + overlay_import, single_token],
        },
        classpath_jars = ["lib/overlay-plugin.jar", "lib/libraries.jar"],
        tags = ["manual"],
    )
    tests.append(overlay_component + "_inputs_test")
    _overlay_inputs_test(name = tests[-1], target_under_test = ":" + overlay_component + "_inputs")

    tests.append(component + "_inputs_test")
    _dev_plugin_inputs_test(
        name = tests[-1],
        target_under_test = ":" + component + "_inputs",
        component_name = component,
        test_jar = ":" + tests_lib + ".jar",
    )

    for case, jars, classpath_jars, message, test_rule in [
        ("no_main", {"lib/x.jar": [_SPLIT_MODULE]}, [], "is merged into no jar", _failure_test),
        ("unknown_module", {"lib/x.jar": [_MAIN_MODULE, "test.dev.unknown"]}, [], "which `modules` does not declare", _failure_test),
        ("twice", {"lib/x.jar": [_MAIN_MODULE, _MAIN_MODULE]}, [], "names module 'test.dev.plugin' twice", _failure_test),
        ("classpath", {"lib/x.jar": [_MAIN_MODULE], "lib/y.jar": [_SPLIT_MODULE]}, ["lib/y.jar"], "must name every jar once", _failure_test),
    ]:
        failing = name + "_failing_" + case
        dev_plugin(
            name = failing,
            main_module = _MAIN_MODULE,
            descriptor = descriptor,
            plugin_directory = "plugins/dev-plugin",
            modules = modules,
            libraries = [library_token],
            jars = jars,
            classpath_jars = classpath_jars,
        )
        tests.append(failing + "_test")
        test_rule(name = tests[-1], target_under_test = ":" + failing, expected_message = message)

    # A test-only module is refused when `modules` also names it, and when its label is not one jar file.
    for case, failing_test_module_jars, message in [
        ("test_module_twice", {":" + tests_lib + ".jar": _MAIN_MODULE}, "module 'test.dev.plugin' is named twice"),
        ("test_module_not_one_jar", {":" + library: _TEST_MODULE}, "is not one jar file for test-only module 'test.dev.tests'"),
    ]:
        failing = name + "_failing_" + case
        dev_plugin(
            name = failing,
            main_module = _MAIN_MODULE,
            descriptor = descriptor,
            plugin_directory = "plugins/dev-plugin",
            modules = modules,
            test_module_jars = failing_test_module_jars,
            jars = {"lib/x.jar": [_MAIN_MODULE]},
        )
        tests.append(failing + "_test")
        _failure_test(name = tests[-1], target_under_test = ":" + failing, expected_message = message)

    # A copy is refused when it meets a jar or another copy, when a single-file destination has two sources, and when a
    # directory copy is empty. An executable pattern is refused outside the glob subset of the collector.
    for case, files, file_prefixes, executables, message in [
        ("many_files", {"bin/helper": resources_token}, {}, [], "copies one file"),
        ("jar_collision", {"lib/x.jar": helper_token}, {}, [], "is both stated in `jars` and copied by `files`"),
        ("executable_outside_the_subset", {"bin/helper.sh": helper_token}, {}, ["bin/helper.s?"], "glob \"bin/helper.s?\": the distribution plan supports only *, ** and {a,b}, but the pattern has '?' at 12"),
        ("executable_nested_group", {"bin/helper.sh": helper_token}, {}, ["bin/{a,{b}}"], "the pattern has a nested '{' at 7"),
        ("empty_directory", {"helpers": resources_token}, {"helpers": "nowhere/at/all"}, [], "has no declared File below nowhere/at/all"),
        ("file_under_directory", {"helpers": resources_token, "helpers/extra.txt": helper_token}, {"helpers": resources_prefix}, [], "is below 'helpers', which `file_prefixes` copies as a whole"),
        ("directory_over_jar", {"lib": resources_token}, {"lib": resources_prefix}, [], "'lib' is a directory of another destination"),
        ("unknown_prefix", {"bin/helper.sh": helper_token}, {"helpers": resources_prefix}, [], "file_prefixes names 'helpers', which `files` does not copy"),
    ]:
        failing = name + "_failing_" + case
        dev_plugin(
            name = failing,
            main_module = _MAIN_MODULE,
            descriptor = descriptor,
            plugin_directory = "plugins/dev-plugin",
            modules = modules,
            jars = {"lib/x.jar": [_MAIN_MODULE]},
            files = files,
            file_prefixes = file_prefixes,
            executables = executables,
        )
        tests.append(failing + "_test")
        _failure_test(name = tests[-1], target_under_test = ":" + failing, expected_message = message)

    # A directory artifact is a copy only in `tree_files`. It is refused as a source tree, and beside another file or
    # directory. `tree_files` refuses a destination whose label is a regular file.
    tree_component = name + "_tree_component"
    dev_plugin(
        name = tree_component,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/dev-plugin",
        modules = modules,
        jars = {"lib/x.jar": [_MAIN_MODULE]},
        files = {"bin/helper.sh": helper_token, "web": tree_token},
        executables = ["bin/helper.sh"],
        tree_files = ["web"],
    )
    tests.append(tree_component + "_test")
    _tree_test(name = tests[-1], target_under_test = ":" + tree_component, tree = ":" + tree)
    for case, files, file_prefixes, executables, tree_files, message in [
        ("tree_without_tree_files", {"web": tree_token}, {}, [], [], "state the destination in `tree_files`"),
        ("tree_as_source_tree", {"web": tree_token}, {"web": "nowhere"}, [], [], "state the destination in `tree_files`"),
        ("tree_files_and_prefix", {"web": tree_token}, {"web": "nowhere"}, [], ["web"], "which `file_prefixes` also names"),
        ("two_trees", {"web": _PACKAGE + ":" + two_trees}, {}, [], ["web"], "and a copy takes regular files only, or one directory alone"),
        ("mixed_tree", {"web": _PACKAGE + ":" + mixed_tree}, {}, [], ["web"], "and a copy takes regular files only, or one directory alone"),
        ("tree_of_a_file", {"bin/helper.sh": helper_token}, {}, [], ["bin/helper.sh"], "produces no single directory"),
        ("unknown_tree", {"bin/helper.sh": helper_token}, {}, [], ["web"], "tree_files names 'web', which `files` does not copy"),
        ("file_under_tree", {"web": tree_token, "web/extra.txt": helper_token}, {}, [], ["web"], "is below 'web', which `tree_files` copies as a whole"),
    ]:
        failing = name + "_failing_" + case
        dev_plugin(
            name = failing,
            main_module = _MAIN_MODULE,
            descriptor = descriptor,
            plugin_directory = "plugins/dev-plugin",
            modules = modules,
            jars = {"lib/x.jar": [_MAIN_MODULE]},
            files = files,
            file_prefixes = file_prefixes,
            executables = executables,
            tree_files = tree_files,
        )
        tests.append(failing + "_test")
        _failure_test(name = tests[-1], target_under_test = ":" + failing, expected_message = message)

    tests.append(_stale_macro_test(name))
    tests.append(_copies_macro_test(name, helper_token, resources_token, resources_prefix, tree_token))

    # One leaf serves a frontend product: it names the split module and the member as refused there. The distribution
    # places the mixed `lib/mode.jar` whole. It places no `lib/split.jar` and no reused member jar.
    # Of the library-only jars, it places the one that a kept module also depends on, and each one with a library that no
    # module depends on. It does not place the one that only the refused split module depends on.
    mode_libraries = {}
    for case in ["refused", "shared"]:
        mode_library = name + "_mode_" + case + "_library"
        _fixture_jar(name = mode_library + "_jar")
        _fixture_library(name = mode_library, jars = [":" + mode_library + "_jar"])
        mode_libraries[case] = _PACKAGE + ":" + mode_library
    mode_owner = name + "_mode_owner"
    _fixture_module(name = mode_owner, module_name = _MODE_MODULE, deps = [mode_libraries["shared"]])
    mode_split = name + "_mode_split"
    _fixture_module(name = mode_split, module_name = _SPLIT_MODULE, deps = [mode_libraries["refused"], mode_libraries["shared"]])
    dist_plugin_descriptor(
        main_module = _MODE_MODULE,
        descriptor = ":" + source,
        mode_refused_content_modules = {"frontend": [_SPLIT_MODULE, _MEMBER_MODULE]},
    )
    mode_component = name + "_mode"
    dev_plugin(
        name = mode_component,
        main_module = _MODE_MODULE,
        descriptor = ":" + dist_plugin_descriptor_target_name(_MODE_MODULE),
        plugin_directory = "plugins/mode",
        modules = {":" + mode_owner: _MODE_MODULE, ":" + mode_split: _SPLIT_MODULE},
        libraries = [library_token] + mode_libraries.values(),
        content_module_jars = [":" + content_jar],
        jars = {
            "lib/mode.jar": [_MODE_MODULE, _SPLIT_MODULE],
            "lib/split.jar": [_SPLIT_MODULE, library_token],
            "lib/library.jar": [library_token],
            "lib/partly-refused-library.jar": [mode_libraries["refused"], library_token],
            "lib/refused-library.jar": [mode_libraries["refused"]],
            "lib/shared-library.jar": [mode_libraries["shared"]],
        },
        files = {"bin/helper.sh": helper_token},
        extra_file_targets = {helper_token: helper_token},
        stamp_class_modes = ["frontend"],
    )
    tests.append(mode_component + "_test")
    _mode_test(
        name = tests[-1],
        target_under_test = ":" + mode_component,
        expected_copies = [helper + ".sh"],
        expected_destinations = ["lib/library.jar", "lib/mode.jar", "lib/partly-refused-library.jar", "lib/shared-library.jar"],
    )

    # A component must state the stamp class of its descriptor. Without the mode, the component would build under no
    # mode, and its descriptor would embed no refused module.
    for case, modes, message in [
        ("no_modes", [], "states the stamp class modes [], and its descriptor states [\"frontend\"]"),
    ]:
        mismatch = name + "_stamp_class_" + case
        dev_plugin(
            name = mismatch,
            main_module = _MODE_MODULE,
            descriptor = ":" + dist_plugin_descriptor_target_name(_MODE_MODULE),
            plugin_directory = "plugins/mode",
            modules = {":" + mode_owner: _MODE_MODULE},
            jars = {"lib/mode.jar": [_MODE_MODULE]},
            stamp_class_modes = modes,
        )
        tests.append(mismatch + "_test")
        _failure_test(name = tests[-1], target_under_test = ":" + mismatch, expected_message = message)

    # Extended `dev_plugin` features: `file_modes`, `archive_trees`, `native_tree_paths`.
    native_module = name + "_native_module"
    _fixture_module(name = native_module, module_name = "test.dev.native")
    _fixture_jar(name = "jna-1.0")
    native_lib_target = name + "_jna_lib"
    java_import(name = native_lib_target, jars = [":jna-1.0.jar"], tags = ["manual"])
    content_module_jar(
        module = ":" + native_module,
        libraries = [":" + native_lib_target],
        native_lib = "jna",
        native_lib_dir = "native",
    )
    native_jar_name = content_module_jar_target_name(native_module)
    extended = name + "_extended"
    dev_plugin(
        name = extended,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/dev-plugin",
        modules = modules,
        content_module_jars = [":" + native_jar_name],
        jars = {
            "lib/main.jar": [_MAIN_MODULE],
            "lib/extra.jar": [_SPLIT_MODULE],
        },
        native_tree_paths = {"test.dev.native": "lib/native"},
        target_platform = "linux_x64",
        files = {"bin/run.sh": helper_token},
        file_modes = {"bin/run.sh": "0755"},
        archive_trees = [json.encode({"destination": "unpacked", "items": [{"target": _PACKAGE + ":foo-1.2.3.jar"}]})],
        source_trees = [json.encode({"destination": "absent", "optional": True, "prefix": "nowhere/at/all", "target": helper_token})],
    )
    tests.append(extended + "_component_test")
    _extended_component_test(name = tests[-1], target_under_test = ":" + extended)

    invalid_mode = name + "_invalid_file_mode"
    dev_plugin(
        name = invalid_mode,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/dev-plugin",
        modules = modules,
        jars = {"lib/main.jar": [_MAIN_MODULE]},
        files = {"bin/run.sh": helper_token},
        file_modes = {"bin/run.sh": "executable"},
    )
    tests.append(invalid_mode + "_test")
    _failure_test(name = tests[-1], target_under_test = ":" + invalid_mode, expected_message = "must be '0644' or '0755'")

    duplicate_tree = name + "_duplicate_tree"
    dev_plugin(
        name = duplicate_tree,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/dev-plugin",
        modules = modules,
        jars = {"lib/main.jar": [_MAIN_MODULE]},
        archive_trees = [
            json.encode({"destination": "unpacked", "items": [{"target": _PACKAGE + ":foo-1.2.3.jar"}]}),
            json.encode({"destination": "unpacked", "items": [{"target": _PACKAGE + ":foo-1.2.3.jar"}]}),
        ],
    )
    tests.append(duplicate_tree + "_test")
    _failure_test(name = tests[-1], target_under_test = ":" + duplicate_tree, expected_message = "duplicate tree placement destination")

    platforms = name + "_platforms"
    dev_plugin_platforms(
        name = platforms,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/dev-plugin",
        modules = modules,
        jars = {"lib/main.jar": [_MAIN_MODULE]},
        platform_jars = {
            "linux_x64": {"lib/linux-only.jar": [single_token]},
        },
        platform_descriptors = {
            "darwin_aarch64": descriptor,
        },
    )
    tests.append(platforms + "_linux_x64_test")
    _platforms_test(
        name = tests[-1],
        target_under_test = ":" + platforms + "_linux_x64_component",
        expected_platform = "linux_x64",
        expected_jars = ["lib/main.jar", "lib/linux-only.jar"],
    )
    tests.append(platforms + "_darwin_aarch64_test")
    _platforms_test(
        name = tests[-1],
        target_under_test = ":" + platforms + "_darwin_aarch64_component",
        expected_platform = "darwin_aarch64",
        expected_jars = ["lib/main.jar"],
    )

    # A bare module target in `content_module_jars` is packed by `content_module_jar_aspect` without an explicit
    # `content_module_jar` target.
    aspect_member = name + "_aspect_member"
    _fixture_module(name = aspect_member, module_name = "test.dev.aspect.member")
    aspect_component = name + "_aspect_component"
    dev_plugin(
        name = aspect_component,
        main_module = _MAIN_MODULE,
        descriptor = descriptor,
        plugin_directory = "plugins/dev-plugin",
        modules = {":" + owner: _MAIN_MODULE},
        content_module_jars = [":" + aspect_member],
        jars = {"lib/main.jar": [_MAIN_MODULE]},
    )
    tests.append(aspect_component + "_test")
    _aspect_content_module_test(
        name = tests[-1],
        target_under_test = ":" + aspect_component,
        expected_jar = aspect_member + ".jar",
    )

    # The leaf computes the refusals from the dependencies of a content module. `backend` is a backend root.
    backend = name + "_backend"
    _fixture_module(name = backend, module_name = "intellij.platform.backend")
    for suffix, stated in {
        "computed": {"stamp_class_modes": ["frontend"]},
        "required": {"required_content_modules": ["test.dev.backend"]},
        "stale": {},
    }.items():
        module = "test.dev.refusal." + suffix
        dist_plugin_descriptor(
            main_module = module,
            content_modules = {"test.dev.backend": ":" + backend},
            descriptor = ":" + source,
            **stated
        )
        tests.append(name + "_refusal_" + suffix + "_test")
        leaf = ":" + dist_plugin_descriptor_target_name(module)
        if suffix == "stale":
            _failure_test(
                name = tests[-1],
                target_under_test = leaf,
                expected_message = "states the stamp class modes [], and the modes [\"frontend\"] refuse a content module",
            )
        else:
            _refusals_test(
                name = tests[-1],
                target_under_test = leaf,
                expected_modes = stated.get("stamp_class_modes", []),
            )

    native.test_suite(name = name, tests = tests)
