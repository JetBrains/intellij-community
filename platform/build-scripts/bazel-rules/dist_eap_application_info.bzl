"""The application info of a product whose release channel is a build setting."""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load(":dist_tool_info.bzl", "dist_tool_inputs")

def _dist_eap_application_info_impl(ctx):
    eap = ctx.attr._eap[BuildSettingInfo].value
    if not eap:
        return [DefaultInfo(files = depset([ctx.file.source]))]
    output = ctx.actions.declare_file(ctx.label.name + ".xml")
    args = ctx.actions.args()
    args.set_param_file_format("multiline")
    args.use_param_file("--flagfile=%s", use_always = True)
    args.add("--eap-application-info")
    args.add(output, format = "--out=%s")
    args.add(ctx.file.source, format = "--source=%s")
    args.add(eap, format = "--eap=%s")
    ctx.actions.run(
        mnemonic = "DistEapApplicationInfo",
        inputs = [ctx.file.source],
        outputs = [output],
        executable = ctx.executable._resolver,
        tools = dist_tool_inputs(ctx.attr._resolver),
        arguments = [args],
        progress_message = "Setting the EAP state of %{label}",
    )
    return [DefaultInfo(files = depset([output]))]

dist_eap_application_info = rule(
    doc = """The application info of a product whose source always describes an EAP.

`ide_eap` states whether the build is an EAP or a release. A release has no version suffix. An EAP has no release date, so
a reader takes the build date. Without the flag, the target gives the source itself and runs no action.

`ProductProperties.applicationInfoTarget` names the target, and every generated plan then reads it instead of the source.""",
    implementation = _dist_eap_application_info_impl,
    attrs = {
        "source": attr.label(
            mandatory = True,
            allow_single_file = [".xml"],
            doc = "`idea/<prefix>ApplicationInfo.xml` of the product, with its markers.",
        ),
        "_eap": attr.label(
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_eap"),
            providers = [BuildSettingInfo],
        ),
        "_resolver": attr.label(
            default = "//platform/build-scripts/bazel-rules:plugin_descriptor_writer",
            executable = True,
            cfg = "exec",
        ),
    },
)
