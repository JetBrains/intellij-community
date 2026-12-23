"""The `dist_plugins` repository rules: the component of every plugin in every product of one repository half.

The source of each fact is the `dist_plugin_products` call in the `BUILD.bazel` file of the plugin. Two rules read them:

- `dist_plugins_scan` reads the `BUILD.bazel` file of each plugin and writes `records.json`. It runs again when one of
  these files changes.
- `dist_plugins` reads only `records.json` and `dev-build.json`, and writes `defs.bzl`. So a change of a `BUILD.bazel`
  file that changes no record loads no package again.

A problem of a record does not fail the fetch, because a failed fetch fails the load of the packages that the plan
generator needs. Each product then gets a component that fails the analysis with the messages.
"""

load(":host_platforms.bzl", "HOST_PLATFORMS")

_CALL = "dist_plugin_products("

_STRINGS = ["name", "package", "component"]
_LISTS = ["bundled", "additional", "not_updated", "platforms"]
_DICTS = ["product_components"]
_FLAGS = ["test"]

# The pseudo plugin of a product whose records have a problem.
_FAILURE_PLUGIN = "dist_plugins_failure"

def _parse_call(body, where, errors):
    """The arguments of one call as a dict. `body` is the text between the parentheses."""
    values = {}
    name = None
    key = None

    # An odd part is the text of a string literal, because no value has a quotation mark or an escape.
    for index, part in enumerate(body.split("\"")):
        if index % 2:
            if name in _STRINGS:
                values[name] = part
            elif name in _LISTS:
                values.setdefault(name, []).append(part)
            elif name in _DICTS and key == None:
                key = part
            elif name in _DICTS:
                values.setdefault(name, {})[key] = part
                key = None
            else:
                errors.append("%s: a string has no argument: %r" % (where, part))
            continue
        for token in part.replace("[", " ").replace("]", " ").replace("{", " ").replace("}", " ").split(","):
            head, equals, tail = token.partition("=")
            if not equals:
                if token.strip() not in ("", ":"):
                    errors.append("%s: the call has a value that is not a literal: %r" % (where, token.strip()))
                continue
            name = head.strip()
            if name in _FLAGS:
                values[name] = tail.strip() == "True"
            elif name not in _STRINGS + _LISTS + _DICTS:
                errors.append("%s: the call has the unknown argument %r" % (where, name))
            elif tail.strip():
                errors.append("%s: the argument %r is not a literal" % (where, name))
    return values

def parse_plugin_products(text, package, errors):
    """The records of the `dist_plugin_products` calls in the text of one `BUILD.bazel` file.

    Args:
        text: The text of the file.
        package: The label of the package, such as `//plugins/sample`.
        errors: The list that gets a message for each problem.

    Returns:
        A list of dicts with the arguments of each call. `package` always has a value.
    """
    records = []
    for part in ("\n" + text).split("\n" + _CALL)[1:]:
        body, end, _ = part.partition("\n)")
        if not end:
            # A call on one line.
            body, end, _ = part.partition(")\n")
        if not end:
            errors.append("%s: a dist_plugin_products call has no end" % package)
            continue
        record = _parse_call(body, package, errors)
        if not record.get("name"):
            errors.append("%s: a dist_plugin_products call has no name" % package)
            continue
        record.setdefault("package", package)
        records.append(record)
    return records

def plugin_packages(generated_file_list):
    """The directories with a plugin module in the text of a `bazel-generated-file-list.txt`, in the order of the file.

    A line holds a directory and the modules that the converter wrote there. A plugin module ends with `*`.
    """
    return [line.split(" ")[0] for line in generated_file_list.splitlines() if "*" in line]

def _expand_products(names, groups, products, where, errors):
    result = {}
    for name in names:
        for product in groups.get(name, [name]):
            if product not in products:
                errors.append("%s names the product or the group '%s', which dev-build.json does not have" % (where, product))
            elif product in result:
                errors.append("%s names the product '%s' twice" % (where, product))
            else:
                result[product] = None
    return result.keys()

