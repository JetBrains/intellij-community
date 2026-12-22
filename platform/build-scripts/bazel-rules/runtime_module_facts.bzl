"""The walk of the production runtime closure of a module: the modes that refuse it, and its runtime module facts.

`ij_plugin_mode_reach_aspect` applies to a module and walks `deps`, `runtime_deps` and `exports`. The plugin component
reads the modes, see `ij_plugin_component.bzl`. Each producer of a runtime layout part reads the facts of its member
modules and writes them beside its part, see `runtime_facts_file`.
"""

load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", _ResourceGroupInfo = "ResourceGroupInfo")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")

# The modules whose presence in the production runtime closure of a module makes the module incompatible with a mode.
# They are `ProductModeLoadingRules.getIncompatibleRootModules`, for the modes of `DIST_STATED_PRODUCT_MODES` of the
# plan generator. So the refusals are the `mode_refused_content_modules` that the generator writes on `dist_plugin`.
INCOMPATIBLE_ROOT_MODULES = {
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
    fields = {"modes": "tuple of string: the mode names of `INCOMPATIBLE_ROOT_MODULES`, sorted."},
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
        A PROVIDED dependency, a `jvm_provided_library` wrapper or a `neverlink` library, is absent, as the run time does
        not load it.""",
        "jars": "tuple of string: the file names of the runtime jars of a library.",
        "libraries": "dict from the label of each library that a module names to the `jars` of that library.",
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
    the JPS backend of `jvm_library` states them. The rules_kotlin backend states the strip prefix of the `resources`
    in `resource_strip_prefix`, and each of its `resource_jars` targets returns the `ResourceGroupInfo` of its group.
    """
    name = module_name + ".xml"
    strip_prefix = getattr(ctx.rule.file, "strip_prefix", None) or getattr(ctx.rule.file, "resource_strip_prefix", None)
    if _has_root_file(getattr(ctx.rule.files, "resources", []), strip_prefix, name):
        return True
    for group in _targets(getattr(ctx.rule.attr, "resource_jars", None)):
        if _ResourceGroupInfo in group and _has_root_file(group[_ResourceGroupInfo].files, group[_ResourceGroupInfo].strip_prefix, name):
            return True
    return False

def _module_facts(target, ctx, module_name):
    dependencies = []
    libraries = {}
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
                libraries[facts.label] = facts.jars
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
        libraries = libraries,
    )

def _runtime_module_facts(target, ctx, module_name):
    """The `RuntimeModuleFactsInfo` of a target, or None for a target that is neither a module nor a library."""
    if module_name:
        return _module_facts(target, ctx, module_name)

    # The plugin module target of `ij_plugin_module` names its `jvm_library` in `module`. A transition on the attribute
    # makes the value a list.
    modules = _targets(getattr(ctx.rule.attr, "module", None))
    if len(modules) == 1:
        return modules[0][RuntimeModuleFactsInfo] if RuntimeModuleFactsInfo in modules[0] else None

    # A `neverlink` library is the PROVIDED variant of a library, which the run time does not load.
    if JavaInfo not in target or getattr(ctx.rule.attr, "neverlink", False):
        return None
    return RuntimeModuleFactsInfo(
        module = "",
        label = str(target.label),
        content_module = False,
        test_only = False,
        dependencies = (),
        jars = tuple([jar.basename for jar in target[JavaInfo].transitive_runtime_jars.to_list()]),
        libraries = {},
    )

def _mode_reach_aspect_impl(target, ctx):
    if _is_provided_wrapper(ctx):
        return [_NO_MODES]
    reached = {}
    module_name = getattr(target[_KtJvmInfo], "module_name", "") if _KtJvmInfo in target else ""
    for mode, roots in INCOMPATIBLE_ROOT_MODULES.items():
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

def runtime_facts(targets, attr, skip_others = False):
    """The runtime module facts of module targets, as `struct(modules, libraries)` in the format of the facts file.

    `modules` maps each module name to its facts, `libraries` maps each library label that they name to its jars. A
    target that is no module fails, or is skipped with `skip_others`.
    """
    modules = {}
    libraries = {}
    for target in targets:
        if RuntimeModuleFactsInfo not in target or not target[RuntimeModuleFactsInfo].module:
            if skip_others:
                continue
            fail("%s of `%s` has no runtime module facts: it is no module" % (target.label, attr), attr = attr)
        facts = target[RuntimeModuleFactsInfo]
        entry = {"testOnly": True} if facts.test_only else {}
        if facts.dependencies:
            entry["dependencies"] = list(facts.dependencies)
        modules[facts.module] = entry
        libraries.update(facts.libraries)
    return struct(modules = modules, libraries = libraries)

NO_RUNTIME_FACTS = struct(modules = {}, libraries = {})

def merge_runtime_facts(label, facts_list):
    """Joins the facts of several producers. A module with two different facts fails, because the target is one."""
    modules = {}
    libraries = {}
    for facts in facts_list:
        for name, entry in facts.modules.items():
            if name in modules and modules[name] != entry:
                fail("%s: two inputs give different runtime module facts for the module '%s'" % (label, name))
            modules[name] = entry
        libraries.update(facts.libraries)
    return struct(modules = modules, libraries = libraries)

def runtime_facts_file(ctx, name, facts):
    """Writes the facts file of a runtime layout part at analysis, `<name>.runtime-facts.json`, see `runtime-layout`."""
    output = ctx.actions.declare_file(name + ".runtime-facts.json")
    ctx.actions.write(output, json.encode({
        "modules": {module: facts.modules[module] for module in sorted(facts.modules)},
        "libraries": {library: list(facts.libraries[library]) for library in sorted(facts.libraries)},
    }) + "\n")
    return output
