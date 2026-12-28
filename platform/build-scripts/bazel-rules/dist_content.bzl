"""The content boundary of the distribution, expressed as a Bazel provider.

`DistContentInfo` carries the module and library jars one slice of a distribution reads. A plugin component publishes
it, and `dist_plugin_content` unions it for the bundled plugins of one product. `DistPlatformPayloadInfo` is the
payload of the packed `lib/` jars of one product.
"""

load("@rules_java//java:defs.bzl", "JavaInfo")
load(":content_module_jar.bzl", "ContentModuleJarInfo", "DistPlatformJarInfo", "content_module_jar_aspect")
load(":dist_plugin_descriptor.bzl", "DIST_STAMP_CLASS_CONSUMER_ATTRS", "dist_stamp_class_consumer_transition")
load(":ij_plugin_component.bzl", "IJ_PLUGIN_COMPONENTS_ATTR", "ij_plugin_component")

DistContentInfo = provider(
    doc = "The module and library jars one slice of the distribution is made of.",
    fields = {
        "module_jars": "depset of File: the jars of the modules this content declares as its own members.",
        # Not bare `File`s, unlike the module halves: a library is named by the label of its container target, which is
        # not derivable from the files. The producer expands the container into its jars.
        "library_jars": """depset of struct(label, jars, maven): `label` being the container target's own label, and `maven`
        the `MavenJarInfo` of each jar that comes from a Maven repository.""",
    },
)

DistPlatformPayloadInfo = provider(
    doc = "The packed `lib/` jars of the platform of one product, and what each of them merges.",
    fields = {
        "packed_jars": "depset of File: the `lib/<module>.jar`s a `content_module_jar` target packed.",
        # Jars only in `packed_jars`. The native tree of a content module jar travels in the record, and the packed-jars
        # component places it from there.
        "packed_metadata": """depset of struct(jar, metadata, relative_path, native_tree, native_metadata,
        native_lib_dir, core_classpath): the metadata and the destination of each packed jar, and the native tree of the
        payload's platform with its own metadata and the `lib/` subdirectory the tree goes to. `None` and empty for a jar
        without one. `core_classpath` is true for a jar on the core classpath, see `core_classpath_jar_names`.""",
        "core_classpath_jar_names": """list of string: the destinations of the packed jars on the core classpath, sorted.

        A packed jar is on the core classpath when it is a direct child of `lib/` and `module_system_loaded` does not
        name it. The plan generator checks this rule against the rule of the production build.""",
        "layout": """list of struct(destination, member_modules, library_jars, runtime_facts), sorted by destination:
        what each packed jar merges, in merge order, and the runtime module facts of its modules, as
        `ContentModuleJarInfo` and `DistPlatformJarInfo` state them. The runtime module repository reads it as the
        layout of the core plugin.""",
    },
)

def _dist_platform_payload_impl(ctx):
    packed_labels = {target.label: True for target in ctx.attr.packed}
    unpacked = [str(target.label) for target in ctx.attr.module_system_loaded if target.label not in packed_labels]
    if unpacked:
        fail("%s: module_system_loaded names jars that packed does not name: %s" % (ctx.label, ", ".join(unpacked)), attr = "module_system_loaded")
    module_system_loaded = {target.label: True for target in ctx.attr.module_system_loaded}
    packed_jars = []
    packed_metadata = []
    packed_destinations = []
    layout = []
    member_jars = []
    library_jars = []
    core_classpath_jar_names = []
    native_dir_owners = {}
    for target in ctx.attr.packed:
        info = target[ContentModuleJarInfo] if ContentModuleJarInfo in target else target[DistPlatformJarInfo]
        packed_jars.append(info.jar)
        packed_destinations.append(struct(destination = info.relative_path, jar = info.jar))

        # Only a content module jar carries natives, and it has a tree for each platform. The payload takes the one of
        # its own platform.
        native = None
        native_lib_dir = ""
        if ContentModuleJarInfo in target and info.native_trees:
            if not ctx.attr.native_platform:
                fail("%s: %s packs native files, so the payload needs native_platform" % (ctx.label, target.label), attr = "native_platform")
            native = info.native_trees.get(ctx.attr.native_platform)
            if native == None:
                fail("%s: %s has no native tree for '%s'" % (ctx.label, target.label, ctx.attr.native_platform), attr = "native_platform")
            native_lib_dir = info.native_lib_dir
        if native != None:
            # One owner per `lib/<dir>/`, like one owner per jar destination below: two trees in one directory would
            # be two producers of whichever files they share.
            previous = native_dir_owners.get(native_lib_dir)
            if previous != None:
                fail("%s: lib/%s/ receives the native tree of both %s and %s" % (ctx.label, native_lib_dir, previous.owner, info.jar.owner))
            native_dir_owners[native_lib_dir] = info.jar

        # Only a direct child of `lib/` can be on the core classpath, and a jar the module system loads is not on it.
        core_classpath = "/" not in info.relative_path and target.label not in module_system_loaded
        if core_classpath:
            core_classpath_jar_names.append(info.relative_path)
        packed_metadata.append(struct(
            jar = info.jar,
            metadata = info.metadata,
            relative_path = info.relative_path,
            native_tree = native.tree if native else None,
            native_metadata = native.metadata if native else None,
            native_lib_dir = native_lib_dir,
            core_classpath = core_classpath,
        ))
        member_jars.extend(info.member_jars)
        library_jars.extend(info.library_jars)
        layout.append(struct(destination = info.relative_path, member_modules = info.member_modules, library_jars = info.library_jars, runtime_facts = info.runtime_facts))

    packed = depset(packed_jars)

    # Keyed by the destination each jar declares, not by the name of the file that holds it. A platform jar can name a
    # subdirectory of `lib/`, so two jars can share a file name and still land in two places, and one destination can be
    # claimed by two jars whose file names differ.
    owner_by_name = {}
    for entry in packed_destinations:
        previous = owner_by_name.get(entry.destination)
        if previous != None and previous != entry.jar:
            # Two producers for one `lib/` path. `mergeDevBuildComponent` would catch it during a compose, but only as a
            # colliding path; here the two owning modules can still be named.
            fail("%s: %s is packed by both %s and %s" % (ctx.label, entry.destination, previous.owner, entry.jar.owner))
        owner_by_name[entry.destination] = entry.jar

    if not owner_by_name:
        fail("%s: no module in this payload packs a `lib/` jar, which cannot be right for a platform payload" % ctx.label)

    return [
        DistPlatformPayloadInfo(
            packed_jars = packed,
            packed_metadata = depset(packed_metadata),
            core_classpath_jar_names = sorted({name: True for name in core_classpath_jar_names}.keys()),
            layout = sorted(layout, key = lambda entry: entry.destination),
        ),
        DistContentInfo(module_jars = depset(member_jars), library_jars = depset(library_jars)),
    ]

