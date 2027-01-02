"""The rules of the installers of a product: the archives, the validations and the inputs manifest of an installer target.

`ide_installer_targets` of `ide_installer_declarations.bzl` declares the targets of these rules. Its file doc describes the
manifest that `ide_installer_inputs` writes.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("//platform/build-scripts/bazel-rules:dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS")
load("//platform/build-scripts/bazel-rules:dist_plugin_stamps.bzl", "PLUGIN_STAMP_ATTRS", "add_plugin_stamp_args")
load("//platform/build-scripts/bazel-rules:dist_tool_info.bzl", "dist_tool_inputs")
load("//platform/build-scripts/bazel-rules:intellij_dist.bzl", "DistPlacementInfo", "IntellijDevComponentInfo", "IntellijDistInfo", "dist_home_path")
load("//platform/build-scripts/bazel-rules:native_files_signing.bzl", "NATIVE_FILES_SIGNING_ATTRS", "SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS", "check_native_files_signatures", "native_files_signing_for", "sign_home")
load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "installer_stamps_execution_requirements")
load(":ide_mac_archive_rules.bzl", "MacSitInfo", "signed_mac_zips")
load(":ide_published_file_rules.bzl", "DMG_SBOM_ATTRS", "PUBLISHED_FILE_ATTRS", "dmg_sbom", "published_file", "published_file_outputs", "sbom_inputs")

WindowsInstallerInfo = provider(
    doc = "The Windows NSIS `.exe` installer (and optional standalone `Uninstall.exe`) built by `ide_windows_installer`.",
    fields = {
        "exe": "File: the Windows `.exe` installer.",
        "uninstaller": "Optional File: the standalone `Uninstall.exe` when `publish_uninstaller` is true.",
    },
)

IdeInstallerPlatformInfo = provider(
    doc = """Per-platform installer outputs assembled from a zero-copy `resolved-layout.json`.

An installer is a struct of `published_file`: the file with its checksums and its software bill of materials.""",
    fields = {
        "platform": "HOST_PLATFORMS key (e.g. `linux_x64`, `darwin_aarch64`, `windows_x64`).",
        "resolved_layout": "File: `<dist>_installer_layout_<platform>.resolved-layout.json`.",
        "resolved_files": "depset of File: all source files referenced by `resolved_layout`.",
        "content": "File: runtime module repository layout JSON of this platform.",
        "product_info": "File: `product-info.json` with bundled runtime.",
        "product_info_without_runtime": "File: `product-info.json` without bundled runtime.",
        "linux_archive": "Optional installer: the `.tar.gz` archive of a Linux platform.",
        "snaps": "Dictionary from the name of a snap to its installer. It is empty without `--//build:installer_snaps`.",
        "mac_archive": "Optional installer: the signed `.sit` of a macOS platform, or the `.mac.zip` when the build does not sign.",
        "mac_archive_without_runtime": "Optional installer: the same archive without the runtime.",
        "mac_dmg_sbom": "Optional directory of `dmg_sbom` for the `.dmg` of `mac_archive`.",
        "mac_dmg_sbom_without_runtime": "Optional directory of `dmg_sbom` for the `.dmg` of `mac_archive_without_runtime`.",
        "mac_sit": "Optional `MacSitInfo` of `mac_archive`.",
        "mac_sit_without_runtime": "Optional `MacSitInfo` of `mac_archive_without_runtime`.",
        "windows_zip": "Optional installer: the `.win.zip` archive with runtime of a Windows platform.",
        "windows_zip_without_runtime": "Optional installer: the `.win.zip` archive without runtime of a Windows platform.",
        "windows_exe": "Optional installer: the Windows NSIS `.exe`.",
        "windows_uninstaller": "Optional File: standalone `Uninstall.exe`.",
    },
)

_ARTIFACT_DIRECTORY_TOOL = "//build/dist-tools/bins/artifact-directory:artifact-directory"

_LINUX_ARCHIVE_TOOL = "//build/dist-tools/bins/linux-archive:linux-archive_opt"

_DIST_INSTALLER_TOOL = "//build/dist-tools/bins/dist-installer:dist-installer"

# The policy of an action that writes an installer archive. Almost each change of the sources changes the archive, so a cache
# entry only holds a copy of a file of the output tree. `no-remote-cache` alone keeps the entry in the disk cache.
_ARCHIVE_EXECUTION_REQUIREMENTS = {
    "block-network": "1",
    "no-cache": "1",
    "no-remote-exec": "1",
}

def _ide_installer_platform_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    if info.resolved_layout == None:
        fail("%s: `dist` must be a layout-only distribution with resolved_layout" % ctx.label, attr = "dist")
    resolved_layout = info.resolved_layout
    resolved_files = info.resolved_files

    validations = []
    junk_checked = ctx.actions.declare_file(ctx.label.name + ".junk-files")
    ctx.actions.run(
        executable = ctx.executable._dist_installer,
        arguments = ["junk-files", "--layout=" + resolved_layout.path, "--out=" + junk_checked.path],
        inputs = [resolved_layout],
        outputs = [junk_checked],
        mnemonic = "DistJunkFiles",
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Checking %{label} for junk files",
    )
    validations.append(junk_checked)

    # The composer writes the plugin classpath into the home, so the check needs no jar and no published plugin.
    versions_checked = ctx.actions.declare_file(ctx.label.name + ".plugin-versions")
    version_args = ctx.actions.args()
    version_args.add("plugin-versions")
    version_args.add(resolved_layout, format = "--layout=%s")
    version_args.add(ctx.file.content, format = "--content=%s")
    stamp_inputs = add_plugin_stamp_args(ctx, version_args, info.plugin_stamps)
    version_args.add(versions_checked, format = "--out=%s")
    ctx.actions.run(
        executable = ctx.executable._dist_installer,
        arguments = [version_args],
        inputs = [resolved_layout, info.home, ctx.file.content] + stamp_inputs,
        outputs = [versions_checked],
        mnemonic = "DistPluginVersions",
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Checking the plugin versions of %{label}",
    )
    validations.append(versions_checked)

    if native_files_signing_for(ctx, "all", ""):
        sig_checked = ctx.actions.declare_file(ctx.label.name + ".native-signatures")
        ctx.actions.run(
            executable = ctx.executable._dist_installer,
            arguments = ["native-signatures", "--layout=" + resolved_layout.path, "--out=" + sig_checked.path],
            inputs = depset([resolved_layout], transitive = [resolved_files]),
            outputs = [sig_checked],
            mnemonic = "DistNativeSignatures",
            execution_requirements = installer_stamps_execution_requirements(ctx),
            progress_message = "Checking the native files of %{label} for signatures",
        )
        validations.append(sig_checked)

    jar_checksums = ctx.actions.declare_file(ctx.label.name + ".jar-checksums.json")
    ctx.actions.run(
        executable = ctx.executable._dist_installer,
        arguments = [
            "jar-checksums",
            "--layout=" + resolved_layout.path,
            "--content=" + ctx.file.content.path,
            "--out=" + jar_checksums.path,
        ],
        inputs = depset([resolved_layout, ctx.file.content], transitive = [resolved_files]),
        outputs = [jar_checksums],
        mnemonic = "DistJarChecksums",
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Computing jar checksums for %{label}",
    )

    validations += ctx.files._native_files_signing_probe

    win_exe = None
    win_uninstaller = None
    if ctx.attr.windows_installer != None:
        wi = ctx.attr.windows_installer[WindowsInstallerInfo]
        win_exe = wi.exe
        win_uninstaller = wi.uninstaller

    inputs = sbom_inputs(
        content = ctx.file.content,
        jar_checksums = jar_checksums,
        library_metadata = ctx.file.library_metadata,
        runtime_checksums = ctx.file.runtime_checksums,
    )
    arch = ctx.attr.platform.rpartition("_")[2]

    # `suffix` of `OsSpecificDistributionBuilder.kt`.
    arch_suffix = "" if arch == "x64" else "-" + arch
    mac_sit = ctx.attr.mac_sit[MacSitInfo] if ctx.attr.mac_sit else None
    mac_sit_without_runtime = ctx.attr.mac_sit_without_runtime[MacSitInfo] if ctx.attr.mac_sit_without_runtime else None

    # `publishBazelArchives` of `MacDistributionBuilder.kt`: a build without the `.sit` and the `.dmg` publishes the `.zip`.
    # Any other build without a signature publishes the `.zip` as a `.sit`.
    skipped = ctx.attr._skip_steps[BuildSettingInfo].value
    mac_file = ctx.file.mac_zip
    mac_file_without_runtime = ctx.file.mac_zip_without_runtime
    if "mac_sit" in skipped and "mac_dmg" in skipped:
        mac_ends = [".mac.%s.zip" % arch, ".mac.%s-no-jdk.zip" % arch]
    else:
        mac_ends = [arch_suffix + ".sit", "-no-jdk%s.sit" % arch_suffix]
        mac_file = (mac_sit and mac_sit.sit) or mac_file
        mac_file_without_runtime = (mac_sit_without_runtime and mac_sit_without_runtime.sit) or mac_file_without_runtime
    snap_arch = "amd64" if arch == "x64" else "arm64"

    platform_info = IdeInstallerPlatformInfo(
        platform = ctx.attr.platform,
        resolved_layout = resolved_layout,
        resolved_files = resolved_files,
        content = ctx.file.content,
        product_info = ctx.file.product_info,
        product_info_without_runtime = ctx.file.product_info_without_runtime,
        linux_archive = published_file(ctx, ctx.file.linux_archive, "linux", arch_suffix + ".tar.gz", inputs),
        snaps = {
            name: published_file(ctx, _single_file(target, "snaps"), "snap-" + name, "%s_@SNAP_VERSION@_%s.snap" % (name, snap_arch), inputs)
            for name, target in ctx.attr.snaps.items()
        },
        mac_archive = published_file(ctx, mac_file, "mac", mac_ends[0], inputs),
        mac_archive_without_runtime = published_file(
            ctx,
            mac_file_without_runtime,
            "mac-without-runtime",
            mac_ends[1],
            inputs,
            with_runtime = False,
        ),
        mac_dmg_sbom = dmg_sbom(ctx, "mac", inputs, with_runtime = True) if mac_file else None,
        mac_dmg_sbom_without_runtime = dmg_sbom(ctx, "mac-without-runtime", inputs, with_runtime = False) if mac_file_without_runtime else None,
        mac_sit = mac_sit,
        mac_sit_without_runtime = mac_sit_without_runtime,
        windows_zip = published_file(ctx, ctx.file.windows_zip, "windows-zip", arch_suffix + ctx.attr.windows_zip_suffix + ".zip", inputs),
        windows_zip_without_runtime = published_file(
            ctx,
            ctx.file.windows_zip_without_runtime,
            "windows-zip-without-runtime",
            arch_suffix + ctx.attr.windows_zip_without_runtime_suffix + ".zip",
            inputs,
            with_runtime = False,
        ),
        windows_exe = published_file(ctx, win_exe, "windows-exe", arch_suffix + ".exe", inputs),
        windows_uninstaller = win_uninstaller,
    )
    return [
        DefaultInfo(files = depset([resolved_layout])),
        platform_info,
        OutputGroupInfo(_validation = depset(validations)),
    ]

ide_installer_platform = rule(
    doc = """Collects and validates one platform's installer outputs from a zero-copy `resolved-layout.json`.

