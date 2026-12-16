"""Packs an `ij_plugin` target with the dist tools, as one plugin component for each mode.

`ij_plugin` and `ij_plugin_module` stay the declaration of the plugin. This file reads them through two aspects, so
their files stay as they are and the plugin needs no `dist_plugin` call.

`ij_plugin_component_aspect` applies to an `ij_plugin` target, and through `descriptor_module` and `content_modules`
to each module of the plugin. On a module it packs one content module jar, the same action for every plugin and every
product that reaches the module. On the plugin it declares the descriptor, the main jar, the jar of each `packed_deps`
library of the descriptor module, and one collector action for each mode. Its required aspect
`ij_plugin_mode_reach_aspect` walks the production runtime closure of each module and finds the modes that refuse it.

The analysis does not read a descriptor. So the descriptor writer decides `<content>`, the `loading` of each content
module and the `package` merge when it runs, and it writes them to `layout.json`. The packer reads that file to merge the
main jar, and the collector reads it to place each content module jar.

The aspect returns `IjPluginComponentInfo`, not the providers of a `dev_plugin` target. An aspect gives one value for
each configured target, and the component differs for each mode. So a consumer takes the component of its mode with
`ij_plugin_component`, and reaches the target through `IJ_PLUGIN_COMPONENTS_ATTR`, with no stamp class.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", _ResourceGroupInfo = "ResourceGroupInfo")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load(":content_module_jar.bzl", "declare_spans", "merge_order_jars", "module_output_jar", "pack_jar")
load(":dist_plugin_descriptor.bzl", "DistPublishStampsInfo", "dist_neutral_product_transition")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":ij_plugin_library_jars.bzl", _library_jars = "library_jars", _remove_version_from_jar = "remove_version")
load(":ij_plugin_module.bzl", "PluginModuleInfo")
load(":native_files_signing.bzl", "library_overlay_aspect", "library_overlays")

# The modules whose presence in the production runtime closure of a module makes the module incompatible with a mode.
# They are `ProductModeLoadingRules.getIncompatibleRootModules`, for the modes of `DIST_STATED_PRODUCT_MODES` of the
# plan generator. So the refusals are the `mode_refused_content_modules` that the generator writes on `dist_plugin`.
_INCOMPATIBLE_ROOT_MODULES = {
    "frontend": [
        "intellij.platform.backend",
        "intellij.platform.backend.baseline",
        "intellij.platform.jps.build",
        "intellij.platform.jps.build.dependencyGraph",
    ],
}

# The attributes of the production runtime closure of a module, the edges of
# `JpsJavaExtensionService.dependencies(module).productionOnly().runtimeOnly()`. jps-to-bazel writes a COMPILE
# dependency to `deps`, or to `runtime_deps` for a module without sources, a RUNTIME dependency to `runtime_deps`, and an
# exported one to `exports` too. A PROVIDED module dependency goes through a `jvm_provided_library` wrapper, and the walk
# stops there. `module` leads from an `ij_plugin_module` target to its `jvm_library`, and the two attributes of
# `ij_plugin` lead to the modules of the plugin.
_MODE_REACH_ATTRS = ["descriptor_module", "content_modules", "module", "deps", "runtime_deps", "exports"]

IjPluginModeReachInfo = provider(
    doc = "The modes whose incompatible root modules the production runtime closure of one target reaches.",
    fields = {"modes": "tuple of string: the mode names of `_INCOMPATIBLE_ROOT_MODULES`, sorted."},
)

_NO_MODES = IjPluginModeReachInfo(modes = ())

def _targets(value):
    """The `Target`s of an attribute value. A value of another type, such as a string `module`, gives none."""
    if type(value) == "Target":
        return [value]
    if type(value) == "list":
        return [item for item in value if type(item) == "Target"]
    return []

def _is_provided_wrapper(ctx):
    """Whether the target is the `jvm_provided_library` wrapper of a PROVIDED dependency.

    The macro names no public rule, so the kind is the private `_rule` of `provided-library.bzl`. Its `_empty_jar`
    attribute tells it from another private rule.
    """
    return ctx.rule.kind == "_rule" and hasattr(ctx.rule.attr, "_empty_jar")

RuntimeModuleFactsInfo = provider(
    doc = """The runtime module facts of one module or library target, read from its configured rule.

