"""Analysis tests for the bridge over `ij_plugin` of `ij_plugin_component.bzl`, and the parity test of a pilot plugin."""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")
load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", "jvm_provided_library")
load("@rules_kotlin//kotlin/internal:defs.bzl", _KtJvmInfo = "KtJvmInfo")
load(":dist_plugin_descriptor.bzl", "DIST_STAMP_CLASS_CONSUMER_ATTRS", "DistPluginDescriptorInfo", "dist_stamp_class_consumer_transition")
load(":ij_plugin.bzl", "ij_plugin")
load(":ij_plugin_component.bzl", "IJ_PLUGIN_COMPONENTS_ATTR", "IjPluginComponentInfo", "ij_plugin_component", "main_jar_destination")
load(":ij_plugin_module.bzl", "PluginModuleInfo")

_EMPTY_JAR = "PK\005\006" + ("\000" * 18)

def _fixture_module_impl(ctx):
    jar = ctx.outputs.jar
    ctx.actions.write(jar, _EMPTY_JAR)
    return [
        DefaultInfo(files = depset([jar])),
        JavaInfo(output_jar = jar, compile_jar = jar),
        _KtJvmInfo(all_output_jars = [jar], module_name = ctx.attr.module_name),
    ]

# A module with the edges of a `jvm_library`, and no compilation.
_fixture_module = rule(
    implementation = _fixture_module_impl,
    attrs = {
        "module_name": attr.string(mandatory = True),
        "deps": attr.label_list(),
        "runtime_deps": attr.label_list(),
        "exports": attr.label_list(),
    },
    outputs = {"jar": "%{name}.jar"},
)

def _fixture_library_impl(ctx):
    jars = []
    for name in ctx.attr.jar_names:
        jar = ctx.actions.declare_file(ctx.label.name + "/" + name)
        ctx.actions.write(jar, _EMPTY_JAR)
        jars.append(jar)
    return [DefaultInfo(files = depset(jars)), JavaInfo(output_jar = jars[0], compile_jar = jars[0])]

_fixture_library = rule(implementation = _fixture_library_impl, attrs = {"jar_names": attr.string_list(mandatory = True)})

def _fixture_plugin_module_impl(ctx):
    module = ctx.attr.module
    jars = [module[_KtJvmInfo].all_output_jars[0]]
    by_label = {}
    for dependency in ctx.attr.packed_deps:
        dependency_jars = [dependency[JavaInfo].output_jar] if hasattr(dependency[JavaInfo], "output_jar") else dependency[JavaInfo].transitive_runtime_jars.to_list()
        jars.extend(dependency_jars)
        by_label[dependency.label] = dependency_jars
    renamings = []
    for dependency, encoded in ctx.attr.renaming.items():
        rules = json.decode(encoded)
        renamings.append(struct(
            jars = by_label[dependency.label],
            renamed = {source: target for source, target in rules.items() if target != "$skip"},
            skipped = [source for source, target in rules.items() if target == "$skip"],
        ))
    data = []
    for target, relative_path in ctx.attr.data.items():
        mode, _, path = relative_path.partition(":")
        data.append(struct(file = target.files.to_list()[0], relative_path = path, mode = mode))
    return [
        module[DefaultInfo],
        PluginModuleInfo(
            module_name = module[_KtJvmInfo].module_name,
            all_output_jars = jars,
            non_classpath_data = data,
            packed_jar_entry_renamings = renamings,
        ),
    ]

# The provider and the attributes of `ij_plugin_module`, with a fixture module.
_fixture_plugin_module = rule(
    implementation = _fixture_plugin_module_impl,
    attrs = {
        "module": attr.label(mandatory = True, providers = [_KtJvmInfo]),
        "packed_deps": attr.label_list(providers = [JavaInfo]),
        "renaming": attr.label_keyed_string_dict(doc = "A `packed_deps` label to the JSON of its entry rules."),
        "data": attr.label_keyed_string_dict(allow_files = True, doc = "A file to `<mode>:<relative path>`."),
    },
)

