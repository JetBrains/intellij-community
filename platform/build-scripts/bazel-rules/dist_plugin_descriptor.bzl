"""Writes one plugin's patched `META-INF/plugin.xml` and its classpath descriptor.

The leaf writes the descriptor that the plugin's main jar receives. A leaf that embeds no content module gets its
classpath descriptor from a separate target in the neutral product configuration. Both plugin tiers read the files
through `DistPluginDescriptorInfo`. The plugin descriptor writer is the one producer of the text.

Modelled on two neighbours, each for what it already settled. `ij_plugin` for the per-plugin grain.
`content_module_jar` for the provider, for the `manual` tag and for a packer named directly rather than pushed in through
a flag.

**No installer stamp.** The descriptor states the version of the checked-in `build.txt` with the version suffix of the
plugin, such as `271.99999999.0-IJ`. So a plugin of an IDE from the sources is newer than each numbered build. The
descriptor states no since and until range, because the run time checks no range of a bundled plugin. The leaf reads no
flag of an installer build, so its action keeps one key across installer builds. Two late steps replace the version and
add the range in a main jar: `dist plugin-repository` for a published plugin zip, and `dist_installer_jars` for a bundled
plugin of an installer. The leaf gives them the facts of the plugin through `DistPluginStampsInfo`: the version suffix
and the stated range.

**Remote-cacheable on purpose.** These actions read tens of small XML files, not a platform's gigabytes, so
`_LOCAL_DISK_CACHE_ONLY` of `intellij_dist.bzl` does not apply here and `local` is not set. A cheap hermetic action
that both caches keep is the property decision 2026-08-25-content-module-in-jar-out-composer-places-it asks for.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("@rules_java//java:defs.bzl", "JavaInfo")
load("//build:host_platforms.bzl", "HOST_PLATFORMS", "MARKETPLACE_NAMES", "platform_parts")
load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "IdeBuildNumberProvider")
load(":content_module_jar.bzl", "library_entries")
load(":dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS")
load(":dist_product_content.bzl", "descriptor_rows", "module_descriptor_rows", "module_label")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":runtime_module_facts.bzl", "INCOMPATIBLE_ROOT_MODULES", "IjPluginModeReachInfo", "ij_plugin_mode_reach_aspect")

# The checked-in `build.txt` gives the version of the plugin and the release version of a retained `product-descriptor`.
# The `ide_build_number` flag gives only the EAP flag of that element: a build without it is a snapshot.
_BUILD_NUMBER_ATTRS = {
    "_build_txt": attr.label(allow_single_file = True, default = Label("@community//:build.txt")),
    "_ide_build_number": attr.label(
        default = Label("@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number"),
        providers = [IdeBuildNumberProvider],
    ),
}

DistPluginStampsInfo = provider(
    doc = """The facts of the version and the range of a plugin.

A published plugin zip and an installer stamp the main jar with the build number, this suffix and this range. A plugin
component returns the instance of its leaf. `context_plugin_dir` writes it into the stamps file of the pool, and
`intellij_components_dist` writes it into the stamps table of the distribution.""",
    fields = {
        "version_suffix": "What the version appends to the plugin build number, such as `-IJ`. Empty for most plugins.",
        "compatible_build_range": """`EXACT` or `NEWER_WITH_SAME_BASELINE`, or empty for the default range of the publish
