"""The plugin tables of the community products. Each fact is in the `dist_plugin_products` call of a plugin.

- `DIST_PLUGIN_COMPONENTS`: the component of every plugin by product key, tier and main module.
- `DIST_UPDATE_PLUGINS`: the plugins that the updater and the installer build of a product publish.
"""

load(
    "@dist_plugins_community//:defs.bzl",
    _DIST_PLUGIN_COMPONENTS = "DIST_PLUGIN_COMPONENTS",
    _DIST_UPDATE_PLUGINS = "DIST_UPDATE_PLUGINS",
)

DIST_PLUGIN_COMPONENTS = _DIST_PLUGIN_COMPONENTS
DIST_UPDATE_PLUGINS = _DIST_UPDATE_PLUGINS