def _probe_impl(ctx):
    target = ctx.attr.plugins[0]
    info = target[IjPluginComponentInfo]
    component = ij_plugin_component(target, ctx.attr.stamp_class)
    return [
        DefaultInfo(files = component.output_groups.dist_plugin_outputs),
        _ProbeInfo(info = info, component = component),
    ]

_ProbeInfo = provider(fields = ["info", "component"])

# Takes the component of one mode, as a consumer does.
ij_plugin_component_probe = rule(
    implementation = _probe_impl,
    attrs = {
        "plugins": IJ_PLUGIN_COMPONENTS_ATTR,
        "stamp_class": attr.string(),
    },
)

def _basenames(files):
    return sorted([file.basename for file in files])

def _refusals_test_impl(ctx):
    env = analysistest.begin(ctx)
    info = analysistest.target_under_test(env)[_ProbeInfo].info
    asserts.equals(env, {"frontend": ["test.component.backend", "test.component.exported"]}, info.mode_refusals)
    asserts.equals(env, ["", "frontend"], sorted(info.components))
    return analysistest.end(env)

_refusals_test = analysistest.make(_refusals_test_impl)

def _component_test_impl(ctx):
    env = analysistest.begin(ctx)
    probe = analysistest.target_under_test(env)[_ProbeInfo]
    component = probe.component
    asserts.equals(env, "test.component.plugin", component.name)
    payload = _basenames(component.payload.to_list())
    asserts.equals(env, sorted(ctx.attr.payload), payload)
    asserts.equals(env, sorted(ctx.attr.module_jars), _basenames(component.content.module_jars.to_list()))
    asserts.equals(env, "test.component.plugin", component.runtime_layout.descriptor_module)
    asserts.equals(env, "plugin.classpath.xml", component.runtime_layout.descriptor.basename)
    return analysistest.end(env)

_component_test = analysistest.make(_component_test_impl, attrs = {
    "payload": attr.string_list(),
    "module_jars": attr.string_list(),
})

def _main_jar_destination_test_impl(ctx):
    env = analysistest.begin(ctx)
    asserts.equals(env, "lib/foo-bar.jar", main_jar_destination("intellij.foo.bar"))
    asserts.equals(env, "lib/foo-bar-plugin.jar", main_jar_destination("intellij.foo.bar.plugin"))
    asserts.equals(env, "lib/other.jar", main_jar_destination("other"))
    return analysistest.end(env)

_main_jar_destination_test = analysistest.make(_main_jar_destination_test_impl)

