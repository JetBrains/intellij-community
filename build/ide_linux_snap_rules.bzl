"""The snap packages of the installers of Linux.

The rule is apart from `ide_installer_rules.bzl`, because a snap can wait for the macOS archives, see `ide_linux_snap`.
"""

load("//platform/build-scripts/bazel-rules:dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS")
load("//platform/build-scripts/bazel-rules:intellij_dist.bzl", "IntellijDistInfo")
load(":ide_mac_archive_rules.bzl", "MacSitInfo")

# The name of each architecture in a snap.
_SNAP_ARCHITECTURES = {
    "linux_aarch64": "arm64",
    "linux_x64": "amd64",
}

# The threads of `mksquashfs`, which the action reserves. The bytes of a snap do not depend on the number.
_PROCESSORS = 8

# A snap is as large as an installer archive, and almost each change of the sources changes it, so no cache holds it.
_EXECUTION_REQUIREMENTS = {
    "block-network": "1",
    "no-cache": "1",
    "no-remote-exec": "1",
}

def _snap_resources(_os, _inputs):
    """`mksquashfs` holds 1 GiB of data, see `snap-archive`."""
    return {"cpu": _PROCESSORS, "memory": 1280}

def _ide_linux_snap_impl(ctx):
    dist = ctx.attr.dist[IntellijDistInfo]
    if dist.resolved_layout == None:
        fail("%s: `dist` must be a layout-only distribution with resolved_layout" % ctx.label, attr = "dist")
    content_arguments = [
        "--resolved-layout=" + dist.resolved_layout.path,
        "--application-info=" + ctx.file.application_info.path,
        "--desktop-entry=" + ctx.file._desktop_entry.path,
        "--base-file-name=" + ctx.attr.base_file_name,
        "--name=" + ctx.attr.snap_name,
        "--description=" + ctx.attr.description,
        "--arch=" + _SNAP_ARCHITECTURES[ctx.attr.platform],
        "--mtime=" + DIST_PINNED_BUILD_DATE_IN_SECONDS,
    ]
    content_inputs = depset(
        [dist.resolved_layout, ctx.file.application_info, ctx.file._desktop_entry],
        transitive = [dist.resolved_files],
    )

    # The tool does not read these files. They only give the order: Apple needs up to an hour for an archive, and the
    # snaps are ready long before that. Without the order, the snaps take the CPU before the macOS archives.
    notarized = []
    for target in ctx.attr.mac_archives:
        info = target[MacSitInfo]
        if info.notarization_log:
            notarized.append(info.sit)

    snap = ctx.actions.declare_file(ctx.label.name + ".snap")
    ctx.actions.run(
        executable = ctx.executable._snap_archive,
        tools = [ctx.executable._mksquashfs],
        arguments = content_arguments + [
            "--mksquashfs=" + ctx.executable._mksquashfs.path,
            "--processors=%d" % _PROCESSORS,
            "--out=" + snap.path,
        ],
        inputs = depset(notarized, transitive = [content_inputs]),
        outputs = [snap],
        execution_requirements = _EXECUTION_REQUIREMENTS,
        resource_set = _snap_resources,
        mnemonic = "DistLinuxSnap",
        progress_message = "Writing the snap package %{label}",
    )

    checked = ctx.actions.declare_file(ctx.label.name + ".checked")
    ctx.actions.run(
        executable = ctx.executable._snap_archive,
        tools = [ctx.executable._unsquashfs],
        arguments = ["check"] + content_arguments + [
            "--unsquashfs=" + ctx.executable._unsquashfs.path,
            "--snap=" + snap.path,
            "--stamp=" + checked.path,
        ],
        inputs = depset([snap], transitive = [content_inputs]),
        outputs = [checked],
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        mnemonic = "DistLinuxSnapCheck",
        progress_message = "Checking the snap package %{label}",
    )
    return [DefaultInfo(files = depset([snap])), OutputGroupInfo(_validation = depset([checked]))]

ide_linux_snap = rule(
    doc = """The snap package of a Linux platform: the home of the `.tar.gz` with `meta/snap.yaml` and a desktop entry.

`snap-archive` packs the snap with `mksquashfs`, without `snapcraft` and Docker. A validation action reads the snap back and
compares each path, mode, link and size with the resolved layout.""",
    implementation = _ide_linux_snap_impl,
    attrs = {
        "application_info": attr.label(
            allow_single_file = True,
            doc = "`ApplicationInfo.xml` of the product, with the version, the names and the motto.",
            mandatory = True,
        ),
        "base_file_name": attr.string(doc = "The name of the launcher and of the PNG icon in `bin`.", mandatory = True),
        "description": attr.string(mandatory = True),
        "dist": attr.label(
            doc = "The layout-only installer distribution of the platform.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "mac_archives": attr.label_list(
            doc = "The `ide_mac_sit` targets of the build. The snap waits for each archive that the build notarizes.",
            providers = [MacSitInfo],
        ),
        "platform": attr.string(mandatory = True, values = sorted(_SNAP_ARCHITECTURES)),
        "snap_name": attr.string(doc = "The name of the snap in the store.", mandatory = True),
        "_desktop_entry": attr.label(
            allow_single_file = True,
            default = Label("//platform/platform-resources:src/entry.desktop"),
        ),
        "_mksquashfs": attr.label(default = Label("@squashfs_tools//:mksquashfs"), executable = True, cfg = "exec"),
        "_snap_archive": attr.label(
            default = Label("//build/dist-tools/bins/snap-archive:snap-archive_opt"),
            executable = True,
            cfg = "exec",
        ),
        "_unsquashfs": attr.label(default = Label("@squashfs_tools//:unsquashfs"), executable = True, cfg = "exec"),
    },
)
