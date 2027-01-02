"""The published name, the checksums and the software bill of materials of each installer.

Bazel gives an installer the name of its target. The published name holds the build number and, for some products, the
version, and only an action can read them. So a caller states the name with placeholders, `artifact-directory checksums`
replaces them, and each later reader takes the name from the result. The build scripts copy the installer to that name.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("//platform/build-scripts/bazel-rules:dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS", "IDE_BUILD_DATE_ATTR", "ide_build_date_in_seconds")
load("//platform/build-scripts/bazel-rules:dist_tool_info.bzl", "dist_tool_inputs")
load("//platform/build-scripts/bazel-rules:native_files_signing.bzl", "NATIVE_FILES_SIGNING_ATTRS", "SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS", "native_files_signing_for")

# The creator that the plan generator requires, see `installerDownloadUrl` of `distPlanGenerator.kt`.
_CREATOR = "Organization: JetBrains s.r.o."

# The step id of the build scripts that writes the software bill of materials.
_SBOM_STEP = "sbom"

# The step id of the build scripts that builds the `.dmg`.
_DMG_STEP = "mac_dmg"

# Each result has the build number, so no later build has the same one.
_EXECUTION_REQUIREMENTS = {
    "block-network": "1",
    "no-remote-cache": "1",
    "no-remote-exec": "1",
}

# The step id of the build scripts that signs the checksums.
_CHECKSUM_SIGN_STEP = "checksum_sign"

PUBLISHED_FILE_ATTRS = NATIVE_FILES_SIGNING_ATTRS | {
    "application_info": attr.label(
        allow_single_file = True,
        doc = "`ApplicationInfo.xml` of the product, with the version in a published name and the EAP state.",
        mandatory = True,
    ),
    "base_name": attr.string(
        doc = "The start of the published name of each installer, with the placeholders of `artifact-directory checksums`.",
        mandatory = True,
    ),
    "download_url": attr.string(
        doc = "The URL of the directory with the published installers. Without it, the installers have no software bill of materials.",
    ),
    "host_application_info": attr.label(
        allow_single_file = True,
        doc = "`ApplicationInfo.xml` of the host product of a frontend.",
    ),
    "product_code": attr.string(mandatory = True),
    "_archive_signer": attr.label(
        default = Label("//platform/build-scripts/bazel-rules:archive_signer"),
        executable = True,
        cfg = "exec",
    ),
    "_artifact_directory": attr.label(
        default = Label("//build/dist-tools/bins/artifact-directory:artifact-directory_opt"),
        executable = True,
        cfg = "exec",
    ),
    "_build_number": attr.label(
        allow_single_file = True,
        default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
    ),
    "_eap_eula": attr.label(allow_single_file = True, default = Label("//platform/platform-resources:src/euaEap.html")),
    "_eula": attr.label(allow_single_file = True, default = Label("//platform/platform-resources:src/eua.html")),
    "_ide_build_date_in_seconds": IDE_BUILD_DATE_ATTR,
    "_sbom": attr.label(default = Label("//build/dist-tools/bins/sbom:sbom"), executable = True, cfg = "exec"),
    "_skip_steps": attr.label(default = Label("//build:installer_skip_steps"), providers = [BuildSettingInfo]),
}

# `sbom` for the macOS agent that builds the `.dmg`, see `dmg_sbom`.
DMG_SBOM_ATTRS = {
    "_sbom_macos_aarch64": attr.label(
        default = Label("//build/dist-tools/bins/sbom:macOS-AArch64"),
        executable = True,
        cfg = "target",
    ),
    "_sbom_macos_x64": attr.label(
        default = Label("//build/dist-tools/bins/sbom:macOS-X86_64"),
        executable = True,
        cfg = "target",
    ),
}

def _application_info_options(ctx):
    files = [ctx.file.application_info]
    options = ["--application-info=" + ctx.file.application_info.path]
    if ctx.file.host_application_info:
        files.append(ctx.file.host_application_info)
        options.append("--host-application-info=" + ctx.file.host_application_info.path)
    return struct(files = files, options = options)

def sbom_inputs(content, jar_checksums, library_metadata, runtime_checksums):
    """The files that describe the content of the installers of one platform.

    Args:
        content: the layout of the runtime module repository.
        jar_checksums: the table of `dist-installer jar-checksums`.
        library_metadata: the output of `library_metadata`.
        runtime_checksums: `archive-checksums.json` of the bundled runtime.
    """
    return struct(
        content = content,
        jar_checksums = jar_checksums,
        library_metadata = library_metadata,
        runtime_checksums = runtime_checksums,
    )

def _sbom_options(ctx, inputs, with_runtime):
    """The options of `sbom` that do not depend on the file of the installer: the `values`, and the `files` by their option."""
    files = {
        "--application-info": ctx.file.application_info,
        "--build-number": ctx.file._build_number,
        "--content": inputs.content,
        "--eap-eula": ctx.file._eap_eula,
        "--eula": ctx.file._eula,
        "--jar-checksums": inputs.jar_checksums,
        "--library-metadata": inputs.library_metadata,
    }
    if ctx.file.host_application_info:
        files["--host-application-info"] = ctx.file.host_application_info
    if with_runtime:
        files["--runtime-checksums"] = inputs.runtime_checksums
    build_date = ide_build_date_in_seconds(ctx.attr._ide_build_date_in_seconds) or DIST_PINNED_BUILD_DATE_IN_SECONDS
    return struct(
        files = files,
        values = [
            "--build-date=" + build_date,
            "--creator=" + _CREATOR,
            "--download-url=" + ctx.attr.download_url,
            "--namespace=" + ctx.attr.download_url,
            "--product-code=" + ctx.attr.product_code,
        ],
    )

def _has_sbom(ctx):
    return bool(ctx.attr.download_url) and _SBOM_STEP not in ctx.attr._skip_steps[BuildSettingInfo].value

def _waiting_resources(_os, _inputs):
    """The tool waits for a service, so it reserves no CPU."""
    return {"cpu": 0, "memory": 64}

def _gpg_signature(ctx, file):
    """Declares the detached GPG signature of a checksum file, or returns `None` when the build does not sign."""
    signing = native_files_signing_for(ctx, "all", "")
    if not signing or not signing.gpg_key_identity or _CHECKSUM_SIGN_STEP in ctx.attr._skip_steps[BuildSettingInfo].value:
        return None
    signature = ctx.actions.declare_file(file.basename + ".asc")
    ctx.actions.run(
        executable = ctx.executable._archive_signer,
        tools = dist_tool_inputs(ctx.attr._archive_signer),
        arguments = [
            "--client=" + signing.client.path,
            "--credentials=" + signing.credentials,
            "--content-type=application/x-binary",
            "--extension=gpg-key-identity=" + signing.gpg_key_identity,
            "--extension=gpg_armor=false",
            "--out=" + signature.path,
            file.path,
        ],
        inputs = [file, signing.client],
        outputs = [signature],
        execution_requirements = SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS | {"no-cache": "1"},
        resource_set = _waiting_resources,
        mnemonic = "DistChecksumSign",
        progress_message = "Signing the checksums %s" % file.short_path,
    )
    return signature

def published_file(ctx, file, key, name_end, inputs, with_runtime = True):
    """Declares the actions of one installer. The rule has the attributes `PUBLISHED_FILE_ATTRS`.

    Args:
        ctx: the context of the rule.
        file: the installer, or `None` when the build does not make it.
        key: the name of the installer in the names of the outputs.
        name_end: the end of the published name after `base_name`, such as `-aarch64.tar.gz`, or the whole name when it has a `@`.
        inputs: the result of `sbom_inputs`.
        with_runtime: whether the installer bundles the runtime.
    Returns:
        A struct with the `file`, the `checksums` with the published name, the `sha256`, the `sha512`, their GPG signatures
        `sha256_signature` and `sha512_signature`, and the `sbom`. A signature or the `sbom` is `None` when the build skips it.
        The result is `None` without a `file`.
    """
    if file == None:
        return None
    prefix = ctx.label.name + "." + key
    checksums = ctx.actions.declare_file(prefix + ".checksums.json")
    sha256 = ctx.actions.declare_file(prefix + ".sha256")
    sha512 = ctx.actions.declare_file(prefix + ".sha512")
    application_info = _application_info_options(ctx)
    ctx.actions.run(
        executable = ctx.executable._artifact_directory,
        arguments = ["checksums"] + application_info.options + [
            "--file=" + file.path,
            "--name=" + (name_end if "@" in name_end else ctx.attr.base_name + name_end),
            "--build-number=" + ctx.file._build_number.path,
            "--out=" + checksums.path,
            "--sha256=" + sha256.path,
            "--sha512=" + sha512.path,
        ],
        inputs = [file, ctx.file._build_number] + application_info.files,
        outputs = [checksums, sha256, sha512],
        execution_requirements = _EXECUTION_REQUIREMENTS,
        mnemonic = "DistArtifactChecksums",
        progress_message = "Computing the checksums of %s" % file.short_path,
    )

    sbom = None
    if _has_sbom(ctx):
        sbom = ctx.actions.declare_file(prefix + ".spdx.json")
        options = _sbom_options(ctx, inputs, with_runtime)
        ctx.actions.run(
            executable = ctx.executable._sbom,
            arguments = options.values + ["%s=%s" % (option, file.path) for option, file in options.files.items()] + [
                "--artifact-checksums=" + checksums.path,
                "--output=" + sbom.path,
            ],
            inputs = options.files.values() + [checksums],
            outputs = [sbom],
            execution_requirements = _EXECUTION_REQUIREMENTS,
            mnemonic = "DistSbom",
            progress_message = "Writing the software bill of materials of %s" % file.short_path,
        )
    return struct(
        file = file,
        checksums = checksums,
        sha256 = sha256,
        sha256_signature = _gpg_signature(ctx, sha256),
        sha512 = sha512,
        sha512_signature = _gpg_signature(ctx, sha512),
        sbom = sbom,
    )

def dmg_sbom(ctx, key, inputs, with_runtime):
    """Declares the directory with which a macOS agent writes the software bill of materials of a `.dmg`.

    Only macOS builds a `.dmg`, so its checksum is not in the graph. `build-template.sh` runs `sbom` on the ready file. The
    directory holds `sbom` for each architecture of macOS, its input files, and `options` with one option on each line. The
    paths in the options are relative to the directory.

    Args:
        ctx: the context of a rule with the attributes `PUBLISHED_FILE_ATTRS` and `DMG_SBOM_ATTRS`.
        key: the name of the archive in the name of the directory.
        inputs: the result of `sbom_inputs`.
        with_runtime: whether the `.dmg` bundles the runtime.
    Returns:
        The directory, or `None` when the build skips the software bill of materials or the `.dmg`.
    """
    if not _has_sbom(ctx) or _DMG_STEP in ctx.attr._skip_steps[BuildSettingInfo].value:
        return None
    out = ctx.actions.declare_directory("%s.%s.dmg-sbom" % (ctx.label.name, key))
    options_file = ctx.actions.declare_file("%s.%s.dmg-sbom-options" % (ctx.label.name, key))
    options = _sbom_options(ctx, inputs, with_runtime)
    lines = list(options.values)
    files = {
        "options": options_file,
        "sbom-arm64": ctx.executable._sbom_macos_aarch64,
        "sbom-x86_64": ctx.executable._sbom_macos_x64,
    }
    for option, file in options.files.items():
        name = option.removeprefix("--") + ("." + file.extension if file.extension else "")
        lines.append("%s=%s" % (option, name))
        files[name] = file
    ctx.actions.write(options_file, "\n".join(lines) + "\n")
    ctx.actions.run(
        executable = ctx.executable._artifact_directory,
        arguments = ["--out=" + out.path] + ["--file=%s=%s" % (name, file.path) for name, file in files.items()],
        inputs = files.values(),
        outputs = [out],
        execution_requirements = _EXECUTION_REQUIREMENTS,
        mnemonic = "DistDmgSbomInputs",
        progress_message = "Collecting the inputs of the .dmg software bill of materials of %{label}",
    )
    return out

def published_file_outputs(published):
    """Every file of a result of `published_file`."""
    return [file for file in [
        published.file,
        published.checksums,
        published.sha256,
        published.sha256_signature,
        published.sha512,
        published.sha512_signature,
        published.sbom,
    ] if file]