step. That default is `EXACT` for an installer build, else `NEWER_WITH_SAME_BASELINE`.""",
    },
)

def plugin_stamps_table(stamps):
    """The text of a stamps table: one `<main module>\t<version suffix>\t<range>` line per plugin, in module order.

    Args:
        stamps: dictionary from a main module to its `DistPluginStampsInfo`.
    """
    return "".join([
        "%s\t%s\t%s\n" % (module, stamps[module].version_suffix, stamps[module].compatible_build_range)
        for module in sorted(stamps)
    ])

# The ranges that a plugin can state. `dist plugin-repository` reads the same two names.
_COMPATIBLE_BUILD_RANGES = ["EXACT", "NEWER_WITH_SAME_BASELINE"]

DistPluginDescriptorInfo = provider(
    doc = """One plugin's patched descriptor, and the plugin it belongs to.

    The provider lets Bazel reject a target that produces no descriptor during analysis.""",
    fields = {
        "plugin_main_module": "The JPS module whose resources carry the descriptor.",
        "descriptor": "The patched `META-INF/plugin.xml` as a `File`.",
        "classpath_descriptor": """The patched descriptor with embedded content modules for classpath generation.

        Always in its final byte form: a classpath writer copies the bytes and applies no XML rewrite.""",
        "platforms": "The `HOST_PLATFORMS` entries this layout variant serves.",
        "mode_refusals": """The content modules each mode refuses at run time, keyed by the mode. The descriptor keeps them.

        A component reads the list of its own mode, see `dist_mode_refusals`. `dev_plugin` and the chain place no jar
        whose every module is in that list, and no reused jar of such a module.""",
        "embeds_content_modules": "Whether the leaf embeds the body of every content module. Then its bytes read no mode.",
        "stamp_class_modes": """The modes whose refusal list of this leaf is not empty, sorted.

        A component of the plugin states the same list, so its stamp class matches the class of this leaf.""",
        "plugin_stamps": "The `DistPluginStampsInfo` of the plugin. A plugin component returns it as it is.",
        "_declaration": "Private versioned metadata with the declared File objects and action parameters.",
        "_declaration_file": "The private metadata file. It is not a default output or an action input.",
    },
)

DistPluginClasspathDescriptorInfo = provider(
    doc = "The classpath descriptor written in the neutral product configuration.",
    fields = {
        "descriptor": "The classpath descriptor as a `File`.",
        "stamp_class": "The stamp class of the classpath descriptor target.",
        "_declaration": "The private versioned metadata of this target's action.",
    },
)

# The flag of the stamp class. Canonical, because a transition resolves neither an apparent repository name nor a
# relative label.
_STAMP_CLASS_FLAG = str(Label("//build:dist_stamp_class"))

# The default of the stamp class flag: no mode.
_NO_STAMP_CLASS = ""

def _dist_stamp_class_consumer_transition_impl(settings, attr):
    stamp_class = getattr(attr, "stamp_class", None)
    if not stamp_class:
        # The consumer states no mode, so the target keeps the configuration it is reached in.
        return {_STAMP_CLASS_FLAG: settings[_STAMP_CLASS_FLAG]}
    return {_STAMP_CLASS_FLAG: stamp_class}

# What names the mode on the way down to a plugin component. The component declares no product, so the target that
# collects components per product states the mode of that product. The component then keeps only its stamp class, see
# `dist_stamp_class_transition`.
dist_stamp_class_consumer_transition = transition(
    implementation = _dist_stamp_class_consumer_transition_impl,
    inputs = [_STAMP_CLASS_FLAG],
    outputs = [_STAMP_CLASS_FLAG],
)

def mode_refusals(ctx):
    """The content modules that each mode refuses, as a dict from the mode to the names in descriptor order.

    A mode refuses an optional content module whose runtime closure reaches a backend root, see
    `ij_plugin_mode_reach_aspect`. `required_content_modules` names each such module that stays.
    `mode_refused_content_modules` adds the names that `content_modules` does not have.
    """
    required = {name: True for name in ctx.attr.required_content_modules}
    result = {}
    for mode in INCOMPATIBLE_ROOT_MODULES:
        refused = [
            name
            for target, names in ctx.attr.content_modules.items()
            if mode in target[IjPluginModeReachInfo].modes
            for name in names.split(" ")
            if name not in required
        ] + ctx.attr.mode_refused_content_modules.get(mode, [])
        if refused:
            result[mode] = refused
    for mode, modules in ctx.attr.mode_refused_content_modules.items():
        if modules and mode not in result:
            result[mode] = list(modules)
    if sorted(result) != sorted(ctx.attr.stamp_class_modes):
        fail("%s states the stamp class modes %s, and the modes %s refuse a content module. Run `bazel run //platform/buildScripts:plugin-model-tool`" % (
            ctx.label,
            sorted(ctx.attr.stamp_class_modes),
            sorted(result),
        ), attr = "stamp_class_modes")
    return result

def _stamp_class_modes(attr):
    # A descriptor that embeds every content module reads no mode, so the leaf and the target that packs its jar keep
    # none. A component states no `embed_content_modules`, because it places the jars of its mode.
    if getattr(attr, "embed_content_modules", False):
        return []
    return attr.stamp_class_modes

def _dist_stamp_class_transition_impl(settings, attr):
    mode = settings[_STAMP_CLASS_FLAG]
    return {_STAMP_CLASS_FLAG: mode if mode in _stamp_class_modes(attr) else _NO_STAMP_CLASS}

# The incoming transition of a plugin component, of a descriptor leaf and of the target that packs the descriptor jar. It
# keeps the mode only when the plugin refuses content modules for that mode. A leaf that embeds every content module
# keeps no mode. The default is trimmed from the configuration. So the components of every product of one mode share
# one configuration, and one action packs them for all.
dist_stamp_class_transition = transition(
    implementation = _dist_stamp_class_transition_impl,
    inputs = [_STAMP_CLASS_FLAG],
    outputs = [_STAMP_CLASS_FLAG],
)

def _dist_neutral_product_transition_impl(_settings, _attr):
    return {_STAMP_CLASS_FLAG: _NO_STAMP_CLASS}

# The reset. A compiled module jar is the same file for every product, so a rule that collects module jars under a
# stamp class resets both flags to their defaults. The defaults are trimmed from the configuration, so the jars come
# from the default configuration and no product recompiles them.
dist_neutral_product_transition = transition(
    implementation = _dist_neutral_product_transition_impl,
    inputs = [],
    outputs = [_STAMP_CLASS_FLAG],
)

# The attributes of a plugin component rule: the facts its incoming transition reads, and the allowlist. The descriptor
# leaf states the same facts, and the component checks both against it, see `dist_check_stamp_class`.
DIST_STAMP_CLASS_ATTRS = {
    "stamp_class_modes": attr.string_list(
        doc = """The modes whose refusal list of the descriptor is not empty, sorted. Empty for most plugins.

The incoming transition keeps the mode of the consumer only when this list names it.""",
    ),
    "_allowlist_function_transition": attr.label(
        default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist"),
    ),
}

# The flag of the mode, for a rule that places the jars of its mode.
DIST_STAMP_CLASS_FLAG_ATTR = {
    "_stamp_class": attr.label(
        doc = "The mode of the stamp class, the flag `dist_stamp_class`.",
        default = Label("//build:dist_stamp_class"),
        providers = [BuildSettingInfo],
    ),
}

def dist_mode_refusals(ctx, descriptor):
    """The content modules that the mode of this rule refuses, from the leaf `descriptor`.

    The rule declares `DIST_STAMP_CLASS_FLAG_ATTR`. A leaf that embeds every content module is configured with no
    mode, so the rule reads its own mode and not the one of the leaf.
    """
    return descriptor.mode_refusals.get(ctx.attr._stamp_class[BuildSettingInfo].value, [])

def dist_check_stamp_class(ctx, descriptor):
    """Fails unless the stamp class modes of a component equal the ones of its descriptor leaf.

    A component whose facts lack a mode would build under no mode, so its descriptor would embed no refused module.

    Args:
        ctx: the rule context of the component.
        descriptor: the `DistPluginDescriptorInfo` of the component.
    """
    if sorted(ctx.attr.stamp_class_modes) != descriptor.stamp_class_modes:
        fail("%s states the stamp class modes %s, and its descriptor states %s" % (
            ctx.label,
            sorted(ctx.attr.stamp_class_modes),
            descriptor.stamp_class_modes,
        ), attr = "stamp_class_modes")

# The attributes a rule that collects per-product components declares, with the allowlist the transition needs.
# Public, because `dist_plugin_content` of `dist_content.bzl` collects plugin components the same way.
DIST_STAMP_CLASS_CONSUMER_ATTRS = {
    "stamp_class": attr.string(
        doc = """The mode of the product, such as `monolith` or `frontend`: the value of `dist_stamp_class` below this target.

