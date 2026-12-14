"""The `ij_plugin_set` rule names the plugins of an IDE, and the `ij_plugin_set_for_platforms` rule gives them for each target platform.

Both rules write the same two JSON files. The old build scripts read them, for example through `ultimate_build_target`.
"""

load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load("//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl", "IJ_TARGET_PLATFORMS", "ij_target_platform")
load(":ij_plugin.bzl", "IjPluginInfo")
load(":ij_plugin_module.bzl", "PluginModuleInfo")

IjPluginSetInfo = provider(
    doc = "The plugins of an `ij_plugin_set` target, for the target platform of its configuration.",
    fields = {
        "entries": """\
A tuple of structs, one for each plugin, in the order of the set. A struct has these fields:
`plugin_descriptor_module`, the name of the module that holds `META-INF/plugin.xml`;
`label`, the label of the plugin target;
`platform`, the `platform` of `IjPluginInfo`, or `None`;
`distribution`, the `IjPluginInfo` of an `ij_plugin` target, or `None` for a module target.""",
    },
)

# The key of the cross-platform variant in a JSON file.
_JVM_KEY = "jvm"

_JVM_PLATFORM = Label("@rules_jvm//rules/impl/platforms:jvm")

def _plugin_entry(target):
    if IjPluginInfo in target:
        info = target[IjPluginInfo]
        return struct(
            plugin_descriptor_module = info.plugin_descriptor_module,
            label = target.label,
            platform = info.platform,
            distribution = info,
        )
    if PluginModuleInfo in target:
        module_name = target[PluginModuleInfo].module_name
    else:
        module_name = getattr(target[_KtJvmInfo], "module_name", "")
    if not module_name:
        fail("%s has no module name, so it cannot be a plugin" % target.label, attr = "plugins")
    return struct(plugin_descriptor_module = module_name, label = target.label, platform = None, distribution = None)

def _ij_plugin_set_impl(ctx):
    entries = []
    labels_by_module = {}
    candidates = [entry for plugin_set in ctx.attr.plugin_sets for entry in plugin_set[IjPluginSetInfo].entries]
    candidates += [_plugin_entry(plugin) for plugin in ctx.attr.plugins]
    for entry in candidates:
        known_label = labels_by_module.get(entry.plugin_descriptor_module)
        if known_label == None:
            labels_by_module[entry.plugin_descriptor_module] = entry.label
            entries.append(entry)
        elif known_label != entry.label:
            fail("Both %s and %s give the plugin '%s'" % (known_label, entry.label, entry.plugin_descriptor_module))
    entries = tuple(entries)
    return [IjPluginSetInfo(entries = entries)] + _outputs(ctx, [_json_entry(entry, entry.platform, entry.distribution) for entry in entries])

def _json_entry(entry, platform, distribution):
    return struct(plugin_descriptor_module = entry.plugin_descriptor_module, platform = platform, distribution = distribution)

def _rlocation_path(ctx, file):
    if file.short_path.startswith("../"):
        return file.short_path[len("../"):]
    return ctx.workspace_name + "/" + file.short_path

def _render(ctx, json_entries, with_distributions):
    plugins = []
    for entry in json_entries:
        plugin = {"pluginDescriptorModule": entry.plugin_descriptor_module}
        if entry.platform:
            plugin["platform"] = entry.platform
        if with_distributions and entry.distribution:
            plugin["distDirectory"] = _rlocation_path(ctx, entry.distribution.packed_modules_file).rpartition("/")[0]
        plugins.append(plugin)
    return json.encode_indent({"plugins": plugins}, indent = "  ") + "\n"

def _outputs(ctx, json_entries):
    """Writes the two JSON files, and gives the providers of the default output and of the output groups."""
    plugin_set_json = ctx.actions.declare_file(ctx.label.name + ".json")
    ctx.actions.write(plugin_set_json, _render(ctx, json_entries, with_distributions = False))
    distributions_json = ctx.actions.declare_file(ctx.label.name + "_distributions.json")
    ctx.actions.write(distributions_json, _render(ctx, json_entries, with_distributions = True))
    distribution_files = []
    for entry in json_entries:
        if entry.distribution:
            distribution_files += [entry.distribution.plugin_directory, entry.distribution.packed_modules_file, entry.distribution.file_attributes_file]
    return [
        DefaultInfo(files = depset([plugin_set_json])),
        OutputGroupInfo(
            plugin_distributions = depset([distributions_json] + distribution_files),
            plugin_distributions_json = depset([distributions_json]),
        ),
    ]

_OUTPUTS_DOC = """\
The rule writes two JSON files. Each file is an object with one field, `plugins`. It is a list of objects with these fields:

- `pluginDescriptorModule`: the name of the module that holds `META-INF/plugin.xml`.
- `platform`: `jvm` or an entry of `IJ_TARGET_PLATFORMS`. The field is absent when the entry is for each target platform and
  has one layout for all of them.
- `distDirectory`: the rlocation path of the dist directory of the `ij_plugin` target. The directory holds the plugin directory,
  `packed-modules.yaml` and `file-attributes.txt`. The field is absent for a module target, because Bazel builds no distribution
  for it. Only the second file has this field.

The pair of `pluginDescriptorModule` and `platform` is unique in a file.

The default output is `<name>.json`, without `distDirectory`. Its build compiles and packs nothing. This output can be used by tools
that only need the list of plugins included in the set.
The output group `plugin_distributions` holds `<name>_distributions.json` and the distributions of the `ij_plugin` targets, so a
consumer gets the paths and the files together. The output group `plugin_distributions_json` holds only `<name>_distributions.json`,
for `$(rlocationpath)`.
"""

