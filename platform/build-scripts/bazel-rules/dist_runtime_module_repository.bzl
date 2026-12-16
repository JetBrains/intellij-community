"""The runtime module repository of the distribution, `modules/module-descriptors.dat` and `.jar`, from Bazel facts.

The layout of the repository is derived in Bazel. The platform payload states what each platform jar merges, and each
plugin component states the layout part of its own jars, see `DistRuntimeLayoutInfo`. The plan generator states
only the platform jars before and after the sorted range, see `dist_platform_jar_order.bzl`. Each producer of a part writes
the runtime module facts of its member modules beside it, see `runtime_facts_file`. `runtime-layout` joins the parts
into the `RuntimeModuleRepositoryLayout` and the facts into the module facts of the repository.
`runtime_module_repository_generator` writes the repository from the layout, the facts and the plugin descriptors.
"""

load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":dev_plugin.bzl", "DistRuntimeLayoutInfo")
load(":dist_content.bzl", "DistPlatformPayloadInfo")
load(":dist_platform_jar_order.bzl", "platform_jar_order")
load(":dist_plugin_descriptor.bzl", "DIST_STAMP_CLASS_CONSUMER_ATTRS", "dist_stamp_class_consumer_transition")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":ij_plugin_component.bzl", "IJ_PLUGIN_COMPONENTS_ATTR", "ij_plugin_component")
load(":intellij_dist.bzl", "IntellijProjectModelTreeInfo")
load(":runtime_module_facts.bzl", "merge_runtime_facts", "runtime_facts_file")

DistRuntimeLayoutPartsInfo = provider(
    doc = "The layout parts of the plugin components of one product, configured for that product.",
    fields = {"plugins": "list of `DistRuntimeLayoutInfo`, or a struct of its fields, in the order of the components."},
)

def _dist_runtime_layout_parts_impl(ctx):
    plugins = [target[DistRuntimeLayoutInfo] for target in ctx.attr.plugins]
    plugins.extend([ij_plugin_component(target, ctx.attr.stamp_class).runtime_layout for target in ctx.attr.ij_plugins])
    return [
        DefaultInfo(files = depset([info.part for info in plugins] + [info.facts for info in plugins] + [info.descriptor for info in plugins])),
        DistRuntimeLayoutPartsInfo(plugins = plugins),
    ]

dist_runtime_layout_parts = rule(
    doc = """The layout parts of the plugin components of one product.

    `plugins` need the mode of the product, which `stamp_class` sets on the way down, as `dist_plugin_content`
    does. A product and its embedded frontend state their plugins in two targets, because each is configured for its own
    mode.""",
    implementation = _dist_runtime_layout_parts_impl,
    attrs = {
        "plugins": attr.label_list(
            doc = "The plugin components. Each one publishes `DistRuntimeLayoutInfo`.",
            cfg = dist_stamp_class_consumer_transition,
            providers = [DistRuntimeLayoutInfo],
        ),
        "ij_plugins": IJ_PLUGIN_COMPONENTS_ATTR,
    } | DIST_STAMP_CLASS_CONSUMER_ATTRS,
)

def _platform_part(ctx, name, payload, descriptor_module, first, last, attr):
    """Writes the layout part of a core plugin at analysis, the packed platform jars in the platform jar order, and its facts.

    Returns `struct(part, facts)`.
    """
    layout = payload[DistPlatformPayloadInfo].layout
    order = platform_jar_order(layout, first = first, last = last)
    if order.error:
        fail("%s: %s" % (ctx.label, order.error), attr = attr)
    by_destination = {entry.destination: entry for entry in layout}
    part = ctx.actions.declare_file(ctx.label.name + "." + name + ".runtime-layout.json")
    ctx.actions.write(part, json.encode({
        "descriptorModule": descriptor_module,
        "directory": "",
        "order": "layout",
        "jars": [
            {
                "destination": "lib/" + entry.destination,
                "members": [{"module": module} for module in entry.member_modules] +
                           [{"library": library.label, "jars": [jar.path for jar in library.jars]} for library in entry.library_jars],
            }
            for entry in [by_destination[destination] for destination in order.destinations]
        ],
    }) + "\n")
    facts = merge_runtime_facts(ctx.label, [by_destination[destination].runtime_facts for destination in order.destinations])
    return struct(part = part, facts = runtime_facts_file(ctx, ctx.label.name + "." + name, facts))

