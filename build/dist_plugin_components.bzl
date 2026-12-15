"""Expands the compact component tables that the plan generator writes into `DIST_PLUGIN_COMPONENTS`.

Data only: this file loads only the host platforms, so a unit test can read it without analysis.
"""

load(":host_platforms.bzl", "HOST_PLATFORMS")

# The tiers that a product of the compact tables can state, in the order of `DIST_PLUGIN_COMPONENTS`.
_TIERS = ["bundled", "additional"]

def _platform_labels(stem):
    return {platform: "%s_%s_component" % (stem, platform) for platform in sorted(HOST_PLATFORMS)}

def _check_overrides(table_name, overrides, products):
    for product, components in overrides.items():
        tiers = products.get(product)
        if tiers == None:
            fail("%s names the product '%s', which products does not have" % (table_name, product))
        main_modules = {main_module: True for main_modules in tiers.values() for main_module in main_modules}
        for main_module in components:
            if main_module not in main_modules:
                fail("%s names the plugin '%s' of '%s', which no tier of that product has" % (table_name, main_module, product))

def plugin_components(labels, platform_stems, products, product_labels = {}, product_platform_stems = {}, ij_plugin_labels = {}):
    """Returns `DIST_PLUGIN_COMPONENTS`: the component of every plugin by product key, tier and main module.

    Most plugins have one component in every product, so the tables state it once per plugin. A product states only
    the main modules of each tier, in tier order. The bundled tier is in composition order. An override table states
    the component of a plugin in one product when it differs.

    The value of a plugin in the result is one label, a dict from host platform to label, or
    `struct(ij_plugin = label)` for a component that is the `ij_plugin` target of the plugin. A consumer gives the
    label of such a struct to an attribute without the stamp class transition. A platform stem `<package>:<stem>`
    stands for the label `<package>:<stem>_<platform>_component` of each `HOST_PLATFORMS` entry, in sorted order.

    Args:
        labels: the main module to the label of the component of every product, or to a dict from host platform to
            label.
        platform_stems: the main module to the platform stem of the component of every product.
        products: the product key to its tiers, `bundled` and `additional`, in this order. A tier is a list of main
            modules. A product states only the tiers that the result has for it.
        product_labels: the product key to the main module to a label or a dict, for a plugin whose component in that
            product differs.
        product_platform_stems: the product key to the main module to a platform stem, for a plugin whose component
            in that product differs.
        ij_plugin_labels: the main module to the label of its `ij_plugin` target, for a plugin whose component in
            every product is that target. No other table of every product names such a plugin. The result gives the
            label as `struct(ij_plugin = label)`.

    Returns:
        The product key to the tier to the main module to the value, in the order of `products`.
    """
    _check_overrides("product_labels", product_labels, products)
    _check_overrides("product_platform_stems", product_platform_stems, products)
    for main_module in ij_plugin_labels:
        if main_module in labels or main_module in platform_stems:
            fail("ij_plugin_labels names the plugin '%s', which labels or platform_stems also names" % main_module)
    result = {}
    for product, tiers in products.items():
        own_labels = product_labels.get(product, {})
        own_platform_stems = product_platform_stems.get(product, {})
        expanded = {}
        for tier, main_modules in tiers.items():
            if tier not in _TIERS:
                fail("The product '%s' states the tier '%s', which is not one of %s" % (product, tier, _TIERS))
            components = {}
            for main_module in main_modules:
                if main_module in components:
                    fail("The tier '%s' of '%s' names the plugin '%s' twice" % (tier, product, main_module))
                if main_module in own_labels:
                    components[main_module] = own_labels[main_module]
                elif main_module in own_platform_stems:
                    components[main_module] = _platform_labels(own_platform_stems[main_module])
                elif main_module in labels:
                    components[main_module] = labels[main_module]
                elif main_module in platform_stems:
                    components[main_module] = _platform_labels(platform_stems[main_module])
                elif main_module in ij_plugin_labels:
                    components[main_module] = struct(ij_plugin = ij_plugin_labels[main_module])
                else:
                    fail("The tier '%s' of '%s' names the plugin '%s', which no table gives a component" % (tier, product, main_module))
            expanded[tier] = components
        result[product] = expanded
    return result

def update_plugins(components, not_updated):
    """Returns `DIST_UPDATE_PLUGINS`: the update plugins of each updater product, sorted.

    The update plugins of a product are the plugins of its `additional` tier that `not_updated` does not name. So the
    generator states only the plugins of that tier that the product does not update.

    Args:
        components: `DIST_PLUGIN_COMPONENTS`.
        not_updated: the updater product key to the main modules of its `additional` tier that are not update plugins.
            An updater product without such a plugin has an empty list.

    Returns:
        The updater product key to the sorted main modules of its update plugins, in the order of `not_updated`.
    """
    result = {}
    for product, main_modules in not_updated.items():
        tiers = components.get(product)
        if tiers == None:
            fail("not_updated names the product '%s', which DIST_PLUGIN_COMPONENTS does not have" % product)
        additional = tiers.get("additional", {})
        for main_module in main_modules:
            if main_module not in additional:
                fail("not_updated names the plugin '%s' of '%s', which its additional tier does not have" % (main_module, product))
        excluded = {main_module: True for main_module in main_modules}
        result[product] = sorted([main_module for main_module in additional if main_module not in excluded])
    return result