def ij_plugin_component_test_suite(name):
    """The fixture plugin and its tests.

    The fixture binds four content modules. `backend` reaches a frontend root through `deps`, `exported` through the
    `exports` of a library module, `provided` only through a PROVIDED wrapper, and `plain` reaches none.
    """
    _fixture_module(name = "root", module_name = "intellij.platform.backend")
    jvm_provided_library(name = "root_provided", lib = ":root")
    _fixture_module(name = "bridge", module_name = "test.component.bridge", exports = [":root"])
    _fixture_module(name = "descriptor", module_name = "test.component.plugin", deps = [":root"])
    _fixture_module(name = "backend", module_name = "test.component.backend", deps = [":root"])
    _fixture_module(name = "exported", module_name = "test.component.exported", runtime_deps = [":bridge"])
    _fixture_module(name = "provided", module_name = "test.component.provided", deps = [":root_provided"])
    _fixture_module(name = "plain", module_name = "test.component.plain")
    _fixture_library(name = "library", jar_names = ["tool-1.2.3.jar"])
    _fixture_library(name = "content_library", jar_names = ["content-4.5.jar"])
    _fixture_plugin_module(
        name = "descriptor_plugin_module",
        module = ":descriptor",
        packed_deps = [":library"],
        renaming = {":library": json.encode({"META-INF/a.txt": "META-INF/b.txt", "META-INF/c.txt": "$skip"})},
        data = {"BUILD.bazel": "0755:bin/tool"},
    )
    _fixture_plugin_module(
        name = "plain_plugin_module",
        module = ":plain",
        packed_deps = [":content_library"],
    )
    ij_plugin(
        name = "plugin",
        descriptor_module = ":descriptor_plugin_module",
        content_modules = [":backend", ":exported", ":provided", ":plain_plugin_module"],
        tags = ["manual"],
    )
    ij_plugin_component_probe(name = "probe_default", plugins = [":plugin"], tags = ["manual"])
    ij_plugin_component_probe(name = "probe_frontend", plugins = [":plugin"], stamp_class = "frontend", tags = ["manual"])

    _refusals_test(name = name + "_refusals", target_under_test = ":probe_default")
    _component_test(
        name = name + "_default",
        target_under_test = ":probe_default",
        payload = [
            "BUILD.bazel",
            "test.component.backend.jar",
            "test.component.exported.jar",
            "test.component.plain.jar",
            "test.component.provided.jar",
            "test-component-plugin.jar",
            "tool.jar",
        ],
        module_jars = ["descriptor.jar", "backend.jar", "exported.jar", "provided.jar", "plain.jar"],
    )
    _component_test(
        name = name + "_frontend",
        target_under_test = ":probe_frontend",
        # The collector drops the jar of a refused optional module, and only the layout knows the loading of a module.
        payload = [
            "BUILD.bazel",
            "test.component.backend.jar",
            "test.component.exported.jar",
            "test.component.plain.jar",
            "test.component.provided.jar",
            "test-component-plugin.jar",
            "tool.jar",
        ],
        module_jars = ["descriptor.jar", "backend.jar", "exported.jar", "provided.jar", "plain.jar"],
    )
    _main_jar_destination_test(name = name + "_main_jar_destination", target_under_test = ":probe_default")
    native.test_suite(
        name = name,
        tests = [
            name + "_refusals",
            name + "_default",
            name + "_frontend",
            name + "_main_jar_destination",
        ],
    )

_ParityInfo = provider(fields = ["plugin", "bridge", "descriptor", "generated"])

def _parity_probe_impl(ctx):
    bridge = ctx.attr.plugin[0][IjPluginComponentInfo]
    descriptor = ctx.attr.descriptor[0][DistPluginDescriptorInfo]
    return [_ParityInfo(
        plugin = bridge.main_module,
        bridge = {mode: sorted(modules) for mode, modules in bridge.mode_refusals.items()},
        descriptor = descriptor.plugin_main_module,
        generated = {mode: sorted(modules) for mode, modules in descriptor.mode_refusals.items() if modules},
    )]

# The bridge component of an `ij_plugin` target beside the generated descriptor leaf of the same plugin.
_parity_probe = rule(
    implementation = _parity_probe_impl,
    attrs = {
        "plugin": IJ_PLUGIN_COMPONENTS_ATTR,
        "descriptor": attr.label_list(cfg = dist_stamp_class_consumer_transition, providers = [DistPluginDescriptorInfo]),
    } | DIST_STAMP_CLASS_CONSUMER_ATTRS,
)

def _parity_test_impl(ctx):
    env = analysistest.begin(ctx)
    info = analysistest.target_under_test(env)[_ParityInfo]
    asserts.equals(env, info.descriptor, info.plugin, "the main module of the bridge and of the generated descriptor")
    asserts.equals(env, info.generated, info.bridge, "the mode refusals of the generated descriptor and of the bridge")
    return analysistest.end(env)

_parity_test = analysistest.make(_parity_test_impl)