Runs `junk-files`, `plugin-versions`, `jar-checksums`, and (when native signing is enabled) `native-signatures` directly on
`resolved-layout.json` without copying a `.dist` directory. A macOS platform also takes the validation of
`archive_signatures`. The rule exposes `IdeInstallerPlatformInfo` for downstream
packaging and validation. For each installer it declares the checksums and the software bill of materials, see
`ide_published_file_rules.bzl`.""",
    implementation = _ide_installer_platform_impl,
    attrs = {
        "archive_signatures": attr.label(doc = "The `ide_installer_archive_signatures` target of a macOS platform."),
        "content": attr.label(allow_single_file = [".json"], mandatory = True),
        "dist": attr.label(mandatory = True, providers = [IntellijDistInfo]),
        "library_metadata": attr.label(allow_single_file = [".json"], mandatory = True),
        "linux_archive": attr.label(allow_single_file = True),
        "mac_sit": attr.label(doc = "The `ide_mac_sit` target of `mac_zip`.", providers = [MacSitInfo]),
        "mac_sit_without_runtime": attr.label(doc = "The `ide_mac_sit` target of `mac_zip_without_runtime`.", providers = [MacSitInfo]),
        "mac_zip": attr.label(allow_single_file = True),
        "mac_zip_without_runtime": attr.label(allow_single_file = True),
        "platform": attr.string(mandatory = True),
        "product_info": attr.label(allow_single_file = True, mandatory = True),
        "product_info_without_runtime": attr.label(allow_single_file = True, mandatory = True),
        "runtime_checksums": attr.label(allow_single_file = True, mandatory = True),
        "snaps": attr.string_keyed_label_dict(allow_files = [".snap"], doc = "The `ide_linux_snap` target of each snap name."),
        "windows_installer": attr.label(providers = [WindowsInstallerInfo]),
        "windows_zip": attr.label(allow_single_file = True),
        "windows_zip_suffix": attr.string(default = ".win", doc = "The end of the name of `windows_zip` before `.zip`."),
        "windows_zip_without_runtime": attr.label(allow_single_file = True),
        "windows_zip_without_runtime_suffix": attr.string(
            default = "-no-jbr.win",
            doc = "The end of the name of `windows_zip_without_runtime` before `.zip`.",
        ),
        "_dist_installer": attr.label(default = Label(_DIST_INSTALLER_TOOL), executable = True, cfg = "exec"),
        "_native_files_signing_probe": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:native_files_signing_probe"),
        ),
    } | INSTALLER_STAMPS_ATTRS | NATIVE_FILES_SIGNING_ATTRS | PLUGIN_STAMP_ATTRS | PUBLISHED_FILE_ATTRS | DMG_SBOM_ATTRS,
)

def _ide_installer_archive_signatures_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    if info.resolved_layout == None:
        fail("%s: `dist` must be a layout-only distribution with resolved_layout" % ctx.label, attr = "dist")
    checked = ctx.actions.declare_file(ctx.label.name + ".archive-signatures")
    ctx.actions.run(
        executable = ctx.executable._dist_installer,
        arguments = ["archive-signatures", "--layout=" + info.resolved_layout.path, "--out=" + checked.path],
        inputs = depset([info.resolved_layout], transitive = [info.resolved_files]),
        outputs = [checked],
        mnemonic = "DistArchiveSignatures",
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Checking the archives of %{label} for unsigned macOS files",
    )
    return [OutputGroupInfo(_validation = depset([checked]))]

ide_installer_archive_signatures = rule(
    doc = """Validates that the archives of a macOS layout hold no unsigned macOS file, see `archive-signatures` of `dist-installer`.

