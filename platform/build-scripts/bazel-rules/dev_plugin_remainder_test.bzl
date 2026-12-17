"""Focused provider wiring tests for generated plugin components."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("@rules_java//java:defs.bzl", "JavaInfo", "java_common", "java_import")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load(":content_module_jar.bzl", "ContentModuleJarInfo", "content_module_jar", "content_module_jar_target_name")
load(":dev_plugin.bzl", "DistRuntimeLayoutInfo")
load(":dev_plugin_remainder.bzl", "DevPluginArtifactCatalogueInfo", "DevPluginGraphInfo", "DevPluginRemainderInfo", "dev_plugin_artifact_catalogue", "dev_plugin_component", "dev_plugin_file_graph", "dev_plugin_remainder_from_plan", "dist_complex_plugin", "dist_complex_plugin_variant", "platform_values_error")
load(":dist_content.bzl", "DistContentInfo")
load(
    ":dist_plugin_descriptor.bzl",
    "DistPluginClasspathDescriptorInfo",
    "DistPluginDescriptorInfo",
    "dist_plugin_descriptor",
    "dist_plugin_descriptor_target_name",
    "dist_stamp_class_consumer_transition",
)
load(":intellij_dist.bzl", "DistPlacementInfo", "IntellijDevComponentInfo")
load(":native_files_signing.bzl", "native_files_signing")
load(":test_fixtures.bzl", "fixture_file")

# The application info of the fixture product, an EAP product without a release date.
_EMPTY_JAR = "PK\005\006" + ("\000" * 18)

_PACKAGE = "//platform/build-scripts/bazel-rules/dev-plugin-remainder-tests"
_SUITE = "dev_plugin_remainder_tests"

_STAMP_CLASS_FLAG = str(Label("//build:dist_stamp_class"))

_SIGNING = str(Label("//platform/build-scripts/bazel-rules:native_files_signing"))
_SIGNING_CREDENTIALS = str(Label("//platform/build-scripts/bazel-rules:native_files_signing_credentials"))

# The signing of the overlay test. `config_settings` takes a fixed label, so the suite declares the target under this name.
_SIGNING_FIXTURE = "dev_plugin_remainder_test_signing"

# A chain states no product, so a test of a remainder or a component sets the mode the way a consumer of a monolith
# product does.
_PRODUCT_CONFIG = {_STAMP_CLASS_FLAG: "monolith"}

def _short_paths(files):
    """The configuration-independent paths of [files]. A target under `config_settings` and a target reached through
    `dist_stamp_class_consumer_transition` state one mode in two output roots, so a test compares these."""
    return [file.short_path for file in files]

# The attributes of a test that reads a chain target beside the one under test, in the configuration of the consumer.
_PRODUCT_ATTRS = {
    "stamp_class": attr.string(default = "monolith"),
    "_allowlist_function_transition": attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
}

def _fixture_module_impl(ctx):
    jar = ctx.outputs.jar
    ctx.actions.write(jar, _EMPTY_JAR)
    return [
        DefaultInfo(files = depset([jar])),
        _KtJvmInfo(all_output_jars = [jar], module_name = ctx.attr.module_name),
    ]

_fixture_module = rule(
    implementation = _fixture_module_impl,
    attrs = {"module_name": attr.string(mandatory = True)},
    outputs = {"jar": "%{name}.jar"},
)

def _fixture_library_impl(ctx):
    jars = ctx.files.jars
    return [
        DefaultInfo(files = depset(jars)),
        java_common.merge([JavaInfo(output_jar = jar, compile_jar = jar) for jar in jars]),
    ]

_fixture_library = rule(
    implementation = _fixture_library_impl,
    attrs = {"jars": attr.label_list(allow_files = [".jar"])},
    doc = "A library container: the shape the library generator emits for a multi-jar library.",
)

def _jar_file_impl(ctx):
    jar = ctx.outputs.jar
    ctx.actions.write(jar, _EMPTY_JAR)
    return [DefaultInfo(files = depset([jar]))]

_jar_file = rule(
    implementation = _jar_file_impl,
    outputs = {"jar": "%{name}.jar"},
    doc = "One jar file without a provider: the shape of a library jar the library generator copies under its own label.",
)

def _file_impl(ctx):
    output = ctx.actions.declare_file(ctx.label.name + ".json")
    ctx.actions.write(output, ctx.attr.content)
    return [DefaultInfo(files = depset([output]))]

_file = rule(
    implementation = _file_impl,
    attrs = {"content": attr.string(default = "{}\n")},
)

def _descriptor_source_file_impl(ctx):
    output = ctx.actions.declare_file(ctx.label.name + ".xml")
    ctx.actions.write(output, "<idea-plugin/>\n")
    return [DefaultInfo(files = depset([output]))]

# A descriptor source of the fixture leaves.
_descriptor_source_file = rule(implementation = _descriptor_source_file_impl)

def _source_files_impl(ctx):
    first = ctx.actions.declare_file(ctx.label.name + ".source-root/first.txt")
    second = ctx.actions.declare_file(ctx.label.name + ".source-root/nested/second.txt")
    outside = ctx.actions.declare_file(ctx.label.name + ".outside.txt")
    for output in [first, second, outside]:
        ctx.actions.write(output, output.basename + "\n")
    return [DefaultInfo(files = depset([first, second, outside]))]

_source_files = rule(implementation = _source_files_impl)

def _graph_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    graph = target[DevPluginGraphInfo]
    asserts.equals(env, ctx.file.projection, graph.projection)
    asserts.equals(env, {}, graph.source_trees)
    asserts.equals(env, [ctx.file.projection], target[DefaultInfo].files.to_list())
    asserts.equals(env, [], analysistest.target_actions(env))
    return analysistest.end(env)

_graph_test = analysistest.make(
    _graph_test_impl,
    attrs = {
        "projection": attr.label(mandatory = True, allow_single_file = True),
    },
)

def _graph_resolution_test_impl(ctx):
    """A platform chain resolves its plan file in one TemplateExpand action. The substitutions are the quoted platform
    for `"{platform}"` and one quoted value per `platform_values` slot. The consumer reads the resolved file as its
    `--projection`."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    graph = target[DevPluginGraphInfo]
    resolved = graph.projection
    asserts.false(env, resolved.is_source)
    asserts.equals(env, target.label.name + ".plan.json", resolved.basename)
    asserts.equals(env, {}, graph.source_trees)
    asserts.equals(env, [resolved], target[DefaultInfo].files.to_list())
    actions = analysistest.target_actions(env)
    asserts.equals(env, ["TemplateExpand"], [action.mnemonic for action in actions])
    asserts.equals(env, [ctx.file.projection], actions[0].inputs.to_list())
    asserts.equals(env, [resolved], actions[0].outputs.to_list())
    substitutions = {'"{platform}"': '"%s"' % ctx.attr.platform}
    for slot, value in ctx.attr.platform_values.items():
        substitutions['"{platform:%s}"' % slot] = '"%s"' % value
    asserts.equals(env, substitutions, actions[0].substitutions)
    consumers = [action for action in ctx.attr.consumer[0].actions if action.mnemonic == "PackPluginRemainder"]
    asserts.equals(env, 1, len(consumers))
    projections = [file for file in consumers[0].inputs.to_list() if file.short_path == resolved.short_path]
    asserts.equals(env, 1, len(projections))
    asserts.true(env, "--projection=" + projections[0].path in consumers[0].argv)
    return analysistest.end(env)

_graph_resolution_test = analysistest.make(
    _graph_resolution_test_impl,
    attrs = {
        "projection": attr.label(mandatory = True, allow_single_file = True, doc = "The source plan file."),
        "platform": attr.string(mandatory = True),
        "platform_values": attr.string_dict(),
        "consumer": attr.label(mandatory = True, cfg = dist_stamp_class_consumer_transition, doc = "The from-plan remainder target of the chain."),
    } | _PRODUCT_ATTRS,
)

def _source_tree_graph_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    graph = target[DevPluginGraphInfo]
    source_tree = graph.source_trees.get(ctx.attr.source_tree_id)
    asserts.true(env, source_tree != None)
    asserts.true(env, source_tree.is_directory)
    asserts.equals(env, [ctx.file.projection, source_tree], target[DefaultInfo].files.to_list())
    actions = analysistest.target_actions(env)
    asserts.equals(env, ["DevPluginSourceTreeArchive", "DevPluginSourceTreeExtract"], [action.mnemonic for action in actions])
    archive = actions[0]
    extract = actions[1]
    resources = {file.basename: file for file in ctx.attr.resources[DefaultInfo].files.to_list()}
    for basename in ctx.attr.included:
        asserts.true(env, resources[basename] in archive.inputs.to_list())
    outside = [file for basename, file in resources.items() if basename not in ctx.attr.included]
    for file in outside:
        asserts.false(env, file in archive.inputs.to_list())
    asserts.true(env, archive.outputs.to_list()[0] in extract.inputs.to_list())
    asserts.equals(env, [source_tree], extract.outputs.to_list())
    return analysistest.end(env)

_source_tree_graph_test = analysistest.make(
    _source_tree_graph_test_impl,
    attrs = {
        "projection": attr.label(mandatory = True, allow_single_file = True),
        "included": attr.string_list(mandatory = True),
        "resources": attr.label(mandatory = True),
        "source_tree_id": attr.string(mandatory = True),
    },
)