The generated `DIST_PRODUCT_INFO` states the mode of each product.""",
        mandatory = True,
    ),
    "_allowlist_function_transition": attr.label(
        default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist"),
    ),
}

def _dist_plugin_descriptor_group_impl(ctx):
    return [
        DefaultInfo(files = depset(transitive = [
            target[DefaultInfo].files
            for target in ctx.attr.descriptors
        ])),
        OutputGroupInfo(_dist_descriptor_metadata = depset(transitive = [
            target[OutputGroupInfo]._dist_descriptor_metadata
            for target in ctx.attr.descriptors
        ])),
    ]

dist_plugin_descriptor_group = rule(
    doc = """Produced descriptors of one product, as one target that states the mode of the product.

    A rule and not a `filegroup`, because the mode arrives through a transition and a `filegroup` states none.
    `//build:idea_dev_descriptor_leaf_build_test` builds one such group, and the produced descriptors are its
    `DefaultInfo` files. `//build:*_descriptor_build_test` is the guard that builds a group.""",
    implementation = _dist_plugin_descriptor_group_impl,
    attrs = {
        "descriptors": attr.label_list(
            doc = "Every `dist_plugin_descriptor` target of this product, every layout variant included.",
            cfg = dist_stamp_class_consumer_transition,
            providers = [DistPluginDescriptorInfo],
        ),
    } | DIST_STAMP_CLASS_CONSUMER_ATTRS,
)

def _os_arch_stamps(ctx):
    """The marker rows and the version suffix of this leaf: the stated ones, or the ones its variant gives.

    Derived here and not in a macro, because every leaf sits in the package of its own plugin. The table the
    derivation reads is `MARKETPLACE_NAMES`, so a leaf states neither the table nor the pair.

    Args:
        ctx: the rule context.

    The leaf applies the marker rows. The version suffix is a fact of the late steps only, see `DistPluginStampsInfo`.

    Returns:
        `struct(markers, version_suffix)`.
    """
    stamps = dist_plugin_descriptor_os_arch_stamps(ctx.attr.variant)
    if stamps == None:
        return struct(markers = ctx.attr.markers, version_suffix = ctx.attr.version_suffix)

    # The convention has one spelling. A stated pair here would be a checked-in copy of what the variant gives, and
    # the leaf writes none, so this is a hand edit rather than a deviation.
    if ctx.attr.markers or ctx.attr.version_suffix:
        fail("variant '%s' gives the marker row and the version suffix, so %s restates them" % (
            ctx.attr.variant,
            ctx.label,
        ), attr = "markers")
    return stamps

def _plugin_stamps(ctx, stamps):
    """The `DistPluginStampsInfo` of the leaf: the version suffix, and the stated range, else `EXACT` for an exact version.

    The default range of the publish step applies to a plugin that states neither, so the precedence is the one of the
    old leaf: the stated range, then `exact_version` or the flag of an installer build, then `NEWER_WITH_SAME_BASELINE`.
    """
    compatible_build_range = ctx.attr.compatible_build_range
    if compatible_build_range and compatible_build_range not in _COMPATIBLE_BUILD_RANGES:
        fail("%s states the range '%s'. The publish step takes only %s" % (
            ctx.label,
            compatible_build_range,
            " and ".join(_COMPATIBLE_BUILD_RANGES),
        ), attr = "compatible_build_range")
    if not compatible_build_range and ctx.attr.exact_version:
        compatible_build_range = "EXACT"
    return DistPluginStampsInfo(version_suffix = stamps.version_suffix, compatible_build_range = compatible_build_range)

def _descriptor_request(ctx, module_name, refusals = {}, embed_content_modules = None, reserialize_before_content_embedding = False):
    """Collects the ordered parameters and File bindings for both descriptor producers.

    Args:
        ctx: the rule context.
        module_name: the plugin's main JPS module.
        refusals: the result of `mode_refusals`. A request that embeds every content module needs none.
        embed_content_modules: an optional override for classpath generation.
        reserialize_before_content_embedding: whether to finish XML normalization before content descriptors are embedded.

    Returns:
        The parameters, declared inputs, source bindings, and resolved stamps.
    """
    stamp_class = ctx.attr._stamp_class[BuildSettingInfo].value
    jars = ctx.attr.jar_inputs[_DistDescriptorJarsInfo] if ctx.attr.jar_inputs != None else _NO_DESCRIPTOR_JARS
    source = ctx.file.descriptor
    source_jar = jars.descriptor_jar
    if (source == None) == (source_jar == None):
        fail("exactly one of descriptor and descriptor_jar must be set")
    if source_jar != None and not ctx.attr.descriptor_entry:
        fail("descriptor_entry is required with descriptor_jar", attr = "descriptor_entry")

    if embed_content_modules == None:
        embed_content_modules = ctx.attr.embed_content_modules

    parameters = [
        ("--main-module", module_name, "formatted"),
    ]

    # The version comes from the checked-in `build.txt`. A retained `product-descriptor` takes the pinned build date as its
    # release date, the baseline of `build.txt` as its release version, and `eap` for a snapshot build number. No leaf reads
    # an application info or the file of an installer stamp, so one leaf serves every product and every installer build.
    stamps = _os_arch_stamps(ctx)
    build_txt = ctx.file._build_txt
    parameters.append(("--build-number-file", build_txt, "formatted"))
    if stamps.version_suffix:
        parameters.append(("--version-suffix", stamps.version_suffix, "literal"))
    if ctx.attr.retain_product_descriptor:
        snapshot = ctx.attr._ide_build_number[IdeBuildNumberProvider].snapshot
        parameters.extend([
            ("--build-date-seconds", DIST_PINNED_BUILD_DATE_IN_SECONDS, "literal"),
            ("--eap", str(snapshot).lower(), "literal"),
        ])
    parameters.extend([
        ("--retain-product-descriptor", str(ctx.attr.retain_product_descriptor).lower(), "literal"),
        ("--embed-content-modules", str(embed_content_modules).lower(), "literal"),
        ("--reserialize-before-content-embedding", str(reserialize_before_content_embedding).lower(), "literal"),
    ])

    # The distribution places no jar of a module the product's mode refuses, so a descriptor that embeds no body
    # still embeds the body of such a module. The run time reads it there and excludes the module.
    if not embed_content_modules:
        parameters.append(("--embed-content-module", refusals.get(stamp_class, []), "repeated"))
    if source != None:
        parameters.insert(1, ("--source", source, "formatted"))
    else:
        parameters.insert(1, ("--source-in-jar", ctx.attr.descriptor_entry + "=" + source_jar.path, "literal"))
    parameters.extend([
        ("--marker", stamps.markers, "repeated"),
        ("--refused-content-module", ctx.attr.refused_content_modules, "repeated"),
        ("--separate-jar", ctx.attr.separate_jar, "repeated"),
    ])

    source_file = source if source != None else source_jar
    source_label = ctx.attr.descriptor.label if source != None else jars.descriptor_jar_label
    inputs = [source_file, build_txt]
    sources = [
        _descriptor_source_binding("descriptor" if source != None else "descriptor_jar", source_label, ctx.attr.descriptor_entry if source_jar != None else None, [source_file]),
        _descriptor_source_binding("build_number", ctx.attr._build_txt.label, None, [build_txt]),
    ]

    # One answer per load path. The writer seeds the files first and puts a jar entry in only when the path is
    # absent. So a load path two declarations answer is refused here, where every declaration is visible.
    answered_by = {}
    for row in module_descriptor_rows(ctx):
        if len(row.files) != 1:
            fail("%s declares %d files, and a descriptor must name exactly one" % (row.label, len(row.files)), attr = "descriptors")
        if row.load_path in answered_by:
            fail("%s and %s both answer the load path '%s'" % (answered_by[row.load_path], row.label, row.load_path), attr = "descriptors")
        answered_by[row.load_path] = row.label
        parameters.append(("--plugin-descriptor", row.load_path + "=" + row.files[0].path, "literal"))
        sources.append(_descriptor_source_binding("descriptors", row.label, row.load_path, row.files))
        inputs.append(row.files[0])
    for jar in jars.descriptor_jars:
        if jar.load_path in answered_by:
            fail("%s and %s both answer the load path '%s'" % (answered_by[jar.load_path], jar.label, jar.load_path), attr = "descriptor_jars")
        answered_by[jar.load_path] = jar.label
        parameters.append(("--plugin-descriptor-in-jar", jar.load_path + "=" + jar.files[0].path, "literal"))
        sources.append(_descriptor_source_binding("descriptor_jars", jar.label, jar.load_path, jar.files))
        inputs.append(jar.files[0])
    for library in jars.library_descriptors:
        for load_path in library.load_paths:
            if load_path in answered_by:
                fail("%s and %s both answer the load path '%s'" % (answered_by[load_path], library.label, load_path), attr = "library_descriptors")
            answered_by[load_path] = library.label
            sources.append(_descriptor_source_binding("library_descriptors", library.label, load_path, library.jars))

            # Every jar of the container, in the container's own order. Which one holds the entry is a fact inside a zip,
            # so no rule can know it. The executor takes the first jar that answers, the way the assembly's
            # `findFileInModuleLibraryDependencies` asks each declared library jar in turn.
            for jar in library.jars:
                parameters.append(("--plugin-descriptor-in-jar", load_path + "=" + jar.path, "literal"))
        inputs.extend(library.jars)
    return struct(parameters = tuple(parameters), inputs = tuple(inputs), sources = tuple(sources), stamps = stamps)

def _descriptor_source_binding(attribute, label, load_path, files):
    return struct(attribute = attribute, label = label, load_path = load_path, files = tuple(files))

_DistDescriptorJarsInfo = provider(
    doc = "The jar inputs of one descriptor leaf, resolved in the neutral product configuration.",
    fields = {
        "descriptor_jar": "The `File` that holds the plugin descriptor, or None when `descriptor` is a source file.",
        "descriptor_jar_label": "Its `Label`, or None.",
        "descriptor_jars": "tuple of struct(label, load_path, files): one content descriptor jar per load path.",
        "library_descriptors": "tuple of struct(label, load_paths, jars): one library container and the load paths it answers.",
    },
)

_NO_DESCRIPTOR_JARS = _DistDescriptorJarsInfo(descriptor_jar = None, descriptor_jar_label = None, descriptor_jars = (), library_descriptors = ())

def _dist_plugin_descriptor_jars_impl(ctx):
    descriptor_jars = []
    for label, load_path in ctx.attr.descriptor_jars.items():
        files = label.files.to_list()
        if len(files) != 1:
            fail("%s declares %d files, and a descriptor jar must name exactly one" % (label.label, len(files)), attr = "descriptor_jars")
        descriptor_jars.append(struct(label = label.label, load_path = load_path, files = tuple(files)))
    library_descriptors = []
    for container, load_paths in ctx.attr.library_descriptors.items():
        jars = library_entries(ctx, [container], attr_name = "library_descriptors")[0].jars
        library_descriptors.append(struct(label = container.label, load_paths = tuple(load_paths.split(" ")), jars = jars))
    return [
        DefaultInfo(files = depset()),
        _DistDescriptorJarsInfo(
            descriptor_jar = ctx.file.descriptor_jar,
            descriptor_jar_label = ctx.attr.descriptor_jar.label if ctx.attr.descriptor_jar != None else None,
            descriptor_jars = tuple(descriptor_jars),
            library_descriptors = tuple(library_descriptors),
        ),
    ]

_dist_plugin_descriptor_jars = rule(
    doc = """The jar inputs of one descriptor leaf, in the neutral product configuration.