The installer build does not sign these archives, so the check runs also with native signing off. It is a target of its
own because the installer check needs it without the macOS archives of `ide_installer_platform`.""",
    implementation = _ide_installer_archive_signatures_impl,
    attrs = {
        "dist": attr.label(mandatory = True, providers = [IntellijDistInfo]),
        "_dist_installer": attr.label(default = Label(_DIST_INSTALLER_TOOL), executable = True, cfg = "exec"),
    } | INSTALLER_STAMPS_ATTRS,
)

def _ide_signed_home_overlay_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    signing = native_files_signing_for(ctx, "all", "")
    if not signing:
        out = ctx.actions.declare_directory(ctx.label.name + ".overlay")
        ctx.actions.run(
            executable = ctx.executable._native_files,
            tools = dist_tool_inputs(ctx.attr._native_files),
            arguments = ["--materialize-overlay=" + out.path],
            outputs = [out],
            execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
            mnemonic = "MaterializeNativeFilesOverlay",
            progress_message = "Writing empty signed native files overlay of %{label}",
        )
        return [DefaultInfo(files = depset([out]))]
    runtime_files = None if info.mac_binaries else info.runtime_files
    signed = sign_home(ctx, signing, info.home, dist_home_path(info), ctx.label.name, runtime_files = runtime_files, resigned_mac_library_dirs = ctx.attr.resigned_mac_library_dirs)
    return [
        DefaultInfo(files = depset([signed.tree])),
        OutputGroupInfo(_validation = depset(signed.checks)),
    ]

ide_signed_home_overlay = rule(
    doc = """The replacement tree of signed native files of an installer export, see `sign_home`.

With signing off, produces an empty directory. With signing on, signs unsigned loose native files (Mach-O, `.exe`,
`.dll`, and `bin/**/*.ps1`) and unsigned native entries inside `.jar` files via content-addressed remote-cached
`SignNativeFiles` actions. It validates their certificates with `CheckNativeFilesSignatures` and materializes the
signed loose files and rewritten `.jar` files as a replacement tree for `intellij_components_dist`.""",
    implementation = _ide_signed_home_overlay_impl,
    attrs = {
        "dist": attr.label(
            doc = "The pre-installer export whose native files get signed.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "resigned_mac_library_dirs": attr.string_list(doc = "See `sign_home`."),
        "_native_files": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:native_files"),
            executable = True,
            cfg = "exec",
        ),
    } | NATIVE_FILES_SIGNING_ATTRS,
)

ARTIFACT_DIRECTORY_ATTRS = {
    "_artifact_directory": attr.label(default = Label(_ARTIFACT_DIRECTORY_TOOL), executable = True, cfg = "exec"),
    "_build_number": attr.label(
        default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
        allow_single_file = True,
    ),
}

def write_artifact_directory(ctx, files, trees = []):
    """Declares the directory `<label name>` with `files` and the files of `trees`, and returns it as the default output.

    Args:
        ctx: the context of a rule with `ARTIFACT_DIRECTORY_ATTRS` and `INSTALLER_STAMPS_ATTRS`.
        files: the pairs of a path in the directory and a file. `@BUILD_NUMBER@` in a path takes the build number.
        trees: directories whose files the directory holds at the same paths.

    Returns:
        The providers of the rule.
    """
    out = ctx.actions.declare_directory(ctx.label.name)
    ctx.actions.run(
        executable = ctx.executable._artifact_directory,
        arguments = ["--build-number=" + ctx.file._build_number.path, "--out=" + out.path] +
                    ["--file=%s=%s" % (destination, file.path) for destination, file in files] +
                    ["--tree=" + tree.path for tree in trees],
        inputs = [ctx.file._build_number] + [file for _, file in files] + trees,
        outputs = [out],
        mnemonic = "DistArtifactDirectory",
        execution_requirements = installer_stamps_execution_requirements(ctx),
        progress_message = "Writing the artifact directory %{label}",
    )
    return [DefaultInfo(files = depset([out]), runfiles = ctx.runfiles(files = [out]))]

def _ide_installer_artifact_directory_impl(ctx):
    artifacts = []
    for target, destination in ctx.attr.files.items():
        files = target[DefaultInfo].files.to_list()
        if len(files) != 1:
            fail("%s gives %d files, and the artifact %s needs one" % (target.label, len(files), destination), attr = "files")
        artifacts.append((destination, files[0]))
    return write_artifact_directory(ctx, files = artifacts, trees = ctx.files.trees)

ide_installer_artifact_directory = rule(
    doc = """The files that the installer build publishes beside the installers, in one directory.

