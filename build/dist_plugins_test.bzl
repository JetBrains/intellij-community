"""Tests of `parse_plugin_products` and `plugin_tables`, the logic of the `dist_plugins` repository rules."""

load("@bazel_skylib//lib:unittest.bzl", "asserts", "unittest")
load(":dist_plugins.bzl", "parse_plugin_products", "plugin_packages", "plugin_tables")
load(":host_platforms.bzl", "HOST_PLATFORMS")

_PRODUCTS = {
    "idea": {"groups": ["IDES"], "updatesPlugins": True},
    "Rider": {"groups": ["IDES"]},
    "Light": {"updatesPlugins": True},
}

_BUILD_FILE = """load("//build:dist_plugin_products.bzl", "dist_plugin_products")

# dist_plugin_products(name = "intellij.comment")
### auto-generated section `products intellij.sample` start
dist_plugin_products(
    name = "intellij.sample",
    additional = ["Light"],
    bundled = [
        "IDES",
    ],
    component = ":intellij.sample_{platform}_component",
    not_updated = ["Light"],
    platforms = ["windows_x64"],
    product_components = {
        "Rider": "//other:c",
    },
    test = True,
)
### auto-generated section `products intellij.sample` end

jvm_library(
    name = "sample",
)
"""

_SAMPLE = {
    "name": "intellij.sample",
    "additional": ["Light"],
    "bundled": ["IDES"],
    "component": ":intellij.sample_{platform}_component",
    "not_updated": ["Light"],
    "platforms": ["windows_x64"],
    "product_components": {"Rider": "//other:c"},
    "test": True,
    "package": "//plugins/sample",
}

def _parse_test_impl(ctx):
    env = unittest.begin(ctx)
    errors = []
    asserts.equals(env, [_SAMPLE], parse_plugin_products(_BUILD_FILE, "//plugins/sample", errors))
    asserts.equals(env, [], errors)

    # Another package can state the component package.
    foreign = "dist_plugin_products(\n    name = \"a\",\n    package = \"@community//a\",\n)\n"
    asserts.equals(env, [{"name": "a", "package": "@community//a"}], parse_plugin_products(foreign, "//build/x", errors))
    asserts.equals(env, [], errors)
    return unittest.end(env)

parse_test = unittest.make(_parse_test_impl)

def _parse_errors_test_impl(ctx):
    env = unittest.begin(ctx)
    for text, message in {
        "dist_plugin_products(\n    bundled = [\"idea\"],\n)\n": "//p: a dist_plugin_products call has no name",
        "dist_plugin_products(\n    name = \"a\",\n    other = \"b\",\n)\n": "//p: the call has the unknown argument \"other\"",
        "dist_plugin_products(\n    name = \"a\",\n    bundled = PRODUCTS,\n)\n": "//p: the argument \"bundled\" is not a literal",
        "dist_plugin_products(\n    name = \"a\",\n": "//p: a dist_plugin_products call has no end",
    }.items():
        errors = []
        parse_plugin_products(text, "//p", errors)
        asserts.equals(env, message, errors[0] if errors else None)
    return unittest.end(env)

parse_errors_test = unittest.make(_parse_errors_test_impl)

def _tables_test_impl(ctx):
    env = unittest.begin(ctx)
    tables = plugin_tables([
        {"name": "z", "package": "//z", "bundled": ["idea"], "additional": ["Light"], "not_updated": ["Light"]},
        {"name": "t", "package": "//t", "additional": ["idea"], "component": ":t", "test": True},
        {"name": "b", "package": "//b", "additional": ["idea", "Light"], "component": ":b_{platform}"},
        {"name": "a", "package": "//a", "bundled": ["IDES"], "component": "//d:a", "product_components": {"Rider": ":r"}},
    ], _PRODUCTS)
    platforms = {platform: "//b:b_" + platform for platform in HOST_PLATFORMS}
    z = struct(ij_plugin = "//z:z_plugin_distribution")
    asserts.equals(env, [], tables.errors)
    asserts.equals(env, {
        "Light": {"additional": {"b": platforms, "z": z}},
        "Rider": {"bundled": {"a": "//a:r"}, "additional": {}},
        "idea": {"bundled": {"a": "//d:a", "z": z}, "additional": {"b": platforms, "t": "//t:t"}},
    }, tables.components)

    # A Starlark dict equality ignores the order.
    asserts.equals(env, ["a", "z"], tables.components["idea"]["bundled"].keys())
    asserts.equals(env, {"idea": ["t"]}, tables.test_plugins)
    asserts.equals(env, {"Light": ["b"], "idea": ["b"]}, tables.update_plugins)
    return unittest.end(env)

tables_test = unittest.make(_tables_test_impl)

def _table_errors_test_impl(ctx):
    env = unittest.begin(ctx)
    good = {"name": "a", "package": "//a", "bundled": ["idea"]}
    for record, message in [
        ({"name": "b", "package": "//b", "bundled": ["Unknown"]}, "names the product or the group 'Unknown', which dev-build.json does not have"),
        ({"name": "b", "package": "//b", "bundled": ["IDES", "idea"]}, "names the product 'idea' twice"),
        ({"name": "b", "package": "//b", "bundled": ["idea"], "additional": ["IDES"]}, "gives two tiers to the product 'idea'"),
        ({"name": "a", "package": "//b", "bundled": ["idea"]}, "is in //a and in //b"),
        ({"name": "b", "package": "//b", "bundled": ["idea"], "product_components": {"Light": ":c"}}, "has a component for the product 'Light', which does not have the plugin"),
        ({"name": "b", "package": "//b", "bundled": ["idea"], "not_updated": ["idea"]}, "names 'idea' in not_updated, and the plugin is not additional there"),
    ]:
        tables = plugin_tables([good, record], _PRODUCTS)
        asserts.true(env, len(tables.errors) == 1 and tables.errors[0].endswith(message), "%s: %s" % (message, tables.errors))

        # The product stays in the table, and its analysis fails.
        asserts.equals(env, "//:failure", tables.components["idea"]["bundled"]["dist_plugins_failure"])
    asserts.equals(env, ["scan"], plugin_tables([good], _PRODUCTS, scan_errors = ["scan"]).errors)
    return unittest.end(env)

table_errors_test = unittest.make(_table_errors_test_impl)

def _plugin_packages_test_impl(ctx):
    env = unittest.begin(ctx)
    asserts.equals(env, ["b", "c/d"], plugin_packages("a intellij.a\nb intellij.b*\nc/d intellij.c intellij.d*\n"))
    return unittest.end(env)

plugin_packages_test = unittest.make(_plugin_packages_test_impl)

def dist_plugins_test_suite(name):
    unittest.suite(name, parse_test, parse_errors_test, tables_test, table_errors_test, plugin_packages_test)
