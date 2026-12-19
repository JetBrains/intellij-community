"""Plugins as plugin directories of an IDE context, built apart from every distribution.

A test reads the pool through the manifest that the `context_plugin_manifest` output group holds, so a change of the
plugin reaches the IDE with no distribution compose. The module index beside the manifest names the plugin directory of
each main module, so a test gets only the plugins that it asks for. The executable list beside the manifest names each
file that needs the executable bit. The stamps file beside the manifest states the facts of the published zip of each
plugin, which `dist plugin-repository` and `dist update` stamp into its main jar. IDE Starter, for `starter_test` and its UI agent, gives the IDE each plugin
directory of the runfiles through `-Dplugin.path`, and the IDE loads it in place. The Air lane daemon installs the files
into `<context>/plugins`.
"""

load(":dist_plugin_descriptor.bzl", "DIST_STAMP_CLASS_CONSUMER_ATTRS", "DistPublishStampsInfo", "dist_stamp_class_consumer_transition")
load(":ij_plugin_component.bzl", "IJ_PLUGIN_COMPONENTS_ATTR", "ij_plugin_component")
load(":intellij_dist.bzl", "DistPlacementInfo", "IntellijDevComponentInfo")

ContextPluginInfo = provider(
    doc = "The files and the directory trees of the plugin directories of an IDE context.",
    fields = {
        "files": "Dictionary from a file destination relative to `<context>/plugins`, in slash form, to its `File`.",
        "trees": """Dictionary from a directory destination relative to `<context>/plugins`, in slash form, to its directory
`File`. The directory holds every entry below the destination at the same relative path.""",
        "manifest": """The manifest `File`, in destination order. A file has one `<destination>\t<path>` line. A directory
tree has one `<destination>/\t<path>/` line. The path is relative to the directory of the manifest. The manifest names
no digest, so a change of a file keeps it.""",
        "directories": "Dictionary from the main module of each plugin to its plugin directory below `<context>/plugins`.",
        "modules": """The module index `File`: one `<main module>\t<plugin directory>` line per plugin, in module order. It
is the sibling `<name>.context-plugin-modules.txt` of the manifest.""",
        "executables": """The destinations of `files` that a component marks executable, sorted. Analysis knows them. A file
below a directory tree can be executable too, and only `executable_list` names it.""",
        "executable_list": """The executable list `File`: one `<destination>` line per executable file of the pool, below a
directory tree too, in destination order. The composer writes it from the component manifests. It is the sibling
`<name>.context-plugin-executables.txt` of the manifest, and it is empty for a pool without an executable file.""",
        "stamps": """The stamps file `File`: one `<main module>\t<version suffix>\t<range>` line per plugin, in module order.
It holds the `DistPublishStampsInfo` of each plugin, and a component without one gives empty fields. It is the sibling
`<name>.context-plugin-stamps.txt` of the manifest.""",
        "component_labels": "List of Label: the labels of the plugin components placed in this pool.",
    },
)

# The facts of a component that returns no `DistPublishStampsInfo`: no version suffix and the default range.
_NO_PUBLISH_STAMPS = DistPublishStampsInfo(version_suffix = "", compatible_build_range = "")

_PLUGINS_PREFIX = "plugins/"

# The directory of a plugin directory that holds every jar of a component. The composer writes it for a component with
# a placed source.
_JAR_TREE_ROOT = "lib"

def _parents(destination):
    """The directories above `destination`, outermost first."""
    parts = destination.split("/")
    return ["/".join(parts[:index]) for index in range(1, len(parts))]

def _views(ctx):
    """One `struct(label, name, manifest, payload, placement, publish_stamps)` for each plugin: a `dev_plugin` target or an `ij_plugin` component."""
    views = []
    for plugin in ctx.attr.plugins:
        component = plugin[IntellijDevComponentInfo]
        publish_stamps = plugin[DistPublishStampsInfo] if DistPublishStampsInfo in plugin else _NO_PUBLISH_STAMPS
        views.append(struct(label = plugin.label, name = component.name, manifest = component.manifest, payload = component.payload, placement = plugin[DistPlacementInfo], publish_stamps = publish_stamps))
    for target in ctx.attr.ij_plugins:
        component = ij_plugin_component(target, ctx.attr.stamp_class)
        views.append(struct(label = target.label, name = component.name, manifest = component.manifest, payload = component.payload, placement = component.placement, publish_stamps = component.publish_stamps))
    return views

