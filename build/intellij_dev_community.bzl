"""The split distributions and launchers of the community products.

The file binds `intellij_dist_declarations` to the generated tables of the community half and re-exports its
macros. `build/intellij_dev_ultimate.bzl` of the ultimate checkout is the twin of this file.
"""

load("//build/dist-content:defs.bzl", "DIST_PLUGIN_COMPONENTS")
load(":component_names.bzl", "PLATFORM_LIB_COMPONENT", "PLATFORM_RUNTIME_MODULE_REPOSITORY_COMPONENT")
load(":dist_module_sets.bzl", "DIST_MODULE_SETS")
load(":dist_plan.bzl", "DIST_APPLICATION_INFOS", "DIST_CASE_SAFE_NAMES", "DIST_COMPONENT_INPUTS", "DIST_PLANS", "DIST_PLATFORM_JAR_ORDERS")
load(":dist_product.bzl", "product_mode")
load(":dist_products.bzl", "DIST_PRODUCTS", "dist_product")
load(":intellij_dist_declarations.bzl", "intellij_dist_declarations")
load(":packed_labels.bzl", "packed_labels")

def _platform_lib_payload(product):
    return packed_labels(DIST_COMPONENT_INPUTS, DIST_MODULE_SETS, product, product_mode(product))

# The class file check of the distributions of each product that has rules.
_CLASS_FILE_CHECK = struct(
    checker = "//build/dist-tools/bins/dist-installer:dist-installer",
    rules = {
        "Idea": [
            "//build/class-file-rules:platform.json",
            "//build/class-file-rules:idea-community.json",
        ],
    },
)

# The generated tables of the community half, which the shared declarations read. The community half has no hook:
# no community launcher changes its flags, and none has a before-run step.
_DECLARATIONS = intellij_dist_declarations(struct(
    plans = DIST_PLANS,
    case_safe_names = DIST_CASE_SAFE_NAMES,
    application_infos = DIST_APPLICATION_INFOS,
    platform_jar_orders = DIST_PLATFORM_JAR_ORDERS,
    component_inputs = DIST_COMPONENT_INPUTS,
    plugin_components = DIST_PLUGIN_COMPONENTS,
    product = dist_product,
    platform_lib_component = PLATFORM_LIB_COMPONENT,
    runtime_module_repository_component = PLATFORM_RUNTIME_MODULE_REPOSITORY_COMPONENT,
    platform_lib_payload = _platform_lib_payload,
    collector = "//build:dist_packed_jars",
    composer = "//build:dist_composer",
    build_package = "//build",
    product_package = lambda _product: "//build",
    product_mode = product_mode,
    launcher_jvm_flags = None,
    check_before_run = None,
    community = None,
    class_file_check = _CLASS_FILE_CHECK,
))

# The platform set of one split product. See `platform_set` in `intellij_dist_declarations.bzl`.
intellij_platform_set_community = _DECLARATIONS.platform_set

# The platform component labels of one split product, for a distribution declared outside `build/BUILD.bazel`.
dist_platform_components = _DECLARATIONS.platform_components

# Assembles the distribution of a product as a Bazel output, for the installers. Bazel names the symbolic macro after this global.
intellij_components_dist_community = _DECLARATIONS.components_dist

# Fails at load time when the generated plan cannot serve a launcher.
dev_run_configuration_check_plan = _DECLARATIONS.check_plan

# The rows of `DEV_RUN_CONFIGURATIONS` grouped by the distribution that their `distribution` field names.
dev_run_distribution_groups = _DECLARATIONS.distribution_groups

# The launchers of `DEV_RUN_CONFIGURATIONS`, the rows the plan generator writes into `dev_server_run_configurations.bzl`.
intellij_dev_run_configurations = _DECLARATIONS.run_configurations

# One dev launcher written by hand over a distribution of its own. Bazel names the symbolic macro after this global.
intellij_dev_run_configuration = _DECLARATIONS.run_configuration

# A `dist_build_test` that builds some rows.
intellij_dev_launch_assembles_test = _DECLARATIONS.launch_assembles_test
