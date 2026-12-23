"""Produces the generated entries of the application-info module jar of a product from declared files.

`dist_product_descriptor` resolves the product descriptor, `META-INF/plugin.xml` or `META-INF/<prefix>Plugin.xml`, and
the prefix of `plugins/plugin-classpath.txt`. The descriptor writer composes the product content from the rows that the
macro derives from the module-set table, see `dist_product_content.bzl`.
`dist_product_application_info` replaces the product markers of `idea/<prefix>ApplicationInfo.xml`, and stamps the build
number and the build date of an installer build. Every product has this target. The generator writes the targets into
`//build/dist-product-descriptors`, and `dist_platform_jar` patches their outputs into the jar.
"""

load("@rules_java//java:defs.bzl", "JavaInfo")
load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":dist_build_date.bzl", "IDE_BUILD_DATE_ATTR", "ide_build_date_in_seconds")
load(":dist_embedded_product_descriptor.bzl", "add_product_content_args", "declared_descriptors")
load(":dist_product_content.bzl", "descriptor_rows", "product_content_attributes")
load(":dist_tool_info.bzl", "dist_tool_inputs")

def _dist_product_descriptor_impl(ctx):
    declared = declared_descriptors(ctx)
    output = ctx.actions.declare_file(ctx.label.name + ".xml")
    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("--flagfile=%s", use_always = True)
    args.add("--product-descriptor")
    args.add(output, format = "--out=%s")
    args.add(ctx.attr.main_module, format = "--main-module=%s")
    add_product_content_args(ctx, args)
    args.add_all(declared.descriptor_args, format_each = "--descriptor=%s")
    args.add_all(declared.descriptor_jar_args, format_each = "--descriptor-in-jar=%s")
    args.add_all(ctx.attr.refused_content_modules, format_each = "--refused-content-module=%s")
    args.add_all(ctx.attr.scrambled_content_modules, format_each = "--scrambled-content-module=%s")
    args.add(ctx.outputs.plugin_classpath_prefix, format = "--plugin-classpath-prefix=%s")
    args.add(ctx.outputs.classpath_descriptor, format = "--classpath-descriptor=%s")
    ctx.actions.run(
        mnemonic = "DistProductDescriptor",
        inputs = declared.inputs,
        outputs = [output, ctx.outputs.plugin_classpath_prefix, ctx.outputs.classpath_descriptor],
        executable = ctx.executable._resolver,
        tools = dist_tool_inputs(ctx.attr._resolver),
        arguments = [args],
        progress_message = "Resolving the product descriptor of %{label}",
    )
    return [DefaultInfo(files = depset([output]))]

_dist_product_descriptor = rule(
    doc = """Resolves the product descriptor, and writes the prefix of `plugins/plugin-classpath.txt` from it.

The prefix is a predeclared output, `<name>.plugin-classpath-prefix`, so a component names it by its label. So is the
descriptor of that prefix alone, `<name>.classpath.xml`: the core plugin descriptor of the runtime module repository.""",
    implementation = _dist_product_descriptor_impl,
    outputs = {
        "plugin_classpath_prefix": "%{name}.plugin-classpath-prefix",
        "classpath_descriptor": "%{name}.classpath.xml",
    },
    attrs = {
        "aliases": attr.string_list(
            doc = "The plugin ids of the `<module value>` rows: the product aliases and the set aliases, sorted.",
        ),
        "includes": attr.string_list(
            doc = "The deprecated includes as `<kind>=<href>`, in order. The kind is `required` or `optional`.",
        ),
        "content_rows": attr.string_list(
            doc = "The rows of the module-set content block in walk order: `name[;loading=<rule>][;required-if-available=<module>]`.",
        ),
        "additional_rows": attr.string_list(
            doc = "The rows of the additional modules in order. A row without a namespace adds `;private` after the name.",
        ),
        "main_module": attr.string(
            mandatory = True,
            doc = "The application-info module, which names the product in a failure.",
        ),
        "descriptors": attr.label_keyed_string_dict(
            allow_files = [".xml"],
            doc = "Exact descriptor inputs keyed by target and valued by resolver load path.",
        ),
        "library_descriptors": attr.label_keyed_string_dict(
            providers = [[JavaInfo]],
            doc = "Ordered runtime jar containers valued by space-separated resolver load paths.",
        ),
        "module_model_files": attr.label_keyed_string_dict(
            allow_files = True,
            doc = """The `<module>_model_files` group of each additional module and of each set member, valued by the module name.

The rule adds the `<module>.xml` of each group as a row at the load path `<module>.xml`, see `module_descriptor_rows`.""",
        ),
        "refused_content_modules": attr.string_list(
            doc = "The optional content modules that the content module filter of the product refuses.",
        ),
        "scrambled_content_modules": attr.string_list(
            doc = "The content modules that the product scrambles. Their `<module/>` elements get no descriptor.",
        ),
        "_resolver": attr.label(
            default = "//platform/build-scripts/bazel-rules:plugin_descriptor_writer",
            executable = True,
            cfg = "exec",
        ),
    },
)