The leaf is configured for a product, so the stamps it writes are that product's. A jar it reads is a module output or a
library, and both are the same files for every product. Without this reset, the product configuration reached the module
behind every jar and compiled it a second time. `_dev_plugin_inputs` of `dev_plugin.bzl` is the same reset for a packed
plugin's jars.""",
    implementation = _dist_plugin_descriptor_jars_impl,
    cfg = dist_neutral_product_transition,
    attrs = {
        "descriptor_jar": attr.label(
            doc = "The test output jar that contains the plugin descriptor.",
            allow_single_file = [".jar"],
        ),
        "descriptor_jars": attr.label_keyed_string_dict(
            doc = "Test output jars that contain content descriptors, valued by descriptor load path.",
            allow_files = [".jar"],
        ),
        "library_descriptors": attr.label_keyed_string_dict(
            doc = """A descriptor no production source root holds, keyed by the library container and valued by its load paths.

A value states one load path, or several separated by a space. The load path is also the zip entry, because `toLoadPath`
strips the leading `/`. `findFileInModuleLibraryDependencies` is the assembly's route to such a file, and it belongs to
`DescriptorSearchPass.MODULE_OUTPUT` alone. One plugin of this product needs it: the Kotlin compiler ships
`META-INF/analysis-api/analysis-api-fir.xml` inside a library jar.

The **container** target, and not a jar of it: a per-jar label carries the artifact version, so a Maven bump rewrote
every checked-in file that named the jar. A container label carries no version, so a bump now rewrites only the
library's own package. The action expands the container back into its jars - see `_descriptor_request`.""",
            providers = [[JavaInfo]],
        ),
        "_allowlist_function_transition": attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
    },
)

def _descriptor_producer_identity(ctx):
    return {
        "label": str(ctx.label),
        "bin_dir": ctx.bin_dir.path,
        "target_platform": str(ctx.fragments.platform.platform),
        "configuration_checksum": None,
    }

def _descriptor_file_identity(file):
    return {
        "path": file.path,
        "short_path": file.short_path,
        "basename": file.basename,
        "owner": str(file.owner) if file.owner != None else None,
        "root": file.root.path,
        "root_kind": "source" if file.is_source else "generated",
        "is_directory": file.is_directory,
    }

