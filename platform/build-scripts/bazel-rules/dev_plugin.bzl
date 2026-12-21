"""Packs one plugin of the distribution directly, with no plan file and no Kotlin preparation.

Each jar merges module outputs, library jars, extra files, and, for the jar of the main module, the patched descriptor.
A plain copy places one file, every file of a source tree, or every file of one directory artifact at a destination.
An archive tree extracts files from an archive into a directory artifact with metadata. The plugin's `BUILD.bazel` states
the jars on `dist_plugin(jars = ...)` and the copies on `dist_plugin(files = ...)`, `source_trees`, or `archive_trees`.
This file packs the jars with the same packer `content_module_jar` uses, and it names the copied files and metadata trees
to the collector, which hashes them; the composer copies their bytes once, into the distribution.

Two rules, because of the stamp class. The consumer reaches `_dev_plugin` in the configuration of its stamp class, so
the descriptor it packs is stamped for that class. Only a jar that merges the main module holds the descriptor. The module
jars, the other packed jars and the copied files are the same files for every class, so `_dev_plugin_inputs` resets both
flags, packs every jar without the main module, and hands them over through a provider.

A plugin without `target_platform` is platform-neutral: the collector writes a manifest with no os and no arch, so one
component serves every target platform of the product. A plugin with `target_platform` produces a platform-specific
component; `dev_plugin_platforms` declares the per-platform components and a `select()` alias over them.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", _jvm_platform_transition = "jvm_platform_transition")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load(":content_module_jar.bzl", "ContentModuleJarInfo", "content_module_jar_aspect", "declare_spans", "library_entries", "merge_order_jars", "module_output_jar", "pack_jar")
load(":dev_plugin_source_tree.bzl", "source_tree_entries", "source_tree_prefix")
load(":dist_content.bzl", "DistContentInfo")
load(":dist_plugin_descriptor.bzl", "DIST_STAMP_CLASS_ATTRS", "DIST_STAMP_CLASS_FLAG_ATTR", "DistPluginDescriptorInfo", "dist_check_stamp_class", "dist_mode_refusals", "dist_neutral_product_transition", "dist_stamp_class_transition")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":intellij_dist.bzl", "DistPlacementInfo", "IntellijDevComponentInfo")
load(":java_glob.bzl", "executable_destinations")
load(":native_files_signing.bzl", "NATIVE_FILES_SIGNING_ATTRS", "library_overlay_aspect", "library_overlays", "native_files_signing_for", "sign_library_jar")
load(":runtime_module_facts.bzl", "ij_plugin_mode_reach_aspect", "merge_runtime_facts", "runtime_facts", "runtime_facts_file")

DistRuntimeLayoutInfo = provider(
    doc = """The layout part of one plugin component: which modules and libraries each of its jars merges.

    The runtime module repository of a product reads the parts of its plugins, see `runtime-layout` in
    `community/build/dist-tools/bins`. A simple plugin writes its part at analysis. A complex plugin derives it
    from its resolved plan file.""",
    fields = {
        "part": "The part `File`, in the part format of `runtime-layout`.",
        "facts": "The facts `File` of the member modules of the part, see `runtime_facts_file`.",
        "descriptor": "The classpath descriptor whose `<content>` order the part follows. The part names it by its path.",
        "descriptor_module": "The JPS module whose resources hold the descriptor, the module the part names the plugin by.",
    },
)

DevPluginInputsInfo = provider(
    doc = "The compiled inputs of one simple plugin, resolved in the neutral product configuration.",
    fields = {
        "module_jars": "dict of JPS module name to its output jar `File`. A test-only module maps to its test jar.",
        "libraries": "dict of library token to `struct(label, jars)`. The token is the label string the plugin's `BUILD.bazel` writes.",
        "content_jars": """dict of JPS module name to `struct(jar, metadata, member_modules, library_jars)`: the jar a
        `content_module_jar` target packed, and what it merges, see `ContentModuleJarInfo`.""",
        "files": """dict of label token to the tuple of `File`s the label produces: regular files, or one directory artifact
        alone. The token is the label string `files` names.""",
        "content": "`DistContentInfo`: every raw module jar and library the plugin merges, the members of a reused content module jar included.",
        "packed_jars": """dict of destination to `struct(jar, metadata, spans)`: every jar of `jars` that does not merge the main
        module, packed in the neutral configuration. A jar that names an undeclared token is left out, and the component
        refuses it.""",
        "library_overlays": """dict of the path of a library jar to the overlay `File` of its signed native entries. Empty
        without signing. The checks of the overlays are validation outputs of the inputs target.""",
        "runtime_facts": """struct(modules, libraries): the runtime module facts of `modules` and of the modules of each
        reused content module jar, see `runtime_facts`. A test-only module states only a jar, so it has none.""",
    },
)

def _resolved_jar_inputs(tokens, module_jars, libraries):
    """The module jars, the module names and the library entries of one jar, or `None` when a token is not declared."""
    jars = []
    names = []
    entries = []
    for token in tokens:
        if is_library_token(token):
            entry = libraries.get(token)
            if entry == None:
                return None
            entries.append(entry)
        else:
            jar = module_jars.get(token)
            if jar == None or token in names:
                return None
            names.append(token)
            jars.append(jar)
    return struct(module_jars = jars, module_names = names, library_entries = entries)

def _pack_plugin_jar(ctx, stem, destination, resolved, overlays, descriptor = None, descriptor_module = None, patches = [], extra_files = [], keep_manifest = False):
    """Packs one jar of a plugin at `<stem>/<destination>`, its metadata at `<stem>.metadata/<destination>.json`.

    Both rules of this file declare their jars under the stem of the component, so a jar keeps its path whichever rule
    packs it. `overlays` maps the path of a library jar to the overlay of its signed native entries.
    """
    library_jars = merge_order_jars(resolved.library_entries)
    output = ctx.actions.declare_file(stem + "/" + destination)
    metadata = ctx.actions.declare_file(stem + ".metadata/" + destination + ".json")
    spans = declare_spans(ctx, stem + "/" + destination[:-len(".jar")])
    pack_jar(
        ctx,
        output = output,
        spans = spans,
        module_jars = resolved.module_jars,
        library_jars = library_jars,
        merged_module_names = resolved.module_names,
        mnemonic = "PackPluginJar",
        progress_message = "Packing %s of %%{label}" % destination,
        extra_flags = ["merge-entities=true"],
        descriptor = descriptor,
        descriptor_module = descriptor_module,
        patches = patches,
        extra_files = extra_files,
        keep_manifest = keep_manifest,
        metadata = metadata,
        library_overlays = {jar.path: overlays[jar.path] for jar in library_jars if jar.path in overlays},
    )
    return struct(jar = output, metadata = metadata, spans = spans)

def _dev_plugin_inputs_impl(ctx):
    module_jars = {}
    for target, name in ctx.attr.modules.items():
        jar = module_output_jar(target)
        if jar == None:
            fail("%s produced no output jar for module '%s'" % (target.label, name), attr = "modules")
        if name in module_jars:
            fail("module '%s' is named twice" % name, attr = "modules")
        module_jars[name] = jar

    # A test jar label is a `.jar` output, as the complex chain names it in `artifact_inputs`. `module_output_jar` looks
    # for `<label name>.jar` and misses it, so the rule reads the one file of the label, as `libraries` does for a jar file.
    for target, name in ctx.attr.test_module_jars.items():
        files = target[DefaultInfo].files.to_list()
        if len(files) != 1 or not files[0].basename.endswith(".jar"):
            fail("%s is not one jar file for test-only module '%s'" % (target.label, name), attr = "test_module_jars")
        if name in module_jars:
            fail("module '%s' is named twice" % name, attr = "test_module_jars")
        module_jars[name] = files[0]

    libraries = {}
    for target, token in ctx.attr.libraries.items():
        if token in libraries:
            fail("library token '%s' is named twice" % token, attr = "libraries")
        if JavaInfo in target:
            libraries[token] = library_entries(ctx, [target], attr_name = "libraries")[0]
            continue

        # A jar file label: one archive the layout takes as it is.
        files = target[DefaultInfo].files.to_list()
        if len(files) != 1 or not files[0].basename.endswith(".jar"):
            fail("%s is neither a library container nor one jar file" % target.label, attr = "libraries")
        libraries[token] = struct(label = str(target.label), jars = tuple(files))

    # A library container reaches its jars through `library_overlay_aspect`, as in `content_module_jar`. A jar file label
    # has no library target, so this rule signs it.
    overlays = {}
    checks = []
    signing = native_files_signing_for(ctx, "all", "")
    if signing:
        for index, (target, token) in enumerate(ctx.attr.libraries.items()):
            if JavaInfo in target:
                signed = library_overlays(ctx.label, [target], libraries[token].jars)
                overlays.update(signed.files)
                checks += signed.checks
            else:
                jar = libraries[token].jars[0]
                signed = sign_library_jar(ctx, signing, jar, "%s.native_overlay/%d/%s" % (ctx.label.name, index, jar.basename))
                overlays[jar.path] = signed.overlay
                checks.append(signed.check)

    # The raw content, for the reference that lays the plugin out without packing it: the plugin's own module jars and
    # libraries, plus what each reused content module jar merged. Its recipe travels with it, see `ContentModuleJarInfo`.
    content_module_jars = list(module_jars.values())
    content_library_jars = list(libraries.values())
    content_jars = {}
    facts = [runtime_facts(ctx.attr.modules.keys(), "modules")]
    for target in ctx.attr.content_module_jars:
        info = target[ContentModuleJarInfo]
        jar = info.jar
        metadata = info.metadata
        if type(jar) != "File" or type(metadata) != "File":
            fail("%s packs no jar" % target.label, attr = "content_module_jars")
        if info.module_name in content_jars:
            fail("content module '%s' is packed twice" % info.module_name, attr = "content_module_jars")
        content_jars[info.module_name] = struct(
            jar = jar,
            metadata = metadata,
            member_modules = info.member_modules,
            library_jars = info.library_jars,
            native_lib_dir = info.native_lib_dir,
            native_trees = info.native_trees,
        )
        content_module_jars.extend(info.member_jars)
        content_library_jars.extend(info.library_jars)
        facts.append(info.runtime_facts)

    files = {}
    for target, token in ctx.attr.file_targets.items():
        if token in files:
            fail("file token '%s' is named twice" % token, attr = "file_targets")
        listed = target[DefaultInfo].files.to_list()
        if len(listed) != 1:
            for file in listed:
                if file.is_directory:
                    fail("%s produces directory %s, and a copy takes regular files only, or one directory alone" % (target.label, file.path), attr = "file_targets")
        files[token] = tuple(listed)

    # Every jar without the main module and without product-scoped patches/files packs here, once for every stamp class.
    # A jar whose every module a mode refuses is declared too, and no action runs for it unless a component places it.
    packed_jars = {}
    keep_manifest_set = {dest: True for dest in ctx.attr.jar_keep_manifest}
    for destination, tokens in ctx.attr.jars.items():
        if ctx.attr.main_module in tokens or destination in ctx.attr.jar_patches or destination in ctx.attr.jar_files or not destination.endswith(".jar"):
            continue
        resolved = _resolved_jar_inputs(tokens, module_jars, libraries)
        if resolved != None:
            packed_jars[destination] = _pack_plugin_jar(
                ctx,
                ctx.attr.output_stem,
                destination,
                resolved,
                overlays,
                keep_manifest = destination in keep_manifest_set,
            )

    return [
        DefaultInfo(files = depset()),
        DevPluginInputsInfo(
            module_jars = module_jars,
            libraries = libraries,
            content_jars = content_jars,
            files = files,
            content = DistContentInfo(module_jars = depset(content_module_jars), library_jars = depset(content_library_jars)),
            packed_jars = packed_jars,
            library_overlays = overlays,
            runtime_facts = merge_runtime_facts(ctx.label, facts),
        ),
        OutputGroupInfo(_validation = depset(checks)),
    ]

_dev_plugin_inputs = rule(
    doc = "The compiled inputs of one simple plugin and its jars without the descriptor, in the neutral configuration.",
    implementation = _dev_plugin_inputs_impl,
    cfg = dist_neutral_product_transition,
    attrs = {
        "modules": attr.label_keyed_string_dict(
            doc = "Every module a jar merges, valued by its JPS module name.",
            providers = [_KtJvmInfo],
            aspects = [ij_plugin_mode_reach_aspect],
        ),
        "test_module_jars": attr.label_keyed_string_dict(
            doc = """The test jar of every test-only module a jar merges, valued by its JPS module name.