def _dist_runtime_module_repository_impl(ctx):
    if bool(ctx.attr.frontend_platform_payload) != bool(ctx.attr.frontend_core_module):
        fail("%s: frontend_platform_payload and frontend_core_module go together" % ctx.label, attr = "frontend_core_module")

    # The core plugin first, then the bundled plugins, then the frontend-only plugins, as the reference states them.
    platform = _platform_part(ctx, "platform", ctx.attr.platform_payload, ctx.attr.core_module, ctx.attr.first_jars, ctx.attr.last_jars, "first_jars")
    parts = [platform.part]
    facts = [platform.facts]
    descriptors = {ctx.attr.core_module: ctx.file.core_descriptor}
    frontend_parts = []
    inputs = [ctx.file.core_descriptor]
    if ctx.attr.frontend_platform_payload:
        frontend_platform = _platform_part(
            ctx,
            "frontend-platform",
            ctx.attr.frontend_platform_payload,
            ctx.attr.frontend_core_module,
            ctx.attr.frontend_first_jars,
            ctx.attr.frontend_last_jars,
            "frontend_first_jars",
        )
        frontend_parts.append(frontend_platform.part)
        facts.append(frontend_platform.facts)
        descriptors[ctx.attr.frontend_core_module] = ctx.file.frontend_core_descriptor
        inputs.append(ctx.file.frontend_core_descriptor)

    # In the order of `orderBundledPluginDescriptors`: the plugins of every platform first, then the plugins of one OS and
    # architecture, then the plugins of one OS, each group sorted by descriptor module. The order is in the bytes: a
    # frontend-only plugin takes the ID of a module that several plugins include from the last of them, see
    # `generateRuntimePluginHeaders`.
    ranks = ctx.attr.plugin_variant_ranks
    for plugins, destination in [(ctx.attr.plugins, parts), (ctx.attr.frontend_plugins, frontend_parts)]:
        infos = plugins[DistRuntimeLayoutPartsInfo].plugins if plugins else []
        for info in sorted(infos, key = lambda info: (ranks.get(info.descriptor_module, "0"), info.descriptor_module)):
            if info.descriptor_module in descriptors:
                fail("%s: two plugins have the descriptor module '%s'" % (ctx.label, info.descriptor_module))
            descriptors[info.descriptor_module] = info.descriptor
            destination.append(info.part)
            facts.append(info.facts)
            inputs.append(info.descriptor)

    layout = ctx.outputs.layout
    selected_facts = ctx.actions.declare_file(ctx.label.name + ".runtime-module-facts.json")
    layout_args = ctx.actions.args()
    layout_args.add_all(parts, format_each = "--part=%s")
    layout_args.add_all(frontend_parts, format_each = "--frontend-only-part=%s")
    layout_args.add_all(facts, format_each = "--facts=%s")
    layout_args.add(layout, format = "--output=%s")
    layout_args.add(selected_facts, format = "--selected-facts=%s")
    ctx.actions.run(
        mnemonic = "DistRuntimeLayout",
        executable = ctx.executable._runtime_layout,
        tools = dist_tool_inputs(ctx.attr._runtime_layout),
        inputs = depset(parts + frontend_parts + facts + inputs),
        outputs = [layout, selected_facts],
        arguments = [layout_args],
        # The layout names the plugin descriptors, and they state the build number.
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Assembling the runtime module repository layout of %{label}",
    )

    # Every plugin of the layout by its descriptor module, as `RuntimeModuleRepositoryMain` requires.
    descriptor_args = ["--descriptor=%s=%s" % (module, descriptor.path) for module, descriptor in descriptors.items()]

    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("@%s", use_always = True)
    args.add(selected_facts, format = "--module-facts=%s")
    args.add(layout, format = "--layout=%s")
    args.add_all(descriptor_args)
    args.add_all(ctx.files.ide_properties, format_each = "--ide-properties=%s")
    args.add("--output-dir=" + ctx.outputs.compact.dirname.removesuffix("/modules"))
    ctx.actions.run(
        mnemonic = "DistRuntimeModuleRepository",
        executable = ctx.executable._generator,
        inputs = depset([selected_facts, layout] + inputs + ctx.files.ide_properties),
        outputs = [ctx.outputs.compact, ctx.outputs.jar],
        arguments = [args],
        # The remote cache gave no gain for this action, see
        # decision 2026-11-19-ci-packs-use-the-remote-cache.
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        resource_set = _repository_resources,
        progress_message = "Generating the runtime module repository of %{label}",
    )
    return [
        DefaultInfo(files = depset([ctx.outputs.compact, ctx.outputs.jar])),
        OutputGroupInfo(runtime_module_repository_layout = depset([layout, selected_facts])),
    ]

def _repository_resources(_os, _inputs):
    """The generator reads the selected module facts and the descriptors. It peaks at about 320 MB."""
    return {"cpu": 1, "memory": 512}

def _facts_writer_resources(_os, _inputs):
    """The facts writer loads the project model. It peaks at about 740 MB."""
    return {"cpu": 1, "memory": 1024}