def _descriptor_action(ctx, request, output, tool, mnemonic, progress_message, reserialized_output = None):
    """Runs one descriptor producer.

    `reserialized_output`, when given, is a second output: the same descriptor with every content module embedded, in
    the byte form a classpath writer copies. The writer produces it from the same request, so the classpath
    descriptor of an ordinary plugin costs no second action.
    """
    operations = (("--out", output, "formatted"),) + request.parameters
    if reserialized_output != None:
        operations += (("--reserialized-output", reserialized_output, "formatted"),)
    action = struct(
        parameters = tuple([
            (flag, item)
            for flag, value, mode in operations
            for item in (value if mode == "repeated" else [value])
        ]),
        inputs = request.inputs,
        outputs = (output,) + ((reserialized_output,) if reserialized_output != None else ()),
        executable = tool[DefaultInfo].files_to_run.executable,
        _tool_target = tool,
        tool_label = tool.label,
        tool_runfiles = tool[DefaultInfo].default_runfiles.files,
        mnemonic = mnemonic,
        param_file_format = "multiline",
        param_file_arg = "--flagfile=%s",
        use_param_file_always = True,
        # The action reads no installer stamp, so both caches keep it.
        execution_requirements = {},
    )
    args = ctx.actions.args()
    args.set_param_file_format(action.param_file_format)
    args.use_param_file(action.param_file_arg, use_always = action.use_param_file_always)
    for flag, value, mode in operations:
        if mode == "repeated":
            args.add_all(value, format_each = flag + "=%s")
        elif mode == "literal":
            args.add(flag + "=" + value)
        else:
            args.add(value, format = flag + "=%s")
    ctx.actions.run(
        mnemonic = action.mnemonic,
        inputs = depset(action.inputs),
        outputs = list(action.outputs),
        executable = action.executable,
        tools = dist_tool_inputs(action._tool_target),
        arguments = [args],
        progress_message = progress_message,
        execution_requirements = action.execution_requirements,
    )
    return action

def _descriptor_declaration_json(declaration):
    return json.encode({
        "version": declaration.version,
        "producer": declaration.producer,
        "scope": declaration.scope,
        "sources": [{
            "attribute": source.attribute,
            "label": str(source.label),
            "load_path": source.load_path,
            "files": [_descriptor_file_identity(file) for file in source.files],
        } for source in declaration.sources],
        "actions": [{
            "mnemonic": action.mnemonic,
            "executable": _descriptor_file_identity(action.executable),
            "tool_label": str(action.tool_label),
            "tool_runfiles": [_descriptor_file_identity(file) for file in action.tool_runfiles.to_list()],
            "parameters": [{"flag": flag, "value": value.path if type(value) == "File" else value} for flag, value in action.parameters],
            "param_file_format": action.param_file_format,
            "param_file_arg": action.param_file_arg,
            "use_param_file_always": action.use_param_file_always,
            "declared_inputs": [_descriptor_file_identity(file) for file in action.inputs],
            "outputs": [_descriptor_file_identity(file) for file in action.outputs],
            "execution_requirements": action.execution_requirements,
        } for action in declaration.actions],
        "primary_output": _descriptor_file_identity(declaration.primary_output),
        "default_outputs": [_descriptor_file_identity(file) for file in declaration.default_outputs],
    }) + "\n"

def _dist_plugin_descriptor_impl(ctx):
    module_name = ctx.attr.main_module
    if not module_name:
        fail("The plugin must state its main module", attr = "main_module")

    # The mode of the stamp class. The incoming transition keeps it only when this leaf refuses modules for it.
    stamp_class = ctx.attr._stamp_class[BuildSettingInfo].value

    # The variant's own directory, so two variants of one plugin never collide and the file's own name stays the main
    # module.
    directory = ctx.attr.variant + "/" if ctx.attr.variant else ""
    descriptor = ctx.actions.declare_file(directory + module_name + ".plugin.xml")

    classpath_descriptor_target = ctx.attr.classpath_descriptor_target
    if ctx.attr.embed_content_modules:
        classpath_descriptor = ctx.actions.declare_file(directory + module_name + ".plugin.classpath.xml")
    else:
        if classpath_descriptor_target == None:
            fail("a plugin that embeds no content modules must state its classpath descriptor target", attr = "classpath_descriptor_target")
        classpath_descriptor = classpath_descriptor_target[DistPluginClasspathDescriptorInfo].descriptor
    refusals = mode_refusals(ctx)
    request = _descriptor_request(ctx, module_name, refusals)
    action = _descriptor_action(
        ctx,
        request,
        descriptor,
        ctx.attr._writer,
        # One mnemonic for every plugin descriptor, so a strategy or an execution-info override reaches all of them.
        mnemonic = "DistPluginDescriptor",
        progress_message = "Patching the plugin descriptor of %{label}",
        reserialized_output = classpath_descriptor if ctx.attr.embed_content_modules else None,
    )

    files = [descriptor]

    platforms = _resolved_platforms(ctx)
    declaration = struct(
        version = 3,
        producer = _descriptor_producer_identity(ctx),
        scope = {
            "main_module": module_name,
            "stamp_class": stamp_class,
            "variant": ctx.attr.variant,
            "declared_platforms": ctx.attr.platforms,
            "platforms": platforms,
            "declared_markers": ctx.attr.markers,
            "declared_version_suffix": ctx.attr.version_suffix,
            "markers": request.stamps.markers,
            "version_suffix": request.stamps.version_suffix,
        },
        sources = request.sources,
        actions = (action,),
        primary_output = descriptor,
        default_outputs = tuple(files),
    )
    metadata = ctx.actions.declare_file(ctx.label.name + ".declaration.json")
    ctx.actions.write(metadata, _descriptor_declaration_json(declaration))
    classpath_metadata = []
    if classpath_descriptor_target != None:
        classpath_metadata = [classpath_descriptor_target[OutputGroupInfo]._dist_descriptor_metadata]
    return [
        DefaultInfo(files = depset(files)),
        OutputGroupInfo(_dist_descriptor_metadata = depset([metadata], transitive = classpath_metadata)),
        DistPluginDescriptorInfo(
            plugin_main_module = module_name,
            descriptor = descriptor,
            classpath_descriptor = classpath_descriptor,
            platforms = platforms,
            mode_refusals = refusals,
            embeds_content_modules = ctx.attr.embed_content_modules,
            stamp_class_modes = sorted(ctx.attr.stamp_class_modes),
            plugin_stamps = _plugin_stamps(ctx, request.stamps),
            _declaration = declaration,
            _declaration_file = metadata,
        ),
    ]