A `.jar` output, as the complex chain names it in `artifact_inputs`, so the `testonly` of the library does not spread to
the component.""",
            allow_files = [".jar"],
        ),
        "libraries": attr.label_keyed_string_dict(
            doc = "Every library container or jar file a jar merges, valued by the token `jars` names it with.",
            allow_files = [".jar"],
            # As in `libraries` of `content_module_jar`: one configured library target, so the plugin shares the
            # `SignNativeFiles` action of each jar with every content module jar.
            cfg = _jvm_platform_transition,
            aspects = [library_overlay_aspect],
        ),
        "content_module_jars": attr.label_list(
            doc = "The `content_module_jar` or module targets of the content modules no `jars` entry merges.",
            providers = [ContentModuleJarInfo],
            aspects = [content_module_jar_aspect],
        ),
        "file_targets": attr.label_keyed_string_dict(
            doc = "Every source file or filegroup `files` copies, valued by the token `files` names it with.",
            allow_files = True,
        ),
        "jars": attr.string_list_dict(doc = "The `jars` of the component. The rule packs each jar that does not merge `main_module`."),
        "jar_patches": attr.string_dict(doc = "Jars with extra patches; skipped here and packed in `_dev_plugin_descriptor_jars`."),
        "jar_files": attr.string_dict(doc = "Jars with extra file entries; skipped here and packed in `_dev_plugin_descriptor_jars`."),
        "jar_keep_manifest": attr.string_list(doc = "Jar destinations that keep their manifest (`keep-manifest=true`)."),
        "main_module": attr.string(doc = "The main JPS module. A jar that merges it holds the descriptor, and the component packs it."),
        "output_stem": attr.string(doc = "The name of the component. Each jar is declared below it, as the component declares its own."),
        "_packer": attr.label(default = "//platform/build-scripts/bazel-rules:content_module_packer", executable = True, cfg = "exec"),
        "_trace_spans": attr.label(default = "//platform/build-scripts/bazel-rules:trace_spans", providers = [BuildSettingInfo]),
        "_allowlist_function_transition": attr.label(default = Label("@bazel_tools//tools/allowlists/function_transition_allowlist")),
        "_native_files": attr.label(
            default = "//platform/build-scripts/bazel-rules:native_files",
            executable = True,
            cfg = "exec",
        ),
    } | NATIVE_FILES_SIGNING_ATTRS,
)

DevPluginDescriptorJarsInfo = provider(
    doc = "The jars of one simple plugin that merge the main module, packed with the descriptor in the class of the leaf.",
    fields = {
        "packed_jars": "dict of destination to `struct(jar, metadata, spans)`, as `DevPluginInputsInfo.packed_jars` states it.",
    },
)

def _resolve_resource_file(resource_targets, token, sub_path = "", prefix = "", what = "jar resource"):
    listed = resource_targets.get(token)
    if listed == None:
        fail("%s names %s, which `jar_resource_targets` does not declare" % (what, token))
    if sub_path:
        entries = source_tree_entries(listed, source_tree_prefix(prefix, what), what, token)
        file = entries.get(sub_path)
        if file == None:
            fail("%s: %s has no entry '%s' below prefix '%s'" % (what, token, sub_path, prefix))
        return file
    if len(listed) != 1:
        fail("%s: %s must produce one file, got %d" % (what, token, len(listed)))
    return listed[0]

def _dev_plugin_descriptor_jars_impl(ctx):
    descriptor_info = ctx.attr.descriptor[DistPluginDescriptorInfo]
    dist_check_stamp_class(ctx, descriptor_info)
    if ctx.attr.embed_content_modules != descriptor_info.embeds_content_modules:
        fail("%s states embed_content_modules = %s, and its descriptor states %s" % (
            ctx.label,
            ctx.attr.embed_content_modules,
            descriptor_info.embeds_content_modules,
        ), attr = "embed_content_modules")
    inputs = ctx.attr.inputs[DevPluginInputsInfo]
    resource_targets = {token: tuple(target[DefaultInfo].files.to_list()) for target, token in ctx.attr.jar_resource_targets.items()}
    keep_manifest_set = {dest: True for dest in ctx.attr.jar_keep_manifest}
    packed_jars = {}
    for destination, tokens in ctx.attr.jars.items():
        has_main = ctx.attr.main_module in tokens
        has_patches = destination in ctx.attr.jar_patches
        has_files = destination in ctx.attr.jar_files
        if (not has_main and not has_patches and not has_files) or not destination.endswith(".jar"):
            continue
        resolved = _resolved_jar_inputs(tokens, inputs.module_jars, inputs.libraries)
        if resolved == None:
            continue
        descriptor = descriptor_info.descriptor if has_main else None
        descriptor_module = ctx.attr.main_module if has_main else None
        patches = []
        if has_patches:
            patch_spec = json.decode(ctx.attr.jar_patches[destination])
            if descriptor_module == None:
                descriptor_module = patch_spec["module"]
            elif descriptor_module != patch_spec["module"]:
                fail("%s: jar_patches module '%s' disagrees with main_module '%s'" % (destination, patch_spec["module"], descriptor_module))
            for patch in patch_spec["patches"]:
                patches.append(struct(
                    path = patch["entry"],
                    file = _resolve_resource_file(resource_targets, patch["target"], what = "jar_patches[%s]" % destination),
                ))
        extra_files = []
        if has_files:
            for item in json.decode(ctx.attr.jar_files[destination]):
                extra_files.append(struct(
                    path = item["entry"],
                    file = _resolve_resource_file(
                        resource_targets,
                        item["target"],
                        sub_path = item.get("path", ""),
                        prefix = item.get("prefix", ""),
                        what = "jar_files[%s]" % destination,
                    ),
                ))
        packed_jars[destination] = _pack_plugin_jar(
            ctx,
            ctx.attr.output_stem,
            destination,
            resolved,
            inputs.library_overlays,
            descriptor = descriptor,
            descriptor_module = descriptor_module,
            patches = patches,
            extra_files = extra_files,
            keep_manifest = destination in keep_manifest_set,
        )
    return [DefaultInfo(files = depset()), DevPluginDescriptorJarsInfo(packed_jars = packed_jars)]

_dev_plugin_descriptor_jars = rule(
    doc = """The jars of one plugin that hold the descriptor or product-scoped patches/files, packed in the stamp class of the descriptor leaf.