def _placed_directory(plugin):
    """The one plugin directory that `plugin` places its files and directory trees in, below `plugins/`."""
    placement = plugin.placement
    for executable in placement.executables:
        if executable not in placement.files:
            fail("%s marks '%s' executable, and it places no file there" % (plugin.label, executable), attr = "plugins")
    destinations = list(placement.files) + list(placement.trees)
    if not destinations:
        fail("%s places no file" % plugin.label, attr = "plugins")
    directories = {}
    for destination in destinations:
        if not destination.startswith(_PLUGINS_PREFIX):
            fail("'%s' is not under `plugins/`" % destination, attr = "plugins")
        relative = destination[len(_PLUGINS_PREFIX):]
        if "/" not in relative:
            fail("%s places '%s' as a whole; a context plugin places entries below its plugin directory" % (plugin.label, destination), attr = "plugins")
        directories[relative.partition("/")[0]] = True
        for parent in _parents(destination):
            if parent in placement.trees:
                fail("%s places '%s' below the directory tree '%s'" % (plugin.label, destination, parent), attr = "plugins")
    if len(directories) != 1:
        fail("%s places files in %d plugin directories %s; a context plugin is one directory" % (
            plugin.label,
            len(directories),
            sorted(directories),
        ), attr = "plugins")
    return directories.keys()[0]

def _context_plugin_dir_impl(ctx):
    if not ctx.attr.plugins and not ctx.attr.ij_plugins:
        fail("%s states no plugin" % ctx.label, attr = "plugins")
    views = _views(ctx)
    owners = {}
    owners_by_view = {}
    directories = {}
    publish_stamps = {}
    for plugin in views:
        directory = _placed_directory(plugin)
        owners_by_view[plugin.label] = directory
        if directory in owners:
            fail("%s and %s both place the plugin directory %s" % (owners[directory], plugin.label, directory), attr = "plugins")
        owners[directory] = plugin.label
        module = plugin.name
        if module in directories:
            fail("Two components have the main module %s" % module, attr = "plugins")
        directories[module] = directory
        publish_stamps[module] = plugin.publish_stamps

    files = {}
    trees = {}
    executables = []
    for plugin in views:
        placement = plugin.placement

        # A placed source has no destination at analysis. Every jar of a component lies below `lib/`, so the composer
        # writes `lib/` of the plugin directory from the component manifest as one directory tree, and the rule links
        # every other file as usual. Starter then finds one root, and `dist update` reads the tree line, in the output
        # tree and in the runfiles alike.
        jar_tree = None
        if getattr(placement, "sources", None):
            directory = owners_by_view[plugin.label]
            jar_tree = _PLUGINS_PREFIX + directory + "/" + _JAR_TREE_ROOT
            tree = ctx.actions.declare_directory(ctx.label.name + "/" + directory + "/" + _JAR_TREE_ROOT)
            tree_arguments = ctx.actions.args()
            tree_arguments.add_all([tree], format_each = "--context-plugin-tree=%s", expand_directories = False)
            tree_arguments.add(jar_tree, format = "--tree-prefix=%s")
            tree_arguments.add(plugin.manifest, format = "--component-manifest=%s")
            ctx.actions.run(
                mnemonic = "ContextPluginTree",
                executable = ctx.executable._composer,
                inputs = depset([plugin.manifest], transitive = [plugin.payload]),
                outputs = [tree],
                arguments = [tree_arguments],
                execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
                progress_message = "Writing the jars of the plugin directory %s of the context plugins %%{label}" % directory,
            )
            trees[directory + "/" + _JAR_TREE_ROOT] = tree

        def in_jar_tree(destination):
            if jar_tree == None:
                return False
            if destination == jar_tree:
                fail("%s places '%s' as a whole, and the composer writes it from the component manifest" % (plugin.label, destination), attr = "ij_plugins")
            return destination.startswith(jar_tree + "/")

        executables.extend([destination[len(_PLUGINS_PREFIX):] for destination in placement.executables if not in_jar_tree(destination)])
        for destination in sorted(placement.files):
            if in_jar_tree(destination):
                continue
            relative = destination[len(_PLUGINS_PREFIX):]
            output = ctx.actions.declare_file(ctx.label.name + "/" + relative)
            ctx.actions.symlink(output = output, target_file = placement.files[destination])
            files[relative] = output
        for destination in sorted(placement.trees):
            if in_jar_tree(destination):
                continue
            relative = destination[len(_PLUGINS_PREFIX):]
            output = ctx.actions.declare_directory(ctx.label.name + "/" + relative)
            ctx.actions.symlink(output = output, target_file = placement.trees[destination])
            trees[relative] = output

    lines = {destination: "%s\t%s/%s\n" % (destination, ctx.label.name, destination) for destination in files}
    lines.update({destination + "/": "%s/\t%s/%s/\n" % (destination, ctx.label.name, destination) for destination in trees})
    manifest = ctx.actions.declare_file(ctx.label.name + ".context-plugins.txt")
    ctx.actions.write(manifest, "".join([lines[destination] for destination in sorted(lines)]))
    modules = ctx.actions.declare_file(ctx.label.name + ".context-plugin-modules.txt")
    ctx.actions.write(modules, "".join([
        "%s\t%s\n" % (module, directories[module])
        for module in sorted(directories)
    ]))
    stamps = ctx.actions.declare_file(ctx.label.name + ".context-plugin-stamps.txt")
    ctx.actions.write(stamps, "".join([
        "%s\t%s\t%s\n" % (module, publish_stamps[module].version_suffix, publish_stamps[module].compatible_build_range)
        for module in sorted(publish_stamps)
    ]))
    executable_list = ctx.actions.declare_file(ctx.label.name + ".context-plugin-executables.txt")
    component_manifests = [plugin.manifest for plugin in views]
    arguments = ctx.actions.args()
    arguments.add(executable_list, format = "--context-plugin-executables=%s")
    arguments.add_all(component_manifests, format_each = "--component-manifest=%s")
    ctx.actions.run(
        mnemonic = "ContextPluginExecutables",
        executable = ctx.executable._composer,
        inputs = component_manifests,
        outputs = [executable_list],
        arguments = [arguments],
        # The component manifests stay out of the remote cache, so the list stays out too.
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        progress_message = "Listing the executable files of the context plugins %{label}",
    )
    outputs = files.values() + trees.values()
    return [
        DefaultInfo(files = depset(outputs), runfiles = ctx.runfiles(files = outputs + [manifest, modules, executable_list, stamps])),
        ContextPluginInfo(
            files = files,
            trees = trees,
            manifest = manifest,
            directories = directories,
            modules = modules,
            executables = sorted(executables),
            executable_list = executable_list,
            stamps = stamps,
            component_labels = [plugin.label for plugin in views],
        ),
        OutputGroupInfo(
            context_plugin_manifest = depset([manifest]),
            context_plugin_modules = depset([modules]),
            context_plugin_executables = depset([executable_list]),
            context_plugin_stamps = depset([stamps]),
        ),
    ]