def _resolved_platforms(ctx):
    """Which platforms this variant serves: the stated set, or the one the variant gives.

    Validated here rather than trusted, because a set filters on these names and a name no platform has would make the
    target reach no set at all.

    Args:
        ctx: the rule context.

    Returns:
        The `HOST_PLATFORMS` entries this target's descriptor is the descriptor of.
    """
    if not ctx.attr.platforms:
        return dist_plugin_descriptor_platforms(ctx.attr.variant)
    for platform in ctx.attr.platforms:
        if platform not in HOST_PLATFORMS:
            fail("'%s' is not one of %s" % (platform, HOST_PLATFORMS), attr = "platforms")
    return ctx.attr.platforms

_dist_plugin_descriptor = rule(
    doc = """Patches one plugin's `META-INF/plugin.xml` the way the legacy engine does.

The incoming `dist_stamp_class_transition` keeps only the stamp class of the leaf, so a group and a component
reach one configured leaf per stamp class.""",
    implementation = _dist_plugin_descriptor_impl,
    cfg = dist_stamp_class_transition,
    fragments = ["platform"],
    attrs = {
        "main_module": attr.string(
            doc = "The main JPS module that identifies this descriptor.",
            mandatory = True,
        ),
        "descriptor": attr.label(
            doc = """The plugin's own `META-INF/plugin.xml`, as the exported source file.

Declared rather than derived: the file sits under a production resource root, and which directory that is cannot be
computed from a label. Everything else about the plugin is derived - see the macro.""",
            allow_single_file = [".xml"],
        ),
        "jar_inputs": attr.label(
            doc = "The leaf's `_dist_plugin_descriptor_jars` target, or None when the leaf reads no jar. The macro declares it.",
            providers = [_DistDescriptorJarsInfo],
        ),
        "descriptor_entry": attr.string(
            doc = "The plugin descriptor path inside the descriptor jar.",
        ),
        "descriptors": attr.label_keyed_string_dict(
            doc = """Every other descriptor this plugin's patch can reach, keyed by target and valued by load path.

The load path is what a resolver asks the descriptor cache for. Seeding the cache from these files is what lets the
action run with no JPS project model: `resolveElement` reads the cache before it touches a module output.""",
            allow_files = [".xml"],
        ),
        "module_model_files": attr.label_keyed_string_dict(
            doc = """The `<module>_model_files` group of each module of the plugin, valued by the module name.

The leaf adds the `<module>.xml` of each group as a row at the load path `<module>.xml`, see `module_descriptor_rows`.""",
            allow_files = True,
        ),
        "variant": attr.string(
            doc = """The layout variant, empty for a plugin whose one layout serves every platform.

`darwin_aarch64` for a variant restricted to one operating system and one architecture, `windows` for one restricted to
an operating system alone. It names the output's directory, so two variants of one plugin never collide. It also gives
`platforms`, which is why a plan states no platform list.""",
        ),
        "platforms": attr.string_list(
            doc = """Which `HOST_PLATFORMS` entries this variant serves. Empty takes the set `variant` gives.

Stated only by a layout whose bundling restriction no variant token spells. No layout of this product states one, so no
generator writes it, and it is kept on purpose: the variant token cannot spell every restriction a layout may take.
`dist_plugin_descriptor_platforms` answers the four shapes a token has, and `layoutVariant` of
`distPluginDescriptorPlan.kt` is the authority both mirror.""",
        ),
        "markers": attr.string_list(
            doc = """The layout's raw text patch as marker-table rows, in the order it applies them.

Two shapes. `os-arch:<osId>:<marketplaceName>` is the OS and architecture dependency placeholder, whose replacement text
`osArchDescriptorMarker` owns; `marker:<literal>:<replacement>` is a plain replacement. The executor replaces the first
occurrence of a plain string, and an unknown shape fails the action rather than emitting an unpatched text.""",
        ),
        "version_suffix": attr.string(
            doc = """What the version of the plugin appends to the plugin build number - `PluginLayout.versionSuffix`.

The descriptor and the late steps append it, see `DistPluginStampsInfo`. Empty for nearly every layout. A variant of one
platform gives the suffix of that platform, so it states none.""",
        ),
        "compatible_build_range": attr.string(
            doc = """The since and until range of the plugin: `EXACT` or `NEWER_WITH_SAME_BASELINE`.

A fact of the late steps only, see `DistPluginStampsInfo`. It wins over `exact_version` and over the default range of the
build. The descriptor of the leaf states no range.""",
        ),
        "refused_content_modules": attr.string_list(
            doc = """The content modules the product's filter refuses. Normally empty.

The assembly drops an optional `<module/>` a `ContentModuleFilter` refuses, and that filter reads the JPS project model.
The survivors are `descriptor`'s own `<content>`, which this action already declares, so only the refusals are stated
here. A refusal that reaches no `<module/>` fails the action.""",
        ),
        "content_modules": attr.label_keyed_string_dict(
            doc = """The module target of each content module, valued by the names of its content modules, separated by a space.

The rule reads no file of a target. It takes the modes that refuse the module from the walk of its runtime closure.""",
            cfg = dist_neutral_product_transition,
            aspects = [ij_plugin_mode_reach_aspect],
        ),
        "required_content_modules": attr.string_list(
            doc = "The modules of `content_modules` that reach a backend root and that no mode refuses: a content module that is not optional, or a member of the plugin that is no content module.",
        ),
        "mode_refused_content_modules": attr.string_list_dict(
            doc = """The refusals of each mode that `content_modules` does not give, keyed by the mode, such as `frontend`.

A content module `<module>/<name>` has no target of its own, so the call states it here.""",
        ),
        "stamp_class_modes": attr.string_list(
            doc = """The modes that refuse a content module of the plugin.

The incoming transition reads this list before the analysis of the modules, so the call states it. The rule fails when the
list differs from the refusals.""",
        ),
        "separate_jar": attr.string_list(
            doc = "Which content module's embedded descriptor takes `separate-jar=\"true\"`. A deviation, normally empty.",
        ),
        "embed_content_modules": attr.bool(
            default = True,
            doc = "False for a layout that scrambles paths: it embeds no content module descriptor, and the assembly agrees.",
        ),
        "exact_version": attr.bool(doc = "`PluginLayout.pluginCompatibilityExactVersion`: the published zip states the range `EXACT`."),
        "retain_product_descriptor": attr.bool(doc = "`PluginLayout.retainProductDescriptorForBundledPlugin`."),
        "_writer": attr.label(
            doc = """The plugin descriptor writer.

A descriptor feeds every plugin main jar. So the writer is a native executable, and no JVM action for it sits on the
critical path of the build.""",
            default = Label("//platform/build-scripts/bazel-rules:plugin_descriptor_writer"),
            executable = True,
            cfg = "exec",
        ),
        "_stamp_class": attr.label(
            doc = "The mode of the stamp class, the flag `dist_stamp_class`. The leaf embeds the refusals of that mode.",
            default = Label("//build:dist_stamp_class"),
            providers = [BuildSettingInfo],
        ),
        "_allowlist_function_transition": attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
        "classpath_descriptor_target": attr.label(
            doc = "Set by the macro to the separate classpath descriptor target when the leaf embeds no content modules.",
            providers = [DistPluginClasspathDescriptorInfo],
        ),
    } | _BUILD_NUMBER_ATTRS,
)