ij_plugin_set = rule(
    doc = """\
Names a set of plugins, for example the plugins that an IDE bundles.

A plugin is the label of its `ij_plugin` target. For a plugin that has no `ij_plugin` target yet, the label may temporarily refer to
the `jvm_library` or `ij_plugin_module` target that holds `META-INF/plugin.xml`. The rule does not check that the module holds that file.

A `select()` with `select_for_target_platform` from `//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl`
gives the plugins for some target platforms only. The `select()` resolves in the configuration of the set. A nested set has the
same configuration. `ij_plugin_set_for_platforms` gives the plugins for each target platform.

The plugins of `plugin_sets` go first, in the order of the attribute, and then the plugins of `plugins`. A plugin that is in the
set two times keeps its first position. Two different targets of one plugin are an error.

""" + _OUTPUTS_DOC + """
In this rule, only an entry of an `ij_plugin` target with `platform_specific = True` has `platform`.

This rule is experimental, and its API may change.
""",
    implementation = _ij_plugin_set_impl,
    attrs = {
        "plugins": attr.label_list(
            doc = "The `ij_plugin` targets, and the module targets of plugins without an `ij_plugin` target.",
            providers = [[IjPluginInfo], [PluginModuleInfo], [_KtJvmInfo]],
        ),
        "plugin_sets": attr.label_list(
            doc = "The `ij_plugin_set` targets whose plugins the set includes.",
            providers = [IjPluginSetInfo],
        ),
    },
    provides = [IjPluginSetInfo],
)

def _platform_keys(platforms):
    """The keys of the split transition, in the order of the entries of a JSON file."""
    return [_JVM_KEY] + platforms

def _platforms_transition_impl(_settings, attr):
    return {
        key: {"//command_line_option:platforms": [_JVM_PLATFORM if key == _JVM_KEY else ij_target_platform(key)]}
        for key in _platform_keys(attr.platforms)
    }

_platforms_transition = transition(
    implementation = _platforms_transition_impl,
    inputs = [],
    outputs = ["//command_line_option:platforms"],
)

def _variant_link(ctx, key, entry):
    """Links the files of a variant to a path of their own, because the runfiles path of a file does not hold its configuration."""
    distribution = entry.distribution
    prefix = "%s_%s/%s/" % (ctx.label.name, key, entry.plugin_descriptor_module)
    plugin_directory = ctx.actions.declare_directory(prefix + distribution.plugin_directory.basename)
    ctx.actions.symlink(output = plugin_directory, target_file = distribution.plugin_directory)
    links = []
    for file in [distribution.packed_modules_file, distribution.file_attributes_file]:
        link = ctx.actions.declare_file(prefix + file.basename)
        ctx.actions.symlink(output = link, target_file = file)
        links.append(link)
    return struct(plugin_directory = plugin_directory, packed_modules_file = links[0], file_attributes_file = links[1])

def _ij_plugin_set_for_platforms_impl(ctx):
    # The module to the key to the entry, in the order of the first key that has the module.
    keys = _platform_keys(ctx.attr.platforms)
    entries_by_module = {}
    for key in keys:
        for entry in ctx.split_attr.set[key][IjPluginSetInfo].entries:
            entries_by_module.setdefault(entry.plugin_descriptor_module, {})[key] = entry
    json_entries = []
    for entries_by_key in entries_by_module.values():
        entries = entries_by_key.values()
        first = entries[0]
        if len(entries_by_key) == len(keys) and all([entry.platform == None and entry.label == first.label for entry in entries]):
            json_entries.append(_json_entry(first, None, first.distribution))
            continue
        for key, entry in entries_by_key.items():
            distribution = entry.distribution
            if distribution and entry.platform != None and key != _JVM_KEY:
                distribution = _variant_link(ctx, key, entry)
            json_entries.append(_json_entry(entry, key, distribution))
    return _outputs(ctx, json_entries)

ij_plugin_set_for_platforms = rule(
    doc = """\
Gives the plugins of an `ij_plugin_set` target for each target platform: `jvm` for the cross-platform distribution, and each
entry of `platforms`.

The rule builds the set once for each target platform, and merges the plugins into one list. A plugin that each target platform
has with the same target, and that has no platform-specific data, gives one entry without `platform`. Each other plugin gives one
entry for each target platform that has it. The entries keep the order of the first target platform that has the plugin.

The variants of a platform-specific plugin have the same runfiles path. So the rule links each variant, except the `jvm` one, to
the `<name>_<platform>/<plugin descriptor module>` directory, and `distDirectory` names that directory.

""" + _OUTPUTS_DOC + """
This rule is experimental, and its API may change.
""",
    implementation = _ij_plugin_set_for_platforms_impl,
    attrs = {
        "set": attr.label(
            doc = "The `ij_plugin_set` target.",
            mandatory = True,
            providers = [IjPluginSetInfo],
            cfg = _platforms_transition,
        ),
        "platforms": attr.string_list(
            doc = """The target platforms, as entries of `IJ_TARGET_PLATFORMS`. The default is all of them. The rule always gives the
`jvm` variant too. A build for the host platform only names `IJ_TARGET_HOST_PLATFORM` here.""",
            default = IJ_TARGET_PLATFORMS,
        ),
    },
)
