"""The native files of a library jar for the `non_classpath_data` attribute of `ij_plugin_module`.

The `native-files` tool selects the files of a target platform from the jar, as it does for the native tree of the dev
distribution. So the plugin and the dev distribution get the same files, and no list of native files is written by hand.
"""

load("@rules_java//java:defs.bzl", "JavaInfo")
load("@rules_jvm//:jvm.bzl", _jvm_platform_transition = "jvm_platform_transition")
load("//platform/build-scripts/bazel-rules/ij-target-platforms:defs.bzl", "IJ_TARGET_PLATFORMS", "select_for_target_platform")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":ij_plugin_library_jars.bzl", "library_jars", "remove_version", "select_library_jar")
load(":ij_plugin_non_classpath_data.bzl", "ij_plugin_archive_data")
load(":native_files_signing.bzl", "NATIVE_FILES_SIGNING_ATTRS", "SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS", "add_signing_arguments", "check_native_files_signatures", "native_files_signing_for")

# The value of `packed_deps_entry_renaming` that skips an entry.
_SKIP_ENTRY = "$skip"

# The separator between the jar file name and the entry path in a key of `packed_deps_entry_renaming`.
_JAR_SEPARATOR = "!/"

# The `platform` value that selects the files of every platform.
_ALL_PLATFORMS = "all"

def _skip_rules(skipped, jar):
    """The entry paths of the `$skip` keys of `skipped` that apply to `jar`, without the `<jar>!/` prefix."""
    names = [jar.basename, remove_version(jar.basename)]
    rules = []
    for key, value in skipped.items():
        if value != _SKIP_ENTRY:
            continue
        if _JAR_SEPARATOR in key:
            jar_name, entry = key.split(_JAR_SEPARATOR, 1)
            if jar_name not in names:
                continue
        else:
            entry = key
        if not entry or "\n" in entry:
            fail("unsupported key %r: expected an entry path without line breaks" % key, attr = "skipped")
        rules.append(entry)
    return sorted(rules)

def _native_files_archive_impl(ctx):
    platform = ctx.attr.platform
    if platform != _ALL_PLATFORMS and platform not in IJ_TARGET_PLATFORMS:
        fail("'%s' is not '%s' and not one of %s" % (platform, _ALL_PLATFORMS, IJ_TARGET_PLATFORMS), attr = "platform")
    library = ctx.attr.library[0]
    jar = select_library_jar(ctx.attr.jar_name, library_jars(library), library.label, attr = "jar_name")

    skipped_file = ctx.actions.declare_file(ctx.label.name + ".skipped.txt")
    ctx.actions.write(skipped_file, "".join([rule + "\n" for rule in _skip_rules(ctx.attr.skipped, jar)]))

    archive = ctx.actions.declare_file(ctx.label.name + ".tar")
    signed_files = None
    args = ctx.actions.args()
    args.add(jar, format = "--library=%s")
    args.add(ctx.attr.native_lib, format = "--native-lib=%s")
    args.add(platform, format = "--platform=%s")
    args.add(skipped_file, format = "--skipped-file=%s")
    args.add(archive, format = "--archive=%s")
    signing = native_files_signing_for(ctx, platform, ctx.attr.native_lib)
    if signing:
        signed_files = ctx.actions.declare_file(ctx.label.name + ".signed_files.txt")
        add_signing_arguments(args, signing, signed_files)
    tools = dist_tool_inputs(ctx.attr._tool)
    ctx.actions.run(
        executable = ctx.executable._tool,
        tools = tools,
        arguments = [args],
        inputs = depset([jar, skipped_file], transitive = [signing.inputs] if signing else []),
        outputs = [archive, signed_files] if signing else [archive],
        # Signed, the mnemonic and the execution requirements of a signing action, see `native_files_signing.bzl`.
        mnemonic = "SignNativeFiles" if signing else "NativeFilesArchive",
        execution_requirements = SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS if signing else None,
        progress_message = ("Selecting and signing the %s native files of %s for %%{label}" if signing else "Selecting the %s native files of %s for %%{label}") % (platform, jar.basename),
    )
    checks = [check_native_files_signatures(
        ctx,
        signing,
        ctx.label.name + ".signatures",
        [struct(output = archive, signed_files = signed_files)],
        ctx.executable._tool,
        tools,
    )] if signing else []
    return [DefaultInfo(files = depset([archive])), OutputGroupInfo(_validation = depset(checks))]