The incoming transition keeps only what changes the bytes of the descriptor. A leaf that embeds every content module
reads no mode, so its jar packs once for a monolith and a frontend product. A jar that names an undeclared token is left
out, and the component refuses it.""",
    implementation = _dev_plugin_descriptor_jars_impl,
    cfg = dist_stamp_class_transition,
    attrs = {
        "inputs": attr.label(mandatory = True, providers = [DevPluginInputsInfo]),
        "descriptor": attr.label(mandatory = True, providers = [DistPluginDescriptorInfo]),
        "jars": attr.string_list_dict(doc = "The `jars` of the component. The rule packs each jar that merges `main_module` or has `jar_patches`/`jar_files`."),
        "jar_patches": attr.string_dict(doc = "JSON-encoded extra patch specs per jar destination."),
        "jar_files": attr.string_dict(doc = "JSON-encoded extra file entry specs per jar destination."),
        "jar_keep_manifest": attr.string_list(doc = "Jar destinations that keep their manifest (`keep-manifest=true`)."),
        "jar_resource_targets": attr.label_keyed_string_dict(allow_files = True, doc = "Targets named by `jar_patches` and `jar_files`."),
        "main_module": attr.string(mandatory = True),
        "output_stem": attr.string(mandatory = True, doc = "The name of the component. Each jar is declared below it."),
        "embed_content_modules": attr.bool(
            default = True,
            doc = "Whether the descriptor embeds every content module. Then the incoming transition keeps no mode.",
        ),
        "_packer": attr.label(default = "//platform/build-scripts/bazel-rules:content_module_packer", executable = True, cfg = "exec"),
        "_trace_spans": attr.label(default = "//platform/build-scripts/bazel-rules:trace_spans", providers = [BuildSettingInfo]),
    } | DIST_STAMP_CLASS_ATTRS,
)

def is_library_token(token):
    """A label token names a library container or a jar file. `isLabelToken` of the generator spells the same rule.

    A container token expands to every runtime jar of the library, in order. A jar file token, which ends in `.jar`, is
    one archive.
    """
    return "//" in token

def dist_plugin_directory(main_module, directory_name = ""):
    """The plugin's directory in the distribution - `("intellij.json", "")` gives `"plugins/json"`.

    The derived name is `convertModuleNameToPluginDirectoryName` of `PluginLayout.kt`: the main module with the
    `intellij.` prefix and the `.plugin` suffix removed, and every dot replaced by a dash. A layout that states `directory_name` takes it instead. Both plugin tiers
    derive their directory here, so a plugin is placed the same way whichever tier packs it.
    """
    return "plugins/" + (directory_name if directory_name else main_module.removeprefix("intellij.").removesuffix(".plugin").replace(".", "-"))

def _check_destination(destination, attr = "jars", jar = True):
    if jar and not destination.endswith(".jar"):
        fail("'%s' is not a jar name" % destination, attr = attr)
    if destination.startswith("/"):
        fail("'%s' is absolute; state the path relative to the plugin directory" % destination, attr = attr)
    for element in destination.split("/"):
        if element == "" or element == "." or element == "..":
            fail("'%s' holds an empty or relative path element" % destination, attr = attr)

def _parents(destination):
    parts = destination.split("/")
    return ["/".join(parts[:size]) for size in range(1, len(parts))]

# Every destination of the plugin, so a jar and a copy never meet. `owned` maps a file destination to the words that say
# where it comes from; `directories` holds every directory a destination implies, and `copied` maps every directory a
# `files` entry copies as a whole to the attribute that states the copy.
def _new_destinations():
    return struct(owned = {}, directories = {}, copied = {})

def _claim_destination(destinations, destination, owner, attr, directory = None):
    """Owns `destination`. `directory` is the copied directory an entry belongs to; any other copied directory is a conflict."""
    if destination in destinations.owned:
        existing = destinations.owned[destination]
        if existing == owner:
            fail("'%s' is %s twice" % (destination, owner), attr = attr)
        fail("'%s' is both %s and %s" % (destination, existing, owner), attr = attr)
    if destination in destinations.directories or destination in destinations.copied:
        fail("'%s' is a directory of another destination" % destination, attr = attr)
    for parent in _parents(destination):
        if parent in destinations.owned:
            fail("'%s' is below '%s', which is %s" % (destination, parent, destinations.owned[parent]), attr = attr)
        if parent in destinations.copied and parent != directory:
            fail("'%s' is below '%s', which `%s` copies as a whole" % (destination, parent, destinations.copied[parent]), attr = attr)
        destinations.directories[parent] = True
    destinations.owned[destination] = owner

def _claim_copied_directory(destinations, destination, attr):
    """Owns the directory `destination` as a whole. `attr` is the attribute that states the copy."""
    if destination in destinations.owned:
        fail("'%s' is both %s and copied as a whole" % (destination, destinations.owned[destination]), attr = attr)
    if destination in destinations.directories:
        fail("'%s' is a directory of another destination" % destination, attr = attr)
    for parent in _parents(destination):
        if parent in destinations.owned:
            fail("'%s' is below '%s', which is %s" % (destination, parent, destinations.owned[parent]), attr = attr)
        if parent in destinations.copied:
            fail("'%s' is below '%s', which `%s` also copies as a whole" % (destination, parent, destinations.copied[parent]), attr = attr)
    destinations.copied[destination] = attr

_STATED_IN_JARS = "stated in `jars`"
_REUSED = "reused from a content module jar"
_COPIED = "copied by `files`"

def _copies(ctx, inputs, extra_files, destinations):
    """The copied files as `struct(destination, file, tree, mode)`, plus `empty_dirs`, sorted by destination.

    A destination in `file_prefixes` is a directory copy: every file of the label below the prefix lands at
    `<destination>/<entry>`. A destination in `tree_files` copies the one directory artifact of its label, and the
    collector walks it. Any other destination copies the one file its label produces.
    `source_trees` lists JSON-encoded `{destination, target, prefix, optional, mode}` specs, allowing multiple source
    trees per destination and optional empty directories.
    """
    for destination, mode in ctx.attr.file_modes.items():
        if destination not in ctx.attr.files:
            fail("file_modes names '%s', which `files` does not copy" % destination, attr = "file_modes")
        if mode not in ("0644", "0755"):
            fail("file_modes['%s'] must be '0644' or '0755', got '%s'" % (destination, mode), attr = "file_modes")
    for destination in ctx.attr.file_prefixes:
        if destination not in ctx.attr.files:
            fail("file_prefixes names '%s', which `files` does not copy" % destination, attr = "file_prefixes")
    for destination in ctx.attr.tree_files:
        if destination not in ctx.attr.files:
            fail("tree_files names '%s', which `files` does not copy" % destination, attr = "tree_files")
        if destination in ctx.attr.file_prefixes:
            fail("tree_files names '%s', which `file_prefixes` also names; a copy takes one directory or one source tree" % destination, attr = "tree_files")
    for destination in ctx.attr.file_prefixes:
        _check_destination(destination, attr = "file_prefixes", jar = False)
        _claim_copied_directory(destinations, destination, "file_prefixes")
    for destination in ctx.attr.tree_files:
        _check_destination(destination, attr = "tree_files", jar = False)
        _claim_copied_directory(destinations, destination, "tree_files")

    copies = []
    empty_dirs = []
    for destination in sorted(ctx.attr.files):
        token = ctx.attr.files[destination]
        sources = extra_files.get(token)
        if sources == None:
            sources = inputs.files.get(token)
        if sources == None:
            fail("'%s' names %s, which `file_targets` does not declare" % (destination, token), attr = "files")
        directory = len(sources) == 1 and sources[0].is_directory
        mode = ctx.attr.file_modes.get(destination)
        if destination in ctx.attr.tree_files:
            if not directory:
                fail("tree_files names '%s', and %s produces no single directory" % (destination, token), attr = "tree_files")
            copies.append(struct(destination = destination, file = sources[0], tree = True, mode = mode))
            continue
        if directory:
            fail("'%s' copies directory %s of %s; state the destination in `tree_files`" % (destination, sources[0].path, token), attr = "files")
        prefix = ctx.attr.file_prefixes.get(destination)
        if prefix == None:
            _check_destination(destination, attr = "files", jar = False)
            if len(sources) != 1:
                fail("'%s' copies one file, and %s produces %d files; state a directory copy in `file_prefixes`" % (destination, token, len(sources)), attr = "files")
            _claim_destination(destinations, destination, _COPIED, "files")
            copies.append(struct(destination = destination, file = sources[0], tree = False, mode = mode))
            continue
        entries = source_tree_entries(sources, source_tree_prefix(prefix, destination), destination, token)
        for entry in sorted(entries):
            path = destination + "/" + entry
            _claim_destination(destinations, path, _COPIED, "files", directory = destination)
            copies.append(struct(destination = path, file = entries[entry], tree = False, mode = mode))

    for raw in ctx.attr.source_trees:
        st = json.decode(raw)
        destination = st.get("destination", "")
        token = st["target"]
        prefix = st.get("prefix", "")
        optional = st.get("optional", False)
        mode = st.get("mode")
        if mode != None and mode not in ("0644", "0755"):
            fail("source_trees '%s' mode must be '0644' or '0755', got '%s'" % (destination, mode), attr = "source_trees")
        if destination:
            _check_destination(destination, attr = "source_trees", jar = False)
        sources = extra_files.get(token)
        if sources == None:
            sources = inputs.files.get(token)
        if sources == None:
            fail("source_trees '%s' names %s, which is not declared" % (destination, token), attr = "source_trees")
        entries = source_tree_entries(sources, source_tree_prefix(prefix, destination or "."), destination or ".", token, optional = optional)
        if not entries and optional:
            if destination and destination not in empty_dirs:
                empty_dirs.append(destination)
            continue
        for entry in sorted(entries):
            path = (destination + "/" + entry) if destination else entry
            _claim_destination(destinations, path, _COPIED, "source_trees")
            copies.append(struct(destination = path, file = entries[entry], tree = False, mode = mode))

    return struct(copies = copies, empty_dirs = empty_dirs)

def _extract_archive_trees(ctx, inputs, extra_files):
    """Declares one `ExtractPluginArchiveTree` action per `archive_trees` entry."""
    metadata_trees = []
    tree_dirs = []
    tree_metas = []
    spans = []
    for idx, raw in enumerate(ctx.attr.archive_trees):
        at = json.decode(raw)
        destination = at.get("destination", "")
        if destination:
            _check_destination(destination, attr = "archive_trees", jar = False)
        resolved_items = []
        action_inputs = []
        for item in at["items"]:
            token = item["target"]
            archive_file = None
            sources = extra_files.get(token)
            if sources == None:
                sources = inputs.files.get(token)
            if sources != None:
                if len(sources) != 1 or sources[0].is_directory:
                    fail("archive_trees '%s': %s must produce one archive file" % (destination, token), attr = "archive_trees")
                archive_file = sources[0]
            elif token in inputs.libraries:
                lib_jars = inputs.libraries[token].jars
                if len(lib_jars) != 1:
                    fail("archive_trees '%s': library %s must have one jar, got %d" % (destination, token, len(lib_jars)), attr = "archive_trees")
                archive_file = lib_jars[0]
            else:
                fail("archive_trees '%s' names %s, which is not declared" % (destination, token), attr = "archive_trees")
            action_inputs.append(archive_file)
            resolved_item = {"archive": archive_file.path}
            if item.get("destination"):
                resolved_item["destination"] = item["destination"]
            if item.get("mode"):
                resolved_item["mode"] = item["mode"]
            if item.get("stripComponents"):
                resolved_item["stripComponents"] = item["stripComponents"]
            if item.get("includes"):
                resolved_item["includes"] = item["includes"]
            if item.get("executables"):
                resolved_item["executables"] = item["executables"]
            if item.get("mappings"):
                resolved_item["mappings"] = item["mappings"]
            overlay = inputs.library_overlays.get(archive_file.path)
            if overlay != None:
                resolved_item["overlay"] = overlay.path
                action_inputs.append(overlay)
            resolved_items.append(resolved_item)

        at_spec = ctx.actions.declare_file(ctx.label.name + ".archive_tree_%d.spec.json" % idx)
        tree_dir = ctx.actions.declare_directory(ctx.label.name + ".archive_tree_%d/tree" % idx)
        tree_meta = ctx.actions.declare_file(ctx.label.name + ".archive_tree_%d.metadata.json" % idx)
        ctx.actions.write(at_spec, json.encode({"items": resolved_items}) + "\n")
        args = ctx.actions.args()
        args.add(at_spec, format = "--spec=%s")
        args.add_all([tree_dir], format_each = "--output-dir=%s", expand_directories = False)
        args.add(tree_meta, format = "--metadata-file=%s")
        outputs = [tree_dir, tree_meta]
        if ctx.attr._trace_spans[BuildSettingInfo].value:
            trace = ctx.actions.declare_file(ctx.label.name + ".archive_tree_%d.spans.json" % idx)
            spans.append(trace)
            outputs.append(trace)
            args.add(trace, format = "--trace-file=%s")
        ctx.actions.run(
            mnemonic = "ExtractPluginArchiveTree",
            executable = ctx.executable._archive_tree,
            tools = dist_tool_inputs(ctx.attr._archive_tree),
            inputs = depset([at_spec] + action_inputs),
            outputs = outputs,
            arguments = [args],
            progress_message = "Extracting archive tree %s of %%{label}" % (destination or "."),
        )
        metadata_trees.append(struct(
            destination = destination,
            tree = tree_dir,
            metadata = tree_meta,
            root = "tree",
            skip_if_empty = False,
        ))
        tree_dirs.append(tree_dir)
        tree_metas.append(tree_meta)
    return struct(metadata_trees = metadata_trees, tree_dirs = tree_dirs, tree_metas = tree_metas, spans = spans)

def _dev_plugin_impl(ctx):
    inputs = ctx.attr.inputs[DevPluginInputsInfo]
    descriptor_info = ctx.attr.descriptor[DistPluginDescriptorInfo]
    dist_check_stamp_class(ctx, descriptor_info)
    main_module = ctx.attr.main_module
    if descriptor_info.plugin_main_module != main_module:
        fail("%s describes '%s', not '%s'" % (ctx.attr.descriptor.label, descriptor_info.plugin_main_module, main_module), attr = "descriptor")
    if not ctx.attr.jars:
        fail("%s states no jar" % ctx.label, attr = "jars")
    plugin_directory = ctx.attr.plugin_directory
    if not plugin_directory.startswith("plugins/") or plugin_directory.count("/") != 1 or plugin_directory.endswith("/"):
        fail("'%s' is not `plugins/<directory>`" % plugin_directory, attr = "plugin_directory")

    packed = []
    spans = []
    module_owner = {}
    destinations = _new_destinations()

    # The jars of the layout part in plan order, each with its merge-order members. The reused jars follow them.
    layout_jars = []

    # The run time excludes the content modules of the product's mode, and the distribution places no jar of them: a jar
    # whose every module is refused is not packed, and a reused jar of a refused module is not placed. A jar that merges
    # a refused module with a kept one is packed whole, with the same bytes for every product, and the run time fences
    # the refused packages. A jar that merges only libraries names no module, so every mode places it.
    refused = {name: True for name in dist_mode_refusals(ctx, descriptor_info)}
    for destination, tokens in ctx.attr.jars.items():
        _check_destination(destination)
        if not tokens:
            fail("'%s' merges nothing" % destination, attr = "jars")
        modules = [token for token in tokens if not is_library_token(token)]
        if modules and all([module in refused for module in modules]):
            continue
        _claim_destination(destinations, destination, _STATED_IN_JARS, "jars")

        module_jars = []
        module_names = []
        library_entries = []
        layout_members = []
        for token in tokens:
            if is_library_token(token):
                entry = inputs.libraries.get(token)
                if entry == None:
                    fail("'%s' names library %s, which `libraries` does not declare" % (destination, token), attr = "jars")
                library_entries.append(entry)
                layout_members.append({"library": token, "jars": [jar.path for jar in entry.jars]})
            else:
                layout_members.append({"module": token})
                jar = inputs.module_jars.get(token)
                if jar == None:
                    fail("'%s' names module '%s', which `modules` does not declare" % (destination, token), attr = "jars")
                if token in module_names:
                    fail("'%s' names module '%s' twice" % (destination, token), attr = "jars")

                # A module may be merged into several jars. `tomee.agent.rt` is in the Tomcat main jar and in a specifics
                # jar, for example.
                module_owner.setdefault(token, destination)
                module_names.append(token)
                module_jars.append(jar)

        # Only a jar of the main module or one with product-scoped patches/files packs in the stamp class of the leaf.
        # The inputs target packed every other jar in the neutral configuration.
        if main_module in module_names or destination in ctx.attr.jar_patches or destination in ctx.attr.jar_files:
            jar = ctx.attr.descriptor_jars[DevPluginDescriptorJarsInfo].packed_jars[destination]
        else:
            jar = inputs.packed_jars[destination]
        packed.append(struct(destination = destination, jar = jar.jar, metadata = jar.metadata))
        layout_jars.append({"destination": destination, "members": layout_members})
        if jar.spans != None:
            spans.append(jar.spans)

    if main_module not in module_owner:
        fail("the main module '%s' is merged into no jar" % main_module, attr = "jars")

    # A content module no jar merges ships the jar its own `content_module_jar` target packed.
    for name in ctx.attr.module_jar_paths:
        if name not in inputs.content_jars:
            fail("module_jar_paths names '%s', which `content_module_jars` does not pack" % name, attr = "module_jar_paths")
    for name in ctx.attr.native_tree_paths:
        if name not in inputs.content_jars:
            fail("native_tree_paths names '%s', which `content_module_jars` does not pack" % name, attr = "native_tree_paths")
    metadata_trees = []
    for name in inputs.content_jars:
        if (name in module_owner and name not in ctx.attr.module_jar_paths) or name in refused:
            continue
        destination = ctx.attr.module_jar_paths.get(name, "lib/modules/%s.jar" % name)
        _check_destination(destination)
        _claim_destination(destinations, destination, _REUSED, "jars")
        content = inputs.content_jars[name]
        packed.append(struct(destination = destination, jar = content.jar, metadata = content.metadata))
        layout_jars.append({
            "destination": destination,
            "members": [{"module": module} for module in content.member_modules] +
                       [{"library": entry.label, "jars": [jar.path for jar in entry.jars]} for entry in content.library_jars],
            "reused": True,
        })
        if name in ctx.attr.native_tree_paths:
            if not ctx.attr.target_platform:
                fail("native_tree_paths requires target_platform", attr = "native_tree_paths")
            native = content.native_trees.get(ctx.attr.target_platform)
            if native == None:
                fail("content module '%s' has no native tree for platform '%s'" % (name, ctx.attr.target_platform), attr = "native_tree_paths")
            native_dest = ctx.attr.native_tree_paths[name]
            _check_destination(native_dest, attr = "native_tree_paths", jar = False)
            metadata_trees.append(struct(
                destination = native_dest,
                tree = native.tree,
                metadata = native.metadata,
                root = "native",
                skip_if_empty = True,
            ))

    # The collector reads the jars in spec order and writes the classpath record in that order. `classpath_jars` states
    # the order when the plan's order is not the default one. The layout part takes the same order, so a reused jar with
    # a custom path keeps its place among the jars of the layout pass.
    if ctx.attr.classpath_jars:
        by_destination = {entry.destination: entry for entry in packed}
        classpath_jars = [destination for destination in ctx.attr.classpath_jars if destination in by_destination] if refused else ctx.attr.classpath_jars
        if sorted(classpath_jars) != sorted(by_destination.keys()):
            fail("classpath_jars must name every jar once; the jars are %s" % sorted(by_destination.keys()), attr = "classpath_jars")
        packed = [by_destination[destination] for destination in classpath_jars]
        layout_by_destination = {entry["destination"]: entry for entry in layout_jars}
        layout_jars = [layout_by_destination[destination] for destination in classpath_jars]

    extra_files = {token: tuple(target[DefaultInfo].files.to_list()) for target, token in ctx.attr.extra_file_targets.items()}
    copy_result = _copies(ctx, inputs, extra_files, destinations)
    copies = copy_result.copies
    empty_dirs = copy_result.empty_dirs
    copied_files = [copy.file for copy in copies]

    extracted = _extract_archive_trees(ctx, inputs, extra_files)
    metadata_trees = metadata_trees + extracted.metadata_trees
    spans.extend(extracted.spans)

    classpath_descriptor = descriptor_info.classpath_descriptor
    spec = ctx.actions.declare_file(ctx.label.name + ".packed.json")
    spec_content = {
        "version": 1,
        "pluginDirectory": plugin_directory,
        "descriptor": classpath_descriptor.path,
        "jars": [
            {"destination": entry.destination, "source": entry.jar.path, "metadata": entry.metadata.path}
            for entry in packed
        ],
    }

    # Absent, and not empty, for a plugin without a copy: the spec of every jar-only plugin stays byte-identical.
    if copies:
        spec_files = []
        for copy in copies:
            entry = {"destination": copy.destination, "source": copy.file.path}
            if copy.tree:
                entry["tree"] = True
            if copy.mode:
                entry["mode"] = copy.mode
            spec_files.append(entry)
        spec_content["files"] = spec_files
    if metadata_trees:
        spec_content["metadataTrees"] = [
            {
                "destination": tree.destination,
                "source": tree.tree.path,
                "metadata": tree.metadata.path,
                "root": tree.root,
                "skipIfEmpty": tree.skip_if_empty,
            }
            for tree in metadata_trees
        ]
    if empty_dirs:
        spec_content["emptyDirs"] = empty_dirs
    if ctx.attr.executables:
        spec_content["executables"] = ctx.attr.executables
    ctx.actions.write(spec, json.encode(spec_content) + "\n")

    manifest = ctx.actions.declare_file(ctx.label.name + ".component.json")
    classpath = ctx.actions.declare_file(ctx.label.name + ".plugin-classpath-part")
    outputs = [manifest, classpath]
    arguments = ctx.actions.args()
    arguments.add(spec, format = "--plugin-component=%s")
    arguments.add(manifest, format = "--component-manifest=%s")
    arguments.add(classpath, format = "--plugin-classpath-part=%s")
    arguments.add(main_module, format = "--kind=%s")
    if ctx.attr.target_platform:
        arguments.add(ctx.attr.target_platform, format = "--platform=%s")
    else:
        arguments.add("--platform-neutral")
    if ctx.attr._trace_spans[BuildSettingInfo].value:
        trace = ctx.actions.declare_file(ctx.label.name + ".component.spans.json")
        spans.append(trace)
        outputs.append(trace)
        arguments.add(trace, format = "--trace-file=%s")
    collector_inputs = (
        [spec, classpath_descriptor] +
        [entry.jar for entry in packed] +
        [entry.metadata for entry in packed] +
        copied_files +
        [tree.metadata for tree in metadata_trees]
    )
    ctx.actions.run(
        mnemonic = "CollectDevPluginComponent",
        executable = ctx.executable._collector,
        inputs = depset(collector_inputs),
        outputs = outputs,
        arguments = [arguments],
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        progress_message = "Collecting plugin component metadata %{label}",
    )

    # Written at analysis, and built only when a runtime module repository asks for it.
    facts_file = runtime_facts_file(ctx, ctx.label.name, inputs.runtime_facts)
    runtime_layout = ctx.actions.declare_file(ctx.label.name + ".runtime-layout.json")
    ctx.actions.write(runtime_layout, json.encode({
        "descriptorModule": main_module,
        "directory": plugin_directory,
        "order": "plugin",
        "descriptor": classpath_descriptor.path,
        "jars": layout_jars,
    }) + "\n")

    payload = depset([entry.jar for entry in packed] + copied_files + [tree.tree for tree in metadata_trees])
    placed_files = {plugin_directory + "/" + entry.destination: entry.jar for entry in packed}
    placed_trees = {}
    explicit_executables = []
    for copy in copies:
        dest_path = plugin_directory + "/" + copy.destination
        if copy.tree and dest_path in placed_trees:
            fail("duplicate tree placement destination '%s'" % dest_path)
        (placed_trees if copy.tree else placed_files)[dest_path] = copy.file
        if copy.mode == "0755" and not copy.tree:
            explicit_executables.append(dest_path)
    for tree in metadata_trees:
        dest_path = (plugin_directory + "/" + tree.destination) if tree.destination else plugin_directory
        if dest_path in placed_trees:
            fail("duplicate tree placement destination '%s'" % dest_path)
        placed_trees[dest_path] = tree.tree
    executables = executable_destinations(ctx.attr.executables, "%s: executables" % ctx.label, plugin_directory, placed_files)
    if explicit_executables:
        executables = sorted({path: True for path in executables + explicit_executables}.keys())
    placement = DistPlacementInfo(files = placed_files, trees = placed_trees, executables = executables)
    return [
        DefaultInfo(files = depset([manifest, classpath]), runfiles = ctx.runfiles(transitive_files = payload)),
        DistRuntimeLayoutInfo(part = runtime_layout, facts = facts_file, descriptor = classpath_descriptor, descriptor_module = main_module),
        # The raw content, published beside the packed component: `dist_plugin_content` unions it per product for
        # the reference that lays the plugin out without packing it.
        inputs.content,
        IntellijDevComponentInfo(
            name = main_module,
            payload = payload,
            manifest = manifest,
            plugin_classpath_part = classpath,
            plugin_classpath_prefix = None,
        ),
        # The facts of the published zip of the plugin, as its leaf states them.
        descriptor_info.publish_stamps,
        placement,
        OutputGroupInfo(
            dist_plugin_outputs = depset([manifest, classpath], transitive = [payload]),
            dist_plugin_classpath = depset([classpath]),
            file_metadata = depset([entry.metadata for entry in packed]),
            trace_spans = depset(spans),
        ),
    ]

_dev_plugin = rule(
    doc = """One simple plugin, packed and collected as a platform-neutral component.