The build copies the directory into its artifact directory. The names of the files are the artifact names.""",
    implementation = _ide_installer_artifact_directory_impl,
    attrs = {
        "files": attr.label_keyed_string_dict(
            doc = "Each file with its path in the directory. `@BUILD_NUMBER@` in a path takes the build number.",
            allow_files = True,
        ),
        "trees": attr.label_list(doc = "Directories whose files the directory holds at the same paths."),
    } | ARTIFACT_DIRECTORY_ATTRS | INSTALLER_STAMPS_ATTRS,
)

def _mac_zips_first(ctx):
    """The macOS archives that the action of another archive waits for."""
    return signed_mac_zips([target[MacSitInfo] for target in ctx.attr.mac_archives])

def _linux_archive_resources(_os, _inputs):
    """`dist linux-archive` compresses on eight threads and holds at most sixteen blocks of 1 MiB with their output."""
    return {"cpu": 8, "memory": 256}

def _linux_archive_impl(ctx):
    dist = ctx.attr.dist[IntellijDistInfo]
    if dist.resolved_layout == None:
        fail("%s: `dist` must be a layout-only distribution with resolved_layout" % ctx.label, attr = "dist")
    if dist.home_prefix:
        fail("%s: a Linux archive needs a distribution with the home at its root" % ctx.label)
    archive = ctx.actions.declare_file(ctx.label.name + ".tar.gz")
    build_number = ctx.file._build_number
    resolved_layout = dist.resolved_layout
    inputs = depset([resolved_layout, build_number], transitive = [dist.resolved_files])
    ctx.actions.run(
        inputs = depset(_mac_zips_first(ctx), transitive = [inputs]),
        outputs = [archive],
        executable = ctx.executable._linux_archive,
        arguments = [
            "--resolved-layout=" + resolved_layout.path,
            "--root-directory=" + ctx.attr.root_directory,
            "--build-number=" + build_number.path,
            "--mtime=" + DIST_PINNED_BUILD_DATE_IN_SECONDS,
            "--out=" + archive.path,
        ],
        # The archive is as large as the distribution, and only the installer build on this host reads it.
        execution_requirements = _ARCHIVE_EXECUTION_REQUIREMENTS,
        resource_set = _linux_archive_resources,
        mnemonic = "DistLinuxArchive",
        progress_message = "Writing the Linux archive %{label}",
    )

    # The check runs wherever a build needs the archive, so a mismatch fails the build that publishes it.
    checked = ctx.actions.declare_file(ctx.label.name + ".checked")
    ctx.actions.run(
        executable = ctx.executable._linux_archive,
        inputs = depset([archive, resolved_layout, build_number], transitive = [dist.resolved_files]),
        outputs = [checked],
        arguments = [
            "check",
            "--archive=" + archive.path,
            "--resolved-layout=" + resolved_layout.path,
            "--root-directory=" + ctx.attr.root_directory,
            "--build-number=" + build_number.path,
            "--stamp=" + checked.path,
        ],
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        mnemonic = "DistLinuxArchiveCheck",
        progress_message = "Checking the Linux archive %{label}",
    )
    return [DefaultInfo(files = depset([archive])), OutputGroupInfo(_validation = depset([checked]))]

ide_linux_archive = rule(
    doc = """The `.tar.gz` of a Linux installer distribution, packed directly from its zero-copy `resolved-layout.json`.

A validation action reads the archive back and checks each entry, mode, link, and `product-info.json` launch path.""",
    implementation = _linux_archive_impl,
    attrs = {
        "dist": attr.label(
            doc = "The layout-only installer distribution of a Linux platform (`resolved_layout`).",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "mac_archives": attr.label_list(
            doc = "The `ide_mac_sit` targets that the action waits for, see `signed_mac_zips`.",
            providers = [MacSitInfo],
        ),
        "root_directory": attr.string(doc = "The name of the root directory, with `@BUILD_NUMBER@` for the build number.", mandatory = True),
        "_build_number": attr.label(
            allow_single_file = True,
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
        ),
        "_linux_archive": attr.label(default = Label(_LINUX_ARCHIVE_TOOL), executable = True, cfg = "exec"),
    },
)

def _zip_archive_resources(_os, _inputs):
    """`linux-archive zip` compresses bounded batches on eight threads."""
    return {"cpu": 8, "memory": 512}

def _zip_archive_impl(ctx):
    dist = ctx.attr.dist[IntellijDistInfo]
    if dist.resolved_layout == None:
        fail("%s: `dist` must be a layout-only distribution with resolved_layout" % ctx.label, attr = "dist")
    archive = ctx.actions.declare_file(ctx.label.name + ".zip")
    build_number = ctx.file._build_number
    resolved_layout = dist.resolved_layout
    direct_inputs = [resolved_layout, build_number]
    common_args = [
        "--resolved-layout=" + resolved_layout.path,
        "--build-number=" + build_number.path,
        "--mtime=" + DIST_PINNED_BUILD_DATE_IN_SECONDS,
    ]
    if ctx.file.launch_model:
        common_args.append("--launch-model=" + ctx.file.launch_model.path)
        direct_inputs.append(ctx.file.launch_model)
    if ctx.file.mac_application_info:
        common_args.append("--mac-application-info=" + ctx.file.mac_application_info.path)
        direct_inputs.append(ctx.file.mac_application_info)
    elif ctx.attr.root_directory:
        common_args.append("--root-directory=" + ctx.attr.root_directory)
    if ctx.file.without_runtime:
        common_args.append("--without-runtime=" + ctx.file.without_runtime.path)
        direct_inputs.append(ctx.file.without_runtime)

    ctx.actions.run(
        inputs = depset(direct_inputs + _mac_zips_first(ctx), transitive = [dist.resolved_files]),
        outputs = [archive],
        executable = ctx.executable._archive_tool,
        arguments = ["zip"] + common_args + [
            "--compression-level=" + str(ctx.attr.compression_level),
            "--out=" + archive.path,
        ],
        execution_requirements = _ARCHIVE_EXECUTION_REQUIREMENTS,
        resource_set = _zip_archive_resources,
        mnemonic = "DistZipArchive",
        progress_message = "Writing the zip archive %{label}",
    )

    checked = ctx.actions.declare_file(ctx.label.name + ".checked")
    ctx.actions.run(
        executable = ctx.executable._archive_tool,
        inputs = depset([archive] + direct_inputs, transitive = [dist.resolved_files]),
        outputs = [checked],
        arguments = ["check-zip", "--archive=" + archive.path] + common_args + ["--stamp=" + checked.path],
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        mnemonic = "DistZipArchiveCheck",
        progress_message = "Checking the zip archive %{label}",
    )
    return [DefaultInfo(files = depset([archive])), OutputGroupInfo(_validation = depset([checked]))]

ide_zip_archive = rule(
    doc = """The `.win.zip` or `.mac.zip` of a Windows or macOS installer distribution (with or without bundled runtime).

