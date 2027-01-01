"""The snap packages of the installers of Linux.

The rule is apart from `ide_installer_rules.bzl`, because a snap can wait for the macOS archives, see `ide_linux_snaps`.
"""

load("//platform/build-scripts/bazel-rules:dist_build_date.bzl", "DIST_PINNED_BUILD_DATE_IN_SECONDS")
load("//platform/build-scripts/bazel-rules:intellij_dist.bzl", "IntellijDistInfo")
load(":ide_mac_archive_rules.bzl", "MacSitInfo")

LinuxSnapsInfo = provider(
    doc = "The snap packages of a product, as one action writes them.",
    fields = {
        "check_arguments": "Dictionary from a platform to the arguments of `snap-archive check` that the snaps of the platform share.",
        "check_inputs": "Dictionary from a platform to the depset of the files that these arguments name.",
        "snaps": "Dictionary from a platform to the dictionary from the name of a snap to the struct of its `description` and its `file`.",
    },
)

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

def _ide_linux_snaps_impl(ctx):
    common_arguments = [
        "--application-info=" + ctx.file.application_info.path,
        "--desktop-entry=" + ctx.file._desktop_entry.path,
        "--base-file-name=" + ctx.attr.base_file_name,
        "--mtime=" + DIST_PINNED_BUILD_DATE_IN_SECONDS,
    ]
    common_inputs = [ctx.file.application_info, ctx.file._desktop_entry]
    arguments = ["write"] + common_arguments + ["--description=%s=%s" % item for item in ctx.attr.snaps.items()]
    check_arguments = {}
    check_inputs = {}
    snaps = {}
    for platform, target in ctx.attr.dists.items():
        architecture = _SNAP_ARCHITECTURES.get(platform)
        if architecture == None:
            fail("%s: a snap is for %s, not for %s" % (ctx.label, sorted(_SNAP_ARCHITECTURES), platform), attr = "dists")
        dist = target[IntellijDistInfo]
        if dist.resolved_layout == None:
            fail("%s: %s must be a layout-only distribution with resolved_layout" % (ctx.label, target.label), attr = "dists")
        arguments.append("--resolved-layout=%s=%s" % (architecture, dist.resolved_layout.path))
        check_arguments[platform] = common_arguments + [
            "--resolved-layout=" + dist.resolved_layout.path,
            "--arch=" + architecture,
        ]
        check_inputs[platform] = depset(common_inputs + [dist.resolved_layout], transitive = [dist.resolved_files])
        snaps[platform] = {}
        for name, description in ctx.attr.snaps.items():
            snap = ctx.actions.declare_file("%s.%s_%s.snap" % (ctx.label.name, name, platform))
            arguments.append("--snap=%s=%s=%s" % (architecture, name, snap.path))
            snaps[platform][name] = struct(description = description, file = snap)

    outputs = [snap.file for by_name in snaps.values() for snap in by_name.values()]
    if outputs:
        # The tool does not read these files. They only give the order: no later action waits for a snap, and the signature
        # and its check come after an archive of macOS or Windows. Without the order, the snaps take the CPU before them.
        signed = [target[MacSitInfo].sit for target in ctx.attr.mac_archives if target[MacSitInfo].sit]
        ctx.actions.run(
            executable = ctx.executable._snap_archive,
            tools = [ctx.executable._mksquashfs],
            arguments = arguments + [
                "--mksquashfs=" + ctx.executable._mksquashfs.path,
                "--processors=%d" % _PROCESSORS,
                "--work=" + outputs[0].path + ".work",
            ],
            inputs = depset(signed, transitive = check_inputs.values()),
            outputs = outputs,
            execution_requirements = _EXECUTION_REQUIREMENTS,
            resource_set = _snap_resources,
            mnemonic = "DistLinuxSnaps",
            progress_message = "Writing the snap packages %{label}",
        )
    return [
        DefaultInfo(files = depset(outputs)),
        LinuxSnapsInfo(check_arguments = check_arguments, check_inputs = check_inputs, snaps = snaps),
    ]

ide_linux_snaps = rule(
    doc = """The snap packages of a product for each selected Linux platform. `ide_linux_snap` gives one of them.

A snap is the home of the `.tar.gz` with `meta/snap.yaml` and a desktop entry. `snap-archive` packs it with `mksquashfs`,
without `snapcraft` and Docker. The snaps of a platform differ only in the metadata, and the platforms share most jars. So one
action writes every snap, and it compresses each block once.

The action waits for each signed archive of `mac_archives`, because no later action waits for a snap.""",
    implementation = _ide_linux_snaps_impl,
    attrs = {
        "application_info": attr.label(
            allow_single_file = True,
            doc = "The `ApplicationInfo.xml` of the product. It gives the version, the grade, the summary and the desktop entry.",
            mandatory = True,
        ),
        "base_file_name": attr.string(
            doc = "The name of the launcher and of its PNG icon in `bin`.",
            mandatory = True,
        ),
        "dists": attr.string_keyed_label_dict(
            doc = "The layout-only installer distribution of each Linux platform that the build selects.",
            providers = [IntellijDistInfo],
        ),
        "mac_archives": attr.label_list(
            doc = "The `ide_mac_sit` targets of the build. The snaps wait for each archive that the build signs.",
            providers = [MacSitInfo],
        ),
        "snaps": attr.string_dict(doc = "The description of each snap by its name in the store.", mandatory = True),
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
    },
)

def _ide_linux_snap_impl(ctx):
    info = ctx.attr.snaps[LinuxSnapsInfo]
    platform = ctx.attr.platform
    if platform not in info.snaps:
        fail("%s: the build does not select %s, so %s has no snap of it" % (ctx.label, platform, ctx.attr.snaps.label))
    snap = info.snaps[platform][ctx.attr.snap_name]

    checked = ctx.actions.declare_file(ctx.label.name + ".checked")
    ctx.actions.run(
        executable = ctx.executable._snap_archive,
        tools = [ctx.executable._unsquashfs],
        arguments = ["check"] + info.check_arguments[platform] + [
            "--name=" + ctx.attr.snap_name,
            "--description=" + snap.description,
            "--unsquashfs=" + ctx.executable._unsquashfs.path,
            "--snap=" + snap.file.path,
            "--stamp=" + checked.path,
        ],
        inputs = depset([snap.file], transitive = [info.check_inputs[platform]]),
        outputs = [checked],
        execution_requirements = {"block-network": "1", "no-remote-cache": "1", "no-remote-exec": "1"},
        mnemonic = "DistLinuxSnapCheck",
        progress_message = "Checking the snap package %{label}",
    )
    return [DefaultInfo(files = depset([snap.file])), OutputGroupInfo(_validation = depset([checked]))]

ide_linux_snap = rule(
    doc = """One snap package of `ide_linux_snaps`. A validation action reads the snap back and compares it with the layout.""",
    implementation = _ide_linux_snap_impl,
    attrs = {
        "platform": attr.string(mandatory = True, values = sorted(_SNAP_ARCHITECTURES)),
        "snap_name": attr.string(doc = "The name of the snap in the store.", mandatory = True),
        "snaps": attr.label(mandatory = True, providers = [LinuxSnapsInfo]),
        "_snap_archive": attr.label(
            default = Label("//build/dist-tools/bins/snap-archive:snap-archive_opt"),
            executable = True,
            cfg = "exec",
        ),
        "_unsquashfs": attr.label(default = Label("@squashfs_tools//:unsquashfs"), executable = True, cfg = "exec"),
    },
)