def _dist_plugin_classpath_descriptor_impl(ctx):
    module_name = ctx.attr.main_module
    if not module_name:
        fail("The plugin must state its main module", attr = "main_module")

    stamp_class = ctx.attr._stamp_class[BuildSettingInfo].value
    directory = ctx.attr.variant + "/" if ctx.attr.variant else ""
    classpath_descriptor = ctx.actions.declare_file(directory + module_name + ".plugin.classpath.xml")
    request = _descriptor_request(
        ctx,
        module_name,
        embed_content_modules = True,
        reserialize_before_content_embedding = True,
    )
    action = _descriptor_action(
        ctx,
        request,
        classpath_descriptor,
        ctx.attr._writer,
        mnemonic = "DistPluginClasspathDescriptor",
        progress_message = "Embedding the classpath descriptor of %{label}",
    )
    platforms = _resolved_platforms(ctx)
    declaration = struct(
        version = 3,
        producer = _descriptor_producer_identity(ctx),
        scope = {
            "main_module": module_name,
            "stamp_class": stamp_class,
            "variant": ctx.attr.variant,
            "declared_platforms": ctx.attr.platforms,
            "platforms": platforms,
            "declared_markers": ctx.attr.markers,
            "declared_version_suffix": ctx.attr.version_suffix,
            "markers": request.stamps.markers,
            "version_suffix": request.stamps.version_suffix,
        },
        sources = request.sources,
        actions = (action,),
        primary_output = classpath_descriptor,
        default_outputs = (classpath_descriptor,),
    )
    metadata = ctx.actions.declare_file(ctx.label.name + ".declaration.json")
    ctx.actions.write(metadata, _descriptor_declaration_json(declaration))
    return [
        DefaultInfo(files = depset([classpath_descriptor])),
        OutputGroupInfo(_dist_descriptor_metadata = depset([metadata])),
        DistPluginClasspathDescriptorInfo(
            descriptor = classpath_descriptor,
            stamp_class = stamp_class,
            _declaration = declaration,
        ),
    ]

_dist_plugin_classpath_descriptor = rule(
    doc = "Writes one plugin's classpath descriptor in the neutral product configuration.",
    implementation = _dist_plugin_classpath_descriptor_impl,
    cfg = dist_neutral_product_transition,
    fragments = ["platform"],
    attrs = {
        "main_module": attr.string(
            doc = "The main JPS module that identifies this descriptor.",
            mandatory = True,
        ),
        "descriptor": attr.label(allow_single_file = [".xml"]),
        "jar_inputs": attr.label(providers = [_DistDescriptorJarsInfo]),
        "descriptor_entry": attr.string(),
        "descriptors": attr.label_keyed_string_dict(allow_files = [".xml"]),
        "module_model_files": attr.label_keyed_string_dict(allow_files = True),
        "variant": attr.string(),
        "platforms": attr.string_list(),
        "markers": attr.string_list(),
        "version_suffix": attr.string(),
        # The facts of the published zip. This target writes no zip, so it takes them only to check them as the leaf does.
        "compatible_build_range": attr.string(),
        "refused_content_modules": attr.string_list(),
        "separate_jar": attr.string_list(),
        "exact_version": attr.bool(),
        "retain_product_descriptor": attr.bool(),
        "_writer": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:plugin_descriptor_writer"),
            executable = True,
            cfg = "exec",
        ),
    } | DIST_STAMP_CLASS_FLAG_ATTR | _BUILD_NUMBER_ATTRS | {
        "_allowlist_function_transition": attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
    },
)

# The operating-system tokens `HOST_PLATFORMS` spells, and the architecture tokens. Derived from that list and never
# written again, because a second spelling of either set would let the two disagree.
_HOST_PLATFORM_OPERATING_SYSTEMS = sorted({platform_parts(platform).os: None for platform in HOST_PLATFORMS})

_HOST_PLATFORM_ARCHITECTURES = sorted({platform_parts(platform).arch: None for platform in HOST_PLATFORMS})

# What a descriptor target's name ends in. `dist_plugin_descriptor_target_name` writes it.
_DEV_DESCRIPTOR_SUFFIX = "_dev_descriptor"

def dist_plugin_descriptor_platforms(variant):
    """Which `HOST_PLATFORMS` entries one layout variant serves - `"darwin"` gives the two macOS platforms.

    A variant has four shapes, and `layoutVariant` of `distPluginDescriptorPlan.kt` is the authority this mirrors.
    The empty variant serves every platform. An operating-system token serves that operating system on every
    architecture. An architecture token serves that architecture on every operating system. A `HOST_PLATFORMS` entry
    serves itself alone.

    So the platform set of an entry follows from its variant, and a plan that stated both would state the same fact
    twice.

    Args:
        variant: the layout variant, or empty for a plugin whose one layout serves every platform.

    Returns:
        The `HOST_PLATFORMS` entries this variant serves, in `HOST_PLATFORMS` order.
    """
    if not variant:
        return HOST_PLATFORMS
    if variant in _HOST_PLATFORM_OPERATING_SYSTEMS:
        return [platform for platform in HOST_PLATFORMS if platform.startswith(variant + "_")]
    if variant in _HOST_PLATFORM_ARCHITECTURES:
        return [platform for platform in HOST_PLATFORMS if platform.endswith("_" + variant)]
    if variant in HOST_PLATFORMS:
        return [variant]
    fail("dist_plugin_descriptor: '%s' is no layout variant. It names no operating system of %s, no architecture of %s and no platform of %s" % (
        variant,
        _HOST_PLATFORM_OPERATING_SYSTEMS,
        _HOST_PLATFORM_ARCHITECTURES,
        HOST_PLATFORMS,
    ))