The consumer reaches it in the configuration of its product. The incoming `dist_stamp_class_transition` keeps only
the stamp class that `stamp_class_modes` states, so one component serves every product of one mode.""",
    cfg = dist_stamp_class_transition,
    implementation = _dev_plugin_impl,
    attrs = {
        "inputs": attr.label(mandatory = True, providers = [DevPluginInputsInfo]),
        "descriptor": attr.label(
            doc = "The plugin's `dist_plugin_descriptor` target, stamped for the product this component is built for.",
            mandatory = True,
            providers = [DistPluginDescriptorInfo],
        ),
        "main_module": attr.string(mandatory = True, doc = "The main JPS module. It names the component."),
        "plugin_directory": attr.string(mandatory = True, doc = "`plugins/<directory>`, the plugin's directory in the distribution."),
        "jars": attr.string_list_dict(
            doc = """The jars, keyed by destination relative to the plugin directory and valued by source tokens in merge order.

A token is a JPS module name, or a label token, which holds `//`, of a library container or a jar file. The jar of the
main module receives the patched descriptor. A destination can name a subdirectory of `lib/`, such as
`lib/rt/debugger-agent.jar`. The packer checks a `Boot-Class-Path` of a module manifest against the file name of the
destination.""",
            mandatory = True,
        ),
        "module_jar_paths": attr.string_dict(
            doc = "The destination of a reused content module jar that is not `lib/modules/<module>.jar`, keyed by module name.",
        ),
        "classpath_jars": attr.string_list(
            doc = """The classpath order of every jar, by destination. Empty takes the default order: the `jars` keys, then the
