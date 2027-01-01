"""The signature of a macOS archive of the installers and its submission to the notary service of Apple.

Both are actions, so they run beside the installers of the other platforms, and Apple gets an archive as soon as it is
signed. The service of Apple answers in about an hour, so no action waits for it: `notary-client wait` does, in another
TeamCity build. The rule is apart from `ide_installer_rules.bzl`, because it needs the network and accounts, and no other
archive does.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("//platform/build-scripts/bazel-rules:dist_tool_info.bzl", "dist_tool_inputs")
load("//platform/build-scripts/bazel-rules:native_files_signing.bzl", "NATIVE_FILES_SIGNING_ATTRS", "SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS", "native_files_signing_for")

MacSitInfo = provider(
    doc = "The signed archive of a macOS platform.",
    fields = {
        "mac_zip": "File: the unsigned `.zip`, from which the build makes the `.sit`.",
        "notarization_submission": "File: the `submit` output of `notary-client` for `sit`, or `None` when the build does not notarize.",
        "sit": "File: the signed `.sit` archive, or `None` when the build does not sign.",
    },
)

def signed_mac_zips(infos):
    """The unsigned `.zip` of each `MacSitInfo` of `infos` whose archive the build signs.

    The action of another archive takes them as inputs that its tool does not read. They only give the order: the service
    needs minutes for a signature, and Bazel has no priority for a local action. An archive reserves half of the CPU of a
    build agent, so without the order the archives of the other platforms delay the ones of macOS.
    """
    return [info.mac_zip for info in infos if info.sit]

# The content type of a zip archive with a macOS application, `signAndBuildDmg` of the build scripts.
_CONTENT_TYPE = "application/x-mac-app-zip"

_NOTARY_CREDENTIALS_FLAG = "//platform/build-scripts/bazel-rules:notary_credentials"

# The build number is in each archive, so no later build has the same one, and a cache entry would only hold a copy.
_EXECUTION_REQUIREMENTS = SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS | {"no-cache": "1"}

def _waiting_resources(_os, _inputs):
    """The tools send a file and wait for a service, so they reserve no CPU.

    With a part of a CPU, such an action waits until another action releases one, and Apple gets the archive later.
    """
    return {"cpu": 0, "memory": 128}

def _ide_mac_sit_impl(ctx):
    skipped = ctx.attr._skip_steps[BuildSettingInfo].value
    signing = native_files_signing_for(ctx, "all", "")

    # Without the `.sit` and the `.dmg`, the build scripts publish the unsigned `.zip`.
    if not signing or "mac_sign" in skipped or ("mac_sit" in skipped and "mac_dmg" in skipped):
        return [DefaultInfo(files = depset()), MacSitInfo(mac_zip = ctx.file.mac_zip, sit = None, notarization_submission = None)]

    sit = ctx.actions.declare_file(ctx.label.name + ".sit")
    args = ctx.actions.args()
    args.add(signing.client, format = "--client=%s")
    args.add(signing.credentials, format = "--credentials=%s")
    args.add(_CONTENT_TYPE, format = "--content-type=%s")
    args.add_all(signing.mac_extensions, format_each = "--extension=%s")
    args.add(signing.entitlements, format = "--file-extension=mac_codesign_entitlements=%s")
    args.add(sit, format = "--out=%s")
    args.add(ctx.file.mac_zip)
    ctx.actions.run(
        executable = ctx.executable._archive_signer,
        tools = dist_tool_inputs(ctx.attr._archive_signer),
        arguments = [args],
        inputs = [ctx.file.mac_zip, signing.client, signing.entitlements],
        outputs = [sit],
        execution_requirements = _EXECUTION_REQUIREMENTS,
        resource_set = _waiting_resources,
        mnemonic = "DistMacArchiveSign",
        progress_message = "Signing the macOS archive %{label}",
    )

    submission = None
    if ctx.attr._notarize[BuildSettingInfo].value and "mac_notarize" not in skipped:
        credentials = ctx.attr._notary_credentials[BuildSettingInfo].value
        if not credentials:
            fail("--@community//build:installer_mac_notarize needs the credentials file in --@community" + _NOTARY_CREDENTIALS_FLAG)
        submission = ctx.actions.declare_file(ctx.label.name + ".notarization.json")
        args = ctx.actions.args()
        args.add("submit")
        args.add(credentials, format = "--credentials=%s")
        args.add(submission, format = "--out=%s")
        args.add(sit)
        ctx.actions.run(
            executable = ctx.executable._notary_client,
            tools = dist_tool_inputs(ctx.attr._notary_client),
            arguments = [args],
            inputs = [sit],
            outputs = [submission],
            execution_requirements = _EXECUTION_REQUIREMENTS,
            resource_set = _waiting_resources,
            mnemonic = "DistMacNotarySubmit",
            progress_message = "Sending the macOS archive %{label} to Apple",
        )

    return [
        DefaultInfo(files = depset([sit] + ([submission] if submission else []))),
        MacSitInfo(mac_zip = ctx.file.mac_zip, sit = sit, notarization_submission = submission),
    ]

ide_mac_sit = rule(
    doc = """The signed `.sit` of a macOS platform: the archive `mac_zip` with the signature of its application.

The flag `native_files_signing` selects the signing, as it does for the native files. Without it, the target is empty. The
flag `--@community//build:installer_skip_steps` turns off the same steps as in the build scripts.
With `--@community//build:installer_mac_notarize`, a second action sends the archive to Apple and gives the identifier
of the submission. The archive stays unchanged, because Apple keeps the ticket, and the build of the `.dmg` attaches it.
The build does not know the decision of Apple: `notary-client wait` reads it, and it fails when Apple refuses the archive.""",
    implementation = _ide_mac_sit_impl,
    attrs = {
        "mac_zip": attr.label(allow_single_file = [".zip"], mandatory = True),
        "_archive_signer": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:archive_signer"),
            executable = True,
            cfg = "exec",
        ),
        "_notarize": attr.label(default = Label("//build:installer_mac_notarize"), providers = [BuildSettingInfo]),
        "_notary_client": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:notary_client"),
            executable = True,
            cfg = "exec",
        ),
        "_notary_credentials": attr.label(default = Label(_NOTARY_CREDENTIALS_FLAG), providers = [BuildSettingInfo]),
        "_skip_steps": attr.label(default = Label("//build:installer_skip_steps"), providers = [BuildSettingInfo]),
    } | NATIVE_FILES_SIGNING_ATTRS,
)