Packs directly from `resolved-layout.json` in parallel without copying a `.dist` export, leaving out dev metadata and
`.DS_Store` files. A validation action checks all entries, Unix modes, symlink attributes, and `product-info.json`
launch paths.""",
    implementation = _zip_archive_impl,
    attrs = {
        "compression_level": attr.int(default = 6, doc = "Deflate compression level (0..=9)."),
        "dist": attr.label(
            doc = "The layout-only installer distribution of a Windows or macOS platform (`resolved_layout`).",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "launch_model": attr.label(
            allow_single_file = [".json"],
            doc = "Optional `ProductLaunchModel` JSON file (synthesized by `dist_launch_model`) providing `macBundle.rootDirectoryName`.",
        ),
        "mac_application_info": attr.label(
            allow_single_file = True,
            doc = "For macOS archives, `ApplicationInfo.xml` used to compute `<App>.app/Contents`.",
        ),
        "mac_archives": attr.label_list(
            doc = "The `ide_mac_sit` targets that the action waits for, see `signed_mac_zips`.",
            providers = [MacSitInfo],
        ),
        "root_directory": attr.string(
            default = "",
            doc = "Optional root directory prefix inside the archive (mutually exclusive with `mac_application_info`).",
        ),
        "without_runtime": attr.label(
            allow_single_file = True,
            doc = "Optional `product-info.json` without runtime; when set, omits `jbr/**` and substitutes this file.",
        ),
        "_archive_tool": attr.label(default = Label(_LINUX_ARCHIVE_TOOL), executable = True, cfg = "exec"),
        "_build_number": attr.label(
            allow_single_file = True,
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
        ),
    },
)

def _cross_platform_zip_impl(ctx):
    archive = ctx.actions.declare_file(ctx.label.name + ".zip")
    args = ctx.actions.args()
    args.add("cross-platform-zip")
    direct_inputs = [ctx.file.launch_model] + ctx.files.dependencies
    transitive_inputs = []
    for platform in sorted(ctx.attr.platforms.keys()):
        info = ctx.attr.platforms[platform][IdeInstallerPlatformInfo]
        args.add("--platform=%s|%s|%s" % (platform, info.resolved_layout.path, info.product_info_without_runtime.path))
        direct_inputs.append(info.resolved_layout)
        direct_inputs.append(info.product_info_without_runtime)
        transitive_inputs.append(info.resolved_files)
        direct_inputs.extend(signed_mac_zips([sit for sit in [info.mac_sit, info.mac_sit_without_runtime] if sit]))
    args.add(ctx.file.launch_model, format = "--launch-model=%s")
    for dep_file in ctx.files.dependencies:
        args.add(dep_file, format = "--dependencies=%s")
    args.add(DIST_PINNED_BUILD_DATE_IN_SECONDS, format = "--mtime=%s")
    args.add(ctx.attr.compression_level, format = "--compression-level=%s")
    args.add(archive, format = "--out=%s")

    ctx.actions.run(
        executable = ctx.executable._archive_tool,
        arguments = [args],
        inputs = depset(direct_inputs, transitive = transitive_inputs),
        outputs = [archive],
        execution_requirements = _ARCHIVE_EXECUTION_REQUIREMENTS,
        resource_set = _zip_archive_resources,
        mnemonic = "DistCrossPlatformZip",
        progress_message = "Writing the cross-platform zip archive %{label}",
    )
    return [DefaultInfo(files = depset([archive]))]

ide_cross_platform_zip = rule(
    doc = """The cross-platform portable `.zip` archive assembled directly from all six `resolved-layout.json` manifests.""",
    implementation = _cross_platform_zip_impl,
    attrs = {
        "compression_level": attr.int(default = 6, doc = "Deflate compression level (0..=9)."),
        "dependencies": attr.label_list(
            allow_files = [".properties"],
            doc = "Property files merged into `dependencies.txt`, in this order.",
            mandatory = True,
        ),
        "launch_model": attr.label(
            allow_single_file = [".json"],
            doc = "`ProductLaunchModel` JSON file providing `baseFileName`, `productCode`, and `languageServer`.",
            mandatory = True,
        ),
        "platforms": attr.string_keyed_label_dict(
            doc = "The six `ide_installer_platform` targets keyed by platform.",
            mandatory = True,
            providers = [IdeInstallerPlatformInfo],
        ),
        "_archive_tool": attr.label(default = Label(_LINUX_ARCHIVE_TOOL), executable = True, cfg = "exec"),
    },
)

def repo_relative_path(file):
    """The path of `file` in its own repository."""
    parts = file.short_path.split("/", 2)
    if len(parts) == 3 and parts[0] == "..":
        return parts[2]
    return file.short_path

def _repo_root_of(file):
    rel = repo_relative_path(file)
    if not file.path.endswith("/" + rel):
        fail("cannot derive repository root of %s (relative %s)" % (file.path, rel))
    return file.path[:-len(rel) - 1]

def _windows_installer_resources(_os, _inputs):
    """`linux-archive nsis` runs parallel LZMA repacking across worker threads.

    It takes about 14 minutes, and an archive takes one or two. So it reserves less than it uses: two installers must not
    keep another archive waiting.
    """
    return {"cpu": 4, "memory": 2048}

def _windows_installer_impl(ctx):
    dist = ctx.attr.dist[IntellijDistInfo]
    if dist.resolved_layout == None:
        fail("%s: `dist` must be a layout-only distribution with resolved_layout" % ctx.label, attr = "dist")
    if dist.home_prefix:
        fail("%s: a Windows NSIS installer needs a distribution with the home at its root" % ctx.label)
    if not ctx.files.nsis:
        fail("%s: `nsis` must provide the extracted NSIS compiler files" % ctx.label, attr = "nsis")
    if not ctx.files._nsis_conf:
        fail("%s: `_nsis_conf` has no files" % ctx.label)

    nsis_dir = _repo_root_of(ctx.files.nsis[0])
    nsis_conf_dirs = {file.dirname: True for file in ctx.files._nsis_conf}
    if len(nsis_conf_dirs) != 1:
        fail("%s: `_nsis_conf` files span %d directories, expected one" % (ctx.label, len(nsis_conf_dirs)))
    nsis_conf_dir = nsis_conf_dirs.keys()[0]

    exe = ctx.actions.declare_file(ctx.label.name + ".exe")
    uninstaller = ctx.actions.declare_file(ctx.label.name + ".Uninstall.exe") if ctx.attr.publish_uninstaller else None
    signing = native_files_signing_for(ctx, "all", "")

    args = ctx.actions.args()
    args.add("nsis")
    args.add(dist.resolved_layout.path, format = "--resolved-layout=%s")
    args.add(nsis_dir, format = "--nsis-dir=%s")
    args.add(nsis_conf_dir, format = "--nsis-conf-dir=%s")
    for img in ctx.files.images:
        args.add(img, format = "--image=%s")
    for custom_nsi in ctx.files.custom_nsi_files:
        args.add(custom_nsi, format = "--custom-nsi=%s")
    args.add(ctx.file.application_info, format = "--application-info=%s")
    args.add(ctx.file._build_number, format = "--build-number=%s")
    args.add(DIST_PINNED_BUILD_DATE_IN_SECONDS, format = "--mtime=%s")
    args.add(ctx.attr.arch, format = "--arch=%s")
    args.add(ctx.file.launch_model, format = "--launch-model=%s")
    if ctx.attr.system_selector:
        args.add(ctx.attr.system_selector, format = "--system-selector=%s")
    if uninstaller:
        args.add(uninstaller, format = "--uninstaller-out=%s")
    args.add(exe, format = "--out=%s")

    outputs = [exe] + ([uninstaller] if uninstaller else [])
    validations = []
    exe_signed_files = None
    uninstaller_signed_files = None
    if signing:
        exe_signed_files = ctx.actions.declare_file(ctx.label.name + ".exe.signed_files.txt")
        outputs.append(exe_signed_files)
        args.add(signing.client, format = "--sign-client=%s")
        args.add(signing.options, format = "--sign-options=%s")
        args.add(signing.credentials, format = "--sign-credentials=%s")
        args.add(exe_signed_files, format = "--signed-files=%s")
        if uninstaller:
            uninstaller_signed_files = ctx.actions.declare_file(ctx.label.name + ".uninstaller.signed_files.txt")
            outputs.append(uninstaller_signed_files)
            args.add(uninstaller_signed_files, format = "--uninstaller-signed-files=%s")

    direct_inputs = (
        [dist.resolved_layout, ctx.file.application_info, ctx.file.launch_model, ctx.file._build_number] +
        ctx.files.images +
        ctx.files.custom_nsi_files +
        ctx.files._nsis_conf +
        ctx.files.nsis +
        _mac_zips_first(ctx)
    )
    transitive_inputs = [dist.resolved_files] + ([signing.inputs] if signing else [])
    inputs = depset(direct_inputs, transitive = transitive_inputs)
    exec_reqs = (
        SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS | {"no-cache": "1"} if signing else _ARCHIVE_EXECUTION_REQUIREMENTS
    )
    ctx.actions.run(
        executable = ctx.executable._archive_tool,
        arguments = [args],
        inputs = inputs,
        outputs = outputs,
        execution_requirements = exec_reqs,
        resource_set = _windows_installer_resources,
        mnemonic = "DistWindowsInstaller",
        progress_message = "Building the Windows NSIS installer %{label}",
    )

    if ctx.file.win_zip:
        checked = ctx.actions.declare_file(ctx.label.name + ".checked")
        check_args = [
            "check-nsis-zip",
            "--exe=" + exe.path,
            "--zip=" + ctx.file.win_zip.path,
            "--stamp=" + checked.path,
        ]
        ctx.actions.run(
            executable = ctx.executable._archive_tool,
            arguments = check_args,
            inputs = [exe, ctx.file.win_zip],
            outputs = [checked],
            execution_requirements = {"block-network": "1"},
            mnemonic = "DistWindowsInstallerCheck",
            progress_message = "Comparing Windows NSIS installer %{label} with .win.zip",
        )
        validations.append(checked)

    if signing:
        signed_entries = [struct(output = exe, signed_files = exe_signed_files)]
        if uninstaller:
            signed_entries.append(struct(output = uninstaller, signed_files = uninstaller_signed_files))
        validations.append(check_native_files_signatures(
            ctx,
            signing,
            ctx.label.name + ".signatures",
            signed_entries,
            ctx.executable._native_files,
            dist_tool_inputs(ctx.attr._native_files),
        ))

    return [
        DefaultInfo(files = depset([exe])),
        WindowsInstallerInfo(exe = exe, uninstaller = uninstaller),
        OutputGroupInfo(_validation = depset(validations)),
    ]

ide_windows_installer = rule(
    doc = """The Windows NSIS `.exe` installer (and optional standalone `Uninstall.exe`) of a Windows installer export.