def _component(label, record):
    if label.startswith(":"):
        label = record["package"] + label
    if "{platform}" in label:
        return {platform: label.replace("{platform}", platform) for platform in sorted(record.get("platforms", HOST_PLATFORMS))}
    return label

def plugin_tables(records, products, scan_errors = [], failure = "//:failure"):
    """Computes the plugin tables of one repository half.

    The function reads only data, so a unit test can call it.

    Args:
        records: The records of `parse_plugin_products`.
        products: The `products` of `dev-build.json`: the product key to a dict. `groups` of a product are the groups that
            have it, and `updatesPlugins` says that `DIST_UPDATE_PLUGINS` has the product.
        scan_errors: The problems that the scan found in the calls.
        failure: The label of the target that fails the analysis.

    Returns:
        A struct with `components`, `test_plugins`, `update_plugins` and `errors`. `components` maps a product key to
        `bundled` and `additional`, and each tier maps a main module to its component. A component is one label, a dict from
        host platform to label, or `struct(ij_plugin = label)` for an `ij_plugin` target. Each table is sorted. A product
        that bundles no plugin of the half has no `bundled` tier.
    """
    errors = list(scan_errors)
    groups = {}
    for product, config in products.items():
        for group in config.get("groups", []):
            if group in products:
                errors.append("The group '%s' of the product '%s' has the name of a product" % (group, product))
            groups.setdefault(group, []).append(product)

    tiers = {}
    test_plugins = {}
    not_updated = {}
    seen = {}
    for record in sorted(records, key = lambda record: record["name"]):
        plugin = record["name"]
        where = "The dist_plugin_products call of '%s'" % plugin
        if plugin in seen:
            errors.append("%s is in %s and in %s" % (where, seen[plugin], record["package"]))
            continue
        seen[plugin] = record["package"]

        # The record of a module has an alias of its `ij_plugin` target, see `jps_module.bzl`.
        label = record.get("component")
        default = _component(label, record) if label else struct(ij_plugin = "%s:%s_plugin_distribution" % (record["package"], plugin))
        own = {}
        for names, other in record.get("product_components", {}).items():
            for product in _expand_products([names], groups, products, where, errors):
                own[product] = _component(other, record)

        owners = {}
        for tier in ["bundled", "additional"]:
            for product in _expand_products(record.get(tier, []), groups, products, where, errors):
                if product in owners:
                    errors.append("%s gives two tiers to the product '%s'" % (where, product))
                    continue
                owners[product] = tier
                tiers.setdefault(product, {}).setdefault(tier, {})[plugin] = own.get(product, default)
                if record.get("test"):
                    test_plugins.setdefault(product, []).append(plugin)
        for product in own:
            if product not in owners:
                errors.append("%s has a component for the product '%s', which does not have the plugin" % (where, product))
        for product in _expand_products(record.get("not_updated", []), groups, products, where, errors):
            if owners.get(product) != "additional":
                errors.append("%s names '%s' in not_updated, and the plugin is not additional there" % (where, product))
            not_updated.setdefault(product, {})[plugin] = None

    components = {}
    for product in sorted(tiers):
        by_tier = tiers[product]
        by_tier = {tier: by_tier.get(tier, {}) for tier in ["bundled", "additional"] if tier in by_tier or tier == "additional"}
        if errors:
            # A plugin has one tier of a product. The bundled tier comes first, because every distribution composes it.
            tier = by_tier.keys()[0]
            by_tier[tier] = {_FAILURE_PLUGIN: failure} | by_tier[tier]
        components[product] = by_tier
    update_plugins = {
        product: [
            plugin
            for plugin in tiers.get(product, {}).get("additional", {})
            if plugin not in not_updated.get(product, {}) and plugin not in test_plugins.get(product, [])
        ]
        for product in sorted(products)
        if products[product].get("updatesPlugins")
    }
    return struct(
        components = components,
        test_plugins = {product: test_plugins[product] for product in sorted(test_plugins)},
        update_plugins = update_plugins,
        errors = errors,
    )

