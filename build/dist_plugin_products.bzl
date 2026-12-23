"""The record of a plugin in the distributions: the products that have the plugin, and its component.

The record is in the `BUILD.bazel` file of the plugin, so a change of one plugin changes no file of another plugin. The
`dist_plugins` repository rules read the records of all plugins and compute `DIST_PLUGIN_COMPONENTS`, see `dist_plugins.bzl`.
"""

def dist_plugin_products(
        name,  # @unused
        bundled = [],
        additional = [],
        package = None,  # @unused
        component = None,  # @unused
        platforms = [],  # @unused
        product_components = {},  # @unused
        not_updated = [],  # @unused
        test = False):  # @unused
    """States the products that have a plugin. It declares no target.

    `bazel run //platform/buildScripts:plugin-model-tool` writes each call. The `dist_plugins_scan` repository rule reads
    the text of the call, so each value is a literal and no string has a quotation mark.

    A product is a key of `build/dev-build.json`, or a group that the `groups` of the products in that file state.

    A component label can have the placeholder `{platform}`. It then stands for one component for each host platform.
    A label that starts with `:` is in `package`.

    Args:
        name: The main module of the plugin.
        bundled: The products that bundle the plugin.
        additional: The products that have a component of the plugin and do not bundle it.
        package: The package of the component. The default is the package of the call.
        component: The label of the component. The default is the `ij_plugin` target of the plugin.
        platforms: The host platforms of `{platform}`. The default is every host platform.
        product_components: The label of the component in each product or group that has another component.
        not_updated: The products that keep the additional plugin out of `DIST_UPDATE_PLUGINS`.
        test: Whether the plugin is a Product DSL test plugin. A test plugin is in no `DIST_UPDATE_PLUGINS` list.
    """
    if not bundled and not additional:
        fail("The plugin has no product")