def _dist_runtime_module_facts_impl(ctx):
    output = ctx.actions.declare_file(ctx.label.name + ".json")
    project_tree = ctx.attr.project_model_tree[IntellijProjectModelTreeInfo].tree
    args = ctx.actions.args()
    args.add("--project-dir=" + project_tree.path)
    args.add(output, format = "--output=%s")
    ctx.actions.run(
        mnemonic = "DistRuntimeModuleFacts",
        executable = ctx.executable._writer,
        inputs = [project_tree],
        outputs = [output],
        arguments = [args],
        # A remote hit downloads the 10 MB output, which takes about as long as the action on the measured link. So
        # only the disk cache applies, see decision 2026-11-19-ci-packs-use-the-remote-cache.
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        resource_set = _facts_writer_resources,
        progress_message = "Writing the runtime module facts of %{label}",
    )
    return [DefaultInfo(files = depset([output]))]

dist_runtime_module_facts = rule(
    doc = """Writes the runtime module facts of every module of a project model tree, see `RuntimeModuleFactsTable`.

One target serves every product. The runtime layout of a product selects the facts of its modules, so an edit of the
project model re-runs the repository action of a product only when a fact of one of its modules changes.""",
    implementation = _dist_runtime_module_facts_impl,
    attrs = {
        "project_model_tree": attr.label(mandatory = True, providers = [IntellijProjectModelTreeInfo]),
        "_writer": attr.label(
            default = "//platform/build-scripts/runtime-module-repository:runtime_module_facts_writer",
            executable = True,
            cfg = "exec",
        ),
    },
)

dist_runtime_module_repository = rule(
    doc = """Writes `modules/module-descriptors.dat` and `modules/module-descriptors.jar` of the distribution.

The two files are predeclared outputs, `<name>.home/modules/module-descriptors.dat` and `.jar`, so a component places
them by label. The output group `runtime_module_repository_layout` holds the layout and the selected module facts that
the repository is generated from. The layout is a predeclared output too, `<name>.runtime-module-repository-layout.json`:
the installer build reads it as the jars of an export with their modules and libraries.
""",
    implementation = _dist_runtime_module_repository_impl,
    outputs = {
        "compact": "%{name}.home/modules/module-descriptors.dat",
        "jar": "%{name}.home/modules/module-descriptors.jar",
        "layout": "%{name}.runtime-module-repository-layout.json",
    },
    attrs = {
        "platform_payload": attr.label(mandatory = True, providers = [DistPlatformPayloadInfo], doc = "The payload of the platform `lib/` jars."),
        "core_module": attr.string(mandatory = True, doc = "The application-info module, which holds the descriptor of the core plugin."),
        "core_descriptor": attr.label(mandatory = True, allow_single_file = [".xml"], doc = "The product descriptor, with the content module descriptors inlined."),
        "first_jars": attr.string_list(doc = "The platform jars before the sorted range, from `DIST_PLATFORM_JAR_ORDERS`."),
        "last_jars": attr.string_list(doc = "The platform jars after the sorted range, with every library-only jar."),
        "plugins": attr.label(providers = [DistRuntimeLayoutPartsInfo], doc = "The layout parts of the bundled plugins."),
        "plugin_variant_ranks": attr.string_dict(
            doc = "The rank of each per-platform plugin by its main module: `1` for a variant of one OS and architecture, " +
                  "`2` for a variant of one OS. A plugin of every platform has none and takes `0`.",
        ),
        "frontend_platform_payload": attr.label(providers = [DistPlatformPayloadInfo], doc = "The platform payload of the embedded frontend, or none."),
        "frontend_core_module": attr.string(doc = "The application-info module of the embedded frontend."),
        "frontend_core_descriptor": attr.label(allow_single_file = [".xml"], doc = "The product descriptor of the embedded frontend."),
        "frontend_first_jars": attr.string_list(doc = "The platform jars of the embedded frontend before the sorted range."),
        "frontend_last_jars": attr.string_list(doc = "The platform jars of the embedded frontend after the sorted range."),
        "frontend_plugins": attr.label(providers = [DistRuntimeLayoutPartsInfo], doc = "The layout parts of the plugins that only the embedded frontend bundles."),
        "ide_properties": attr.label_list(allow_files = True, doc = "The `idea.properties` of the product, which can suppress plugins."),
        "_runtime_layout": attr.label(default = "//platform/build-scripts/bazel-rules:runtime_layout", executable = True, cfg = "exec"),
        "_generator": attr.label(
            default = "//platform/build-scripts/runtime-module-repository:runtime_module_repository_generator",
            executable = True,
            cfg = "exec",
        ),
    } | INSTALLER_STAMPS_ATTRS,
)