def ij_plugin_mode_refusal_parity_test(name, plugin, descriptor, **kwargs):
    """Fails unless the bridge over `plugin` refuses the content modules that the generated leaf `descriptor` refuses.

    Args:
        name: the test.
        plugin: the `ij_plugin` target.
        descriptor: the `dist_plugin_descriptor` target that the generated `dist_plugin` call of the plugin declares.
        **kwargs: common attributes of the test.
    """
    _parity_probe(
        name = name + "_probe",
        plugin = [plugin],
        descriptor = [descriptor],
        # Every leaf states the refusals of every mode, so one mode reads all of them.
        stamp_class = "frontend",
        tags = ["manual"],
        testonly = True,
    )
    _parity_test(name = name, target_under_test = ":" + name + "_probe", **kwargs)

# Lists each `<mode>\t<path>` of the file entries of a component manifest below `prefix`, as `file-attributes.txt`
# states a mode: only a mode other than 0644. The manifest has one key on each line.
_MANIFEST_FILES_AWK = """
/"type":/ { type = $2 }
/"relativePath":/ { path = $2; gsub(/[",]/, "", path) }
/"executable": true/ { executable = 1 }
/^    }/ {
  if (type == "\\"component-file\\"," && index(path, prefix) == 1) {
    print substr(path, length(prefix) + 1) (executable ? ":0755" : "")
  }
  type = ""; path = ""; executable = 0
}
"""

def _layout_parity_test_impl(ctx):
    target = ctx.attr.plugin[0]
    component = ij_plugin_component(target, ctx.attr.stamp_class)
    outputs = target[DefaultInfo].files.to_list()
    trees = [file for file in outputs if file.is_directory]
    attributes = [file for file in outputs if file.basename == "file-attributes.txt"]
    if len(trees) != 1 or len(attributes) != 1:
        fail("%s gives no plugin directory and `file-attributes.txt`" % target.label)
    tree = trees[0]
    script = ctx.actions.declare_file(ctx.label.name + ".sh")
    ctx.actions.write(script, """#!/bin/sh
set -eu
tree='{tree}'
expected=$( (cd "$tree" && find -L . -type f) | sed 's|^[.]/||' | awk -F: -v attributes='{attributes}' 'BEGIN {{ while ((getline line < attributes) > 0) {{ split(line, part, ":"); mode[part[1]] = ":" part[2] }} }} {{ print $0 mode[$0] }}' | LC_ALL=C sort)
actual=$(awk -v prefix='plugins/'"$(basename "$tree")"'/' '{awk}' '{manifest}' | LC_ALL=C sort)
if [ "$expected" != "$actual" ]; then
  echo "The bridge component of {label} places other files than the ij_plugin rule."
  echo "--- the ij_plugin rule"; echo "$expected"
  echo "--- the bridge"; echo "$actual"
  exit 1
fi
""".format(
        tree = tree.short_path,
        attributes = attributes[0].short_path,
        manifest = component.manifest.short_path,
        awk = _MANIFEST_FILES_AWK,
        label = target.label,
    ), is_executable = True)
    return [DefaultInfo(executable = script, runfiles = ctx.runfiles(files = [tree, attributes[0], component.manifest]))]

_layout_parity_test = rule(
    implementation = _layout_parity_test_impl,
    test = True,
    attrs = {
        "plugin": IJ_PLUGIN_COMPONENTS_ATTR,
    } | DIST_STAMP_CLASS_CONSUMER_ATTRS,
)

def ij_plugin_layout_parity_test(name, plugin, stamp_class = "monolith", **kwargs):
    """Fails unless the bridge component of `plugin` places the files and modes of the `ij_plugin` rule.

    The JVM packager of `ij_plugin` writes the plugin directory and `file-attributes.txt`. The test compares their paths
    and modes with the file entries of the component manifest of the bridge. It reads no bytes, because the two packers
    write other jar bytes and other version stamps.

    Args:
        name: the test.
        plugin: the `ij_plugin` target.
        stamp_class: the mode of the component.
        **kwargs: common attributes of the test.
    """
    _layout_parity_test(name = name, plugin = [plugin], stamp_class = stamp_class, **kwargs)