The runtime module repository of a distribution takes the facts of its modules from this provider, see
`runtime-layout`. A module states its dependencies, a library its jars.""",
    fields = {
        "module": "The module name, from `KtJvmInfo.module_name`. Empty for a library.",
        "label": "The label of the target, as `str(Label)` gives it.",
        "content_module": "Whether a resource root of the module holds `<module>.xml`, the descriptor of a content module.",
        "test_only": "Whether the module target is `testonly`.",
        "dependencies": """tuple of dict: the dependencies of a module in the order `deps`, `runtime_deps`, `exports`,
        each once. `{"module": <name>}` with `"contentModule": True` for a content module, or `{"library": <label>}`.
        A PROVIDED dependency is absent, as the run time does not load it.""",
        "jars": "tuple of string: the file names of the runtime jars of a library.",
    },
)

# The attributes of a module whose order is the order of its dependencies.
_FACTS_DEPENDENCY_ATTRS = ["deps", "runtime_deps", "exports"]

def _has_root_file(files, strip_prefix, name):
    """Whether one of `files` lies at `name` under the directory `strip_prefix`."""
    if strip_prefix == None:
        return False
    for file in files:
        if file.basename == name and file.path == strip_prefix.path + "/" + name:
            return True
    return False

def _is_content_module(ctx, module_name):
    """Whether a resource root of the module holds `<module_name>.xml`.

    The roots are the `resources` under `strip_prefix` and each `resource_jars` group under its own `strip_prefix`, as
    the JPS backend of `jvm_library` states them.
    """
    name = module_name + ".xml"
    if _has_root_file(getattr(ctx.rule.files, "resources", []), getattr(ctx.rule.file, "strip_prefix", None), name):
        return True
    for group in _targets(getattr(ctx.rule.attr, "resource_jars", None)):
        if _ResourceGroupInfo in group and _has_root_file(group[_ResourceGroupInfo].files, group[_ResourceGroupInfo].strip_prefix, name):
            return True
    return False

def _module_facts(target, ctx, module_name):
    dependencies = []
    seen = {}
    for attribute in _FACTS_DEPENDENCY_ATTRS:
        for dependency in _targets(getattr(ctx.rule.attr, attribute, None)):
            if RuntimeModuleFactsInfo not in dependency:
                continue
            facts = dependency[RuntimeModuleFactsInfo]
            if facts.module:
                key = "m:" + facts.module
                entry = {"module": facts.module, "contentModule": True} if facts.content_module else {"module": facts.module}
            else:
                key = "l:" + facts.label
                entry = {"library": facts.label}
            if key not in seen:
                seen[key] = True
                dependencies.append(entry)
    return RuntimeModuleFactsInfo(
        module = module_name,
        label = str(target.label),
        content_module = _is_content_module(ctx, module_name),
        test_only = bool(getattr(ctx.rule.attr, "testonly", False)),
        dependencies = tuple(dependencies),
        jars = (),
    )

def _runtime_module_facts(target, ctx, module_name):
    """The `RuntimeModuleFactsInfo` of a target, or None for a target that is neither a module nor a library."""
    if module_name:
        return _module_facts(target, ctx, module_name)
    if ctx.rule.kind == "ij_plugin_module":
        module = getattr(ctx.rule.attr, "module", None)
        return module[RuntimeModuleFactsInfo] if type(module) == "Target" and RuntimeModuleFactsInfo in module else None
    if JavaInfo not in target:
        return None
    return RuntimeModuleFactsInfo(
        module = "",
        label = str(target.label),
        content_module = False,
        test_only = False,
        dependencies = (),
        jars = tuple([jar.basename for jar in target[JavaInfo].transitive_runtime_jars.to_list()]),
    )

def _mode_reach_aspect_impl(target, ctx):
    if _is_provided_wrapper(ctx):
        return [_NO_MODES]
    reached = {}
    module_name = getattr(target[_KtJvmInfo], "module_name", "") if _KtJvmInfo in target else ""
    for mode, roots in _INCOMPATIBLE_ROOT_MODULES.items():
        if module_name and module_name in roots:
            reached[mode] = True
    for attribute in _MODE_REACH_ATTRS:
        for dependency in _targets(getattr(ctx.rule.attr, attribute, None)):
            if IjPluginModeReachInfo in dependency:
                for mode in dependency[IjPluginModeReachInfo].modes:
                    reached[mode] = True
    facts = _runtime_module_facts(target, ctx, module_name)
    result = [_NO_MODES if not reached else IjPluginModeReachInfo(modes = tuple(sorted(reached)))]
    return result + [facts] if facts else result

ij_plugin_mode_reach_aspect = aspect(
    doc = """Finds the modes that refuse a module, as `JpsProductModeMatcher` does on the JPS model.