def _dist_plugins_scan_impl(rctx):
    # The list is `build/bazel-generated-file-list.txt` below the root of the half.
    file_list = rctx.path(rctx.attr.generated_file_list)
    root = file_list.dirname.dirname
    errors = []
    records = []
    for directory in plugin_packages(rctx.read(file_list, watch = "yes")) + rctx.attr.extra_packages:
        file = root.get_child(*directory.split("/")).get_child("BUILD.bazel")

        # A watch of a file that does not exist runs the rule again when the converter writes the file.
        rctx.watch(file)
        if file.exists:
            records += parse_plugin_products(rctx.read(file, watch = "no"), "//" + directory, errors)
    rctx.file("BUILD.bazel", "exports_files([\"records.json\"])\n")
    rctx.file("records.json", json.encode_indent({"errors": errors, "records": records}))

dist_plugins_scan = repository_rule(
    doc = "The `dist_plugin_products` calls of one repository half as `records.json`. Only `dist_plugins` reads it.",
    implementation = _dist_plugins_scan_impl,
    attrs = {
        "generated_file_list": attr.label(
            doc = "The `build/bazel-generated-file-list.txt` of the half, which marks each plugin module.",
            mandatory = True,
        ),
        "extra_packages": attr.string_list(
            doc = "The packages with records that the converter does not write.",
        ),
    },
)

def _dist_plugins_impl(rctx):
    data = json.decode(rctx.read(rctx.path(rctx.attr.records), watch = "yes"))
    products = json.decode(rctx.read(rctx.path(rctx.attr.dev_build), watch = "yes"))["products"]
    tables = plugin_tables(data["records"], products, scan_errors = data["errors"], failure = "@@%s//:failure" % rctx.name)
    rctx.file("BUILD.bazel", _BUILD_TEMPLATE.format(
        failure_bzl = str(Label("//build:jps_module.bzl")),
        errors = json.encode_indent(tables.errors),
    ))
    rctx.file("defs.bzl", _DEFS_TEMPLATE.format(
        components = _starlark(tables.components),
        test_plugins = _starlark(tables.test_plugins),
        update_plugins = _starlark(tables.update_plugins),
    ))

def _starlark(tables):
    """The text of a dict with one line for each second-level key."""
    lines = ["{"]
    for key, value in tables.items():
        lines.append("    %r: %r," % (key, value))
    return "\n".join(lines + ["}"])

_BUILD_TEMPLATE = """\
# Generated by the `dist_plugins` repository rule from the `dist_plugin_products` calls. Do not edit.

load("{failure_bzl}", "jps_modules_failure")

# The problems of the calls. Each product with a problem has this component, so its analysis fails.
jps_modules_failure(
    name = "failure",
    messages = {errors},
    visibility = ["//visibility:public"],
)
"""

_DEFS_TEMPLATE = """\
# Generated by the `dist_plugins` repository rule from the `dist_plugin_products` calls. Do not edit.

DIST_PLUGIN_COMPONENTS = {components}

DIST_TEST_PLUGINS = {test_plugins}

DIST_UPDATE_PLUGINS = {update_plugins}
"""

dist_plugins = repository_rule(
    doc = """The plugin tables of one repository half in `defs.bzl`.

`DIST_PLUGIN_COMPONENTS` is the component of every plugin by product key, tier and main module. `DIST_TEST_PLUGINS` is the
sorted test plugins of each product that has one. `DIST_UPDATE_PLUGINS` is the sorted update plugins of each product with
`updatesPlugins` in `dev-build.json`: the plugins of its `additional` tier without the test plugins and the plugins that
`not_updated` names. See `plugin_tables`.
""",
    implementation = _dist_plugins_impl,
    attrs = {
        "records": attr.label(
            doc = "The `records.json` of the `dist_plugins_scan` repository of the half.",
            mandatory = True,
        ),
        "dev_build": attr.label(
            doc = "The `dev-build.json` of the half.",
            mandatory = True,
        ),
    },
)