def _optional_source_tree_graph_test_impl(ctx):
    """An optional source tree is a directory artifact in both of its states. With files below the prefix, the zipper
    archives exactly those files, as a required tree does. With none, the rule writes an empty archive and the resource
    files reach no action. The extract action reads a different archive in each state, so the two states have
    different action keys, and the tree is the same catalogue artifact either way."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    graph = target[DevPluginGraphInfo]
    source_tree = graph.source_trees.get(ctx.attr.source_tree_id)
    asserts.true(env, source_tree != None)
    asserts.true(env, source_tree.is_directory)
    asserts.equals(env, [ctx.file.projection, source_tree], target[DefaultInfo].files.to_list())
    actions = analysistest.target_actions(env)
    resources = ctx.attr.resources[DefaultInfo].files.to_list()
    extract = actions[1]
    if ctx.attr.included:
        asserts.equals(env, ["DevPluginSourceTreeArchive", "DevPluginSourceTreeExtract"], [action.mnemonic for action in actions])
        archive = actions[0]
        asserts.equals(
            env,
            sorted(ctx.attr.included),
            sorted([file.basename for file in archive.inputs.to_list() if file in resources]),
        )
        asserts.true(env, archive.outputs.to_list()[0] in extract.inputs.to_list())
    else:
        asserts.equals(env, ["FileWrite", "DevPluginSourceTreeExtract"], [action.mnemonic for action in actions])
        written = actions[0]
        asserts.equals(env, _EMPTY_JAR, written.content)
        for action in actions:
            for file in resources:
                asserts.false(env, file in action.inputs.to_list())
        asserts.true(env, written.outputs.to_list()[0] in extract.inputs.to_list())
    asserts.equals(env, [source_tree], extract.outputs.to_list())
    return analysistest.end(env)

_optional_source_tree_graph_test = analysistest.make(
    _optional_source_tree_graph_test_impl,
    attrs = {
        "projection": attr.label(mandatory = True, allow_single_file = True),
        "included": attr.string_list(doc = "The basenames of the resource files below the prefix. Empty for the absent state."),
        "resources": attr.label(mandatory = True),
        "source_tree_id": attr.string(mandatory = True),
    },
)

def _shared_source_tree_graph_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    graph = target[DevPluginGraphInfo]
    identifiers = ["shared-source-tree-first", "shared-source-tree-second"]
    asserts.equals(env, identifiers, sorted(graph.source_trees.keys()))
    first = graph.source_trees[identifiers[0]]
    second = graph.source_trees[identifiers[1]]
    asserts.true(env, first.is_directory)
    asserts.true(env, second.is_directory)
    asserts.false(env, first == second)
    actions = analysistest.target_actions(env)
    asserts.equals(env, 2, len([action for action in actions if action.mnemonic == "DevPluginSourceTreeArchive"]))
    asserts.equals(env, 2, len([action for action in actions if action.mnemonic == "DevPluginSourceTreeExtract"]))
    return analysistest.end(env)

_shared_source_tree_graph_test = analysistest.make(_shared_source_tree_graph_test_impl)

def _source_tree_catalogue_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    catalogue = target[DevPluginArtifactCatalogueInfo]
    source_tree = ctx.attr.graph[DevPluginGraphInfo].source_trees[ctx.attr.source_tree_id]
    asserts.equals(env, source_tree, catalogue.artifacts[ctx.attr.source_tree_id])
    asserts.equals(env, [catalogue.catalogue], target[DefaultInfo].files.to_list())
    return analysistest.end(env)

_source_tree_catalogue_test = analysistest.make(
    _source_tree_catalogue_test_impl,
    attrs = {
        "graph": attr.label(mandatory = True, providers = [DevPluginGraphInfo]),
        "source_tree_id": attr.string(default = "source-tree"),
    },
)

def _library_catalogue_test_impl(ctx):
    """The catalogue expands a library container to one member row per jar, in the container's order, under
    `<library ID>/<jar basename>`. A jar two libraries share is one row, under the ID of the first library."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    catalogue = target[DevPluginArtifactCatalogueInfo]
    jars = ctx.files.jars
    members = ["@lib//:two/" + jar.basename for jar in jars]
    asserts.equals(env, {"@lib//:two": members, "@lib//:shared": [members[0]]}, catalogue.libraries)
    asserts.equals(env, ["raw"] + members, catalogue.artifacts.keys())
    for member, jar in zip(members, jars):
        asserts.equals(env, jar.short_path, catalogue.artifacts[member].short_path)
    asserts.equals(env, [catalogue.catalogue], target[DefaultInfo].files.to_list())

    # The raw content names each container once, with its jars in container order. A resource is no content.
    content = target[DistContentInfo]
    asserts.equals(env, [], content.module_jars.to_list())
    entries = {entry.label: entry for entry in content.library_jars.to_list()}
    asserts.equals(env, sorted([str(container.label) for container in ctx.attr.containers]), sorted(entries.keys()))
    for container in ctx.attr.containers:
        expected = [jar.short_path for jar in container[JavaInfo].transitive_runtime_jars.to_list()]
        asserts.equals(env, expected, [jar.short_path for jar in entries[str(container.label)].jars])
    return analysistest.end(env)

_library_catalogue_test = analysistest.make(
    _library_catalogue_test_impl,
    attrs = {
        "jars": attr.label_list(mandatory = True, allow_files = [".jar"], doc = "The member jars in container order."),
        "containers": attr.label_list(mandatory = True, providers = [JavaInfo], doc = "The library containers the catalogue expands."),
    },
)

def _archive_catalogue_test_impl(ctx):
    """An archive is one artifact under its ID, and one content entry under its own label with its one file. The
    catalogue reads it in the configuration of a compiled input. A resource stays in the product configuration."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    catalogue = target[DevPluginArtifactCatalogueInfo]
    asserts.equals(env, ctx.attr.artifact_ids, catalogue.artifacts.keys())
    archive = catalogue.artifacts["archive"]
    asserts.equals(env, ctx.file.archive.short_path, archive.short_path)
    asserts.equals(env, catalogue.artifacts["compiled"].root.path, archive.root.path)
    asserts.false(env, catalogue.artifacts["raw"].root.path == archive.root.path)

    content = target[DistContentInfo]
    asserts.equals(env, [catalogue.artifacts["compiled"].short_path], _short_paths(content.module_jars.to_list()))
    entries = content.library_jars.to_list()
    asserts.equals(env, [str(ctx.attr.archive.label)], [entry.label for entry in entries])
    if entries:
        asserts.equals(env, [archive.short_path], _short_paths(entries[0].jars))
    return analysistest.end(env)

_archive_catalogue_test = analysistest.make(
    _archive_catalogue_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {
        "archive": attr.label(mandatory = True, allow_single_file = [".jar"], doc = "The library jar the catalogue names as an archive."),
        "artifact_ids": attr.string_list(default = ["compiled", "archive", "raw"], doc = "The catalogue IDs in their order."),
    },
)

def _overlay_catalogue_test_impl(ctx):
    """With signing on, the catalogue names the overlay of each library jar: a member jar of a library container and an
    archive. A compiled module and a resource take none. The overlays are inputs of each packing action."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    catalogue = target[DevPluginArtifactCatalogueInfo]
    writes = [action for action in analysistest.target_actions(env) if catalogue.catalogue in action.outputs.to_list()]
    asserts.equals(env, 1, len(writes))
    rows = {row["id"]: row for row in json.decode(writes[0].content)["artifacts"]}
    member = "@lib//:signed/" + ctx.file.library_jar.basename
    asserts.equals(env, sorted(["compiled", "archive", "raw", member]), sorted(rows.keys()))
    for identifier in ["compiled", "raw"]:
        asserts.false(env, "overlay" in rows[identifier], str(rows[identifier]))
    overlays = []
    for identifier, jar in [(member, ctx.file.library_jar), ("archive", ctx.file.archive)]:
        overlay = rows[identifier].get("overlay", "")
        asserts.true(env, overlay.endswith(".native_overlay/%s.zip" % jar.basename) or overlay.endswith("/%s.zip" % jar.basename), str(rows[identifier]))
        overlays.append(overlay)
    asserts.equals(env, sorted(overlays), sorted([file.path for file in catalogue.overlays]))
    return analysistest.end(env)

_overlay_catalogue_test = analysistest.make(
    _overlay_catalogue_test_impl,
    config_settings = _PRODUCT_CONFIG | {
        _SIGNING: str(Label(_PACKAGE + ":" + _SIGNING_FIXTURE)),
        _SIGNING_CREDENTIALS: "/credentials",
    },
    attrs = {
        "archive": attr.label(mandatory = True, allow_single_file = [".jar"], doc = "The archive input."),
        "library_jar": attr.label(mandatory = True, allow_single_file = [".jar"], doc = "The jar of the library container."),
    },
)

def _resource_jar_catalogue_test_impl(ctx):
    """A jar among the resource inputs is one artifact under its ID and no content."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    asserts.equals(env, ["downloaded"], target[DevPluginArtifactCatalogueInfo].artifacts.keys())
    content = target[DistContentInfo]
    asserts.equals(env, [], content.module_jars.to_list())
    asserts.equals(env, [], content.library_jars.to_list())
    return analysistest.end(env)

_resource_jar_catalogue_test = analysistest.make(_resource_jar_catalogue_test_impl)

def _expected_failure_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.expect_failure(env, ctx.attr.expected_message)
    return analysistest.end(env)

_expected_failure_test = analysistest.make(
    _expected_failure_test_impl,
    expect_failure = True,
    attrs = {"expected_message": attr.string(mandatory = True)},
)

# The same check for a target that reads the product, such as a remainder.
_expected_product_failure_test = analysistest.make(
    _expected_failure_test_impl,
    expect_failure = True,
    config_settings = _PRODUCT_CONFIG,
    attrs = {"expected_message": attr.string(mandatory = True)},
)

def _component_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    remainder = ctx.attr.remainder[0][DevPluginRemainderInfo]
    component = target[IntellijDevComponentInfo]
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "CollectDevPluginComponent"]
    asserts.equals(env, 1, len(actions))
    action = actions[0]
    asserts.equals(env, ctx.attr.kind, component.name)
    asserts.equals(env, _short_paths(remainder.outputs.values()), _short_paths(component.payload.to_list()))

    # A remainder without a reused jar places each of its outputs at its own destination.
    placement = target[DistPlacementInfo]
    asserts.equals(env, {"plugins/test/" + key: value.short_path for key, value in remainder.outputs.items()}, {key: value.short_path for key, value in placement.files.items()})
    asserts.equals(env, {}, placement.trees)
    for input_file in [remainder.metadata, remainder.assets, remainder.classpath_descriptor]:
        asserts.true(env, input_file.short_path in _short_paths(action.inputs.to_list()))
    asserts.true(env, "--kind=" + ctx.attr.kind in action.argv)
    asserts.false(env, [argument for argument in action.argv if argument.startswith("--platform-prefix")])
    platform_arguments = [argument for argument in action.argv if argument.startswith("--platform=")]
    if ctx.attr.neutral:
        asserts.true(env, "--platform-neutral" in action.argv)
        asserts.equals(env, [], platform_arguments)
    else:
        asserts.false(env, "--platform-neutral" in action.argv)
        asserts.equals(env, ["--platform=linux_x64"], platform_arguments)

    # The component forwards the raw content of its remainder unchanged.
    remainder_content = ctx.attr.remainder[0][DistContentInfo]
    content = target[DistContentInfo]
    asserts.equals(env, _short_paths(remainder_content.module_jars.to_list()), _short_paths(content.module_jars.to_list()))
    asserts.equals(env, _short_paths(remainder_content.library_jars.to_list()), _short_paths(content.library_jars.to_list()))
    return analysistest.end(env)

_component_test = analysistest.make(
    _component_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {
        "remainder": attr.label(mandatory = True, cfg = dist_stamp_class_consumer_transition, providers = [DevPluginRemainderInfo]),
        "neutral": attr.bool(doc = "Whether the component states no target platform."),
        "kind": attr.string(default = "plugin-test", doc = "The component name the collector receives as `--kind`."),
    } | _PRODUCT_ATTRS,
)

def _direct_files_component_test_impl(ctx):
    """Direct `files` bypass the remainder packer and reach the collector action inputs, component payload, and
    `DistPlacementInfo` (including `executables` matching)."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    component = target[IntellijDevComponentInfo]
    placement = target[DistPlacementInfo]
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "CollectDevPluginComponent"]
    asserts.equals(env, 1, len(actions))
    action_inputs = _short_paths(actions[0].inputs.to_list())
    payload_paths = _short_paths(component.payload.to_list())
    expected_file = ctx.attr.expected_file[0][DefaultInfo].files.to_list()[0]
    asserts.true(env, expected_file.short_path in action_inputs)
    asserts.true(env, expected_file.short_path in payload_paths)
    asserts.equals(env, expected_file.short_path, placement.files[ctx.attr.expected_destination].short_path)
    asserts.equals(env, ctx.attr.expected_executables, placement.executables)
    return analysistest.end(env)

_direct_files_component_test = analysistest.make(
    _direct_files_component_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {
        "expected_file": attr.label(mandatory = True, allow_single_file = True, cfg = dist_stamp_class_consumer_transition),
        "expected_destination": attr.string(mandatory = True),
        "expected_executables": attr.string_list(default = []),
    } | _PRODUCT_ATTRS,
)