Compiles `community/build/conf/nsis/idea.nsi` with the pinned `@nsis_extracted` (or `@nsisbi_extracted`) compiler,
optionally signing `Uninstall.exe` and the resulting `.exe` via JetSign when `native_files_signing` is enabled.
Validation actions compare the unpacked `.exe` contents with `win_zip` (`DistWindowsInstallerCheck`) and verify the
signer certificates against `codesignWindowsCertificate` (`CheckNativeFilesSignatures`).""",
    implementation = _windows_installer_impl,
    attrs = {
        "application_info": attr.label(
            allow_single_file = True,
            doc = "`ApplicationInfo.xml` of the product.",
            mandatory = True,
        ),
        "arch": attr.string(doc = "Target Windows CPU architecture (`x64` or `aarch64`).", mandatory = True),
        "custom_nsi_files": attr.label_list(allow_files = True, doc = "Custom `.nsi`/`.ini` files overriding `nsis_conf`."),
        "dist": attr.label(
            doc = "The layout-only installer distribution of a Windows platform (`resolved_layout`).",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "images": attr.label(
            allow_files = True,
            doc = "Filegroup of Windows installer artwork (`install.ico`, `uninstall.ico`, `logo.bmp`, `headerlogo.bmp`).",
            mandatory = True,
        ),
        "launch_model": attr.label(
            allow_single_file = [".json"],
            doc = "`ProductLaunchModel` JSON file (synthesized by `dist_launch_model`) providing `baseFileName`, `productCode`, and `windowsInstaller`.",
            mandatory = True,
        ),
        "mac_archives": attr.label_list(
            doc = "The `ide_mac_sit` targets that the action waits for, see `signed_mac_zips`.",
            providers = [MacSitInfo],
        ),
        "nsis": attr.label(
            allow_files = True,
            default = Label("@nsis_extracted//:files"),
            doc = "Extracted NSIS (`@nsis_extracted//:files`) or NSISBI (`@nsisbi_extracted//:files`) compiler files.",
        ),
        "publish_uninstaller": attr.bool(default = True, doc = "Whether to emit standalone `Uninstall.exe`."),
        "system_selector": attr.string(default = "", doc = "Optional override for `PRODUCT_PATHS_SELECTOR` (defaults to `dataDirectoryName` in `product-info.json`)."),
        "win_zip": attr.label(
            allow_single_file = [".zip"],
            doc = "Optional `.win.zip` target validated for byte-for-byte file equivalence against the `.exe`.",
        ),
        "_archive_tool": attr.label(default = Label(_LINUX_ARCHIVE_TOOL), executable = True, cfg = "exec"),
        "_build_number": attr.label(
            allow_single_file = True,
            default = Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_build_number_file"),
        ),
        "_native_files": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:native_files"),
            executable = True,
            cfg = "exec",
        ),
        "_nsis_conf": attr.label(
            allow_files = True,
            default = Label("//build/conf/nsis:nsis_conf"),
        ),
    } | NATIVE_FILES_SIGNING_ATTRS,
)

def rlocation_path(ctx, file):
    """The `$(rlocationpath)` of `file`."""
    path = file.short_path
    return path[3:] if path.startswith("../") else ctx.workspace_name + "/" + path

def _single_file(target, attr):
    files = target[DefaultInfo].files.to_list()
    if len(files) != 1:
        fail("%s gives %d files, and the installer inputs need one" % (target.label, len(files)), attr = attr)
    return files[0]

def is_linux_platform(platform):
    """Whether the installers of `platform` are the ones of Linux."""
    return platform.startswith("linux_")

def _installer_entry(ctx, installer):
    entry = {
        "file": rlocation_path(ctx, installer.file),
        "checksums": rlocation_path(ctx, installer.checksums),
        "sha256": rlocation_path(ctx, installer.sha256),
        "sha512": rlocation_path(ctx, installer.sha512),
    }
    for key, file in [
        ("sbom", installer.sbom),
        ("sha256Signature", installer.sha256_signature),
        ("sha512Signature", installer.sha512_signature),
    ]:
        if file:
            entry[key] = rlocation_path(ctx, file)
    return entry

def _ide_installer_inputs_impl(ctx):
    platforms = sorted(ctx.attr.platforms.keys())
    targets = [ctx.attr.artifacts]
    runfile_files = []
    manifest = {
        "artifacts": rlocation_path(ctx, _single_file(ctx.attr.artifacts, "artifacts")),
    }
    exports = []
    for platform in platforms:
        info = ctx.attr.platforms[platform][IdeInstallerPlatformInfo]
        export = {
            "platform": platform,
            "content": rlocation_path(ctx, info.content),
            "productInfo": rlocation_path(ctx, info.product_info),
            "productInfoWithoutRuntime": rlocation_path(ctx, info.product_info_without_runtime),
        }
        runfile_files.extend([info.content, info.product_info, info.product_info_without_runtime])
        for key, installer in [
            ("linuxArchive", info.linux_archive),
            ("windowsZip", info.windows_zip),
            ("windowsZipWithoutRuntime", info.windows_zip_without_runtime),
            ("windowsExe", info.windows_exe),
            ("macArchive", info.mac_archive),
            ("macArchiveWithoutRuntime", info.mac_archive_without_runtime),
        ]:
            if installer:
                export[key] = _installer_entry(ctx, installer)
                runfile_files.extend(published_file_outputs(installer))
        for key, file in [
            ("windowsUninstaller", info.windows_uninstaller),
            ("macDmgSbom", info.mac_dmg_sbom),
            ("macDmgSbomWithoutRuntime", info.mac_dmg_sbom_without_runtime),
            ("macNotarizationSubmission", info.mac_sit and info.mac_sit.notarization_submission),
            ("macNotarizationSubmissionWithoutRuntime", info.mac_sit_without_runtime and info.mac_sit_without_runtime.notarization_submission),
        ]:
            if file:
                export[key] = rlocation_path(ctx, file)
                runfile_files.append(file)
        if info.snaps:
            export["snaps"] = {name: _installer_entry(ctx, installer) for name, installer in info.snaps.items()}
            for installer in info.snaps.values():
                runfile_files.extend(published_file_outputs(installer))
        if is_linux_platform(platform) and info.linux_archive == None:
            fail("The Linux platform %s has no linux_archive" % platform, attr = "platforms")
        exports.append(export)
    manifest["exports"] = exports
    if [key for export in exports for key in export if key.startswith("macNotarizationSubmission")]:
        manifest["notaryClient"] = rlocation_path(ctx, ctx.executable._notary_client)
        runfile_files.append(ctx.executable._notary_client)
    if ctx.file.cross_platform_zip:
        manifest["crossPlatformZip"] = rlocation_path(ctx, ctx.file.cross_platform_zip)
        runfile_files.append(ctx.file.cross_platform_zip)
    if ctx.attr.published_plugins:
        manifest["publishedPlugins"] = rlocation_path(ctx, _single_file(ctx.attr.published_plugins, "published_plugins"))
        targets.append(ctx.attr.published_plugins)
    if ctx.attr.published_plugin_problems:
        manifest["publishedPluginProblems"] = rlocation_path(ctx, ctx.file.published_plugin_problems)
        runfile_files.append(ctx.file.published_plugin_problems)
    manifest["skippedSteps"] = sorted([step for step in ctx.attr._skip_steps[BuildSettingInfo].value if step.strip()])

    out = ctx.actions.declare_file(ctx.label.name + ".json")
    ctx.actions.write(out, json.encode_indent(manifest) + "\n")
    runfiles = ctx.runfiles(
        files = [out] + runfile_files,
        transitive_files = depset(transitive = [target[DefaultInfo].files for target in targets]),
    )
    return [DefaultInfo(
        files = depset([out]),
        runfiles = runfiles.merge_all([target[DefaultInfo].default_runfiles for target in targets]),
    )]

ide_installer_inputs = rule(
    doc = """The inputs of an installer target: a manifest `<name>.json` with the `$(rlocationpath)` of each input, see
