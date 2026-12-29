"""The pools and the index of the plugins that the installers of a product publish."""

load("//platform/build-scripts/bazel-rules:context_plugin_dir.bzl", "context_plugin_dir")
load(":dist_product.bzl", "product_mode")
load(":host_platforms.bzl", "HOST_PLATFORMS")
load(":installer_selection.bzl", "selected_by_platform")
load(":published_plugin_rules.bzl", "installer_plugin_index")

def _host_condition(platform):
    return Label("//build:host_" + platform)

def _pool_plugins(module, component):
    """The `plugins` of the pool of `module`: its component, or a `select` over the host platforms for a dict."""
    if type(component) != "dict":
        return [component]
    return select(
        {_host_condition(platform): [label] for platform, label in component.items()},
        no_match_error = "The plugin '%s' has no component for the target platform" % module,
    )

def plugin_pool(name, module, component, product, platform = None):
    """The `context_plugin_dir` `name` of `module` in the mode of `product`: its component, the component of `platform`, or a
    host `select`."""
    ij_plugin = type(component) == "struct"
    if platform != None:
        plugins = [component[platform]]
    elif ij_plugin:
        plugins = []
    else:
        plugins = _pool_plugins(module, component)
    context_plugin_dir(
        name = name,
        plugins = plugins,
        ij_plugins = [component.ij_plugin] if ij_plugin else [],
        stamp_class = product_mode(product),
        tags = ["manual"],
    )

def _host_variant_platform(component, platform):
    """The platform of `component` whose variant a host of `platform` publishes: its own, else one of the same architecture.

    A plugin of one OS, such as a look and feel, has no component for a host of another OS. Its installers still publish
    one zip, so such a host takes the variant of the same architecture, else the first platform of the component.
    """
    if platform in component:
        return platform
    arch = platform.rpartition("_")[2]
    same_arch = [candidate for candidate in sorted(component) if candidate.rpartition("_")[2] == arch]
    return (same_arch or sorted(component))[0]

def installer_plugin_index_targets(
        name,
        product,
        modules,
        components,
        per_platform,
        host_variant,
        neutral,
        own_pool_modules,
        pool_modules = [],
        scrambled = {},
        scrambled_pools_condition = None,
        community_only = False):
    """Declares `<name>_installer_plugin_index` and `<name>_installer_plugin_pools` for an installer product.

    The index holds each plugin of `modules`. A plugin of `per_platform` gets a pool of each platform. A plugin of `neutral`
    also gets the pool `<name>_installer_neutral_<main module>` of its published variant, which every installer publishes. For
    a plugin that is not per platform, that pool is its only pool: the published variant is its layout without the platform
    content. A plugin of `host_variant` whose component misses a host platform gets the pool
    `<name>_installer_host_variant_<main module>`, see `_host_variant_platform`. The index and the pools hold a pool of one
    platform only when the build selects that platform, see `installer_selection.bzl`.

    Args:
        name: the prefix of the target names.
        product: the `build/dev-build.json` key of the product.
        modules: the main modules of the published plugins.
        components: the component of each plugin, by main module.
        per_platform: `installer_per_platform_plugins` of the plan.
        host_variant: `installer_host_variant_plugins` of the plan.
        neutral: `installer_neutral_plugins` of the plan.
        own_pool_modules: the plugins that get the pool `<name>_plugin_<main module>` here.
        pool_modules: the plugins whose pool `<name>_plugin_<main module>` the package declares already.
        scrambled: the plugins of `pool_modules` that ZKM scrambles, each with the pool of its scrambled jars.
        scrambled_pools_condition: the condition of a build that does not scramble. It takes the pools of the plain jars.
        community_only: whether a pool with a component outside this repository fails.
    """
    pools = []
    scrambled_pools = []
    platform_pools = {}
    for module in modules:
        component = components[module]
        pool = "%s_plugin_%s" % (name, module)
        if module in per_platform:
            if type(component) != "dict":
                fail("%s publishes %s once per platform, and its component is not per platform" % (product, module))
            for platform in component:
                plugin_pool(name = "%s_%s" % (pool, platform), module = module, component = component, product = product, platform = platform)
                platform_pools.setdefault(platform, []).append(":%s_%s" % (pool, platform))
            if module in neutral:
                neutral_pool = "%s_installer_neutral_%s" % (name, module)
                plugin_pool(name = neutral_pool, module = module, component = neutral[module], product = product)
                pools.append(":" + neutral_pool)
        elif module in neutral:
            neutral_pool = "%s_installer_neutral_%s" % (name, module)
            plugin_pool(name = neutral_pool, module = module, component = neutral[module], product = product)
            pools.append(":" + neutral_pool)
        elif module in host_variant and type(component) == "dict" and [platform for platform in HOST_PLATFORMS if platform not in component]:
            host_variant_pool = "%s_installer_host_variant_%s" % (name, module)
            context_plugin_dir(
                name = host_variant_pool,
                plugins = select({
                    _host_condition(platform): [component[_host_variant_platform(component, platform)]]
                    for platform in HOST_PLATFORMS
                }),
                stamp_class = product_mode(product),
                tags = ["manual"],
            )
            pools.append(":" + host_variant_pool)
        elif module in own_pool_modules:
            plugin_pool(name = pool, module = module, component = component, product = product)
            pools.append(":" + pool)
        elif module in scrambled:
            if module not in pool_modules:
                fail("%s scrambles %s, which has no pool" % (product, module))
            scrambled_pools.append((":" + pool, scrambled[module]))
        elif module in pool_modules:
            pools.append(":" + pool)
        else:
            fail("The installers of %s publish %s, which has no pool: it is an excluded or a test plugin" % (product, module))

    if scrambled_pools:
        pools = pools + select({
            scrambled_pools_condition: [plain for plain, _ in scrambled_pools],
            "//conditions:default": [scrambled_pool for _, scrambled_pool in scrambled_pools],
        })
    installer_plugin_index(
        name = name + "_installer_plugin_index",
        community_only = community_only,
        pools = pools,
        platform_pools = selected_by_platform(
            {platform: {pool: platform for pool in platform_pools[platform]} for platform in platform_pools},
            empty = {},
        ),
        tags = ["manual"],
    )
    native.filegroup(
        name = name + "_installer_plugin_pools",
        srcs = pools + selected_by_platform(platform_pools, empty = []),
        tags = ["manual"],
    )