def _derived_remainder_test_impl(ctx):
    """The derived form binds the platform-substituted resource, adds the descriptor under the derived ID, and states
    the plugin directory of the runtime layout part from the main module."""
    env = analysistest.begin(ctx)
    asserts.equals(env, 1, len(ctx.attr.catalogue))
    asserts.equals(env, 1, len(ctx.attr.raw))
    catalogue = ctx.attr.catalogue[0][DevPluginArtifactCatalogueInfo]
    asserts.equals(env, ctx.attr.raw[0][DefaultInfo].files.to_list()[0], catalogue.artifacts["raw"])
    asserts.equals(env, ["raw", ctx.attr.descriptor_id], catalogue.artifacts.keys())
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "DistRuntimeLayoutPart"]
    asserts.equals(env, 1, len(actions))
    asserts.true(env, "--plugin-directory=" + ctx.attr.plugin_directory in actions[0].argv)
    return analysistest.end(env)

_derived_remainder_test = analysistest.make(
    _derived_remainder_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {
        "catalogue": attr.label(
            mandatory = True,
            cfg = dist_stamp_class_consumer_transition,
            providers = [DevPluginArtifactCatalogueInfo],
        ),
        "raw": attr.label(
            mandatory = True,
            allow_single_file = True,
            cfg = dist_stamp_class_consumer_transition,
        ),
        "stamp_class": attr.string(default = "monolith"),
        "descriptor_id": attr.string(mandatory = True),
        "plugin_directory": attr.string(mandatory = True),
        "_allowlist_function_transition": attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
    },
)

def _remainder_from_plan_test_impl(ctx):
    """A chain packs the remainder from the plan file in one action. The action reads the plan file, the input
    catalogue and every catalogue artifact. It writes the remainder, the inventory and the asset table, and the provider
    hands all three to the component, with the classpath descriptor of the record."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    remainder = target[DevPluginRemainderInfo]
    asserts.equals(env, 1, len(ctx.attr.graph))
    graph = ctx.attr.graph[0][DevPluginGraphInfo]
    asserts.equals(env, 1, len(ctx.attr.catalogue))
    asserts.equals(env, 1, len(ctx.attr.descriptor))
    asserts.equals(env, 1, len(ctx.attr.raw))
    catalogue = ctx.attr.catalogue[0][DevPluginArtifactCatalogueInfo]
    descriptor_target = ctx.attr.descriptor[0]
    descriptor_info = descriptor_target[DistPluginDescriptorInfo]
    descriptor = descriptor_info.descriptor
    classpath_descriptor = descriptor_info.classpath_descriptor
    raw = ctx.attr.raw[0][DefaultInfo].files.to_list()[0]
    asserts.equals(env, ["descriptor", "raw"], catalogue.artifacts.keys())
    asserts.equals(env, descriptor, catalogue.artifacts["descriptor"])

    # The classpath descriptor is always a file of its own. An ordinary plugin gets it from the primary action as its
    # reserialized second output. A plugin that embeds no content module gets it from a neutral target.
    asserts.true(env, descriptor != classpath_descriptor)
    asserts.equals(env, [descriptor], descriptor_target[DefaultInfo].files.to_list())
    descriptor_actions = descriptor_info._declaration.actions
    asserts.equals(env, 1, len(descriptor_actions))
    primary_actions = [candidate for candidate in descriptor_actions if descriptor in candidate.outputs]
    if ctx.attr.separate_classpath_descriptor:
        classpath_info = ctx.attr.classpath_descriptor_target[DistPluginClasspathDescriptorInfo]
        classpath_actions = classpath_info._declaration.actions
        asserts.equals(env, [_short_paths([classpath_descriptor])[0]], _short_paths([classpath_info.descriptor]))
        asserts.equals(
            env,
            sorted(_short_paths(primary_actions[0].inputs)),
            sorted(_short_paths(classpath_actions[0].inputs)),
        )
    else:
        classpath_actions = [candidate for candidate in descriptor_actions if classpath_descriptor in candidate.outputs]
    asserts.equals(env, 1, len(primary_actions))
    asserts.equals(env, 1, len(classpath_actions))
    primary_embed = [value for flag, value in primary_actions[0].parameters if flag == "--embed-content-modules"]
    classpath_embed = [value for flag, value in classpath_actions[0].parameters if flag == "--embed-content-modules"]
    primary_reserialize = [value for flag, value in primary_actions[0].parameters if flag == "--reserialize-before-content-embedding"]
    classpath_reserialize = [value for flag, value in classpath_actions[0].parameters if flag == "--reserialize-before-content-embedding"]
    reserialized_output = [value for flag, value in primary_actions[0].parameters if flag == "--reserialized-output"]
    asserts.equals(env, ["false" if ctx.attr.separate_classpath_descriptor else "true"], primary_embed)
    asserts.equals(env, ["true"], classpath_embed)
    asserts.equals(env, ["false"], primary_reserialize)
    asserts.equals(env, ["true" if ctx.attr.separate_classpath_descriptor else "false"], classpath_reserialize)
    asserts.equals(env, [] if ctx.attr.separate_classpath_descriptor else [classpath_descriptor], reserialized_output)
    actions = analysistest.target_actions(env)
    asserts.equals(env, ["PackPluginRemainder", "DistRuntimeLayoutPart", "FileWrite"], [action.mnemonic for action in actions])
    action = actions[0]
    asserts.equals(env, ctx.attr.graph[0].label, remainder.graph.label)
    asserts.equals(env, ["lib/test.jar"], remainder.outputs.keys())
    asserts.false(env, remainder.outputs["lib/test.jar"].is_directory)
    asserts.equals(env, remainder.metadata.dirname + "/" + target.label.name + ".plugin", remainder.root)
    asserts.equals(env, remainder.root + "/lib/test.jar", remainder.outputs["lib/test.jar"].path)
    asserts.equals(env, [], remainder.independent_artifacts.to_list())
    packer = action.argv[0]
    asserts.true(env, packer.split("/")[-1].startswith("plugin-remainder-packer"))

    # The tool inputs are the packer and its runfiles tree, both below the executable's path.
    expected_inputs = [graph.projection, catalogue.catalogue, descriptor, raw]
    inputs = [file for file in action.inputs.to_list() if not file.path.startswith(packer)]
    asserts.equals(env, sorted(_short_paths(expected_inputs)), sorted(_short_paths(inputs)))
    input_by_short_path = {file.short_path: file for file in inputs}
    asserts.equals(env, remainder.outputs.values() + [remainder.metadata, remainder.assets], action.outputs.to_list())
    asserts.equals(env, classpath_descriptor.short_path, remainder.classpath_descriptor.short_path)
    asserts.equals(env, [
        "--projection=" + input_by_short_path[graph.projection.short_path].path,
        "--input-catalogue=" + input_by_short_path[catalogue.catalogue.short_path].path,
        "--output-dir=" + remainder.root,
        "--inventory=" + remainder.metadata.path,
        "--assets=" + remainder.assets.path,
    ], action.argv[1:])
    asserts.equals(env, remainder.outputs.values(), target[DefaultInfo].files.to_list())

    # The layout part comes from the same plan file and catalogue, in an action of its own that reads no packed byte.
    layout = target[DistRuntimeLayoutInfo]
    layout_action = actions[1]
    asserts.equals(env, [layout.part], layout_action.outputs.to_list())
    asserts.equals(env, classpath_descriptor.short_path, layout.descriptor.short_path)
    layout_tool = layout_action.argv[0]
    asserts.true(env, layout_tool.split("/")[-1].startswith("runtime-layout"), layout_tool)
    layout_inputs = [file for file in layout_action.inputs.to_list() if not file.path.startswith(layout_tool)]
    asserts.equals(env, sorted(_short_paths([graph.projection, catalogue.catalogue])), sorted(_short_paths(layout_inputs)))
    asserts.equals(env, [
        "plan-part",
        "--plan=" + input_by_short_path[graph.projection.short_path].path,
        "--catalogue=" + input_by_short_path[catalogue.catalogue.short_path].path,
        "--descriptor-module=" + descriptor_info.plugin_main_module,
        "--plugin-directory=plugins/test",
        "--descriptor=" + layout.descriptor.path,
        "--output=" + layout.part.path,
    ], layout_action.argv[1:])

    groups = target[OutputGroupInfo]
    asserts.equals(env, remainder.outputs.values(), groups.dist_plugin_remainder.to_list())
    asserts.equals(env, [remainder.metadata], groups.file_metadata.to_list())
    asserts.equals(env, [remainder.assets], groups.dist_plugin_assets.to_list())
    asserts.false(env, hasattr(groups, "dist_plugin_classpath"))

    # A catalogue of resources alone is empty content, and a remainder without a reused jar adds nothing to it.
    content = target[DistContentInfo]
    asserts.equals(env, [], content.module_jars.to_list())
    asserts.equals(env, [], content.library_jars.to_list())
    return analysistest.end(env)

_remainder_from_plan_test = analysistest.make(
    _remainder_from_plan_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {
        "graph": attr.label(mandatory = True, cfg = dist_stamp_class_consumer_transition, providers = [DevPluginGraphInfo]),
        "catalogue": attr.label(
            mandatory = True,
            cfg = dist_stamp_class_consumer_transition,
            providers = [DevPluginArtifactCatalogueInfo],
        ),
        "descriptor": attr.label(
            mandatory = True,
            cfg = dist_stamp_class_consumer_transition,
            providers = [DistPluginDescriptorInfo],
        ),
        "classpath_descriptor_target": attr.label(providers = [DistPluginClasspathDescriptorInfo]),
        "raw": attr.label(
            mandatory = True,
            allow_single_file = True,
            cfg = dist_stamp_class_consumer_transition,
        ),
        "stamp_class": attr.string(default = "monolith"),
        "separate_classpath_descriptor": attr.bool(),
        "_allowlist_function_transition": attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
    },
)

def _check_chain_shape(chain, component_visibility = ["//visibility:public"]):
    """Fails at load time when the targets of a chain differ from the one chain shape.

    A chain has four targets: the graph, the catalogue, a `dev_plugin_remainder_from_plan` and the component. Each is
    `manual`. No chain declares a preparation target. The component states `component_visibility`, public unless the
    call names another.
    """
    expected = {
        "graph": "dev_plugin_file_graph",
        "catalogue": "_dev_plugin_artifact_catalogue",
        "catalogue_compiled_inputs": "_compiled_artifact_inputs",
        "remainder": "dev_plugin_remainder_from_plan",
        "component": "dev_plugin_component",
    }
    for suffix, kind in expected.items():
        rule = native.existing_rule(chain + "_" + suffix)
        if rule == None or rule["kind"] != kind:
            fail("chain %s declares %s_%s as %s; expected %s" % (chain, chain, suffix, rule["kind"] if rule else None, kind))
        if "manual" not in rule.get("tags", []):
            fail("chain %s declares %s_%s without the manual tag" % (chain, chain, suffix))
    if native.existing_rule(chain + "_preparation") != None:
        fail("chain %s declares a preparation target" % chain)

    # `existing_rule` reports a canonical label, `@@//visibility:public`. The comparison drops the repository.
    visibility = ["//" + label.split("//", 1)[1] for label in native.existing_rule(chain + "_component").get("visibility", [])]
    if visibility != component_visibility:
        fail("chain %s declares %s_component with the visibility %s; expected %s" % (chain, chain, visibility, component_visibility))

def _split_part_test_impl(ctx):
    """One part of a split remainder: its packer action names the part and the descriptor assets, and writes only its
    own file assets. The neutral part reads no descriptor and writes no asset rows. The descriptor part writes the rows
    of each mode in `rows`, with the refusals in `refusals`."""
    env = analysistest.begin(ctx)
    packs = [action for action in analysistest.target_actions(env) if action.mnemonic == "PackPluginRemainder"]
    asserts.equals(env, 1, len(packs))
    argv = packs[0].argv
    asserts.true(env, "--part=" + ctx.attr.part in argv, str(argv))
    asserts.true(env, "--descriptor-asset=" + ctx.attr.descriptor_asset in argv, str(argv))
    written = sorted([file.path.split(".plugin/", 1)[1] for file in packs[0].outputs.to_list() if ".plugin/" in file.path])
    asserts.equals(env, ctx.attr.files, written)
    asserts.equals(env, [], [argument for argument in argv if argument.startswith("--classpath-descriptor=")])
    asserts.equals(env, [], [argument for argument in argv if argument.startswith("--assets=") or argument.startswith("--refused-module=")])
    asserts.equals(env, sorted(ctx.attr.rows), sorted([argument.removeprefix("--rows=").split(":", 1)[0] for argument in argv if argument.startswith("--rows=")]))
    asserts.equals(env, sorted(ctx.attr.refusals), sorted([argument.removeprefix("--mode-refused-module=") for argument in argv if argument.startswith("--mode-refused-module=")]))
    return analysistest.end(env)

_SPLIT_PART_ATTRS = {
    "part": attr.string(mandatory = True),
    "files": attr.string_list(mandatory = True, doc = "The file assets the part writes, below the plugin directory."),
    "descriptor_asset": attr.string(default = "lib/test.jar"),
    "rows": attr.string_list(doc = "The modes whose rows the part writes. The empty text is the default."),
    "refusals": attr.string_list(doc = "Each `<mode>:<module>` that the part states."),
}

_split_part_test = analysistest.make(_split_part_test_impl, config_settings = _PRODUCT_CONFIG, attrs = _SPLIT_PART_ATTRS)

def _split_chain_remainder_test_impl(ctx):
    """The chain of a split remainder packs nothing. It derives only its runtime layout part, and writes its facts."""
    env = analysistest.begin(ctx)
    asserts.equals(env, ["DistRuntimeLayoutPart", "FileWrite"], [action.mnemonic for action in analysistest.target_actions(env)])
    return analysistest.end(env)

_split_chain_remainder_test = analysistest.make(_split_chain_remainder_test_impl, config_settings = _PRODUCT_CONFIG)

def _split_component_test_impl(ctx):
    """The component of a split remainder names the neutral part as `remainder` and the other part as
    `descriptorRemainder`, and places the files of both."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    specs = [action for action in analysistest.target_actions(env) if [file for file in action.outputs.to_list() if file.basename.endswith(".collection.json")]]
    asserts.equals(env, 1, len(specs))
    spec = json.decode(specs[0].content)
    asserts.true(env, spec["remainder"]["directory"].endswith("_neutral_remainder.plugin"), spec["remainder"]["directory"])
    descriptor_part = spec["descriptorRemainder"]["directory"]
    asserts.true(env, descriptor_part.endswith("_descriptor_remainder.plugin"), descriptor_part)
    asserts.true(env, spec["descriptorRemainder"]["metadata"].startswith(descriptor_part.rsplit("/", 1)[0] + "/"), str(spec))
    asserts.true(env, spec["assets"].endswith("_descriptor_remainder" + ctx.attr.rows_suffix + ".assets.json"), spec["assets"])
    asserts.false(env, "classpath" in spec)
    asserts.true(env, spec.get("descriptor"), str(spec))

    # The descriptor part runs in the class of the leaf. That is the class of the component, unless the leaf embeds
    # every content module and the component keeps a mode.
    configuration = specs[0].outputs.to_list()[0].path.split("/bin/", 1)[0]
    asserts.equals(env, ctx.attr.own_class, descriptor_part.split("/bin/", 1)[0] == configuration, descriptor_part + " and " + configuration)
    placed = sorted([file.path.split(".plugin/", 1)[1] for file in target[IntellijDevComponentInfo].payload.to_list() if ".plugin/" in file.path])
    asserts.equals(env, ctx.attr.placed, placed)
    return analysistest.end(env)

