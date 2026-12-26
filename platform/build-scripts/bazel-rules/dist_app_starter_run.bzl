"""Runs an app starter of a composed IDE export as a Bazel action, for example `traverseUI` or `listBundledPlugins`."""

load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "INSTALLER_STAMPS_ATTRS", "ide_run_execution_requirements")
load(":intellij_dist.bzl", "IntellijDistInfo", "dist_home_path")

def _app_starter_resources(_os, _inputs):
    """One IDE process: the JVM heap of the export's vmoptions and the threads of its start-up."""
    return {"cpu": 4, "memory": 4096}

def _launcher_path(ctx, info):
    home = dist_home_path(info)
    if info.home_prefix == "Contents":
        return home + "/MacOS/" + ctx.attr.launcher
    if ctx.attr.launcher.endswith(".exe"):
        fail("%s: the run script is a shell script, so a Windows export cannot run" % ctx.label, attr = "launcher")
    return home + "/bin/" + ctx.attr.launcher

def _dist_app_starter_run_impl(ctx):
    info = ctx.attr.dist[IntellijDistInfo]
    if not info.mac_binaries:
        fail("%s: `dist` must be an export, not a local launch" % ctx.label, attr = "dist")
    if ctx.attr.out:
        output = ctx.actions.declare_file(ctx.attr.out)
    else:
        output = ctx.actions.declare_directory(ctx.label.name)
    args = ctx.actions.args()
    args.add(ctx.file._script)
    args.add(_launcher_path(ctx, info))
    args.add(output.path)
    args.add_all(["-D%s=%s" % (key, value) for key, value in sorted(ctx.attr.properties.items())])
    args.add("--")
    args.add_all(ctx.attr.command)
    inputs = [ctx.file._script, info.home]
    env = {}
    if ctx.attr.libraries:
        env["DIST_APP_STARTER_LIBRARIES"] = " ".join(ctx.attr.libraries)
        if ctx.file.libraries_dir:
            env["DIST_APP_STARTER_LIBRARIES_DIR"] = ctx.file.libraries_dir.path
            inputs.append(ctx.file.libraries_dir)
    ctx.actions.run(
        # The shell runs the script, so the action does not depend on the file mode of the script in a checkout.
        executable = "/bin/sh",
        arguments = [args],
        inputs = inputs,
        outputs = [output],
        env = env,
        mnemonic = "DistAppStarterRun",
        progress_message = "Running %s of %s" % (ctx.attr.command[0], ctx.attr.dist.label),
        # The IDE writes only below its work directory and the output. The remote cache keeps the output of a Linux run,
        # so an export with the same bytes runs once. An export with the build number or the build date of an installer
        # build is new in each build, so its run stays out of the remote cache. A macOS run reaches the keychain and the
        # JetBrains daemon of the user, so its output can name the account of the user and never enters the remote cache.
        execution_requirements = {"block-network": "1", "no-remote-cache": "1"} if info.home_prefix == "Contents" else ide_run_execution_requirements(ctx, {"block-network": "1"}),
        resource_set = _app_starter_resources,
    )
    return [DefaultInfo(files = depset([output]))]

dist_app_starter_run = rule(
    doc = """Runs one app starter of an IDE export with the native launcher of the export, and writes its output.

The action starts `MacOS/<launcher>` of a macOS export or `bin/<launcher>` of a Linux export. The launcher reads the
vmoptions and `product-info.json` of the export, as for a user. `IJ_JAVA_OPTIONS` adds a headless run, a disabled
built-in server, the `properties`, and new config, system, log, plugins, home and temporary directories in a work
directory. The script removes the work directory at the end.

The output is a directory `<name>`, or the file `out` when it is set. Each `@OUT@` of `command` becomes the absolute path
of the output.

The output depends on the export, so a new build number changes the export and runs the action again. A Linux run
is hermetic: the network is blocked, the IDE finds no state of the user, and it reads only the fonts of the JBR of the
export and the `libraries` before the libraries of the host. A macOS run also reaches the keychain and
the JetBrains daemon of the user, which the sandbox does not hide. So its output can depend on the account of the user,
and the action keeps it out of the remote cache. A Windows export cannot run: the run script is a shell script.""",
    implementation = _dist_app_starter_run_impl,
    attrs = {
        "dist": attr.label(
            doc = "The export to run, an `intellij_components_dist` target without `local_launch`.",
            mandatory = True,
            providers = [IntellijDistInfo],
        ),
        "launcher": attr.string(
            doc = "The file name of the native launcher of the export, the base file name of the product.",
            mandatory = True,
        ),
        "command": attr.string_list(
            doc = "The app starter id and its arguments. `@OUT@` names the output.",
            mandatory = True,
        ),
        "properties": attr.string_dict(
            doc = "More system properties of the IDE process.",
        ),
        "libraries": attr.string_list(
            doc = "Libraries of the home, as paths relative to it, that a Linux run loads before the libraries of the " +
                  "host. A build agent can lack a library that the IDE loads, for example fontconfig.",
        ),
        "libraries_dir": attr.label(
            doc = "The directory that holds the `libraries`, for an export whose home lacks them. The paths of the " +
                  "`libraries` are then relative to this directory.",
            allow_single_file = True,
        ),
        "out": attr.string(
            doc = "The file name of a file output. Without it, the output is the directory `<name>`.",
        ),
        "_script": attr.label(
            default = ":dist_app_starter_run.sh",
            allow_single_file = True,
        ),
    } | INSTALLER_STAMPS_ATTRS,
)