def _dist_product_application_info_impl(ctx):
    # `ide_build_number_file` gives the checked-in `build.txt` without the flag, and a written file with it.
    build_number = ctx.file._build_number_file if not ctx.file._build_number_file.is_source else None
    build_date = ide_build_date_in_seconds(ctx.attr._build_date)
    if not ctx.attr.replacements and not build_number and not build_date:
        # The source itself, so the jar of a product without replacements keeps its action key in a dev build.
        return [DefaultInfo(files = depset([ctx.file.source]))]
    output = ctx.actions.declare_file(ctx.label.name + ".xml")
    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("--flagfile=%s", use_always = True)
    args.add("--stamp-application-info")
    args.add(output, format = "--out=%s")
    args.add(ctx.file.source, format = "--source=%s")
    args.add_all(ctx.attr.replacements, format_each = "--replacement=%s")
    inputs = [ctx.file.source]
    if build_number:
        args.add(build_number, format = "--build-number=%s")
        args.add(ctx.attr.product_code, format = "--product-code=%s")
        inputs.append(build_number)
    if build_date:
        args.add(build_date, format = "--build-date-seconds=%s")
    ctx.actions.run(
        mnemonic = "DistProductApplicationInfo",
        inputs = inputs,
        outputs = [output],
        executable = ctx.executable._resolver,
        tools = dist_tool_inputs(ctx.attr._resolver),
        arguments = [args],
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Replacing the product markers of the application info of %{label}",
    )
    return [DefaultInfo(files = depset([output]))]

_dist_product_application_info = rule(
    doc = """Replaces the markers of `ProductProperties.appInfoXmlReplacements` in the application info.

An installer build sets `ide_build_number` and `ide_build_date_in_seconds`, and the action stamps them as
`computeAppInfoXml` does. Without the flags, the markers of the build number and the build date stay. The run time reads
the build number from `build.txt` then. A product without replacements gives the source itself then and runs no action.""",
    implementation = _dist_product_application_info_impl,
    attrs = {
        "source": attr.label(
            mandatory = True,
            allow_single_file = [".xml"],
            doc = "The `idea/<prefix>ApplicationInfo.xml` of the application-info module, with its markers.",
        ),
        "replacements": attr.string_list(
            doc = "`ProductProperties.appInfoXmlReplacements` as `<key>=<value>`, in their order.",
        ),
        "product_code": attr.string(
            mandatory = True,
            doc = "`ApplicationInfoProperties.productCode`, the prefix of `__BUILD_NUMBER__` in an installer build.",
        ),
        "_build_number_file": attr.label(
            allow_single_file = True,
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
        ),
        "_build_date": IDE_BUILD_DATE_ATTR,
        "_resolver": attr.label(
            default = "//platform/build-scripts/bazel-rules:plugin_descriptor_writer",
            executable = True,
            cfg = "exec",
        ),
    } | INSTALLER_STAMPS_ATTRS,
)

def dist_product_descriptor(
        name,
        aliases = [],
        includes = {},
        module_sets = [],
        module_set_table = {},
        loading_overrides = {},
        content_modules = [],
        private_content_modules = [],
        content_module_loading = {},
        content_module_required_if_available = {},
        descriptors = {},
        module_descriptors = [],
        tags = [],
        visibility = ["//visibility:public"],
        **kwargs):
    """Declares one product descriptor action. The target is `manual`, like every packing target.

    The content of the product comes from the module-set table, see `product_content_rows`. The macro derives the
    `descriptors` row of each set member whose set states a descriptor, less the refused modules. An explicit row wins
    by label and by load path.

    Args:
        name: the target name.
        aliases: the product aliases.
        includes: the deprecated includes, href to `required` or `optional`, in order.
        module_sets: the top-level set names, in DSL order.
        module_set_table: `DIST_MODULE_SETS` of the half.
        loading_overrides: the loading rule of a member, which a top-level set states for its own members.
        content_modules: the additional modules in DSL order: a list of names, or a dict from each name to a
            label in the package of the module. With the dict, the rule takes the descriptor of each module that the product does not refuse from
            its record.
        private_content_modules: the additional modules without a namespace.
        content_module_loading: the loading rule of an additional module.
        content_module_required_if_available: the `required-if-available` module of an additional module.
        descriptors: the explicit descriptor rows, keyed by label and valued by load path. With a list of
            `content_modules`, the conventional row of each additional module is explicit too.
        module_descriptors: the labels of the explicit rows whose load path is the base name of the file.
        tags: extra tags. `manual` is added.
        visibility: public by default.
        **kwargs: see `_dist_product_descriptor`.
    """
    attributes = dict(kwargs)
    attributes.update(product_content_attributes(
        caller = "dist_product_descriptor",
        aliases = aliases,
        includes = includes,
        module_sets = module_sets,
        module_set_table = module_set_table,
        loading_overrides = loading_overrides,
        content_modules = content_modules,
        private_content_modules = private_content_modules,
        content_module_loading = content_module_loading,
        content_module_required_if_available = content_module_required_if_available,
        descriptors = descriptor_rows("dist_product_descriptor", descriptors, module_descriptors),
        refused_content_modules = kwargs.get("refused_content_modules", []),
    ))
    _dist_product_descriptor(name = name, tags = tags + ["manual"], visibility = visibility, **attributes)

def dist_product_application_info(name, tags = [], visibility = ["//visibility:public"], **kwargs):
    """Declares one application info marker action. The target is `manual`, like every packing target."""
    _dist_product_application_info(name = name, tags = tags + ["manual"], visibility = visibility, **kwargs)