_SPLIT_COMPONENT_ATTRS = {
    "rows_suffix": attr.string(doc = "The mode part of the name of the rows the component reads, such as `.frontend`."),
    "own_class": attr.bool(default = True, doc = "Whether the descriptor part runs in the configuration of the component."),
    "placed": attr.string_list(default = ["lib/other.jar", "lib/test.jar"]),
}

_split_component_test = analysistest.make(_split_component_test_impl, config_settings = _PRODUCT_CONFIG, attrs = _SPLIT_COMPONENT_ATTRS)

def _plan(variant, destination):
    """The plan file of a fixture: one jar packed from a layout-assets operation over the raw input. An analysis test
    runs no action, so the packer never reads it. The content states what the chain would pack."""
    return json.encode({
        "version": 1,
        "plugin": "test.plugin",
        "variant": variant,
        "assets": [{
            "destination": destination,
            "recipe": {
                "sources": [
                    {"input": "layout-assets:raw:output", "kind": "prepared", "filter": "prepared"},
                    {"input": "descriptor", "kind": "file", "filter": "none", "entry": "META-INF/plugin.xml", "options": ["patch"]},
                ],
                "writer": {"manifest": "drop", "mergeEntities": True},
            },
        }],
        "preparations": [{"id": "layout-assets:raw", "inputs": ["raw"], "outputs": ["layout-assets:raw:output"], "modelSignature": "0" * 64}],
        "operations": [{
            "id": "layout-assets:raw",
            "kind": "layout-assets",
            "inputs": [{"artifact": "raw"}],
            "output": "layout-assets:raw:output",
            "manifest": "keep",
            "layoutAssets": {"format": "entries", "assets": [{"destination": "", "sources": [0]}]},
        }],
    }) + "\n"

_PLAN = _plan("", "lib/test.jar")

# The folded form of the same plan: the variant is the chain's platform, and the leaf that differs per platform is a
# slot. The graph of each chain resolves it from the call's `platform_values`.
_FOLDED_PLAN = _plan("{platform}", "{platform:destination}")

# A folded plan without a slot: only the variant differs per platform. The call states neither `platform_values` nor
# `platform_plans`.
_ZERO_SLOT_PLAN = _plan("{platform}", "lib/test.jar")

def _check_platform_values_refusals(main_module):
    """Fails at load time when `platform_values_error` accepts a shape or a value the macro must refuse, or refuses a
    call that fits its platforms."""
    platforms = ["linux_x64", "darwin_aarch64"]
    values = {"linux_x64": {"destination": "lib/linux"}, "darwin_aarch64": {"destination": "lib/darwin"}}
    for call_platforms, platform_values, platform_plans, expected in [
        (None, values, False, "platform_values without platforms"),
        (["linux_x64"], values, False, "but its platforms are"),
        (platforms, {"linux_x64": {"destination": "lib/linux"}, "darwin_aarch64": {"pattern": "libx"}}, False, "states the slots"),
        (platforms, {"linux_x64": {"destination": 'a"b'}, "darwin_aarch64": {"destination": "b"}}, False, "needs JSON escaping"),
        (platforms, {"linux_x64": {"destination": "{platform}"}, "darwin_aarch64": {"destination": "b"}}, False, "holds a token"),
        (None, {}, True, "platform_plans without platforms"),
        (platforms, values, True, "states platform_values and platform_plans"),
    ]:
        error = platform_values_error(main_module, call_platforms, platform_values, platform_plans)
        if error == None or expected not in error:
            fail("platform_values_error accepted %s and platform_plans %s with platforms %s: %s" % (platform_values, platform_plans, call_platforms, error))
    for accepted, platform_plans in [({}, False), (values, False), ({}, True)]:
        error = platform_values_error(main_module, platforms, accepted, platform_plans)
        if error != None:
            fail("platform_values_error refused %s and platform_plans %s: %s" % (accepted, platform_plans, error))

def _reused_component_test_impl(ctx):
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    remainder = ctx.attr.remainder[0][DevPluginRemainderInfo]
    content = ctx.attr.content_jar[ContentModuleJarInfo]
    component = target[IntellijDevComponentInfo]
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "CollectDevPluginComponent"]
    asserts.equals(env, 1, len(actions))

    # The macro derives the remainder and the component from one list of owner targets, so the reused content module
    # jar reaches the payload beside the remainder.
    payload = component.payload.to_list()
    asserts.equals(env, 2, len(payload))
    asserts.true(env, remainder.outputs["lib/test.jar"].short_path in _short_paths(payload))
    asserts.true(env, content.jar.short_path in [file.short_path for file in payload])

    # The reused jar is placed at `lib/modules/<module>.jar` beside the remainder output, so no file is cloned.
    placement = target[DistPlacementInfo]
    asserts.equals(
        env,
        {
            "plugins/test/lib/test.jar": remainder.outputs["lib/test.jar"].short_path,
            "plugins/test/lib/modules/%s.jar" % content.module_name: content.jar.short_path,
        },
        {key: value.short_path for key, value in placement.files.items()},
    )
    asserts.equals(env, [content.jar.short_path], [file.short_path for file in remainder.independent_artifacts.to_list()])

    # The module name is the key of the reused jar: the component writes it as the artifact of the collection row.
    spec_actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "FileWrite"]
    asserts.equals(env, 1, len(spec_actions))
    spec = json.decode(spec_actions[0].content)
    asserts.equals(env, [content.module_name], [row["artifact"] for row in spec["independent"]])
    sources = [row["source"] for row in spec["independent"]]
    asserts.equals(env, 1, len(sources))
    asserts.true(env, sources[0].endswith("/" + content.jar.short_path.removeprefix("../")), sources[0])

    # The component forwards the layout part of its remainder, and no action of its own writes one.
    layout = ctx.attr.remainder[0][DistRuntimeLayoutInfo]
    asserts.equals(env, layout.part.short_path, target[DistRuntimeLayoutInfo].part.short_path)
    return analysistest.end(env)

_reused_component_test = analysistest.make(
    _reused_component_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {
        "remainder": attr.label(mandatory = True, cfg = dist_stamp_class_consumer_transition, providers = [DevPluginRemainderInfo]),
        "content_jar": attr.label(mandatory = True, providers = [ContentModuleJarInfo]),
    } | _PRODUCT_ATTRS,
)

def _reused_remainder_test_impl(ctx):
    """The remainder action names each reused module to the packer, and no other input of it overlaps the reused jar."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    content = ctx.attr.content_jar[ContentModuleJarInfo]
    remainder = target[DevPluginRemainderInfo]
    asserts.equals(env, [content.jar.short_path], [file.short_path for file in remainder.independent_artifacts.to_list()])
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "PackPluginRemainder"]
    asserts.equals(env, 1, len(actions))
    asserts.equals(env, ["--independent-module=" + content.module_name], [argument for argument in actions[0].argv if argument.startswith("--independent-module=")])
    asserts.false(env, content.jar.short_path in [file.short_path for file in actions[0].inputs.to_list()])

    # The reused jar's members are raw content of the plugin, though the remainder action never reads them.
    raw_content = target[DistContentInfo]
    asserts.equals(env, [jar.short_path for jar in content.member_jars], [file.short_path for file in raw_content.module_jars.to_list()])
    asserts.equals(env, list(content.library_jars), raw_content.library_jars.to_list())
    return analysistest.end(env)

_reused_remainder_test = analysistest.make(
    _reused_remainder_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {"content_jar": attr.label(mandatory = True, providers = [ContentModuleJarInfo])},
)

def _remainder_outputs_test_impl(ctx):
    """The remainder declares one file per file asset and one directory per outermost tree asset, below its root."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    remainder = target[DevPluginRemainderInfo]
    asserts.equals(env, sorted(ctx.attr.files), sorted([key for key, file in remainder.outputs.items() if not file.is_directory]))
    asserts.equals(env, sorted(ctx.attr.trees), sorted([key for key, file in remainder.outputs.items() if file.is_directory]))
    asserts.equals(env, ctx.attr.executables, remainder.executables)
    for key, file in remainder.outputs.items():
        asserts.equals(env, remainder.root + ("/" + key if key else ""), file.path)
    actions = [action for action in analysistest.target_actions(env) if action.mnemonic == "PackPluginRemainder"]
    asserts.equals(env, 1, len(actions))
    asserts.equals(env, remainder.outputs.values() + [remainder.metadata, remainder.assets], actions[0].outputs.to_list())
    return analysistest.end(env)