reused content module jars in `content_module_jars` order. The layout part states its jars in the same order.""",
        ),
        "files": attr.string_dict(
            doc = """The plain copies, keyed by destination relative to the plugin directory and valued by the label token of
the source. A destination `file_prefixes` names copies every file of the label below the prefix. A destination
`tree_files` names copies every file of the one directory artifact the label produces. Any other destination copies the
one file the label produces. A copied file is not on the plugin classpath.""",
        ),
        "file_prefixes": attr.string_dict(
            doc = """The repository-relative prefix of each directory copy in `files`, keyed by destination. A file of the label
at `<prefix>/<entry>` lands at `<destination>/<entry>`.""",
        ),
        "executables": attr.string_list(
            doc = """The files the plugin ships with the executable bit, as `java.nio` globs relative to the plugin directory.
The collector marks each regular file that a pattern matches, in every copy kind, and fails for a pattern that matches
no file. The placement marks the placed files that a pattern matches.""",
        ),
        "tree_files": attr.string_list(
            doc = """The destinations of `files` whose label produces one directory artifact. The collector walks the directory
when it runs. Each directory and regular file lands at `<destination>/<relative path>`, a file with the mode 0644 and a
directory with 0755. A link is refused.""",
        ),
        "target_platform": attr.string(
            doc = "Target host platform token (e.g. `linux_x64`), or empty for a platform-neutral component.",
        ),
        "native_tree_paths": attr.string_dict(
            doc = "Destination relative to the plugin directory for the native tree of a reused `content_module_jar`, keyed by module name.",
        ),
        "jar_patches": attr.string_dict(doc = "Jars with extra patches packed by `_dev_plugin_descriptor_jars`."),
        "jar_files": attr.string_dict(doc = "Jars with extra file entries packed by `_dev_plugin_descriptor_jars`."),
        "file_modes": attr.string_dict(doc = "Explicit file modes (`0644` or `0755`) keyed by destination in `files`."),
        "source_trees": attr.string_list(doc = "JSON-encoded `{destination, target, prefix, optional, mode}` source tree specs."),
        "archive_trees": attr.string_list(doc = "JSON-encoded `{destination, items}` archive-tree extraction specs."),
        "extra_file_targets": attr.label_keyed_string_dict(
            allow_files = True,
            doc = "Per-platform or conditional targets named by `files`, `source_trees`, and `archive_trees`.",
        ),
        "_archive_tree": attr.label(default = "//platform/build-scripts/bazel-rules:archive_tree", executable = True, cfg = "exec"),
        "_collector": attr.label(default = "//platform/build-scripts/bazel-rules:dist_collector", executable = True, cfg = "exec"),
        "_trace_spans": attr.label(default = "//platform/build-scripts/bazel-rules:trace_spans", providers = [BuildSettingInfo]),
        "descriptor_jars": attr.label(
            doc = "The `_dev_plugin_descriptor_jars` target, which packs the jars that hold the descriptor.",
            mandatory = True,
            providers = [DevPluginDescriptorJarsInfo],
        ),
    } | DIST_STAMP_CLASS_ATTRS | DIST_STAMP_CLASS_FLAG_ATTR,
)

def dev_plugin(
        name,
        main_module,
        descriptor,
        plugin_directory,
        modules = {},
        test_module_jars = {},
        libraries = [],
        content_module_jars = [],
        jars = {},
        jar_patches = {},
        jar_files = {},
        jar_keep_manifest = [],
        jar_resource_targets = [],
        module_jar_paths = {},
        native_tree_paths = {},
        classpath_jars = [],
        files = {},
        file_prefixes = {},
        file_modes = {},
        source_trees = [],
        archive_trees = [],
        extra_file_targets = {},
        executables = [],
        tree_files = [],
        target_platform = "",
        embed_content_modules = True,
        tags = [],
        visibility = ["//visibility:public"],
        **kwargs):
    """Declares one plugin component, its compiled inputs and its descriptor jars, all `manual`."""
    inputs = name + "_inputs"
    inputs_attrs = {"testonly": kwargs["testonly"]} if "testonly" in kwargs else {}
    file_target_map = {label: label for label in files.values()} if type(files) == "dict" else {}
    _dev_plugin_inputs(
        name = inputs,
        jars = jars,
        jar_patches = jar_patches,
        jar_files = jar_files,
        jar_keep_manifest = jar_keep_manifest,
        main_module = main_module,
        output_stem = name,
        modules = modules,
        test_module_jars = test_module_jars,
        libraries = {library: library for library in libraries},
        content_module_jars = content_module_jars,
        file_targets = file_target_map,
        tags = ["manual"],
        visibility = ["//visibility:private"],
        **inputs_attrs
    )
    descriptor_jars = name + "_descriptor_jars"
    _dev_plugin_descriptor_jars(
        name = descriptor_jars,
        inputs = ":" + inputs,
        descriptor = descriptor,
        jars = jars,
        jar_patches = jar_patches,
        jar_files = jar_files,
        jar_keep_manifest = jar_keep_manifest,
        jar_resource_targets = {label: label for label in jar_resource_targets},
        main_module = main_module,
        output_stem = name,
        embed_content_modules = embed_content_modules,
        stamp_class_modes = kwargs.get("stamp_class_modes", []),
        tags = ["manual"],
        visibility = ["//visibility:private"],
        **inputs_attrs
    )
    _dev_plugin(
        name = name,
        visibility = visibility,
        inputs = ":" + inputs,
        descriptor_jars = ":" + descriptor_jars,
        descriptor = descriptor,
        main_module = main_module,
        plugin_directory = plugin_directory,
        jars = jars,
        jar_patches = jar_patches,
        jar_files = jar_files,
        module_jar_paths = module_jar_paths,
        native_tree_paths = native_tree_paths,
        classpath_jars = classpath_jars,
        files = files,
        file_prefixes = file_prefixes,
        file_modes = file_modes,
        source_trees = source_trees,
        archive_trees = archive_trees,
        extra_file_targets = extra_file_targets,
        executables = executables,
        tree_files = tree_files,
        target_platform = target_platform,
        tags = tags + ["manual"],
        **kwargs
    )

def dev_plugin_platforms(
        name,
        platforms,
        main_module,
        descriptor,
        plugin_directory,
        modules = {},
        test_module_jars = {},
        libraries = [],
        content_module_jars = [],
        jars = {},
        jar_patches = {},
        jar_files = {},
        jar_keep_manifest = [],
        jar_resource_targets = [],
        module_jar_paths = {},
        native_tree_paths = {},
        classpath_jars = [],
        files = {},
        file_prefixes = {},
        file_modes = {},
        source_trees = [],
        archive_trees = [],
        extra_file_targets = {},
        executables = [],
        tree_files = [],
        platform_files = {},
        platform_file_prefixes = {},
        platform_file_modes = {},
        platform_source_trees = {},
        platform_archive_trees = {},
        platform_extra_file_targets = {},
        platform_executables = {},
        platform_tree_files = {},
        platform_native_tree_paths = {},
        embed_content_modules = True,
        tags = [],
        visibility = ["//visibility:public"],
        **kwargs):
    """Declares per-platform plugin components (`<name>_<platform>_component`) sharing one neutral `_dev_plugin_inputs`."""
    inputs = name + "_inputs"
    inputs_attrs = {"testonly": kwargs["testonly"]} if "testonly" in kwargs else {}
    file_target_map = {label: label for label in files.values()} if type(files) == "dict" else {}
    _dev_plugin_inputs(
        name = inputs,
        jars = jars,
        jar_patches = jar_patches,
        jar_files = jar_files,
        jar_keep_manifest = jar_keep_manifest,
        main_module = main_module,
        output_stem = name,
        modules = modules,
        test_module_jars = test_module_jars,
        libraries = {library: library for library in libraries},
        content_module_jars = content_module_jars,
        file_targets = file_target_map,
        tags = ["manual"],
        visibility = ["//visibility:private"],
        **inputs_attrs
    )
    shared_descriptor_jars = None
    if "{platform}" not in descriptor:
        shared_descriptor_jars = name + "_descriptor_jars"
        _dev_plugin_descriptor_jars(
            name = shared_descriptor_jars,
            inputs = ":" + inputs,
            descriptor = descriptor,
            jars = jars,
            jar_patches = jar_patches,
            jar_files = jar_files,
            jar_keep_manifest = jar_keep_manifest,
            jar_resource_targets = {label: label for label in jar_resource_targets},
            main_module = main_module,
            output_stem = name,
            embed_content_modules = embed_content_modules,
            stamp_class_modes = kwargs.get("stamp_class_modes", []),
            tags = ["manual"],
            visibility = ["//visibility:private"],
            **inputs_attrs
        )
    for platform in platforms:
        plat_descriptor = descriptor.replace("{platform}", platform)
        if shared_descriptor_jars != None:
            desc_jars = shared_descriptor_jars
        else:
            desc_jars = "%s_%s_descriptor_jars" % (name, platform)
            _dev_plugin_descriptor_jars(
                name = desc_jars,
                inputs = ":" + inputs,
                descriptor = plat_descriptor,
                jars = jars,
                jar_patches = jar_patches,
                jar_files = jar_files,
                jar_keep_manifest = jar_keep_manifest,
                jar_resource_targets = {label: label for label in jar_resource_targets},
                main_module = main_module,
                output_stem = "%s_%s" % (name, platform),
                embed_content_modules = embed_content_modules,
                stamp_class_modes = kwargs.get("stamp_class_modes", []),
                tags = ["manual"],
                visibility = ["//visibility:private"],
                **inputs_attrs
            )
        p_files = platform_files.get(platform, files)
        p_file_prefixes = platform_file_prefixes.get(platform, file_prefixes)
        p_file_modes = platform_file_modes.get(platform, file_modes)
        p_source_trees = platform_source_trees.get(platform, source_trees)
        p_archive_trees = platform_archive_trees.get(platform, archive_trees)
        p_extra_file_targets = platform_extra_file_targets.get(platform, extra_file_targets)
        p_executables = platform_executables.get(platform, executables)
        p_tree_files = platform_tree_files.get(platform, tree_files)
        p_native_tree_paths = platform_native_tree_paths.get(platform, native_tree_paths)
        _dev_plugin(
            name = "%s_%s_component" % (name, platform),
            visibility = visibility,
            inputs = ":" + inputs,
            descriptor_jars = ":" + desc_jars,
            descriptor = plat_descriptor,
            main_module = main_module,
            plugin_directory = plugin_directory,
            jars = jars,
            jar_patches = jar_patches,
            jar_files = jar_files,
            module_jar_paths = module_jar_paths,
            native_tree_paths = p_native_tree_paths,
            classpath_jars = classpath_jars,
            files = p_files,
            file_prefixes = p_file_prefixes,
            file_modes = p_file_modes,
            source_trees = p_source_trees,
            archive_trees = p_archive_trees,
            extra_file_targets = p_extra_file_targets,
            executables = p_executables,
            tree_files = p_tree_files,
            target_platform = platform,
            tags = tags + ["manual"],
            **kwargs
        )