A module is incompatible with a mode when its production runtime closure reaches a root module of that mode. The plan
generator refuses an optional content module of a plugin by this rule, and the run time excludes it.

The same walk gives the `RuntimeModuleFactsInfo` of each module and library that it reaches.""",
    implementation = _mode_reach_aspect_impl,
    attr_aspects = _MODE_REACH_ATTRS,
    provides = [IjPluginModeReachInfo],
)

_IjPluginModuleInfo = provider(
    doc = "One module of an `ij_plugin` target, its packed jar, and what the plugin needs to know of it.",
    fields = {
        "name": "The module name: the `<module>` name of a content module, or the JPS name of the descriptor module.",
        "jar": "The module output `File`. It holds the resources of the module, so the descriptor writer reads it.",
        "libraries": "tuple of struct(label, jars): each `packed_deps` target with its jars, in the order of the attribute.",
        "library_rules": "dict from the path of a library jar to the tuple of its `rename=` and `skip=` packer lines.",
        "library_overlays": """struct(files, checks) of `library_overlays`: the overlay of the signed native entries of
        each library jar, and the stamps of their checks. Empty without signing.""",
        "data": "tuple of struct(file, relative_path, mode): the `non_classpath_data` of the module.",
        "modes": "tuple of string: the modes that refuse the module, see `ij_plugin_mode_reach_aspect`.",
        "content_jar": """struct(jar, metadata, spans): the content module jar, with the module output first and the
        `packed_deps` jars after it. Declared for every module, and no action runs for the jar of a descriptor module.""",
    },
)

IjPluginComponentInfo = provider(
    doc = """The plugin component of one `ij_plugin` target, for every mode.

