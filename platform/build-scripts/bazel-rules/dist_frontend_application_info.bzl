"""Produces the application info of an embedded frontend from declared files."""

load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":dist_build_date.bzl", "IDE_BUILD_DATE_ATTR", "ide_build_date_in_seconds")
load(":dist_tool_info.bzl", "dist_tool_inputs")

def dist_frontend_application_info_target_name(main_module, product = None):
    """Returns the target name for a plugin's embedded frontend application info.

    The baseline product keeps the unsuffixed name. A divergent product appends `_<product>` so one package can hold
    one helper per product that packs a CWM frontend of its own.
    """
    name = main_module + "_dev_frontend_application_info"
    return name if not product else name + "_" + product

def _dist_frontend_application_info_impl(ctx):
    output = ctx.actions.declare_file(ctx.label.name + ".xml")
    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("--flagfile=%s", use_always = True)
    args.add("--application-info")
    args.add(output, format = "--out=%s")
    args.add(ctx.file.client_application_info, format = "--client-application-info=%s")
    args.add(ctx.file.product_application_info, format = "--product-application-info=%s")
    inputs = [ctx.file.client_application_info, ctx.file.product_application_info]

    # `ide_build_number_file` gives the checked-in `build.txt` without the flag, and a written file with it. Without the
    # flags the action keeps its arguments and its inputs, so a dev build keeps its action key.
    build_number = ctx.file._build_number_file if not ctx.file._build_number_file.is_source else None
    if build_number:
        args.add(build_number, format = "--build-number=%s")
        inputs.append(build_number)
    build_date = ide_build_date_in_seconds(ctx.attr._build_date)
    if build_date:
        args.add(build_date, format = "--build-date-seconds=%s")
    ctx.actions.run(
        mnemonic = "DistFrontendApplicationInfo",
        inputs = inputs,
        outputs = [output],
        executable = ctx.executable._resolver,
        tools = dist_tool_inputs(ctx.attr._resolver),
        arguments = [args],
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Producing the frontend application info of %{label}",
    )
    return [DefaultInfo(files = depset([output]))]

_dist_frontend_application_info = rule(
    doc = """Produces the application info of an embedded frontend from its template and the product application info.

An installer build sets `ide_build_number` and `ide_build_date_in_seconds`, and the action stamps them as
`computeAppInfoXml` does. Without the flags, the markers of the build number and the build date stay. The run time reads
the build number from `build.txt` then.""",
    implementation = _dist_frontend_application_info_impl,
    attrs = {
        "client_application_info": attr.label(
            mandatory = True,
            allow_single_file = [".xml"],
            doc = "The application info template of the embedded frontend. The prefix of its build number is the product code.",
        ),
        "product_application_info": attr.label(
            mandatory = True,
            allow_single_file = [".xml"],
            doc = "The application info of the product whose names, version and release date the frontend takes.",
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

def dist_frontend_application_info(
        main_module,
        client_application_info,
        product_application_info,
        product = None,
        tags = [],
        visibility = ["//visibility:public"],
        **kwargs):
    """Declares one embedded frontend application info action.

    `product` is the `dev-build.json` key of a divergent product. The baseline product omits it and keeps the unsuffixed
    target name.
    """
    _dist_frontend_application_info(
        name = dist_frontend_application_info_target_name(main_module, product),
        client_application_info = client_application_info,
        product_application_info = product_application_info,
        tags = tags + ["manual"],
        visibility = visibility,
        **kwargs
    )