native_files_archive = rule(
    doc = """A TAR archive of the native files of a library jar for one target platform, or for all of them.

    The `native-files` tool selects the files and their paths as the native tree of the dev distribution has them. Each
    executable file gets the mode `0755`, each other file `0644`. The tool fails when the jar has a native entry that no
    rule of `skipped` covers, so `skipped` and the jar cannot diverge. With the signing of `native_files_signing.bzl` on,
    the tool signs the macOS and the Windows files of a macOS, a Windows or the `all` archive, and of each archive of
    async-profiler. Use the `native_files` macro.
    """,
    implementation = _native_files_archive_impl,
    attrs = {
        "library": attr.label(
            mandatory = True,
            providers = [JavaInfo],
            # the jar is the same for each target platform, as in `packed_deps`
            cfg = _jvm_platform_transition,
            doc = "The library target, for example `@lib//:libraries-jna-jna`.",
        ),
        "jar_name": attr.string(
            mandatory = True,
            doc = "The file name of the jar of `library`, with or without the version, for example `jna.jar`.",
        ),
        "native_lib": attr.string(
            mandatory = True,
            doc = "The Maven artifact name of the library, for example `jna`. The tool refuses a jar of another library.",
        ),
        "platform": attr.string(
            mandatory = True,
            doc = "An `IJ_TARGET_PLATFORMS` entry, or `all` for the files of every platform.",
        ),
        "skipped": attr.string_dict(
            mandatory = True,
            doc = """The inner dict of `packed_deps_entry_renaming` for `library`. Each key with the value `$skip` is a rule.
            A key with the `<jar>!/` prefix applies only to that jar. A key that ends with `/` covers each entry under it.""",
        ),
        "_tool": attr.label(
            default = "//platform/build-scripts/bazel-rules:native_files",
            executable = True,
            cfg = "exec",
        ),
    } | NATIVE_FILES_SIGNING_ATTRS,
)

def native_files(name, library, jar_name, native_lib, destination, skipped, visibility = None):
    """Declares the native files of a library jar for each target platform, and for the cross-platform variant.

    For each `IJ_TARGET_PLATFORMS` entry and for `all`, the macro declares `<name>_<platform>`: an `ij_plugin_archive_data`
    target that puts the files into `destination`. Its archive is `<name>_<platform>_archive`. Give the targets to
    `non_classpath_data` with `native_files_select`.

    Args:
        name: The prefix of the target names, usually `natives`.
        library: The library target, for example `@lib//:libraries-jna-jna`.
        jar_name: The file name of the jar of `library`, with or without the version.
        native_lib: The Maven artifact name of the library, for example `jna`.
        destination: The directory of the files, relative to the plugin directory, for example `lib/jna`.
        skipped: The inner dict of `packed_deps_entry_renaming` for `library`. The tool fails for a native entry of the jar
            that no `$skip` key covers.
        visibility: The visibility of the `ij_plugin_archive_data` targets.
    """
    for platform in IJ_TARGET_PLATFORMS + [_ALL_PLATFORMS]:
        native_files_archive(
            name = name + "_" + platform + "_archive",
            library = library,
            jar_name = jar_name,
            native_lib = native_lib,
            platform = platform,
            skipped = skipped,
        )
        ij_plugin_archive_data(
            name = name + "_" + platform,
            archive = name + "_" + platform + "_archive",
            destination = destination,
            visibility = visibility,
        )

def native_files_select(label):
    """Gives the `native_files` targets of `label` as a `select()` on the target platform.

    The cross-platform variant gets the files of all platforms, as the build scripts give them without a target OS.

    Args:
        label: The `name` of a `native_files` call with its package, for example `//libraries/jna:natives`.

    Returns:
        The `select()` for `non_classpath_data`.
    """
    return select_for_target_platform(
        {platform: [label + "_" + platform] for platform in IJ_TARGET_PLATFORMS},
        default = [label + "_" + _ALL_PLATFORMS],
    )