_REMAINDER_OUTPUTS_ATTRS = {
    "files": attr.string_list(doc = "The file destinations the remainder declares."),
    "trees": attr.string_list(doc = "The tree destinations the remainder declares."),
    "executables": attr.string_list(doc = "The declared files with the executable bit."),
}

_remainder_outputs_test = analysistest.make(_remainder_outputs_test_impl, config_settings = _PRODUCT_CONFIG, attrs = _REMAINDER_OUTPUTS_ATTRS)

# The product of the refusal case: its mode is `frontend`, so a descriptor that refuses a module for that mode omits it.
_FRONTEND_PRODUCT_CONFIG = {
    str(Label("//build:dist_stamp_class")): "frontend",
}

_refused_remainder_outputs_test = analysistest.make(_remainder_outputs_test_impl, config_settings = _FRONTEND_PRODUCT_CONFIG, attrs = _REMAINDER_OUTPUTS_ATTRS)

_frontend_split_part_test = analysistest.make(_split_part_test_impl, config_settings = _FRONTEND_PRODUCT_CONFIG, attrs = _SPLIT_PART_ATTRS)

_frontend_split_component_test = analysistest.make(_split_component_test_impl, config_settings = _FRONTEND_PRODUCT_CONFIG, attrs = _SPLIT_COMPONENT_ATTRS)

_expected_frontend_failure_test = analysistest.make(
    _expected_failure_test_impl,
    expect_failure = True,
    config_settings = _FRONTEND_PRODUCT_CONFIG,
    attrs = {"expected_message": attr.string(mandatory = True)},
)

def _placement_test_impl(ctx):
    """A component places the remainder outputs and the reused jars at their destinations, or states no placement."""
    env = analysistest.begin(ctx)
    target = analysistest.target_under_test(env)
    if not ctx.attr.placed:
        asserts.false(env, DistPlacementInfo in target)
        return analysistest.end(env)
    placement = target[DistPlacementInfo]
    asserts.equals(env, sorted(ctx.attr.files), sorted(placement.files.keys()))
    asserts.equals(env, sorted(ctx.attr.trees), sorted(placement.trees.keys()))

    # The collector reads the patterns from the spec. The placement marks the placed files that they match, and no file
    # below a placed tree.
    asserts.equals(env, ctx.attr.executables, placement.executables)
    specs = [action for action in analysistest.target_actions(env) if [file for file in action.outputs.to_list() if file.basename.endswith(".collection.json")]]
    asserts.equals(env, 1, len(specs))
    asserts.equals(env, ctx.attr.patterns, json.decode(specs[0].content).get("executables", []))
    return analysistest.end(env)

_placement_test = analysistest.make(
    _placement_test_impl,
    config_settings = _PRODUCT_CONFIG,
    attrs = {
        "placed": attr.bool(default = True, doc = "Whether the component states a placement."),
        "files": attr.string_list(doc = "The placed file destinations."),
        "trees": attr.string_list(doc = "The placed tree destinations."),
        "executables": attr.string_list(doc = "The placed file destinations with the executable bit."),
        "patterns": attr.string_list(doc = "The executable patterns of the collector spec."),
    },
)