the file doc. The runfiles hold only the installers with their checksums and their software bills of materials, the manifests,
`product-info.json`, artifacts, and published plugins — zero `.dist` directories and no `stage-home` tool.""",
    implementation = _ide_installer_inputs_impl,
    attrs = {
        "artifacts": attr.label(doc = "The artifact directory of `ide_installer_artifact_directory`.", mandatory = True, allow_files = True),
        "cross_platform_zip": attr.label(
            doc = "Optional cross-platform portable `.zip` archive of `ide_cross_platform_zip`.",
            allow_single_file = [".zip"],
        ),
        "platforms": attr.string_keyed_label_dict(
            doc = "The `ide_installer_platform` targets keyed by platform.",
            mandatory = True,
            providers = [IdeInstallerPlatformInfo],
        ),
        "published_plugin_problems": attr.label(
            doc = "The report of `published_plugin_problems` on `published_plugins`.",
            allow_single_file = [".json"],
        ),
        "published_plugins": attr.label(doc = "The layout of the published plugins.", allow_files = True),
        # The build publishes it with the submissions, and a small Linux agent without a checkout runs it.
        "_notary_client": attr.label(
            default = Label("//build/dist-tools/bins/notary-client:Linux-X86_64"),
            executable = True,
            cfg = "target",
        ),
        "_skip_steps": attr.label(default = Label("//build:installer_skip_steps"), providers = [BuildSettingInfo]),
    },
)

def _ide_installer_check_inputs_impl(ctx):
    manifest = {
        "product": ctx.attr.product,
        "artifacts": rlocation_path(ctx, _single_file(ctx.attr.artifacts, "artifacts")),
    }
    archive = ctx.attr.archive_platform[IdeInstallerPlatformInfo].linux_archive
    if archive == None:
        fail("%s has no linux_archive" % ctx.attr.archive_platform.label, attr = "archive_platform")

    # The checks before a merge also write the software bill of materials, so a library without a license fails them.
    files = published_file_outputs(archive)
    transitive = [ctx.attr.artifacts[DefaultInfo].files, ctx.attr.archive_platform[DefaultInfo].files]
    if ctx.attr.published_plugins:
        manifest["publishedPlugins"] = rlocation_path(ctx, _single_file(ctx.attr.published_plugins, "published_plugins"))
        transitive.append(ctx.attr.published_plugins[DefaultInfo].files)

    layouts = {}
    for platform in sorted(ctx.attr.layouts.keys()):
        info = ctx.attr.layouts[platform][IntellijDistInfo]
        if info.resolved_layout == None:
            fail("%s is not a layout-only distribution" % ctx.attr.layouts[platform].label, attr = "layouts")
        layouts[platform] = rlocation_path(ctx, info.resolved_layout)
        files.append(info.resolved_layout)
        transitive.append(info.resolved_files)
    manifest["layouts"] = layouts

    out = ctx.actions.declare_file(ctx.label.name + ".json")
    ctx.actions.write(out, json.encode_indent(manifest) + "\n")
    return [DefaultInfo(
        files = depset([out]),
        runfiles = ctx.runfiles(files = [out] + files, transitive_files = depset(transitive = transitive)),
    )]

ide_installer_check_inputs = rule(
    doc = """The inputs of the installer check of a product: a manifest `<name>.json` with the `$(rlocationpath)` of each input.

