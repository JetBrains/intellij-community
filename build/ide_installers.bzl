"""The Bazel inputs of the installers of the community products, for a build of a checkout of this repository alone.

`ide_installer_declarations.bzl` describes the inputs. This file binds its macro to the tables of the community half. The
monorepo has its own inputs of the same products in `//build/dist-products/community`: its installers have JetBrains
signatures.
"""

load("//build/dist-content:defs.bzl", "DIST_PLUGIN_COMPONENTS", "DIST_UPDATE_PLUGINS")
load(":dist_plan.bzl", "DIST_APPLICATION_INFOS", "DIST_PLANS")
load(":ide_installer_declarations.bzl", "ide_installer_declarations", "installer_target_prefix")
load(":intellij_dev_community.bzl", "dist_platform_components", "intellij_components_dist_community", "intellij_platform_set_community")
load(":published_plugin_rules.bzl", "ide_published_plugins")
load(":published_plugins.bzl", "installer_plugin_index_targets")

# The package that declares the installer inputs of each product.
_PRODUCT_PACKAGES = {
    "Idea": "//build/dist-products/idea",
    "PyCharmCore": "//python/build/dist",
}

def _application_info(product):
    info = DIST_APPLICATION_INFOS[product]
    return struct(source = info.source, host = getattr(info, "host", None))

_DECLARATIONS = ide_installer_declarations(struct(
    plans = DIST_PLANS,
    application_info = _application_info,
    product_package = lambda product: _PRODUCT_PACKAGES[product],
    platform_set = intellij_platform_set_community,
    platform_components = dist_platform_components,
    components_dist = intellij_components_dist_community,
    dependencies = [
        "//build:dependencies/dependencies.properties",
        "//build:dependencies/runtime.properties",
    ],
))

def _published_plugins(product, visibility):
    """Declares the published plugins of the installers of `product`, the ones of `DIST_UPDATE_PLUGINS`, and returns their label."""
    prefix = installer_target_prefix(DIST_PLANS, product)
    plan = DIST_PLANS[product]
    modules = DIST_UPDATE_PLUGINS[product]
    installer_plugin_index_targets(
        name = prefix,
        components = DIST_PLUGIN_COMPONENTS[product]["additional"],
        host_variant = plan.installer_host_variant_plugins,
        modules = modules,
        neutral = getattr(plan, "installer_neutral_plugins", {}),
        own_pool_modules = modules,
        per_platform = plan.installer_per_platform_plugins,
        product = product,
    )
    name = prefix + "_installer_published_plugins"
    ide_published_plugins(
        name = name,
        index = ":%s_installer_plugin_index" % prefix,
        pools = ":%s_installer_plugin_pools" % prefix,
        product_code = plan.launch.model["productCode"],
        tags = ["manual"],
        visibility = visibility,
    )
    return ":" + name

def ide_installer_targets(product, publish_plugins = False, visibility = None, **kwargs):
    """Declares the installer inputs of one product in the package of `_PRODUCT_PACKAGES`.

    Args:
        product: the `build/dev-build.json` key of the product.
        publish_plugins: whether the build publishes the plugins that the product does not bundle.
        visibility: the visibility of the inputs targets and of the targets that they name.
        **kwargs: the other arguments of `ide_installer_targets` of `ide_installer_declarations`.
    """
    _DECLARATIONS.ide_installer_targets(
        product = product,
        published_plugins = _published_plugins(product, visibility) if publish_plugins else None,
        visibility = visibility,
        **kwargs
    )