dist_platform_payload = rule(
    doc = """The packed `lib/` jars of the platform of one product, and what each of them merges.

    `packed` names one packing target per jar. One provider answers every consumer, so the answers cannot disagree:

    * `packed_jars` and `packed_metadata` go to `intellij_packed_jars_component`, which composes them in and marks
      the jars of the core classpath;
    * `core_classpath_jar_names` go to `dist_product_files`;
    * `layout` goes to `dist_runtime_module_repository` as the layout of the core plugin.

    `DistContentInfo` holds the raw module and library jars that the packed jars merge. `library_metadata` reads it.
    """,
    implementation = _dist_platform_payload_impl,
    attrs = {
        "packed": attr.label_list(
            doc = "The `content_module_jar`, module, and `dist_platform_jar` targets of the platform, one per `lib/` jar. " +
                  "This list is the handover set.",
            providers = [[ContentModuleJarInfo], [DistPlatformJarInfo]],
            aspects = [content_module_jar_aspect],
            mandatory = True,
        ),
        "module_system_loaded": attr.label_list(
            doc = "The `content_module_jar` or module targets of `packed` whose jars the module system loads. Every other " +
                  "packed jar that is a direct child of `lib/` is on the core classpath.",
            providers = [ContentModuleJarInfo],
            aspects = [content_module_jar_aspect],
        ),
        "native_platform": attr.string(
            doc = "The `HOST_PLATFORMS` token of the payload's native trees. Configurable: the macro passes a " +
                  "`select()` over the host when the set names no target platform. Empty when no packed jar has natives.",
        ),
    },
)

def _dist_plugin_content_impl(ctx):
    module_jars = []
    library_jars = []
    contents = [target[DistContentInfo] for target in ctx.attr.plugins + ctx.attr.deps]
    contents.extend([ij_plugin_component(target, ctx.attr.stamp_class).content for target in ctx.attr.ij_plugins])
    for content in contents:
        module_jars.append(content.module_jars)
        library_jars.append(content.library_jars)
    content = DistContentInfo(
        module_jars = depset(transitive = module_jars),
        library_jars = depset(transitive = library_jars),
    )

    # A build-scripts binary can name this target as data. Under `bazel run`, `BazelModuleOutputProvider` then finds each
    # jar in the runfiles tree: a module jar by its label, a library jar by its label or by its container file.
    library_files = [jar for entry in content.library_jars.to_list() for jar in entry.jars]
    runfiles = ctx.runfiles(transitive_files = depset(library_files, transitive = [content.module_jars]))
    return [
        DefaultInfo(files = depset(), runfiles = runfiles),
        content,
    ]