The runfiles hold the resolved layout of every platform with its files, the artifacts, the published plugins, and the
archive of one Linux platform with its software bill of materials. The check thus builds no macOS or Windows archive and no NSIS installer.""",
    implementation = _ide_installer_check_inputs_impl,
    attrs = {
        "archive_platform": attr.label(
            doc = "The `ide_installer_platform` target of the Linux platform whose archive and validations the check builds.",
            mandatory = True,
            providers = [IdeInstallerPlatformInfo],
        ),
        "archive_signatures": attr.label_list(
            doc = "The `ide_installer_archive_signatures` targets of the macOS platforms, whose validations the check builds.",
        ),
        "artifacts": attr.label(doc = "The artifact directory of `ide_installer_artifact_directory`.", mandatory = True, allow_files = True),
        "layouts": attr.string_keyed_label_dict(
            doc = "The layout-only installer distributions keyed by platform.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "product": attr.string(doc = "The `build/dev-build.json` key of the product.", mandatory = True),
        "published_plugins": attr.label(doc = "The layout of the published plugins.", allow_files = True),
    },
)

def _ide_external_plugin_component_impl(ctx):
    files = ctx.files.files
    if not files:
        fail("%s: `files` must not be empty" % ctx.label, attr = "files")

    plugin_dirs = {}
    entries = []
    lib_jars = []
    for file in files:
        if file.is_directory:
            fail("%s: `files` must provide ordinary files, not directory %s" % (ctx.label, file.path), attr = "files")
        archive_path = file.owner.name
        plugin_dir, sep, rel = archive_path.partition("/")
        if not sep or not plugin_dir or not rel:
            fail("%s: expected <pluginDir>/<relativePath>, got '%s'" % (ctx.label, archive_path), attr = "files")
        plugin_dirs[plugin_dir] = True
        is_lib_jar = rel.startswith("lib/") and "/" not in rel.removeprefix("lib/") and rel.endswith(".jar")
        entries.append((rel, file, is_lib_jar))
        if is_lib_jar:
            lib_jars.append((rel, file))
    if len(plugin_dirs) != 1:
        fail("%s: expected one top-level plugin directory, found %s" % (ctx.label, sorted(plugin_dirs)), attr = "files")
    if not lib_jars:
        fail("%s: external plugin has no lib/*.jar files" % ctx.label, attr = "files")

    plugin_dir = plugin_dirs.keys()[0]
    entries = sorted(entries, key = lambda item: item[0])
    lib_jars = [file for _, file in sorted(lib_jars, key = lambda item: item[0])]

    descriptor = ctx.actions.declare_file(ctx.label.name + ".plugin.xml")
    extract_args = ctx.actions.args()
    extract_args.add("extract-plugin-descriptor")
    for jar in lib_jars:
        extract_args.add(jar, format = "--jar=%s")
    extract_args.add(descriptor, format = "--out=%s")
    ctx.actions.run(
        executable = ctx.executable._installer_tool,
        arguments = [extract_args],
        inputs = lib_jars,
        outputs = [descriptor],
        mnemonic = "DistExternalPluginDescriptor",
        progress_message = "Extracting plugin.xml of %{label}",
    )

    spec_file = ctx.actions.declare_file(ctx.label.name + ".spec.json")
    ctx.actions.write(spec_file, json.encode({
        "version": 1,
        "pluginDirectory": "plugins/" + plugin_dir,
        "descriptor": descriptor.path,
        "jars": [],
        "files": [
            {
                "destination": rel,
                "source": file.path,
                "classPath": is_lib_jar,
            }
            for rel, file, is_lib_jar in entries
        ],
    }) + "\n")

    manifest = ctx.actions.declare_file(ctx.label.name + ".component.json")
    classpath_part = ctx.actions.declare_file(ctx.label.name + ".plugin-classpath.part")
    collect_args = ctx.actions.args()
    collect_args.add(manifest, format = "--component-manifest=%s")
    collect_args.add(ctx.attr.component_name, format = "--kind=%s")
    collect_args.add(ctx.attr.target_platform, format = "--platform=%s")
    collect_args.add(spec_file, format = "--plugin-component=%s")
    collect_args.add(classpath_part, format = "--plugin-classpath-part=%s")
    ctx.actions.run(
        executable = ctx.executable._collector,
        arguments = [collect_args],
        inputs = [spec_file, descriptor] + files,
        outputs = [manifest, classpath_part],
        mnemonic = "IntellijDevFiles",
        progress_message = "Collecting external plugin %{label}",
    )
    return [
        DefaultInfo(files = depset([manifest, classpath_part] + files), runfiles = ctx.runfiles(files = files)),
        IntellijDevComponentInfo(
            name = ctx.attr.component_name,
            manifest = manifest,
            payload = depset(files),
            plugin_classpath_part = classpath_part,
            plugin_classpath_prefix = None,
        ),
        DistPlacementInfo(
            files = {"plugins/" + file.owner.name: file for file in files},
            trees = {},
            executables = [],
        ),
    ]

ide_external_plugin_component = rule(
    doc = "Collects an unpacked external plugin zip (`extracted_download_repo`) as an `IntellijDevComponentInfo` with its plugin-classpath record.",
    implementation = _ide_external_plugin_component_impl,
    attrs = {
        "component_name": attr.string(mandatory = True),
        "files": attr.label(mandatory = True, allow_files = True),
        "target_platform": attr.string(mandatory = True),
        "_collector": attr.label(default = Label("//build:dist_packed_jars"), executable = True, cfg = "exec"),
        "_installer_tool": attr.label(default = Label(_DIST_INSTALLER_TOOL), executable = True, cfg = "exec"),
    },
)

def _ide_filter_builtin_modules_impl(ctx):
    out = ctx.actions.declare_file(ctx.attr.out)
    args = ctx.actions.args()
    args.add("filter-builtin-modules")
    args.add(ctx.file.src, format = "--in=%s")
    args.add(out, format = "--out=%s")
    for alias in ctx.attr.allowed_plugin_aliases:
        args.add(alias, format = "--allow-plugin-alias=%s")
    if ctx.attr.clear_file_extensions:
        args.add("--clear-file-extensions")
    ctx.actions.run(
        executable = ctx.executable._installer_tool,
        arguments = [args],
        inputs = [ctx.file.src],
        outputs = [out],
        mnemonic = "DistFilterBuiltinModules",
        progress_message = "Filtering builtin modules of %{label}",
    )
    return [DefaultInfo(files = depset([out]))]

ide_filter_builtin_modules = rule(
    doc = "Filters `listBundledPlugins` output in the same way as `customizeBuiltinModulesAllowOnlySpecified`.",
    implementation = _ide_filter_builtin_modules_impl,
    attrs = {
        "allowed_plugin_aliases": attr.string_list(),
        "clear_file_extensions": attr.bool(),
        "out": attr.string(mandatory = True),
        "src": attr.label(mandatory = True, allow_single_file = True),
        "_installer_tool": attr.label(default = Label(_DIST_INSTALLER_TOOL), executable = True, cfg = "exec"),
    },
)