`ij_plugin_component` takes the component of one mode. Its fields are the fields of the providers of a `dev_plugin`
target, so a consumer reads both kinds of component the same way.""",
    fields = {
        "main_module": "The JPS name of the descriptor module. It names the component.",
        "mode_refusals": "dict from a mode to the content modules it refuses, in `content_modules` order. A mode that refuses none is absent.",
        "components": "dict from a mode to the component of that mode. The key `\"\"` is the component of every other mode.",
        "content": "struct(module_jars, library_jars), the fields of `DistContentInfo`: every raw module jar and library of the plugin.",
        "publish_stamps": "The `DistPublishStampsInfo` of the plugin, the same for every mode.",
    },
)

def _rule_part(value, label):
    """A part of a packer rule line. The packer cuts the line at each `=`, so a part holds none."""
    if "=" in value:
        fail("%s: the packer cannot state the entry path '%s' of `packed_deps_entry_renaming`, because it holds '='" % (label, value))
    return value

def _library_rules(label, module_name, renamings):
    """The `rename=` and `skip=` lines of each library jar, keyed by the path of the jar.

    One rule of `packed_deps_entry_renaming` has one id on every jar of its group. So the packer fails only when no jar
    of the group has the entry, as `LibraryEntryRenaming.checkAllRulesApplied` does.
    """
    rules = {}
    for group_index, renaming in enumerate(renamings):
        lines = []
        for entry_index, source in enumerate(renaming.renamed):
            rule_id = "%s.%d.%d" % (module_name, group_index, entry_index)
            lines.append("rename=%s=%s=%s" % (rule_id, _rule_part(source, label), _rule_part(renaming.renamed[source], label)))
        for entry_index, source in enumerate(renaming.skipped):
            rule_id = "%s.%d.s%d" % (module_name, group_index, entry_index)
            lines.append("skip=%s=%s" % (rule_id, _rule_part(source, label)))
        for jar in renaming.jars:
            rules[jar.path] = rules.get(jar.path, ()) + tuple(lines)
    return rules

def _plugin_module_facts(target, ctx):
    """`struct(name, jar, libraries, data, renamings)` of a module target, or None for a target that is no module."""
    if PluginModuleInfo in target:
        info = target[PluginModuleInfo]
        libraries = []
        packed = []
        for dependency in getattr(ctx.rule.attr, "packed_deps", []):
            jars = _library_jars(dependency)
            libraries.append(struct(label = str(dependency.label), jars = tuple(jars)))
            packed.extend(jars)
        if [jar.path for jar in info.all_output_jars[1:]] != [jar.path for jar in packed]:
            fail("%s: the jars of PluginModuleInfo are not the module output and the jars of `packed_deps`" % target.label)
        return struct(
            name = info.module_name,
            jar = info.all_output_jars[0],
            libraries = tuple(libraries),
            data = tuple(info.non_classpath_data),
            renamings = info.packed_jar_entry_renamings,
        )
    if _KtJvmInfo in target and getattr(target[_KtJvmInfo], "module_name", ""):
        jar = module_output_jar(target)
        if jar == None:
            fail("%s has a module name ('%s') but produced no output jar" % (target.label, target[_KtJvmInfo].module_name))
        return struct(name = target[_KtJvmInfo].module_name, jar = jar, libraries = (), data = (), renamings = [])
    return None

def _module_info(target, ctx):
    facts = _plugin_module_facts(target, ctx)
    if facts == None:
        return []
    library_rules = _library_rules(target.label, facts.name, facts.renamings)
    library_jars = merge_order_jars(facts.libraries)

    # The required `library_overlay_aspect` on the module target collects the overlays of its `packed_deps`.
    overlays = library_overlays(target.label, [target], library_jars)
    stem = ctx.label.name + ".ij_plugin_module/"
    content_jar = struct(
        jar = ctx.actions.declare_file(stem + facts.name + ".jar"),
        metadata = ctx.actions.declare_file(stem + facts.name + ".metadata.json"),
        spans = declare_spans(ctx, stem + facts.name),
    )
    pack_jar(
        ctx,
        output = content_jar.jar,
        spans = content_jar.spans,
        metadata = content_jar.metadata,
        module_jars = [facts.jar],
        library_jars = library_jars,
        merged_module_names = [facts.name],
        mnemonic = "PackContentModuleJar",
        progress_message = "Packing the content module jar of %{label}",
        extra_flags = ["merge-entities=true"],
        library_rules = library_rules,
        library_overlays = overlays.files,
    )
    return [_IjPluginModuleInfo(
        name = facts.name,
        jar = facts.jar,
        libraries = facts.libraries,
        library_rules = library_rules,
        library_overlays = overlays,
        data = facts.data,
        modes = target[IjPluginModeReachInfo].modes,
        content_jar = content_jar,
    )]

def _plugin_directory(directory_name, descriptor_module):
    """`plugins/<directory>`: `_computeDirectoryName` of `ij_plugin.bzl`, which `dist_plugin_directory` also gives."""
    if directory_name == "$auto":
        return "plugins/" + descriptor_module.removeprefix("intellij.").removesuffix(".plugin").replace(".", "-")
    if not directory_name or "/" in directory_name or "\\" in directory_name or directory_name in [".", ".."]:
        fail("`directory_name` must be `$auto` or a valid directory name, but it is '%s'" % directory_name)
    return "plugins/" + directory_name

def main_jar_destination(descriptor_module):
    """`lib/foo-bar.jar` for `intellij.foo.bar`: `main_jar_destination` of the `pluginlayout` crate."""
    return "lib/" + descriptor_module.removeprefix("intellij.").replace(".", "-") + ".jar"

def _publish_stamps(ctx):
    """The facts of the published zip of the plugin: no version suffix, and `EXACT` for `until_build = "$since_build"`.

    A bundled descriptor states no version and no range, so the bridge reads neither `since_build` nor `until_build` for
    it. `$since_build` is `exact_version` of a `dist_plugin`, and the publish step gives every other plugin its default
    range.
    """
    exact = ctx.rule.attr.until_build == "$since_build"
    return DistPublishStampsInfo(version_suffix = "", compatible_build_range = "EXACT" if exact else "")

def _write_descriptor(ctx, stem, descriptor_module, content_modules):
    """Declares `DistPluginDescriptor`: the descriptor, the classpath descriptor and the layout of the plugin."""
    descriptor = ctx.actions.declare_file(stem + "/descriptor/plugin.xml")
    classpath_descriptor = ctx.actions.declare_file(stem + "/descriptor/plugin.classpath.xml")
    layout = ctx.actions.declare_file(stem + "/layout.json")

    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("--flagfile=%s", use_always = True)
    args.add("--bound-modules")
    args.add(descriptor, format = "--out=%s")
    args.add(classpath_descriptor, format = "--reserialized-output=%s")
    args.add(layout, format = "--layout=%s")
    args.add(descriptor_module.jar, format = "--descriptor-module=" + descriptor_module.name + "=%s")
    for module in content_modules:
        args.add(module.jar, format = "--content-module=" + module.name + "=%s")
    for module in content_modules:
        if module.libraries:
            args.add(module.name, format = "--content-module-with-packed-deps=%s")
    inputs = [descriptor_module.jar] + [module.jar for module in content_modules]
    ctx.actions.run(
        # The mnemonic of every plugin descriptor, so a strategy or an execution-info override reaches all of them.
        mnemonic = "DistPluginDescriptor",
        inputs = depset(inputs),
        outputs = [descriptor, classpath_descriptor, layout],
        executable = ctx.executable._writer,
        tools = dist_tool_inputs(ctx.attr._writer),
        arguments = [args],
        progress_message = "Writing the plugin descriptor of %{label}",
    )
    return struct(descriptor = descriptor, classpath_descriptor = classpath_descriptor, layout = layout)

def _pack_plugin_jar(ctx, stem, destination, members, **kwargs):
    """Packs one jar of the plugin at `<stem>/<destination>`, its metadata at `<stem>.metadata/<destination>.json`.

    `members` are the members of the jar in the runtime layout part.
    """
    jar = struct(
        destination = destination,
        members = members,
        jar = ctx.actions.declare_file(stem + "/" + destination),
        metadata = ctx.actions.declare_file(stem + ".metadata/" + destination + ".json"),
        spans = declare_spans(ctx, stem + "/" + destination[:-len(".jar")]),
    )
    pack_jar(
        ctx,
        output = jar.jar,
        spans = jar.spans,
        metadata = jar.metadata,
        mnemonic = "PackDevPluginJar",
        progress_message = "Packing %s of %%{label}" % destination,
        extra_flags = ["merge-entities=true"],
        **kwargs
    )
    return jar

def _plugin_jars(ctx, stem, descriptor_module, content_modules, written):
    """The main jar and the jar of each `packed_deps` jar of the descriptor module, in classpath order."""

    # A content module with one jar can merge into the main jar. The layout names the ones that do, and the unused
    # inputs list drops the others from the key of the action.
    candidates = [struct(module = module.name, jar = module.jar) for module in content_modules if not module.libraries]
    main = _pack_plugin_jar(
        ctx,
        stem,
        main_jar_destination(descriptor_module.name),
        members = [{"module": descriptor_module.name}],
        module_jars = [descriptor_module.jar],
        library_jars = [],
        merged_module_names = [descriptor_module.name],
        descriptor = written.descriptor,
        descriptor_module = descriptor_module.name,
        main_jar_merge = struct(
            layout = written.layout,
            candidates = candidates,
            unused_inputs_list = ctx.actions.declare_file(stem + ".metadata/main-jar.unused-inputs.txt"),
        ),
    )
    jars = [main]
    owners = {main.destination: "the main jar"}
    for library in descriptor_module.libraries:
        for file in library.jars:
            destination = "lib/" + _remove_version_from_jar(file.basename)
            if destination in owners:
                fail("%s: the jar %s of %s goes to %s, which is %s" % (ctx.label, file.basename, library.label, destination, owners[destination]))
            owners[destination] = "a jar of " + library.label
            jars.append(_pack_plugin_jar(
                ctx,
                stem,
                destination,
                members = [{"library": library.label, "jars": [file.path]}],
                module_jars = [],
                library_jars = [file],
                merged_module_names = [],
                library_rules = descriptor_module.library_rules,
                library_overlays = {file.path: descriptor_module.library_overlays.files[file.path]} if file.path in descriptor_module.library_overlays.files else {},
            ))
    return jars

# The modes of a copied file that the collector takes. `ij_plugin_module` writes a mode as four octal digits.
_COPY_MODES = ["0644", "0755"]

def _copies(ctx, descriptor_module, content_modules):
    """The `non_classpath_data` of every module as collector `files` entries, sorted by destination.

    The data of a content module goes below `modules/<module>`, as `ij_plugin` places it.
    """
    copies = {}
    for module, prefix in [(descriptor_module, "")] + [(module, "modules/" + module.name + "/") for module in content_modules]:
        for data in module.data:
            if data.relative_path == ".":
                fail("%s: a `non_classpath_data` entry of %s maps onto its directory itself" % (ctx.label, module.name))
            if data.mode not in _COPY_MODES:
                fail("%s: a `non_classpath_data` entry of %s states the mode %s, and a plugin file has the mode 0644 or 0755" % (ctx.label, module.name, data.mode))
            destination = prefix + data.relative_path
            if destination in copies:
                fail("%s: two `non_classpath_data` entries map to '%s'" % (ctx.label, destination))
            entry = {"destination": destination, "source": data.file.path}
            if data.file.is_directory:
                entry["tree"] = True
            if data.mode != "0644":
                entry["mode"] = data.mode
            copies[destination] = struct(file = data.file, entry = entry)
    return [copies[destination] for destination in sorted(copies)]

def _placement(plugin_directory, jars, content_jars, copies):
    files = {plugin_directory + "/" + jar.destination: jar.jar for jar in jars}
    trees = {}
    executables = []
    for copy in copies:
        destination = plugin_directory + "/" + copy.entry["destination"]
        if copy.entry.get("tree"):
            trees[destination] = copy.file
            continue
        files[destination] = copy.file
        if copy.entry.get("mode") == "0755":
            executables.append(destination)
    return struct(files = files, trees = trees, executables = sorted(executables), sources = [jar.jar for jar in content_jars])

def _content_jar_members(module):
    return [{"module": module.name}] + [{"library": library.label, "jars": [jar.path for jar in library.jars]} for library in module.libraries]

def _collect(ctx, stem, mode, main_module, plugin_directory, written, jars, content_modules, refused, copies, signature_checks):
    """Declares `CollectDevPluginComponent` of one mode, and returns the component of that mode.

    The spec names every content module jar. The collector places each one where the layout puts it, and it drops the
    jar of a module in `refused` when the layout states it optional or on-demand.
    """
    name = stem + "." + (mode or "default")
    spec = ctx.actions.declare_file(name + ".packed.json")
    content_jars = [module.content_jar for module in content_modules]
    spec_content = {
        "version": 1,
        "pluginDirectory": plugin_directory,
        "descriptor": written.classpath_descriptor.path,
        "jars": [
            {"destination": jar.destination, "source": jar.jar.path, "metadata": jar.metadata.path, "members": jar.members}
            for jar in jars
        ] + [
            {"module": module.name, "source": module.content_jar.jar.path, "metadata": module.content_jar.metadata.path, "members": _content_jar_members(module)}
            for module in content_modules
        ],
    }

    # The collector refuses a layout that no jar of the spec reads, so a plugin without content modules names none.
    if content_modules:
        spec_content["layout"] = written.layout.path
    if refused:
        spec_content["refusedModules"] = refused

    # Absent, and not empty, for a plugin without a copy, as `dev_plugin` writes it.
    if copies:
        spec_content["files"] = [copy.entry for copy in copies]
    ctx.actions.write(spec, json.encode(spec_content) + "\n")

    manifest = ctx.actions.declare_file(name + ".component.json")
    classpath = ctx.actions.declare_file(name + ".plugin-classpath-part")
    runtime_layout = ctx.actions.declare_file(name + ".runtime-layout.json")
    outputs = [manifest, classpath, runtime_layout]
    spans = []
    arguments = ctx.actions.args()
    arguments.add(spec, format = "--plugin-component=%s")
    arguments.add(manifest, format = "--component-manifest=%s")
    arguments.add(classpath, format = "--plugin-classpath-part=%s")
    arguments.add(runtime_layout, format = "--runtime-layout-part=%s")
    arguments.add(main_module, format = "--kind=%s")
    arguments.add("--platform-neutral")
    if ctx.attr._trace_spans[BuildSettingInfo].value:
        trace = ctx.actions.declare_file(name + ".component.spans.json")
        spans.append(trace)
        outputs.append(trace)
        arguments.add(trace, format = "--trace-file=%s")
    all_jars = list(jars) + content_jars
    copied_files = [copy.file for copy in copies]
    ctx.actions.run(
        mnemonic = "CollectDevPluginComponent",
        executable = ctx.executable._collector,
        tools = dist_tool_inputs(ctx.attr._collector),
        inputs = depset([spec, written.classpath_descriptor, written.layout] + [jar.jar for jar in all_jars] + [jar.metadata for jar in all_jars] + copied_files),
        outputs = outputs,
        arguments = [arguments],
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        progress_message = "Collecting plugin component metadata %{label}",
    )
    payload = depset([jar.jar for jar in all_jars] + copied_files)
    return struct(
        # The fields of `DistPlacementInfo`. Only the layout knows the destination of a content module jar, so the
        # placement names the jar in `sources`, and the component manifest gives its destination.
        placement = _placement(plugin_directory, jars, content_jars, copies),
        # The fields of `IntellijDevComponentInfo`.
        name = main_module,
        manifest = manifest,
        payload = payload,
        plugin_classpath_part = classpath,
        plugin_classpath_prefix = None,
        # The fields of `DistRuntimeLayoutInfo`.
        runtime_layout = struct(part = runtime_layout, descriptor = written.classpath_descriptor, descriptor_module = main_module),
        output_groups = struct(
            dist_plugin_outputs = depset([manifest, classpath], transitive = [payload]),
            dist_plugin_classpath = depset([classpath]),
            file_metadata = depset([jar.metadata for jar in all_jars]),
            trace_spans = depset(spans + [jar.spans for jar in all_jars if jar.spans != None]),
            # The checks of the overlays of the signed native entries. An aspect gives no validation output of its own,
            # so the composition takes this group as its validation.
            native_files_signatures = signature_checks,
        ),
    )

def _module_of(target, attr):
    if _IjPluginModuleInfo not in target:
        fail("%s of `%s` is no module: it has neither `PluginModuleInfo` nor a `KtJvmInfo` with a module name" % (target.label, attr))
    return target[_IjPluginModuleInfo]

def _plugin_component(ctx):
    descriptor_module = _module_of(ctx.rule.attr.descriptor_module, "descriptor_module")
    content_modules = []
    names = {descriptor_module.name: True}
    for target in ctx.rule.attr.content_modules:
        module = _module_of(target, "content_modules")
        if module.name in names:
            fail("%s binds the module '%s' twice" % (ctx.label, module.name))
        names[module.name] = True
        content_modules.append(module)

    main_module = descriptor_module.name
    plugin_directory = _plugin_directory(ctx.rule.attr.directory_name, main_module)
    stem = ctx.label.name + ".component"
    written = _write_descriptor(ctx, stem, descriptor_module, content_modules)
    jars = _plugin_jars(ctx, stem, descriptor_module, content_modules, written)
    copies = _copies(ctx, descriptor_module, content_modules)

    # The run time excludes a refused content module, so the component of its mode places no jar of an optional one. The
    # descriptor keeps the module, and its bytes are the same for every mode.
    mode_refusals = {}
    for mode in _INCOMPATIBLE_ROOT_MODULES:
        refused = [module.name for module in content_modules if mode in module.modes]
        if refused:
            mode_refusals[mode] = refused
    modules = [descriptor_module] + content_modules
    signature_checks = depset([check for module in modules for check in module.library_overlays.checks])
    components = {}
    for mode in [""] + sorted(mode_refusals):
        components[mode] = _collect(ctx, stem, mode, main_module, plugin_directory, written, jars, content_modules, mode_refusals.get(mode, []), copies, signature_checks)

    return [IjPluginComponentInfo(
        main_module = main_module,
        mode_refusals = mode_refusals,
        components = components,
        publish_stamps = _publish_stamps(ctx),
        content = struct(
            module_jars = depset([module.jar for module in modules]),
            library_jars = depset([library for module in modules for library in module.libraries]),
        ),
    )]

def _component_aspect_impl(target, ctx):
    if ctx.rule.kind == "ij_plugin":
        return _plugin_component(ctx)
    return _module_info(target, ctx)

ij_plugin_component_aspect = aspect(
    doc = """The plugin component of an `ij_plugin` target, and the content module jar of each of its modules.

