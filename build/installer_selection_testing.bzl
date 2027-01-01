"""The test tools of `installer_selection.bzl`: the graph of the inputs of an installer target under a choice of the flags.

`installer_input_graph` takes the edges from the declared targets, and Bazel resolves only their `select` values under the
flags. A test does not analyze the inputs. The flags are a part of each configuration, so one more selection would analyze
every module and native binary of the product again.
"""

load("@bazel_skylib//lib:unittest.bzl", "analysistest", "asserts")

# The attributes from the inputs target to each kind of input that the flags select, with the attribute of `_selected_value`
# that takes a `select` of the same type.
_INPUT_ATTRIBUTES = {
    "additions": "dict_value",
    "components": "list_value",
    "cross_platform_zip": "label_value",
    "dist": "label_value",
    "index": "label_value",
    "linux_archive": "label_value",
    "mac_archives": "list_value",
    "mac_sit": "label_value",
    "mac_zip": "label_value",
    "options": "label_value",
    "platform_pools": "dict_value",
    "platforms": "dict_value",
    "pools": "list_value",
    "published_plugin_problems": "label_value",
    "published_plugins": "label_value",
    "replacement_trees": "list_value",
    "resource": "label_value",
    "snaps": "dict_value",
    "srcs": "list_value",
    "windows_installer": "label_value",
    "windows_zip": "label_value",
}

_SelectedValueInfo = provider(
    doc = "The labels that a `select` of an installer input gives in this configuration.",
    fields = {
        "labels": "list of string: the labels.",
        "owner": "string: the name of the target with the `select`.",
    },
)

_InputGraphInfo = provider(
    doc = "The graph of the inputs of an installer target in this configuration.",
    fields = {"names": "list of string: the names of the root and of its inputs."},
)

def _labels(value):
    """The labels in the value of an attribute. A dict has them as keys or as values, and the other side matches no target."""
    if not value:
        return []
    if type(value) == "string":
        return [value]
    if type(value) == "dict":
        return value.keys() + value.values()
    return list(value)

def _selected_value_impl(ctx):
    values = [ctx.attr.dict_value, ctx.attr.label_value, ctx.attr.list_value]
    return [_SelectedValueInfo(labels = [label for value in values for label in _labels(value)], owner = ctx.attr.owner)]

_selected_value = rule(
    doc = "Resolves one `select` of the target `owner`. The labels are strings, so Bazel does not analyze their targets.",
    implementation = _selected_value_impl,
    attrs = {
        "dict_value": attr.string_dict(),
        "label_value": attr.string(),
        "list_value": attr.string_list(),
        "owner": attr.string(mandatory = True),
    },
)

def _input_graph_impl(ctx):
    edges = {name: list(labels) for name, labels in ctx.attr.edges.items()}
    for selected in ctx.attr.selected:
        info = selected[_SelectedValueInfo]
        edges.setdefault(info.owner, []).extend(info.labels)
    names = {ctx.attr.root: True}
    level = [ctx.attr.root]
    for _ in range(len(edges) + 1):
        level = {
            label.rpartition(":")[2]: True
            for name in level
            for label in edges.get(name, [])
            if label.rpartition(":")[2] not in names
        }
        names.update(level)
    return [_InputGraphInfo(names = sorted(names))]

_input_graph = rule(
    implementation = _input_graph_impl,
    attrs = {
        "edges": attr.string_list_dict(doc = "The labels of the inputs that no `select` gives, keyed by the name of the target."),
        "root": attr.string(mandatory = True),
        "selected": attr.label_list(providers = [_SelectedValueInfo]),
    },
)

def installer_input_graph(name, root):
    """Declares the graph of the inputs of the target `root` of this package, for a test of `make_installer_inputs_test`.

    The call is the last one of the package: `native.existing_rules` gives only the targets above it.

    Args:
        name: the name of the graph target.
        root: the name of the `ide_installer_inputs` target.
    """
    rules = native.existing_rules()
    if root not in rules:
        fail("%s declares no target '%s' above the graph" % (native.package_name(), root))
    edges = {}
    selected = []
    for rule_name in list(rules.keys()):
        for attribute, value_attribute in _INPUT_ATTRIBUTES.items():
            value = rules[rule_name].get(attribute)
            if type(value) == "select":
                target = "%s_%s.%s" % (name, rule_name, attribute)
                _selected_value(name = target, owner = rule_name, tags = ["manual"], **{value_attribute: value})
                selected.append(":" + target)
            elif value:
                edges.setdefault(rule_name, []).extend(_labels(value))
    _input_graph(
        name = name,
        edges = edges,
        root = root,
        selected = selected,
        tags = ["manual"],
        visibility = ["//build:__pkg__"],
    )

def installer_selection_config(target_os = "all", target_arch = "", skip_steps = [], snaps = False):
    """The `config_settings` of an analysis test for a build with this choice of the flags of `installer_selection.bzl`."""

    # Bazel limits an analysis test with `config_settings` to 2000 dependencies. The limit keeps the tests cheap: a transition
    # of another rule has no such limit.
    return {
        str(Label("//build:installer_skip_steps")): skip_steps,
        str(Label("//build:installer_snaps")): snaps,
        str(Label("//build:installer_target_arch")): target_arch,
        str(Label("//build:installer_target_os")): target_os,
    }

def _inputs_test_impl(ctx):
    env = analysistest.begin(ctx)
    names = analysistest.target_under_test(env)[_InputGraphInfo].names
    prefix = ctx.attr.prefix + "_installer_platform_"
    platforms = [name.removeprefix(prefix) for name in names if name.startswith(prefix)]
    asserts.equals(env, sorted(ctx.attr.platforms), platforms, "platforms of the inputs")
    unselected = [name for name in names if [fragment for fragment in ctx.attr.absent if fragment in name]]
    asserts.equals(env, [], unselected, "The graph must not have an unselected input.")
    for fragment in ctx.attr.present:
        asserts.true(env, [name for name in names if fragment in name], "The graph must have a target with '%s' in its name." % fragment)
    return analysistest.end(env)

def make_installer_inputs_test(**selection):
    """An analysis test of an `installer_input_graph` for a build with the choice `selection`, see `installer_selection_config`."""
    return analysistest.make(
        _inputs_test_impl,
        attrs = {
            "absent": attr.string_list(doc = "The name fragments of the targets that the graph must not have."),
            "platforms": attr.string_list(),
            "prefix": attr.string(doc = "The prefix of the installer targets of the product.", mandatory = True),
            "present": attr.string_list(doc = "The name fragments that the graph must have. They also prove that the graph has each kind of input."),
        },
        config_settings = installer_selection_config(**selection),
    )
