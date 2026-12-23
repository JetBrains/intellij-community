"""The descriptor and the application info targets of the products, `dist-product-descriptors`, from the product files."""

load("//platform/build-scripts/bazel-rules:dist_embedded_product_descriptor.bzl", "dist_embedded_product_descriptor")
load("//platform/build-scripts/bazel-rules:dist_frontend_application_info.bzl", "dist_frontend_application_info")
load("//platform/build-scripts/bazel-rules:dist_product_descriptor.bzl", "dist_product_application_info", "dist_product_descriptor")

_FRONTEND_SUFFIX = "JetBrainsClient"

# The fields of the content that `dist_embedded_product_descriptor` takes. A plugin embeds the content of the frontend without
# the refusals and the scrambling of the frontend product.
_EMBEDDED_FIELDS = [
    "aliases",
    "content_module_loading",
    "content_module_required_if_available",
    "content_modules",
    "descriptors",
    "includes",
    "library_descriptors",
    "loading_overrides",
    "module_descriptors",
    "module_sets",
    "private_content_modules",
]

# The fields of the content that `dist_product_descriptor` takes.
_DESCRIPTOR_FIELDS = _EMBEDDED_FIELDS + ["main_module", "refused_content_modules", "scrambled_content_modules"]

def _attributes(content, names):
    return {name: getattr(content, name) for name in names if hasattr(content, name)}

def dist_product_descriptor_targets(contents, application_infos, case_safe_names, module_set_table, embedded_main_module = None, baseline_product = None):
    """Declares the generated entries of the application-info module jar of each product.

    `<product>_product_descriptor` resolves the product descriptor, and `<product>_application_info` replaces the markers of
    the application info. The other targets belong to `embedded_main_module`: one embedded product descriptor for each
    frontend content with `embedded`, and one frontend application info for each IDE with a frontend product.

    Args:
        contents: `DIST_PRODUCT_CONTENTS` of the half.
        application_infos: `DIST_APPLICATION_INFOS` of the half.
        case_safe_names: `DIST_CASE_SAFE_NAMES` of the half.
        module_set_table: `DIST_MODULE_SETS` of the half.
        embedded_main_module: The module that packs the embedded frontend, or `None` for a half without frontends.
        baseline_product: The IDE whose embedded targets have no product suffix.
    """
    for product, content in contents.items():
        name = case_safe_names.get(product, product)
        dist_product_descriptor(
            name = name + "_product_descriptor",
            module_set_table = module_set_table,
            **_attributes(content, _DESCRIPTOR_FIELDS)
        )
        info = application_infos[product]
        dist_product_application_info(
            name = name + "_application_info",
            product_code = info.product_code,
            replacements = getattr(info, "replacements", []),
            source = info.source,
        )
        if hasattr(content, "embedded"):
            ide = product.removesuffix(_FRONTEND_SUFFIX)
            attributes = _attributes(content, _EMBEDDED_FIELDS)
            attributes["module_descriptors"] = attributes.get("module_descriptors", []) + getattr(content.embedded, "module_descriptors", [])
            dist_embedded_product_descriptor(
                main_module = embedded_main_module,
                module_set_table = module_set_table,
                product = None if ide == baseline_product else ide,
                separate_jar = getattr(content.embedded, "separate_jar", []),
                **attributes
            )
    for frontend, info in application_infos.items():
        # A frontend of a plugin has the name of no IDE, and it reads the application info of the frontend of its IDE.
        ide = frontend.removesuffix(_FRONTEND_SUFFIX)
        if ide != frontend and ide in application_infos:
            dist_frontend_application_info(
                client_application_info = info.source,
                main_module = embedded_main_module,
                product = None if ide == baseline_product else ide,
                product_application_info = application_infos[ide].source,
            )
