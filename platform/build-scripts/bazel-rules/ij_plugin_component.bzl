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
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load(":content_module_jar.bzl", "declare_spans", "merge_order_jars", "module_output_jar", "pack_jar")
load(":dist_plugin_descriptor.bzl", "dist_neutral_product_transition")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":ij_plugin_module.bzl", "PluginModuleInfo")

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

def _mode_reach_aspect_impl(target, ctx):
    if _is_provided_wrapper(ctx):
        return [_NO_MODES]
    reached = {}
    if _KtJvmInfo in target:
        module_name = getattr(target[_KtJvmInfo], "module_name", "")
        for mode, roots in _INCOMPATIBLE_ROOT_MODULES.items():
            if module_name and module_name in roots:
                reached[mode] = True
    for attribute in _MODE_REACH_ATTRS:
        for dependency in _targets(getattr(ctx.rule.attr, attribute, None)):
            if IjPluginModeReachInfo in dependency:
                for mode in dependency[IjPluginModeReachInfo].modes:
                    reached[mode] = True
    if not reached:
        return [_NO_MODES]
    return [IjPluginModeReachInfo(modes = tuple(sorted(reached)))]

ij_plugin_mode_reach_aspect = aspect(
    doc = """Finds the modes that refuse a module, as `JpsProductModeMatcher` does on the JPS model.

A module is incompatible with a mode when its production runtime closure reaches a root module of that mode. The plan
generator refuses an optional content module of a plugin by this rule, and the run time excludes it.""",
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
    },
)

def _dep_jars(dependency):
    """The jars of a `packed_deps` target, as `_dep_jars` of `ij_plugin_module.bzl` takes them."""
    java_info = dependency[JavaInfo]
    if hasattr(java_info, "output_jar"):
        return [java_info.output_jar]
    return java_info.transitive_runtime_jars.to_list()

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
            jars = _dep_jars(dependency)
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
        library_jars = merge_order_jars(facts.libraries),
        merged_module_names = [facts.name],
        mnemonic = "PackContentModuleJar",
        progress_message = "Packing the content module jar of %{label}",
        extra_flags = ["merge-entities=true"],
        library_rules = library_rules,
    )
    return [_IjPluginModuleInfo(
        name = facts.name,
        jar = facts.jar,
        libraries = facts.libraries,
        library_rules = library_rules,
        data = facts.data,
        modes = target[IjPluginModeReachInfo].modes,
        content_jar = content_jar,
    )]

def _remove_version(file_name):
    """`asm-tree-9.10.1.jar` gives `asm-tree.jar`: `removeVersionFromJar` of `IjPluginPackager.kt`.

    `_remove_version` of `ij_plugin_module.bzl` is the same rule. That file is private to the JVM packager.
    """
    if not file_name.endswith(".jar"):
        return file_name
    parts = file_name[:-len(".jar")].rsplit("-", 1)
    if len(parts) == 2 and all([part.isdigit() for part in parts[1].split(".")]):
        return parts[0] + ".jar"
    return file_name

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

def _compatible_build_range(ctx):
    """The `--compatible-build-range` of the plugin, as `_compatible_build_range` of `dist_plugin_descriptor.bzl` gives it.

    A bundled plugin has the range of its product, so the writer stamps the version and the range from the build number,
    as it stamps a `dist_plugin` descriptor. `until_build = "$since_build"` is `exact_version`, and so is the flag
    `ij_plugin_force_exact_build_compatibility`, as `ij_plugin` reads it. A stated value is no range of a bundled
    plugin, so the bridge refuses it.
    """
    since_build = ctx.rule.attr.since_build
    until_build = ctx.rule.attr.until_build
    if since_build != "$auto" or until_build not in ["$auto", "$since_build"]:
        fail("%s states since_build = '%s' and until_build = '%s'. A bundled plugin takes the range of its product, so the bridge takes only `$auto`, and `$since_build` for `until_build`" % (ctx.label, since_build, until_build))
    exact = until_build == "$since_build" or ctx.attr._force_exact_build_compatibility[BuildSettingInfo].value
    return "EXACT" if exact else "NEWER_WITH_SAME_BASELINE"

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

    # The standalone community repository has no ultimate modules, so a community plugin packs without them.
    if not ctx.attr._inside_ultimate[BuildSettingInfo].value:
        args.add("--skip-unbound-optional-modules")
    args.add(ctx.file._build_number_file, format = "--build-number-file=%s")
    args.add(_compatible_build_range(ctx), format = "--compatible-build-range=%s")
    inputs = [descriptor_module.jar] + [module.jar for module in content_modules] + [ctx.file._build_number_file]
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
            destination = "lib/" + _remove_version(file.basename)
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

def _collect(ctx, stem, mode, main_module, plugin_directory, written, jars, content_modules, refused, copies):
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
    components = {}
    for mode in [""] + sorted(mode_refusals):
        components[mode] = _collect(ctx, stem, mode, main_module, plugin_directory, written, jars, content_modules, mode_refusals.get(mode, []), copies)

    modules = [descriptor_module] + content_modules
    return [IjPluginComponentInfo(
        main_module = main_module,
        mode_refusals = mode_refusals,
        components = components,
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
    requires = [ij_plugin_mode_reach_aspect],
    attrs = {
        "_build_number_file": attr.label(allow_single_file = True, default = Label("@community//:build.txt")),
        "_force_exact_build_compatibility": attr.label(
            default = Label("@community//platform/build-scripts/bazel-rules/ij-ide-build-settings:ij_plugin_force_exact_build_compatibility"),
            providers = [BuildSettingInfo],
        ),
        "_collector": attr.label(default = "//platform/build-scripts/bazel-rules:dist_collector", executable = True, cfg = "exec"),
        "_inside_ultimate": attr.label(default = Label("@community//build:inside_ultimate"), providers = [BuildSettingInfo]),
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
        output_groups, content)`. The first five are the fields of `IntellijDevComponentInfo`, `placement` has the
        fields of `DistPlacementInfo`, `runtime_layout` has the fields of `DistRuntimeLayoutInfo`, and `content` has the
        fields of `DistContentInfo`.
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
    )