dist_plugin_content = rule(
    doc = """The raw module and library jars of the bundled plugins of one product, as one `DistContentInfo`.

    The runtime module repository reference lays every bundled plugin out without files and resolves the output and the
    libraries of each module it reaches. Those jars used to arrive as a generated name list of ~2 000 names per
    product. They are the same jars every plugin component already reads, so the components publish them and this
    rule unions them. Raw jars only: no packed plugin jar and no descriptor is in here, so a plugin source edit
    re-keys no reference through this target.

    `plugins` are the components of the product's own bundled plugins. They need the mode of the product, which
    `stamp_class` sets on the way down, exactly as `intellij_components_dist` does. The module jars below them
    still come from the neutral configuration through each component's inputs target, so no module compiles twice.
    `deps` are other content targets, already configured: the content of the embedded frontend's own bundled plugins,
    collected under the frontend's product.

    The jars are also the runfiles of the target. So a build-scripts binary that packs a plugin names this target as
    its data, instead of every target of the repository.
    """,
    implementation = _dist_plugin_content_impl,
    attrs = {
        "plugins": attr.label_list(
            doc = "The plugin components this product bundles. Each one publishes `DistContentInfo`.",
            cfg = dist_stamp_class_consumer_transition,
            providers = [DistContentInfo],
        ),
        "ij_plugins": IJ_PLUGIN_COMPONENTS_ATTR,
        "deps": attr.label_list(
            doc = "Other content targets, merged as they are.",
            providers = [DistContentInfo],
        ),
    } | DIST_STAMP_CLASS_CONSUMER_ATTRS,
)

def _dist_platform_content_impl(ctx):
    module_jars = []
    library_jars = []
    for target in ctx.attr.packed:
        info = target[ContentModuleJarInfo] if ContentModuleJarInfo in target else target[DistPlatformJarInfo]
        module_jars.extend(info.member_jars)
        library_jars.extend(info.library_jars)
    return [DistContentInfo(module_jars = depset(module_jars), library_jars = depset(library_jars))]

dist_platform_content = rule(
    doc = """The raw module and library jars of the platform of one product, as one `DistContentInfo`.

    `packed` is the list of the `dist_platform_payload` of the product. The content holds what each packed jar merges,
    not the packed jar. `dist_plugin_content` takes it in `deps`.
    """,
    implementation = _dist_platform_content_impl,
    attrs = {
        "packed": attr.label_list(
            doc = "The `content_module_jar`, module, and `dist_platform_jar` targets of the platform, one per `lib/` jar.",
            providers = [[ContentModuleJarInfo], [DistPlatformJarInfo]],
            aspects = [content_module_jar_aspect],
            mandatory = True,
        ),
    },
)

def _dist_runtime_content_impl(ctx):
    module_jars = [target[JavaInfo].transitive_runtime_jars for target in ctx.attr.deps]
    return [DistContentInfo(module_jars = depset(transitive = module_jars), library_jars = depset())]

dist_runtime_content = rule(
    doc = """The runtime jars of `deps`, as the module jars of one `DistContentInfo`.

    A dev-build test lays out its test plugin from the test library and its runtime closure, which no plugin component
    of the product holds. `dist_plugin_content` takes this content in `deps`.
    """,
    implementation = _dist_runtime_content_impl,
    attrs = {
        "deps": attr.label_list(doc = "The libraries whose runtime jars the content holds.", providers = [JavaInfo]),
    },
)

def _dist_plugin_components_impl(ctx):
    outputs = [target[OutputGroupInfo].dist_plugin_outputs for target in ctx.attr.plugins]
    outputs.extend([ij_plugin_component(target, ctx.attr.stamp_class).output_groups.dist_plugin_outputs for target in ctx.attr.ij_plugins])
    return [DefaultInfo(files = depset(transitive = outputs))]

dist_plugin_components = rule(
    doc = """Builds plugin components under one product, every platform variant of each.

    A component is `manual`, because it builds only under a product. A distribution is `manual` too, and it reaches
    only the variant of the host platform. This target is not `manual`, so `bazel build //...` builds each listed
    component with its descriptor. `stamp_class` sets the mode on the way down, as `dist_plugin_content` does.
    """,
    implementation = _dist_plugin_components_impl,
    attrs = {
        "plugins": attr.label_list(
            doc = "The plugin components to build. Each one publishes the `dist_plugin_outputs` output group.",
            cfg = dist_stamp_class_consumer_transition,
        ),
        "ij_plugins": IJ_PLUGIN_COMPONENTS_ATTR,
    } | DIST_STAMP_CLASS_CONSUMER_ATTRS,
)

def dist_plugin_component_builds(components, modes):
    """Declares one `<product>_plugin_components` target per product, so that each component builds once.

    A component serves every product of its stamp class, so the first product that names a component builds it.

    Args:
        components: The component map, `{product: {tier: {main module: label, {platform: label} or
            struct(ij_plugin = label)}}}`. The label of an `ij_plugin` struct goes to `ij_plugins`.
        modes: The mode of each product of the map, keyed by the product key. It is the stamp class of the product.
    """
    claimed = {}
    for product, tiers in components.items():
        plugins = []
        ij_plugins = []
        for entries in tiers.values():
            for value in entries.values():
                if type(value) == "struct":
                    labels, target = [value.ij_plugin], ij_plugins
                elif type(value) == "dict":
                    labels, target = value.values(), plugins
                else:
                    labels, target = [value], plugins
                for label in labels:
                    if label not in claimed:
                        claimed[label] = True
                        target.append(label)
        if plugins or ij_plugins:
            dist_plugin_components(
                name = product + "_plugin_components",
                plugins = plugins,
                ij_plugins = ij_plugins,
                stamp_class = modes[product],
            )