def dist_plugin_descriptor_os_arch_stamps(variant):
    """The marker row and the version suffix a one-platform layout variant takes.

    Both are mechanical. The row states the `<!-- OS/ARCH-DEPENDENCY-PLACEHOLDER -->` replacement, whose text
    `osArchDescriptorMarker` owns, and a published plugin of one platform states that platform in its version. So the
    plan states neither, and `osArchStamps` of `distPluginDescriptorPlan.kt` verifies the layout against the same
    pair. A layout that disagrees is held out by name, which is why deriving both here is safe. The suffix goes to the
    version that a late step stamps, see `DistPluginStampsInfo`.

    The spellings come from `MARKETPLACE_NAMES`: `OsFamily.osId` and `JvmArchitecture.marketplaceName`, keyed
    by the token `HOST_PLATFORMS` spells. Generated, because no rule can read an enum.

    Args:
        variant: the layout variant.

    Returns:
        `struct(markers, version_suffix)`, or `None` for a variant that names no single platform.
    """
    if variant not in HOST_PLATFORMS:
        return None
    parts = platform_parts(variant)
    os = MARKETPLACE_NAMES.get(parts.os)
    arch = MARKETPLACE_NAMES.get(parts.arch)
    if os == None or arch == None:
        fail("dist_plugin_descriptor: MARKETPLACE_NAMES does not answer both '%s' and '%s' of variant '%s'" % (
            parts.os,
            parts.arch,
            variant,
        ))
    return struct(
        markers = ["os-arch:%s:%s" % (os, arch)],
        version_suffix = "-%s-%s" % (os, arch),
    )

def dist_plugin_descriptor_target_name(main_module, variant = ""):
    """This target's name - `("intellij.xpath", "")` gives `"intellij.xpath_dev_descriptor"`.

    Keyed by the main module and not by the module target's own name, because a target name repeats: several plugins
    keep their main module in a package whose production target is called `plugin`, and two of those would declare one
    target twice. The main module is unique across the product, and it is already the stem of the output file.

    The variant joins the name where the plugin has one, because a plugin whose descriptor differs by operating system
    or architecture declares one target per variant.

    Public because the same name is written in two places that must agree: the target, and whatever names it.

    Args:
        main_module: the plugin's main JPS module.
        variant: the layout variant, or empty for a plugin whose one layout serves every platform.
    """
    if variant:
        return main_module + "_" + variant + _DEV_DESCRIPTOR_SUFFIX
    return main_module + _DEV_DESCRIPTOR_SUFFIX

def dist_plugin_descriptor(
        main_module,
        descriptor = "",
        descriptor_jar = None,
        descriptor_entry = "",
        variant = "",
        content_modules = {},
        tags = [],
        visibility = ["//visibility:public"],
        **kwargs):
    """`_dist_plugin_descriptor` with what every plugin says the same way filled in.

    Two things the macro derives rather than have them restated once per plugin. `name` comes from `main_module`, the
    way `content_module_jar` derives its own. And `manual` is added, for `content_module_jar`'s reason: these are
    per-plugin targets of a measurement, and `bazel build //...` must not run all of them.

    The leaf takes the descriptor of each module of `module_model_files` from the record of the module. `descriptors`
    and `module_descriptors` state every other row. The macro merges the two attributes into the `descriptors` of the
    rule.

    A leaf that embeds no content module also gets a `<name>_classpath` target. That target writes the classpath
    descriptor in the neutral product configuration.

    Args:
        main_module: the plugin's main JPS module, which names the target.
        descriptor: the label of the plugin's `META-INF/plugin.xml`, package-relative or full.
        descriptor_jar: the jar that holds the plugin descriptor, in place of `descriptor`.
        descriptor_entry: the plugin descriptor path inside `descriptor_jar`.
        variant: the layout variant, which joins the target's name and the output's directory.
        content_modules: the module label of each content module, in descriptor order.
        tags: extra tags. `manual` is added.
        visibility: public by default.
        **kwargs: see `_dist_plugin_descriptor`.
    """
    if bool(descriptor) == bool(descriptor_jar):
        fail("dist_plugin_descriptor requires exactly one descriptor source")
    source = descriptor or None

    descriptors = descriptor_rows("dist_plugin_descriptor", kwargs.pop("descriptors", {}), kwargs.pop("module_descriptors", []))

    # A module can have several content modules, `<module>` and `<module>/<name>`, and a dict of labels has one key for all.
    names_by_label = {}
    for module, label in content_modules.items():
        names_by_label.setdefault(module_label(label), []).append(module)
    mode_attrs = {
        "content_modules": {label: " ".join(names) for label, names in names_by_label.items()},
        "mode_refused_content_modules": kwargs.pop("mode_refused_content_modules", {}),
        "required_content_modules": kwargs.pop("required_content_modules", []),
    }
    mode_attrs["stamp_class_modes"] = kwargs.pop("stamp_class_modes", [mode for mode, modules in mode_attrs["mode_refused_content_modules"].items() if modules])

    # The leaf owns the order of the rows, see `module_descriptor_rows`.
    if descriptors:
        kwargs["descriptors"] = descriptors
    name = dist_plugin_descriptor_target_name(main_module, variant)
    descriptor_jars = kwargs.pop("descriptor_jars", {})
    library_descriptors = kwargs.pop("library_descriptors", {})
    jar_inputs = None
    if descriptor_jar or descriptor_jars or library_descriptors:
        jar_inputs = name + "_jars"
        _dist_plugin_descriptor_jars(
            name = jar_inputs,
            descriptor_jar = descriptor_jar,
            descriptor_jars = descriptor_jars,
            library_descriptors = library_descriptors,
            tags = ["manual"],
            visibility = ["//visibility:private"],
            **{key: kwargs[key] for key in ["testonly"] if key in kwargs}
        )
    if not kwargs.get("embed_content_modules", True):
        classpath_kwargs = {
            key: value
            for key, value in kwargs.items()
            if key != "embed_content_modules"
        }
        classpath_name = name + "_classpath"
        _dist_plugin_classpath_descriptor(
            name = classpath_name,
            main_module = main_module,
            descriptor = source,
            jar_inputs = ":" + jar_inputs if jar_inputs else None,
            descriptor_entry = descriptor_entry,
            variant = variant,
            tags = ["manual"],
            visibility = ["//visibility:private"],
            **classpath_kwargs
        )
        kwargs["classpath_descriptor_target"] = ":" + classpath_name
    _dist_plugin_descriptor(
        name = name,
        main_module = main_module,
        descriptor = source,
        jar_inputs = ":" + jar_inputs if jar_inputs else None,
        descriptor_entry = descriptor_entry,
        variant = variant,
        tags = tags + ["manual"],
        visibility = visibility,
        **(kwargs | mode_attrs)
    )
