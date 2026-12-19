"""The per-product facts that the platform set of a split distribution needs, for the community products.

A product is keyed by its `community/build/dev-build.json` key, the same key `DIST_PLANS` uses. One entry per
product whose dev launchers run from a split distribution. Data only: this file loads nothing, so a unit test can
read it without analysis. `build/dist_products.bzl` of the ultimate checkout is the twin of this file.
"""

# The platform set of each product: the name of its `intellij_platform_set_community` call in `community/build/BUILD.bazel`.
DIST_PRODUCTS = {
    "AndroidStudio": struct(platform_set = "android_studio_platform"),
    "Idea": struct(platform_set = "idea_community_platform"),
    "PyCharmCore": struct(platform_set = "pycharm_core_platform"),
}

def dist_product(product):
    """Returns the `DIST_PRODUCTS` entry of one product, or fails with the product name and this file."""
    entry = DIST_PRODUCTS.get(product)
    if entry == None:
        fail("Product '%s' has no entry in DIST_PRODUCTS (community/build/dist_products.bzl)" % product)
    return entry