context_plugin_dir = rule(
    doc = """The plugin directories of an IDE context, as one output per placed file and per placed directory tree.

Each entry of `plugins` is the generated `dev_plugin` component of one plugin, and it places one plugin directory. Two
plugins never place the same directory. A component can place directory trees in its plugin directory. The stamp class
transition gives the components the mode they require, and `stamp_class` names that mode.
Each output is a link to the packed file or directory tree, at `<name>/<destination below plugins/>`. The manifest
`<name>.context-plugins.txt` names the files and the directory trees of every plugin. It is a runfile beside them and the
`context_plugin_manifest` output group. The module index `<name>.context-plugin-modules.txt` names the plugin directory of
each main module. It is a runfile too and the `context_plugin_modules` output group. The executable list
`<name>.context-plugin-executables.txt` names each executable file of the component manifests, below a directory tree
too. The composer writes it. It is a runfile too and the `context_plugin_executables` output group. The stamps file
`<name>.context-plugin-stamps.txt` states the version suffix and the range of the published zip of each plugin. It is a
runfile too and the `context_plugin_stamps` output group.

An `ij_plugin` component of `ij_plugins` places each content module jar by its source, because only its layout file
knows the destination. For such a component the composer writes `lib/` of the plugin directory from the component
manifest as one directory tree `<name>/<plugin directory>/lib`, and the manifest has one tree line for it. Every other
file is a link, as for any component. So the pool keeps one root, each path ends with its destination, and a reader
resolves it in the output tree, as `dist update` does, and in the runfiles, as IDE Starter does.""",
    implementation = _context_plugin_dir_impl,
    attrs = dict(
        DIST_STAMP_CLASS_CONSUMER_ATTRS,
        plugins = attr.label_list(
            doc = "The `dev_plugin` component of each plugin. `plugins` and `ij_plugins` together name at least one plugin.",
            providers = [DistPlacementInfo, IntellijDevComponentInfo],
            cfg = dist_stamp_class_consumer_transition,
        ),
        ij_plugins = IJ_PLUGIN_COMPONENTS_ATTR,
        _composer = attr.label(default = "//platform/build-scripts/bazel-rules:dist_composer", executable = True, cfg = "exec"),
    ),
)