On an `ij_plugin` target it returns `IjPluginComponentInfo`. It reaches the modules of the plugin through
`descriptor_module` and `content_modules`, and on such a module it packs the content module jar.""",
    implementation = _component_aspect_impl,
    attr_aspects = ["descriptor_module", "content_modules"],
    requires = [ij_plugin_mode_reach_aspect, library_overlay_aspect],
    attrs = {
        "_collector": attr.label(default = "//platform/build-scripts/bazel-rules:dist_collector", executable = True, cfg = "exec"),
        "_packer": attr.label(default = "//platform/build-scripts/bazel-rules:content_module_packer", executable = True, cfg = "exec"),
        "_trace_spans": attr.label(default = "//platform/build-scripts/bazel-rules:trace_spans", providers = [BuildSettingInfo]),
        "_writer": attr.label(default = "//platform/build-scripts/bazel-rules:plugin_descriptor_writer", executable = True, cfg = "exec"),
    },
)

# The attribute of a consumer that takes `ij_plugin` targets. The reset to no stamp class keeps one configured target
# per plugin, whatever the product, and the consumer takes the component of its mode with `ij_plugin_component`. The
# rule needs `_allowlist_function_transition`, which `DIST_STAMP_CLASS_CONSUMER_ATTRS` states.
IJ_PLUGIN_COMPONENTS_ATTR = attr.label_list(
    doc = "The `ij_plugin` targets whose component this target takes, in the mode of `stamp_class`.",
    cfg = dist_neutral_product_transition,
    aspects = [ij_plugin_component_aspect],
)

def ij_plugin_component(target, stamp_class):
    """The component of the `ij_plugin` target `target` in the mode `stamp_class`.

    Returns:
        `struct(name, manifest, payload, plugin_classpath_part, plugin_classpath_prefix, placement, runtime_layout,
        output_groups, content, publish_stamps)`. The first five are the fields of `IntellijDevComponentInfo`,
        `placement` has the fields of `DistPlacementInfo`, `runtime_layout` has the fields of `DistRuntimeLayoutInfo`,
        `content` has the fields of `DistContentInfo`, and `publish_stamps` is a `DistPublishStampsInfo`.
    """
    if IjPluginComponentInfo not in target:
        fail("%s is no `ij_plugin` target" % target.label)
    info = target[IjPluginComponentInfo]
    component = info.components.get(stamp_class, info.components[""])
    return struct(
        name = component.name,
        manifest = component.manifest,
        payload = component.payload,
        plugin_classpath_part = component.plugin_classpath_part,
        plugin_classpath_prefix = component.plugin_classpath_prefix,
        placement = component.placement,
        runtime_layout = component.runtime_layout,
        output_groups = component.output_groups,
        content = info.content,
        publish_stamps = info.publish_stamps,
    )