def dev_plugin_remainder_test_suite(name):
    """Declares the focused generated-component tests.

    Args:
        name: The test suite name. It must be `dev_plugin_remainder_tests`, because the test configurations name its
            product info.
    """
    if name != _SUITE or native.package_name() != _PACKAGE.lstrip("/"):
        fail("dev_plugin_remainder_test_suite must be declared as '%s' in package '%s'" % (_SUITE, _PACKAGE))
    projection = name + "_projection"
    descriptor_source = name + "_descriptor_source"
    raw = name + "_raw"
    for target in [projection, raw]:
        _file(name = target)
    _descriptor_source_file(
        name = descriptor_source,
        tags = ["manual"],
    )
    normal_main_module = "test.%s.normal" % name
    normal_descriptor = dist_plugin_descriptor_target_name(normal_main_module)
    dist_plugin_descriptor(
        main_module = normal_main_module,
        descriptor = ":" + descriptor_source,
    )
    scrambled_main_module = "test.%s.scrambled" % name
    scrambled_descriptor = dist_plugin_descriptor_target_name(scrambled_main_module)
    dist_plugin_descriptor(
        main_module = scrambled_main_module,
        descriptor = ":" + descriptor_source,
        embed_content_modules = False,
    )

    graph = name + "_graph"
    dev_plugin_file_graph(
        name = graph,
        projection = ":" + projection,
    )
    graph_test = graph + "_test"
    _graph_test(
        name = graph_test,
        target_under_test = ":" + graph,
        projection = ":" + projection,
    )

    source_files = name + "_source_files"
    _source_files(name = source_files)
    resources = name + "_resources"
    native.filegroup(name = resources, srcs = [":" + source_files])
    source_tree_graph = name + "_source_tree_graph"
    dev_plugin_file_graph(
        name = source_tree_graph,
        projection = ":" + projection,
        source_tree_targets = {"source-tree": ":" + resources},
        source_tree_prefixes = {"source-tree": native.package_name() + "/" + source_files + ".source-root"},
    )
    source_tree_graph_test = source_tree_graph + "_test"
    _source_tree_graph_test(
        name = source_tree_graph_test,
        target_under_test = ":" + source_tree_graph,
        projection = ":" + projection,
        included = ["first.txt", "second.txt"],
        resources = ":" + resources,
        source_tree_id = "source-tree",
    )
    root_source_tree_graph = name + "_root_source_tree_graph"
    dev_plugin_file_graph(
        name = root_source_tree_graph,
        projection = ":" + projection,
        source_tree_targets = {"root-source-tree": ":" + resources},
        source_tree_prefixes = {"root-source-tree": ""},
    )
    root_source_tree_graph_test = root_source_tree_graph + "_test"
    _source_tree_graph_test(
        name = root_source_tree_graph_test,
        target_under_test = ":" + root_source_tree_graph,
        projection = ":" + projection,
        included = ["first.txt", "second.txt", source_files + ".outside.txt"],
        resources = ":" + resources,
        source_tree_id = "root-source-tree",
    )

    # One target under two IDs: the ID-keyed attribute needs no alias for that.
    shared_source_tree_graph = name + "_shared_source_tree_graph"
    dev_plugin_file_graph(
        name = shared_source_tree_graph,
        projection = ":" + projection,
        source_tree_targets = {
            "shared-source-tree-first": ":" + resources,
            "shared-source-tree-second": ":" + resources,
        },
        source_tree_prefixes = {
            "shared-source-tree-first": native.package_name() + "/" + source_files + ".source-root",
            "shared-source-tree-second": native.package_name() + "/" + source_files + ".source-root",
        },
    )
    shared_source_tree_graph_test = shared_source_tree_graph + "_test"
    _shared_source_tree_graph_test(
        name = shared_source_tree_graph_test,
        target_under_test = ":" + shared_source_tree_graph,
    )
    source_tree_catalogue = name + "_source_tree_catalogue"
    dev_plugin_artifact_catalogue(
        name = source_tree_catalogue,
        source_tree_graph = ":" + source_tree_graph,
    )
    source_tree_catalogue_test = source_tree_catalogue + "_test"
    _source_tree_catalogue_test(
        name = source_tree_catalogue_test,
        target_under_test = ":" + source_tree_catalogue,
        graph = ":" + source_tree_graph,
    )

    # A library reaches the catalogue as its version-free container. The rule expands it to its member jars.
    library_first = name + "_library_first"
    library_second = name + "_library_second"
    for jar in [library_first, library_second]:
        _fixture_module(name = jar, module_name = "test." + jar)
    _fixture_library(name = name + "_two_library", jars = [":" + library_second, ":" + library_first])
    _fixture_library(name = name + "_shared_library", jars = [":" + library_second])
    library_catalogue = name + "_library_catalogue"
    dev_plugin_artifact_catalogue(
        name = library_catalogue,
        resource_inputs = {":" + raw: "raw"},
        libraries = {
            ":" + name + "_two_library": "@lib//:two",
            ":" + name + "_shared_library": "@lib//:shared",
        },
    )
    library_catalogue_test = library_catalogue + "_test"
    _library_catalogue_test(
        name = library_catalogue_test,
        target_under_test = ":" + library_catalogue,
        jars = [":" + library_second, ":" + library_first],
        containers = [":" + name + "_two_library", ":" + name + "_shared_library"],
    )

    # A library jar the plan names jar by jar is an archive input. The catalogue binds it under its ID and hands it to
    # the content boundary under its own label, in the neutral configuration of the compiled inputs. A jar among the
    # resource inputs is a resource and no content: a downloaded jar arrives that way.
    archive = name + "_archive"
    _jar_file(name = archive)
    archive_compiled = name + "_archive_compiled"
    _fixture_module(name = archive_compiled, module_name = "test." + archive_compiled)
    archive_catalogue = name + "_archive_catalogue"
    dev_plugin_artifact_catalogue(
        name = archive_catalogue,
        artifact_inputs = {":" + archive_compiled: "compiled"},
        archive_inputs = {":" + archive: "archive"},
        resource_inputs = {":" + raw: "raw"},
    )
    archive_catalogue_test = archive_catalogue + "_test"
    _archive_catalogue_test(
        name = archive_catalogue_test,
        target_under_test = ":" + archive_catalogue,
        archive = ":" + archive,
    )

    # With signing on, each library jar gets the overlay of its signed native entries: a library container through the
    # aspect, an archive through a signing action of the catalogue.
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
    overlay_jar = name + "_overlay_jar"
    _jar_file(name = overlay_jar, tags = ["manual"])
    java_import(name = overlay_jar + "_import", jars = [":" + overlay_jar + ".jar"], tags = ["manual"])
    overlay_catalogue = name + "_overlay_catalogue"
    dev_plugin_artifact_catalogue(
        name = overlay_catalogue,
        artifact_inputs = {":" + archive_compiled: "compiled"},
        archive_inputs = {":" + archive: "archive"},
        resource_inputs = {":" + raw: "raw"},
        libraries = {":" + overlay_jar + "_import": "@lib//:signed"},
    )
    overlay_catalogue_test = overlay_catalogue + "_test"
    _overlay_catalogue_test(
        name = overlay_catalogue_test,
        target_under_test = ":" + overlay_catalogue,
        archive = ":" + archive,
        library_jar = ":" + overlay_jar + ".jar",
    )
    resource_jar_catalogue = name + "_resource_jar_catalogue"
    dev_plugin_artifact_catalogue(
        name = resource_jar_catalogue,
        resource_inputs = {":" + archive: "downloaded"},
    )
    resource_jar_catalogue_test = resource_jar_catalogue + "_test"
    _resource_jar_catalogue_test(
        name = resource_jar_catalogue_test,
        target_under_test = ":" + resource_jar_catalogue,
    )

    # An optional source tree: the same target and ID shape as a required tree, present with files below the prefix
    # and absent with none. A required tree with no file below its prefix fails, and an optional ID must name a tree.
    absent_prefix = native.package_name() + "/" + source_files + ".absent"
    optional_source_tree_tests = []
    for suffix, prefix, included in [
        ("present", native.package_name() + "/" + source_files + ".source-root", ["first.txt", "second.txt"]),
        ("absent", absent_prefix, []),
    ]:
        optional_graph = name + "_optional_" + suffix + "_source_tree_graph"
        dev_plugin_file_graph(
            name = optional_graph,
            projection = ":" + projection,
            source_tree_targets = {"optional-tree": ":" + resources},
            source_tree_prefixes = {"optional-tree": prefix},
            optional_source_trees = ["optional-tree"],
        )
        optional_graph_test = optional_graph + "_test"
        _optional_source_tree_graph_test(
            name = optional_graph_test,
            target_under_test = ":" + optional_graph,
            projection = ":" + projection,
            included = included,
            resources = ":" + resources,
            source_tree_id = "optional-tree",
        )
        optional_source_tree_tests.append(optional_graph_test)
        optional_catalogue = name + "_optional_" + suffix + "_source_tree_catalogue"
        dev_plugin_artifact_catalogue(
            name = optional_catalogue,
            source_tree_graph = ":" + optional_graph,
        )
        optional_catalogue_test = optional_catalogue + "_test"
        _source_tree_catalogue_test(
            name = optional_catalogue_test,
            target_under_test = ":" + optional_catalogue,
            graph = ":" + optional_graph,
            source_tree_id = "optional-tree",
        )
        optional_source_tree_tests.append(optional_catalogue_test)
    for suffix, prefix, optional_source_trees, expected_message in [
        ("required_absent", absent_prefix, [], "has no declared File below"),
        ("undeclared_optional", absent_prefix, ["optional-tree", "missing-tree"], "optional source tree IDs are not declared source trees"),
    ]:
        refused_source_tree_graph = name + "_" + suffix + "_source_tree_graph"
        dev_plugin_file_graph(
            name = refused_source_tree_graph,
            projection = ":" + projection,
            source_tree_targets = {"optional-tree": ":" + resources},
            source_tree_prefixes = {"optional-tree": prefix},
            optional_source_trees = optional_source_trees,
            tags = ["manual"],
        )
        refused_source_tree_graph_test = refused_source_tree_graph + "_test"
        _expected_failure_test(
            name = refused_source_tree_graph_test,
            target_under_test = ":" + refused_source_tree_graph,
            expected_message = expected_message,
        )
        optional_source_tree_tests.append(refused_source_tree_graph_test)

    unsafe_source_tree_graph = name + "_unsafe_source_tree_graph"
    dev_plugin_file_graph(
        name = unsafe_source_tree_graph,
        projection = ":" + projection,
        source_tree_targets = {"source-tree": ":" + resources},
        source_tree_prefixes = {"source-tree": "../unsafe"},
        tags = ["manual"],
    )
    unsafe_source_tree_graph_test = unsafe_source_tree_graph + "_test"
    _expected_failure_test(
        name = unsafe_source_tree_graph_test,
        target_under_test = ":" + unsafe_source_tree_graph,
        expected_message = "unsafe repository-relative prefix",
    )

    # The explicit rules: a remainder over a normal descriptor and over a descriptor that embeds no content module.
    plan_file = name + "_plan"
    _file(name = plan_file, content = _PLAN)
    plan_graph = name + "_plan_graph"
    dev_plugin_file_graph(
        name = plan_graph,
        projection = ":" + plan_file,
    )
    remainders = {}
    remainder_tests = []
    for suffix, descriptor, separate_classpath_descriptor in [
        ("normal", normal_descriptor, False),
        ("scrambled", scrambled_descriptor, True),
    ]:
        catalogue = name + "_" + suffix + "_catalogue"
        dev_plugin_artifact_catalogue(
            name = catalogue,
            resource_inputs = {
                ":" + descriptor: "descriptor",
                ":" + raw: "raw",
            },
        )
        remainder = name + "_" + suffix + "_remainder"
        remainders[suffix] = remainder
        dev_plugin_remainder_from_plan(
            name = remainder,
            graph = ":" + plan_graph,
            artifact_catalogue = ":" + catalogue,
            descriptor = ":" + descriptor,
            plugin_directory = "plugins/test",
            remainder_files = {"lib/test.jar": []},
            tags = ["manual"],
        )
        remainder_test = remainder + "_test"
        remainder_tests.append(remainder_test)
        _remainder_from_plan_test(
            name = remainder_test,
            target_under_test = ":" + remainder,
            graph = ":" + plan_graph,
            catalogue = ":" + catalogue,
            descriptor = ":" + descriptor,
            classpath_descriptor_target = ":" + descriptor + "_classpath" if separate_classpath_descriptor else None,
            raw = ":" + raw,
            separate_classpath_descriptor = separate_classpath_descriptor,
        )

    remainder = remainders["normal"]

    # The declared outputs. A tree holds the assets below it, so only the outermost tree and the files outside a tree
    # are outputs. A tree at the plugin root is the root itself. A file whose every module the mode refuses is omitted.
    outputs_tests = []
    refusing_main_module = "test.%s.refusing" % name
    refusing_descriptor = dist_plugin_descriptor_target_name(refusing_main_module)
    dist_plugin_descriptor(
        main_module = refusing_main_module,
        descriptor = ":" + descriptor_source,
        mode_refused_content_modules = {"frontend": ["test.refused"]},
    )
    refusing_scrambled_main_module = "test.%s.refusing.scrambled" % name
    refusing_scrambled_descriptor = dist_plugin_descriptor_target_name(refusing_scrambled_main_module)
    dist_plugin_descriptor(
        main_module = refusing_scrambled_main_module,
        descriptor = ":" + descriptor_source,
        mode_refused_content_modules = {"frontend": ["test.refused"]},
        embed_content_modules = False,
    )
    for suffix, test_rule, descriptor, arguments, expected in [
        (
            "nested",
            _remainder_outputs_test,
            normal_descriptor,
            {
                "remainder_files": {
                    "lib/test.jar": ["test.kept"],
                    "lib/server/server.jar": [],
                    "lib/run.sh": [],
                    "bin/tool": [],
                    "bin/helpers/helper.py": [],
                },
                "remainder_trees": ["lib/server", "bin", "bin/helpers"],
                "remainder_executables": ["lib/run.sh", "bin/tool"],
            },
            struct(files = ["lib/run.sh", "lib/test.jar"], trees = ["bin", "lib/server"], executables = ["lib/run.sh"]),
        ),
        (
            "root_tree",
            _remainder_outputs_test,
            normal_descriptor,
            {"remainder_files": {"lib/test.jar": []}, "remainder_trees": ["", "lib/native"]},
            struct(files = [], trees = [""], executables = []),
        ),
        (
            "refused",
            _refused_remainder_outputs_test,
            refusing_descriptor,
            {"remainder_files": {
                "lib/test.jar": [],
                "lib/modules/test.refused.jar": ["test.refused"],
                "lib/mixed.jar": ["test.refused", "test.kept"],
            }},
            struct(files = ["lib/mixed.jar", "lib/test.jar"], trees = [], executables = []),
        ),
        (
            # An asset of `omitted_assets`, whose input the catalogue lacks, has no output, as a refused one.
            "omitted",
            _remainder_outputs_test,
            normal_descriptor,
            {
                "remainder_files": {"lib/test.jar": [], "bin/tool": []},
                "remainder_trees": ["tool/license"],
                "remainder_executables": ["bin/tool"],
                "omitted_assets": ["bin/tool", "tool/license"],
            },
            struct(files = ["lib/test.jar"], trees = [], executables = []),
        ),
    ]:
        outputs_remainder = name + "_outputs_" + suffix + "_remainder"
        dev_plugin_remainder_from_plan(
            name = outputs_remainder,
            graph = ":" + plan_graph,
            artifact_catalogue = ":" + name + "_normal_catalogue",
            descriptor = ":" + descriptor,
            plugin_directory = "plugins/test",
            tags = ["manual"],
            **arguments
        )
        outputs_test = outputs_remainder + "_test"
        test_rule(
            name = outputs_test,
            target_under_test = ":" + outputs_remainder,
            files = expected.files,
            trees = expected.trees,
            executables = expected.executables,
        )
        outputs_tests.append(outputs_test)
    for suffix, arguments in [
        ("tree_and_file", {"remainder_files": {"lib": []}, "remainder_trees": ["lib"]}),
        ("unsafe", {"remainder_files": {"../lib/test.jar": []}}),
        ("executable_tree", {"remainder_trees": ["bin"], "remainder_executables": ["bin"]}),
        ("unknown_omitted", {"remainder_files": {"lib/test.jar": []}, "omitted_assets": ["bin/tool"]}),
    ]:
        refused_remainder = name + "_outputs_" + suffix + "_remainder"
        dev_plugin_remainder_from_plan(
            name = refused_remainder,
            graph = ":" + plan_graph,
            artifact_catalogue = ":" + name + "_normal_catalogue",
            descriptor = ":" + normal_descriptor,
            plugin_directory = "plugins/test",
            tags = ["manual"],
            **arguments
        )
        refused_test = refused_remainder + "_test"
        _expected_product_failure_test(
            name = refused_test,
            target_under_test = ":" + refused_remainder,
            expected_message = {
                "tree_and_file": "is a file asset and a tree asset",
                "unsafe": "is no safe destination",
                "executable_tree": "is no file asset",
                "unknown_omitted": "is no file asset and no tree asset",
            }[suffix],
        )
        outputs_tests.append(refused_test)

    component = name + "_component"
    dev_plugin_component(
        name = component,
        remainder = ":" + remainder,
        plugin_directory = "plugins/test",
        component_name = "plugin-test",
        target_platform = "linux_x64",
        tags = ["manual"],
    )
    component_test = component + "_test"
    _component_test(
        name = component_test,
        target_under_test = ":" + component,
        remainder = ":" + remainder,
    )

    neutral_component = name + "_neutral_component"
    dev_plugin_component(
        name = neutral_component,
        remainder = ":" + remainder,
        plugin_directory = "plugins/test",
        component_name = "plugin-test",
        tags = ["manual"],
    )
    neutral_component_test = neutral_component + "_test"
    _component_test(
        name = neutral_component_test,
        target_under_test = ":" + neutral_component,
        remainder = ":" + remainder,
        neutral = True,
    )

    # The explicit form declares the four targets of a chain under the generator's names. The component takes the
    # visibility the call states.
    member = name + "_member"
    _fixture_module(name = member, module_name = "test.%s.member" % name)
    content_module_jar(module = ":" + member)
    content_jar = content_module_jar_target_name(member)
    complex = name + "_complex"
    dist_complex_plugin_variant(
        name = complex,
        projection = ":" + projection,
        descriptor = ":" + normal_descriptor,
        plugin_directory = "plugins/test",
        component_name = "plugin-test",
        target_platform = "linux_x64",
        resource_inputs = {
            ":" + normal_descriptor: "descriptor",
            ":" + raw: "raw",
        },
        independent_artifacts = [":" + content_jar],
        remainder_files = {"lib/test.jar": []},
        tags = ["manual"],
        visibility = ["//visibility:private"],
    )
    _check_chain_shape(complex, component_visibility = ["//visibility:private"])
    complex_graph_test = complex + "_graph_test"
    _graph_resolution_test(
        name = complex_graph_test,
        target_under_test = ":" + complex + "_graph",
        projection = ":" + projection,
        platform = "linux_x64",
        consumer = ":" + complex + "_remainder",
    )
    complex_component_test = complex + "_component_test"
    _reused_component_test(
        name = complex_component_test,
        target_under_test = ":" + complex + "_component",
        remainder = ":" + complex + "_remainder",
        content_jar = ":" + content_jar,
    )
    complex_remainder_test = complex + "_remainder_test"
    _reused_remainder_test(
        name = complex_remainder_test,
        target_under_test = ":" + complex + "_remainder",
        content_jar = ":" + content_jar,
    )

    # A reused jar outside `lib/modules/<module>.jar` states its destination. A reused jar below a remainder tree has
    # no placement, because a runfiles tree cannot write below a linked directory.
    placement_tests = []
    member_module = "test.%s.member" % name
    for suffix, arguments, expected in [
        (
            "moved",
            {"remainder_trees": ["lib/native"], "independent_destinations": {member_module: "lib/member.jar"}},
            struct(placed = True, files = ["plugins/test/lib/member.jar"], trees = ["plugins/test/lib/native"], executables = []),
        ),
        (
            "executable",
            {
                "remainder_trees": ["lib/native"],
                "independent_destinations": {member_module: "lib/member.jar"},
                "executables": ["lib/*.jar", "lib/native/**"],
            },
            struct(placed = True, files = ["plugins/test/lib/member.jar"], trees = ["plugins/test/lib/native"], executables = ["plugins/test/lib/member.jar"]),
        ),
        ("below_tree", {"remainder_trees": ["lib"]}, struct(placed = False, files = [], trees = [], executables = [])),
    ]:
        placement_chain = complex + "_" + suffix
        dist_complex_plugin_variant(
            name = placement_chain,
            projection = ":" + projection,
            descriptor = ":" + normal_descriptor,
            plugin_directory = "plugins/test",
            component_name = "plugin-test",
            target_platform = "linux_x64",
            resource_inputs = {
                ":" + normal_descriptor: "descriptor",
                ":" + raw: "raw",
            },
            independent_artifacts = [":" + content_jar],
            tags = ["manual"],
            **arguments
        )
        placement_test = placement_chain + "_placement_test"
        _placement_test(
            name = placement_test,
            target_under_test = ":" + placement_chain + "_component",
            placed = expected.placed,
            files = expected.files,
            trees = expected.trees,
            executables = expected.executables,
            patterns = arguments.get("executables", []),
        )
        placement_tests.append(placement_test)

    # The variant sorts a resource whose label names a jar into the archive inputs. So a library jar the plan names
    # jar by jar reaches the content boundary in the neutral configuration without a generated argument of its own.
    archive_chain = name + "_archive_chain"
    dist_complex_plugin_variant(
        name = archive_chain,
        projection = ":" + plan_file,
        descriptor = ":" + normal_descriptor,
        plugin_directory = "plugins/test",
        component_name = "plugin-test",
        target_platform = "linux_x64",
        artifact_inputs = {":" + archive_compiled: "compiled"},
        resource_inputs = {
            ":" + normal_descriptor: "descriptor",
            ":" + archive + ".jar": "archive",
            ":" + raw: "raw",
        },
        remainder_files = {"lib/test.jar": []},
        tags = ["manual"],
    )
    archive_chain_test = archive_chain + "_catalogue_test"
    _archive_catalogue_test(
        name = archive_chain_test,
        target_under_test = ":" + archive_chain + "_catalogue",
        archive = ":" + archive + ".jar",
        artifact_ids = ["compiled", "archive", "descriptor", "raw"],
    )

    # A chain over a plan file with a layout-assets operation. The packer executes the operation in the remainder
    # action. The same action writes the asset table that the component reads.
    plan_chain = name + "_plan_chain"
    dist_complex_plugin_variant(
        name = plan_chain,
        projection = ":" + plan_file,
        descriptor = ":" + normal_descriptor,
        plugin_directory = "plugins/test",
        component_name = "plugin-test",
        target_platform = "linux_x64",
        resource_inputs = {
            ":" + normal_descriptor: "descriptor",
            ":" + raw: "raw",
        },
        remainder_files = {"lib/test.jar": []},
        tags = ["manual"],
    )
    _check_chain_shape(plan_chain)
    plan_chain_graph_test = plan_chain + "_graph_test"
    _graph_resolution_test(
        name = plan_chain_graph_test,
        target_under_test = ":" + plan_chain + "_graph",
        projection = ":" + plan_file,
        platform = "linux_x64",
        consumer = ":" + plan_chain + "_remainder",
    )
    plan_chain_remainder_test = plan_chain + "_remainder_test"
    _remainder_from_plan_test(
        name = plan_chain_remainder_test,
        target_under_test = ":" + plan_chain + "_remainder",
        graph = ":" + plan_chain + "_graph",
        catalogue = ":" + plan_chain + "_catalogue",
        descriptor = ":" + normal_descriptor,
        raw = ":" + raw,
    )
    plan_chain_component_test = plan_chain + "_component_test"
    _component_test(
        name = plan_chain_component_test,
        target_under_test = ":" + plan_chain + "_component",
        remainder = ":" + plan_chain + "_remainder",
    )

    # A split remainder: the jar of the main module reads the descriptor, so the chain packs every other asset in a
    # neutral part. The descriptor part packs the main jar and writes the rows.
    split_chain = name + "_split_chain"
    dist_complex_plugin_variant(
        name = split_chain,
        projection = ":" + plan_file,
        descriptor = ":" + normal_descriptor,
        plugin_directory = "plugins/test",
        component_name = "plugin-test",
        target_platform = "linux_x64",
        resource_inputs = {
            ":" + normal_descriptor: "descriptor",
            ":" + raw: "raw",
        },
        remainder_files = {"lib/test.jar": ["plugin-test"], "lib/other.jar": []},
        tags = ["manual"],
    )
    split_tests = [split_chain + "_neutral_test", split_chain + "_descriptor_test", split_chain + "_chain_test", split_chain + "_component_test"]
    _split_part_test(name = split_tests[0], target_under_test = ":" + split_chain + "_neutral_remainder", part = "neutral", files = ["lib/other.jar"])
    _split_part_test(name = split_tests[1], target_under_test = ":" + split_chain + "_descriptor_remainder", part = "descriptor", files = ["lib/test.jar"], rows = [""])
    _split_chain_remainder_test(name = split_tests[2], target_under_test = ":" + split_chain + "_remainder")
    _split_component_test(name = split_tests[3], target_under_test = ":" + split_chain + "_component")

    # A split remainder of a leaf that refuses a module for `frontend`. A leaf that embeds every content module reads
    # no mode, so its descriptor part packs the main jar once, without a mode, and writes the rows of both modes. A
    # frontend component reads the frontend rows from there. A leaf that embeds no content module reads the mode, so
    # its descriptor part runs in the frontend class and writes the frontend rows alone.
    refusing_remainder_files = {
        "lib/test.jar": ["plugin-test"],
        "lib/other.jar": [],
        "lib/modules/test.refused.jar": ["test.refused"],
    }
    for case, descriptor, embed, rows, own_class in [
        ("embedding", refusing_descriptor, True, ["", "frontend"], False),
        ("scrambled", refusing_scrambled_descriptor, False, ["frontend"], True),
    ]:
        refusing_chain = name + "_refusing_" + case + "_chain"
        dist_complex_plugin_variant(
            name = refusing_chain,
            projection = ":" + plan_file,
            descriptor = ":" + descriptor,
            plugin_directory = "plugins/test",
            component_name = "plugin-test",
            target_platform = "linux_x64",
            resource_inputs = {
                ":" + descriptor: "descriptor",
                ":" + raw: "raw",
            },
            remainder_files = refusing_remainder_files,
            stamp_class_modes = ["frontend"],
            embed_content_modules = embed,
            tags = ["manual"],
        )
        split_tests.append(refusing_chain + "_descriptor_test")
        _frontend_split_part_test(
            name = split_tests[-1],
            target_under_test = ":" + refusing_chain + "_descriptor_remainder",
            part = "descriptor",
            files = ["lib/test.jar"],
            rows = rows,
            refusals = ["frontend:test.refused"],
        )
        split_tests.append(refusing_chain + "_component_test")
        _frontend_split_component_test(
            name = split_tests[-1],
            target_under_test = ":" + refusing_chain + "_component",
            rows_suffix = ".frontend",
            own_class = own_class,
        )

    # No mode may refuse every module of a descriptor asset, because the collector places every one.
    omitting_chain = name + "_omitting_chain"
    dist_complex_plugin_variant(
        name = omitting_chain,
        projection = ":" + plan_file,
        descriptor = ":" + refusing_descriptor,
        plugin_directory = "plugins/test",
        component_name = "test.refused",
        target_platform = "linux_x64",
        resource_inputs = {
            ":" + refusing_descriptor: "descriptor",
            ":" + raw: "raw",
        },
        remainder_files = {"lib/test.jar": ["test.refused"], "lib/other.jar": []},
        stamp_class_modes = ["frontend"],
        tags = ["manual"],
    )
    split_tests.append(omitting_chain + "_test")
    _expected_frontend_failure_test(
        name = split_tests[-1],
        target_under_test = ":" + omitting_chain + "_descriptor_remainder",
        expected_message = "the mode 'frontend' refuses every module of the descriptor asset 'lib/test.jar'",
    )

    # The derived form: one call, one chain per platform, the plan label `<main module>.<platform>.dev-plan.json` in
    # the package of the call and the descriptor entry derived, and the platform token substituted in a label.
    # `platform_plans` states that the call keeps a plan file per platform. The component of each chain takes the
    # executable patterns of its platform, and a platform that the dict omits has none.
    derived_module = "test.%s.derived" % name
    derived_platforms = ["linux_x64", "darwin_aarch64"]
    for platform in derived_platforms:
        _file(name = name + "_derived_raw_" + platform)
        _file(name = derived_module + "." + platform + ".dev-plan.json")
    dist_complex_plugin(
        main_module = derived_module,
        descriptor = ":" + normal_descriptor,
        platforms = derived_platforms,
        platform_plans = True,
        resource_inputs = {":" + name + "_derived_raw_{platform}": "raw"},
        executables = {"darwin_aarch64": ["bin/tool"]},
    )
    derived_tests = []
    for platform in derived_platforms:
        stem = derived_module + "_" + platform
        _check_chain_shape(stem)
        executables = native.existing_rule(stem + "_component")["executables"]
        if list(executables) != ({"darwin_aarch64": ["bin/tool"]}).get(platform, []):
            fail("chain %s states the executables %s" % (stem, executables))
        derived_test = stem + "_test"
        _derived_remainder_test(
            name = derived_test,
            target_under_test = ":" + stem + "_remainder",
            catalogue = ":" + stem + "_catalogue",
            raw = ":" + name + "_derived_raw_" + platform,
            descriptor_id = "descriptor:" + derived_module,
            plugin_directory = "plugins/" + derived_module.replace(".", "-"),
        )
        derived_tests.append(derived_test)
        derived_graph_test = stem + "_graph_test"
        _graph_resolution_test(
            name = derived_graph_test,
            target_under_test = ":" + stem + "_graph",
            projection = ":" + derived_module + "." + platform + ".dev-plan.json",
            platform = platform,
            consumer = ":" + stem + "_remainder",
        )
        derived_tests.append(derived_graph_test)

    # The homed form: `plan_package` names the package that holds the plan file, and the chain stays in the package of
    # the call. The plan home exports the file, as the community section of a cross-half plugin does.
    plan_home_module = "test.%s.plan_home" % name
    plan_home_package = "//" + native.package_name() + "/plan-home"
    plan_home_projection = plan_home_package + ":" + plan_home_module + ".linux_x64.dev-plan.json"
    plan_home_raw = name + "_plan_home_raw"
    _file(name = plan_home_raw)
    dist_complex_plugin(
        main_module = plan_home_module,
        plan_package = plan_home_package,
        descriptor = ":" + normal_descriptor,
        platforms = ["linux_x64"],
        platform_plans = True,
        resource_inputs = {":" + plan_home_raw: "raw"},
        tags = ["manual"],
    )
    plan_home_stem = plan_home_module + "_linux_x64"
    _check_chain_shape(plan_home_stem)
    plan_home_test = plan_home_stem + "_graph_test"
    _graph_resolution_test(
        name = plan_home_test,
        target_under_test = ":" + plan_home_stem + "_graph",
        projection = plan_home_projection,
        platform = "linux_x64",
        consumer = ":" + plan_home_stem + "_remainder",
    )

    # The folded form: one call, one plan file with tokens, one chain per platform, and the values of each platform on
    # the call. The graph of each chain resolves the plan file, and the from-plan remainder reads the resolved file.
    folded_module = "test.%s.folded" % name
    folded_platforms = ["linux_x64", "darwin_aarch64"]
    folded_values = {
        "linux_x64": {"destination": "lib/linux-x64/test.jar"},
        "darwin_aarch64": {"destination": "lib/darwin-aarch64/test.jar"},
    }
    _check_platform_values_refusals(folded_module)
    folded_projection = folded_module + ".dev-plan.json"
    _file(name = folded_projection, content = _FOLDED_PLAN)
    for platform in folded_platforms:
        _file(name = name + "_folded_raw_" + platform)
    dist_complex_plugin(
        main_module = folded_module,
        descriptor = ":" + normal_descriptor,
        platforms = folded_platforms,
        platform_values = folded_values,
        resource_inputs = {":" + name + "_folded_raw_{platform}": "raw"},
        tags = ["manual"],
    )
    folded_tests = []
    for platform in folded_platforms:
        stem = folded_module + "_" + platform
        _check_chain_shape(stem)
        folded_test = stem + "_graph_test"
        _graph_resolution_test(
            name = folded_test,
            target_under_test = ":" + stem + "_graph",
            projection = ":" + folded_projection,
            platform = platform,
            platform_values = folded_values[platform],
            consumer = ":" + stem + "_remainder",
        )
        folded_tests.append(folded_test)

    # The folded form without a slot: the call states neither `platform_values` nor `platform_plans`, so every chain
    # reads `<main module>.dev-plan.json`, and its graph substitutes the platform token alone.
    zero_slot_module = "test.%s.zero_slot" % name
    zero_slot_projection = zero_slot_module + ".dev-plan.json"
    _file(name = zero_slot_projection, content = _ZERO_SLOT_PLAN)
    for platform in folded_platforms:
        _file(name = name + "_zero_slot_raw_" + platform)
    dist_complex_plugin(
        main_module = zero_slot_module,
        descriptor = ":" + normal_descriptor,
        platforms = folded_platforms,
        resource_inputs = {":" + name + "_zero_slot_raw_{platform}": "raw"},
        tags = ["manual"],
    )
    for platform in folded_platforms:
        stem = zero_slot_module + "_" + platform
        _check_chain_shape(stem)
        zero_slot_test = stem + "_graph_test"
        _graph_resolution_test(
            name = zero_slot_test,
            target_under_test = ":" + stem + "_graph",
            projection = ":" + zero_slot_projection,
            platform = platform,
            consumer = ":" + stem + "_remainder",
        )
        folded_tests.append(zero_slot_test)

    # The plan class: `plan_class` names a plan text that differs from the baseline text, `<main module>.<plan_class>`,
    # before the platform of a refused fold and alone for a folded plan. The descriptor entry stays
    # `descriptor:<main module>`, and the chain stem does not change.
    class_module = "test.%s.plan_class" % name
    class_platforms = ["linux_x64", "darwin_aarch64"]
    for platform in class_platforms:
        _file(name = name + "_plan_class_raw_" + platform)
        _file(name = class_module + ".Light." + platform + ".dev-plan.json")
    dist_complex_plugin(
        main_module = class_module,
        plan_class = "Light",
        descriptor = ":" + normal_descriptor,
        platforms = class_platforms,
        platform_plans = True,
        resource_inputs = {":" + name + "_plan_class_raw_{platform}": "raw"},
        tags = ["manual"],
    )
    class_tests = []
    for platform in class_platforms:
        stem = class_module + "_" + platform
        _check_chain_shape(stem)
        class_graph_test = stem + "_graph_test"
        _graph_resolution_test(
            name = class_graph_test,
            target_under_test = ":" + stem + "_graph",
            projection = ":" + class_module + ".Light." + platform + ".dev-plan.json",
            platform = platform,
            consumer = ":" + stem + "_remainder",
        )
        class_tests.append(class_graph_test)
        class_remainder_test = stem + "_remainder_test"
        _derived_remainder_test(
            name = class_remainder_test,
            target_under_test = ":" + stem + "_remainder",
            catalogue = ":" + stem + "_catalogue",
            raw = ":" + name + "_plan_class_raw_" + platform,
            descriptor_id = "descriptor:" + class_module,
            plugin_directory = "plugins/" + class_module.replace(".", "-"),
        )
        class_tests.append(class_remainder_test)
    class_folded_module = "test.%s.plan_class_folded" % name
    class_folded_projection = class_folded_module + ".Light.dev-plan.json"
    _file(name = class_folded_projection, content = _FOLDED_PLAN)
    for platform in class_platforms:
        _file(name = name + "_plan_class_folded_raw_" + platform)
    dist_complex_plugin(
        main_module = class_folded_module,
        plan_class = "Light",
        descriptor = ":" + normal_descriptor,
        platforms = class_platforms,
        platform_values = folded_values,
        resource_inputs = {":" + name + "_plan_class_folded_raw_{platform}": "raw"},
        tags = ["manual"],
    )
    for platform in class_platforms:
        stem = class_folded_module + "_" + platform
        _check_chain_shape(stem)
        class_folded_test = stem + "_graph_test"
        _graph_resolution_test(
            name = class_folded_test,
            target_under_test = ":" + stem + "_graph",
            projection = ":" + class_folded_projection,
            platform = platform,
            platform_values = folded_values[platform],
            consumer = ":" + stem + "_remainder",
        )
        class_tests.append(class_folded_test)

    # The chain class: `chain_class` keeps the chain stems of a second call of one plugin apart,
    # `<main module>.<chain_class>[_<platform>]`. The call still reads the baseline plan file.
    chain_class_module = "test.%s.chain_class" % name
    chain_class_platforms = ["linux_x64"]
    for platform in chain_class_platforms:
        _file(name = name + "_chain_class_raw_" + platform)
        _file(name = chain_class_module + "." + platform + ".dev-plan.json")
    dist_complex_plugin(
        main_module = chain_class_module,
        chain_class = "Light",
        descriptor = ":" + normal_descriptor,
        platforms = chain_class_platforms,
        platform_plans = True,
        resource_inputs = {":" + name + "_chain_class_raw_{platform}": "raw"},
        tags = ["manual"],
    )
    for platform in chain_class_platforms:
        stem = chain_class_module + ".Light_" + platform
        _check_chain_shape(stem)
        chain_class_graph_test = stem + "_graph_test"
        _graph_resolution_test(
            name = chain_class_graph_test,
            target_under_test = ":" + stem + "_graph",
            projection = ":" + chain_class_module + "." + platform + ".dev-plan.json",
            platform = platform,
            consumer = ":" + stem + "_remainder",
        )
        class_tests.append(chain_class_graph_test)
        chain_class_component_test = stem + "_component_test"
        _component_test(
            name = chain_class_component_test,
            target_under_test = ":" + stem + "_component",
            remainder = ":" + stem + "_remainder",
            kind = chain_class_module,
        )
        class_tests.append(chain_class_component_test)

    # The graph refuses a slot value on a chain that serves every platform, and a value that cannot stand as a whole
    # JSON string leaf.
    refused_graph_tests = []
    for suffix, platform, platform_values, expected_message in [
        ("neutral_values", "", {"destination": "lib/test.jar"}, "serves every platform"),
        ("quoted_value", "linux_x64", {"destination": 'lib/"test".jar'}, "needs JSON escaping"),
        ("token_value", "linux_x64", {"destination": "lib/{platform}/test.jar"}, "holds a token"),
    ]:
        refused_graph = name + "_" + suffix + "_graph"
        dev_plugin_file_graph(
            name = refused_graph,
            projection = ":" + projection,
            platform = platform,
            platform_values = platform_values,
            tags = ["manual"],
        )
        refused_graph_test = refused_graph + "_test"
        _expected_failure_test(
            name = refused_graph_test,
            target_under_test = ":" + refused_graph,
            expected_message = expected_message,
        )
        refused_graph_tests.append(refused_graph_test)

    # Direct `files` per platform in `dist_complex_plugin`: different files per platform, bypassing the remainder.
    direct_files_module = "test.%s.direct_files" % name
    direct_files_platforms = ["linux_x64", "windows_x64"]
    _file(name = direct_files_module + ".dev-plan.json")
    _file(name = name + "_direct_linux_bin")
    _file(name = name + "_direct_windows_exe")
    dist_complex_plugin(
        main_module = direct_files_module,
        descriptor = ":" + normal_descriptor,
        platforms = direct_files_platforms,
        files = {
            "linux_x64": {"bin/agent": ":" + name + "_direct_linux_bin"},
            "windows_x64": {"bin/agent.exe": ":" + name + "_direct_windows_exe"},
        },
        executables = {
            "linux_x64": ["bin/agent"],
        },
        tags = ["manual"],
    )
    direct_files_tests = []
    for platform, expected_file, expected_dest, expected_exec in [
        ("linux_x64", ":" + name + "_direct_linux_bin", "plugins/" + direct_files_module.replace(".", "-") + "/bin/agent", ["plugins/" + direct_files_module.replace(".", "-") + "/bin/agent"]),
        ("windows_x64", ":" + name + "_direct_windows_exe", "plugins/" + direct_files_module.replace(".", "-") + "/bin/agent.exe", []),
    ]:
        test_name = "%s_%s_direct_files_test" % (direct_files_module, platform)
        _direct_files_component_test(
            name = test_name,
            target_under_test = ":%s_%s_component" % (direct_files_module, platform),
            expected_file = expected_file,
            expected_destination = expected_dest,
            expected_executables = expected_exec,
        )
        direct_files_tests.append(test_name)

    native.test_suite(
        name = name,
        tests = [
            graph_test,
            source_tree_graph_test,
            root_source_tree_graph_test,
            shared_source_tree_graph_test,
            source_tree_catalogue_test,
        ] + optional_source_tree_tests + [
            library_catalogue_test,
            archive_catalogue_test,
            overlay_catalogue_test,
            resource_jar_catalogue_test,
            unsafe_source_tree_graph_test,
        ] + remainder_tests + outputs_tests + placement_tests + [
            component_test,
            neutral_component_test,
            complex_graph_test,
            complex_component_test,
            complex_remainder_test,
            plan_chain_graph_test,
            plan_chain_remainder_test,
            plan_chain_component_test,
        ] + split_tests + [
            plan_home_test,
            archive_chain_test,
        ] + derived_tests + folded_tests + class_tests + refused_graph_tests + direct_files_tests,
    )
