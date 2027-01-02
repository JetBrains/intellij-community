"""The signing of the native files of a native library in Bazel.

The label flag `//platform/build-scripts/bazel-rules:native_files_signing` names a `native_files_signing` target. Its
default names no signing client, so a build writes the native files unsigned. An installer build of the repository that
wraps this one sets the flag to a target with the client, and the string flag `native_files_signing_credentials` to the
credentials file of its agent:

    --@community//platform/build-scripts/bazel-rules:native_files_signing=//build:native_files_signing
    --@community//platform/build-scripts/bazel-rules:native_files_signing_credentials=/path/of/the/credentials

Then the native files tool signs the macOS and the Windows files of a native tree or archive of a macOS, a Windows or
the `all` platform before it writes them. The action `SignNativeFiles` keeps the signed files in the remote cache: the
signing options key it, and the credentials do not. A Linux tree stays unsigned, under its packing action. The exception
is a Linux tree of async-profiler: it holds the agents of every platform, see `native_files_signing_for`.

A native entry that stays in a library jar gets the same signing through `library_overlay_aspect`: one action for each
library jar writes an overlay of the signed entries, and the packer writes the overlay entries in place of the jar
entries. A published plugin pool also holds native files that no library target gives, such as the loose files of
plugin assets and the jars of an unpacked archive. `sign_pool` signs them, and `dist plugin-repository` writes them in
place of the pool files. Similarly, `sign_home` signs the native files of an installer home, both loose files and
entries inside `.jar` files. It splits them into `bin/` + `MacOS/` and stable plugin/runtime buckets so build-stamped
launchers do not invalidate the cache of stable binaries. Then it materializes a replacement tree for
`intellij_components_dist`.

The Bazel tool signs a file without a valid signature and keeps a file with a valid signature from any signer. The legacy
build may replace third-party signatures with JetBrains signatures for pre-signed libraries and Windows plugin binaries.
Each signing action also writes the list of the files that it signed. A validation action `CheckNativeFilesSignatures`,
which no cache keeps, checks each listed file against the pinned certificates of the signing options, and each other
signable file for a signature. `native_files_signing_probe` signs a probe file of each OS at each build, so a new
certificate of the signing service fails the build even when every signed output comes from a cache.
"""

load("@bazel_skylib//rules:common_settings.bzl", "BuildSettingInfo")
load("@rules_java//java:defs.bzl", "JavaInfo")
load(":dist_tool_info.bzl", "dist_tool_inputs")
load(":ij_plugin_library_jars.bzl", "library_jars", "select_library_jar")

NativeFilesSigningInfo = provider(
    doc = "The signing client of the native files, with its options. A target without a client signs nothing.",
    fields = {
        "client": "File: the signing client of the exec platform, or `None`, which turns the signing off.",
        "options": "File: the signing options file of the native files tool, or `None`.",
        "inputs": "depset of File: the client, the options file and the files that the options name.",
        "credentials": "string: the path of the credentials file, which the tool reads at run time without a declaration, or empty.",
        "entitlements": "File: the entitlements of a macOS binary, or `None`. The rule of a macOS archive passes them itself.",
        "gpg_key_identity": "string: the fingerprint of the GPG key that signs the checksums of an installer, or empty.",
        "mac_extensions": "list of string: the other extensions of a macOS file, each as `name=value`, for the same rule.",
    },
)

# The options of the build scripts: `macSigningOptions` and `signMacBinaries` of `sign.kt` sign a Mach-O binary with the
# content type `application/x-mac-app-bin`, the hardened runtime and `--force`. `signWindowsBinaries` signs a Windows
# binary without a valid signature with the content type `application/x-exe` and `jsign_replace`, which replaces an
# invalid signature.
_MAC_CONTENT_TYPE = "application/x-mac-app-bin"
_MAC_EXTENSIONS = [
    ("mac_codesign_options", "runtime"),
    ("mac_codesign_force", "true"),
]
_WINDOWS_CONTENT_TYPE = "application/x-exe"
_WINDOWS_EXTENSIONS = [
    ("jsign_replace", "true"),
]

# The native library whose tree of each platform holds the files of every platform, `ALL_PLATFORMS_LIB` of the `jarpack`
# crate: the profiler copies the agent of a remote target to that machine. So its Linux tree holds macOS and Windows
# files to sign.
_ALL_PLATFORMS_NATIVE_LIB = "async-profiler"

_FLAG = "//platform/build-scripts/bazel-rules:native_files_signing"

def _native_files_signing_impl(ctx):
    client = ctx.file.client
    if not client:
        return [NativeFilesSigningInfo(client = None, options = None, inputs = depset(), credentials = "", entitlements = None, gpg_key_identity = "", mac_extensions = [])]
    mac_extensions = ["%s=%s" % extension for extension in _MAC_EXTENSIONS]
    mac_extensions.insert(1, "mac_codesign_identity=" + ctx.attr.mac_identity)
    lines = ["client-version=" + ctx.attr.client_version, "mac-content-type=" + _MAC_CONTENT_TYPE]
    lines += ["mac-extension=" + extension for extension in mac_extensions]
    lines += [
        "mac-entitlements=" + ctx.file.entitlements.path,
        "mac-certificate=" + ctx.attr.mac_certificate,
        "mac-certificate-property=" + ctx.attr.mac_certificate_property,
        "windows-content-type=" + _WINDOWS_CONTENT_TYPE,
    ]
    lines += ["windows-extension=%s=%s" % extension for extension in _WINDOWS_EXTENSIONS]
    lines += [
        "windows-certificate=" + ctx.attr.windows_certificate,
        "windows-certificate-property=" + ctx.attr.windows_certificate_property,
    ]
    options = ctx.actions.declare_file(ctx.label.name + ".options.txt")
    ctx.actions.write(options, "\n".join(lines) + "\n")
    return [NativeFilesSigningInfo(
        client = client,
        options = options,
        inputs = depset([client, options, ctx.file.entitlements]),
        credentials = ctx.attr._credentials[BuildSettingInfo].value,
        entitlements = ctx.file.entitlements,
        gpg_key_identity = ctx.attr.gpg_key_identity,
        mac_extensions = mac_extensions,
    )]

native_files_signing = rule(
    doc = """The signing client of the native files and the options of `--sign-options` of the native files tool.

Without `client`, the target turns the signing off: the default of the flag `native_files_signing` is such a target.
The options carry the revision of the client and the SHA-256 fingerprints of the macOS and the Windows signing
certificates, so a new revision or a new pin re-signs every native file. A change of the client alone re-signs nothing.""",
    implementation = _native_files_signing_impl,
    attrs = {
        "client": attr.label(
            doc = "The client of the JetBrains signing service, such as `:codesign_client`.",
            allow_single_file = True,
            cfg = "exec",
        ),
        "client_version": attr.string(doc = "The revision of the client. A new value re-signs every native file."),
        "entitlements": attr.label(
            doc = "The entitlements of a macOS binary, as `macSigningOptions` passes them.",
            allow_single_file = True,
            default = "//platform/build-scripts:tools/mac/scripts/entitlements.xml",
        ),
        "gpg_key_identity": attr.string(
            doc = "The fingerprint of the GPG key of the checksums. The options do not hold it, so a new key re-signs no native file.",
        ),
        "mac_certificate": attr.string(doc = "The SHA-256 fingerprint of the macOS signing certificate, in lowercase hex."),
        "mac_certificate_property": attr.string(doc = "The name of the pin of `mac_certificate`, for the error text."),
        "mac_identity": attr.string(doc = "The keychain identity of the macOS signing certificate, `mac_codesign_identity`."),
        "windows_certificate": attr.string(doc = "The SHA-256 fingerprint of the Windows signing certificate, in lowercase hex."),
        "windows_certificate_property": attr.string(doc = "The name of the pin of `windows_certificate`, for the error text."),
        "_credentials": attr.label(
            default = "//platform/build-scripts/bazel-rules:native_files_signing_credentials",
            providers = [BuildSettingInfo],
        ),
    },
)

# The attribute of a rule that signs native files. The label flag selects the signing.
NATIVE_FILES_SIGNING_ATTRS = {
    "_native_files_signing": attr.label(
        default = _FLAG,
        providers = [NativeFilesSigningInfo],
    ),
}

# A signing action runs the client, which reads the credentials file of the agent and the network. So it runs without the
# sandbox and on the host. The remote cache keeps its output: the credentials are not in its key.
SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS = {
    "no-remote-exec": "1",
    "no-sandbox": "1",
    "requires-network": "1",
}

# A check that no cache keeps: it must see the signatures of each build.
_UNCACHED_EXECUTION_REQUIREMENTS = {
    "no-cache": "1",
    "no-remote-cache": "1",
    "no-remote-exec": "1",
}

def native_files_signing_for(ctx, platform, native_lib):
    """The signing of the native files of `native_lib` for `platform`, or `None` when the build signs none.

    Args:
        ctx: the context of a rule with `NATIVE_FILES_SIGNING_ATTRS`.
        platform: a `HOST_PLATFORMS` token or `all`. A Linux platform signs nothing, except for async-profiler, whose
            Linux tree holds the files of every platform.
        native_lib: the Maven artifact name of the native library, for example `jna`.

    Returns:
        The `NativeFilesSigningInfo` of the flag, or `None`.
    """
    signing = ctx.attr._native_files_signing[NativeFilesSigningInfo]
    if not signing.client or (platform.startswith("linux_") and native_lib != _ALL_PLATFORMS_NATIVE_LIB):
        return None
    if not signing.credentials:
        fail("--@community%s names a signing client, so --@community%s_credentials must name the credentials file" % (_FLAG, _FLAG))
    return signing

def add_signing_arguments(args, signing, signed_files):
    """Adds the four signing options of the native files tool to `args`.

    Args:
        args: the arguments of the signing action.
        signing: the `NativeFilesSigningInfo` of the signing.
        signed_files: the declared output that lists the files that the action signs.
    """
    args.add(signing.client, format = "--sign-client=%s")
    args.add(signing.options, format = "--sign-options=%s")
    args.add(signing.credentials, format = "--sign-credentials=%s")
    args.add(signed_files, format = "--signed-files=%s")

def check_native_files_signatures(ctx, signing, name, signed, tool, tool_inputs):
    """Declares the check of the signed trees or archives `signed` and returns its stamp, a validation output.

    Args:
        ctx: the rule context.
        signing: the `NativeFilesSigningInfo` of the signing.
        name: the name of the stamp file.
        signed: a list of `struct(output, signed_files)`: each signed tree or archive with the list of the files that its
            action signed.
        tool: the native files tool, an executable.
        tool_inputs: the tool inputs of `dist_tool_inputs`.

    Returns:
        The stamp file.
    """
    stamp = ctx.actions.declare_file(name)
    args = ctx.actions.args()
    args.add(stamp, format = "--check-signatures=%s")
    args.add(signing.options, format = "--sign-options=%s")
    for entry in signed:
        args.add_all([entry.output], format_each = "--signed=%s", expand_directories = False)
        args.add(entry.signed_files, format = "--signed-files=%s")
    ctx.actions.run(
        mnemonic = "CheckNativeFilesSignatures",
        inputs = depset([entry.output for entry in signed] + [entry.signed_files for entry in signed] + [signing.options]),
        outputs = [stamp],
        executable = tool,
        tools = tool_inputs,
        execution_requirements = _UNCACHED_EXECUTION_REQUIREMENTS,
        arguments = [args],
        progress_message = "Checking the signatures of the native files of %{label}",
    )
    return stamp

# The platforms of the probe: one archive of each OS that a client signs.
_PROBE_PLATFORMS = ["darwin_aarch64", "windows_x64"]

def _native_files_signing_probe_impl(ctx):
    signing = native_files_signing_for(ctx, _PROBE_PLATFORMS[0], ctx.attr.native_lib)
    if not signing:
        return [DefaultInfo(files = depset())]
    jar = select_library_jar(ctx.attr.jar_name, library_jars(ctx.attr.library), ctx.attr.library.label, attr = "jar_name")
    tool = ctx.executable._native_files
    tools = dist_tool_inputs(ctx.attr._native_files)
    archives = []
    for platform in _PROBE_PLATFORMS:
        archive = ctx.actions.declare_file("%s.%s.tar" % (ctx.label.name, platform))
        signed_files = ctx.actions.declare_file("%s.%s.signed_files.txt" % (ctx.label.name, platform))
        args = ctx.actions.args()
        args.add(jar, format = "--library=%s")
        args.add(ctx.attr.native_lib, format = "--native-lib=%s")
        args.add(platform, format = "--platform=%s")
        args.add(archive, format = "--archive=%s")
        add_signing_arguments(args, signing, signed_files)
        ctx.actions.run(
            mnemonic = "SignNativeFilesProbe",
            inputs = depset([jar], transitive = [signing.inputs]),
            outputs = [archive, signed_files],
            executable = tool,
            tools = tools,
            execution_requirements = SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS | _UNCACHED_EXECUTION_REQUIREMENTS,
            arguments = [args],
            progress_message = "Signing the %s probe files of %%{label}" % platform,
        )
        archives.append(struct(output = archive, signed_files = signed_files))
    return [DefaultInfo(files = depset([check_native_files_signatures(ctx, signing, ctx.label.name + ".signatures", archives, tool, tools)]))]

native_files_signing_probe = rule(
    doc = """Signs the files of a native library for one macOS and one Windows platform at each build, and checks their
signer certificates against the pins of the signing options.

The signing service holds the certificates, so a new certificate changes no input of a signing action, and a cache can
still give the files of the old one. No cache keeps the probe, so it sees the certificate of each build. Without a
signing client, the target is empty. An installer target takes its file as a validation output.""",
    implementation = _native_files_signing_probe_impl,
    attrs = {
        "jar_name": attr.string(mandatory = True, doc = "The file name of the jar of `library`, with or without the version."),
        "library": attr.label(mandatory = True, providers = [JavaInfo], doc = "The library target of the probe files."),
        "native_lib": attr.string(mandatory = True, doc = "The Maven artifact name of the library."),
        "_native_files": attr.label(
            default = "//platform/build-scripts/bazel-rules:native_files",
            executable = True,
            cfg = "exec",
        ),
    } | NATIVE_FILES_SIGNING_ATTRS,
)

LibraryOverlayInfo = provider(
    doc = "The overlays of the signed native entries of the library jars of a library target and of what it exports.",
    fields = {
        "overlays": """depset of struct(jar, overlay, check): each library jar with its overlay zip and the stamp of the
        check of the overlay. Empty without a signing client.""",
        "signing": "bool: whether the build signs, so each library jar must have an overlay.",
    },
)

# The rule kinds whose own jars are library jars: `jvm_import` of a Maven library and `java_import` of a local one. A
# multi-jar library is a `java_library` that exports one `jvm_import` for each jar, so the aspect reaches the jars
# through `exports`. A module target has its own jar too, and the aspect declares nothing for it.
_LIBRARY_KINDS = ["jvm_import", "java_import"]

# `exports` and `runtime_deps` lead from a library target to the targets of its jars, and `packed_deps` leads from an
# `ij_plugin_module` target to its libraries.
_OVERLAY_ATTRS = ["exports", "runtime_deps", "packed_deps"]

_NO_OVERLAYS = LibraryOverlayInfo(overlays = depset(), signing = False)

def sign_library_jar(ctx, signing, jar, prefix):
    """Declares the `SignNativeFiles` action that writes the overlay of the signed native entries of the library jar `jar`.

    A jar without such an entry gets an empty overlay, and the signing client does not run for it.

    Args:
        ctx: the context of a rule or an aspect with `NATIVE_FILES_SIGNING_ATTRS` and the `_native_files` tool.
        signing: the `NativeFilesSigningInfo` of `native_files_signing_for`.
        jar: the library jar.
        prefix: the path prefix of the outputs, unique in the package.

    Returns:
        `struct(jar, overlay, check)`: the jar, its overlay zip and the stamp of the check of the overlay.
    """
    signed = _sign_overlay(ctx, signing, "--library", jar, prefix, "Signing the native entries of %s of %%{label}" % jar.basename)
    return struct(jar = jar, overlay = signed.overlay, check = signed.check)

def _sign_overlay(ctx, signing, input_option, input, prefix, progress_message):
    """Declares the `SignNativeFiles` action that writes the overlay of the signed entries of the archive `input`.

    Returns:
        `struct(overlay, check)`: the overlay zip and the stamp of its check.
    """
    tool = ctx.executable._native_files
    tools = dist_tool_inputs(ctx.attr._native_files)
    overlay = ctx.actions.declare_file(prefix + ".zip")
    signed_files = ctx.actions.declare_file(prefix + ".signed_files.txt")
    args = ctx.actions.args()
    args.add(input, format = input_option + "=%s")
    args.add(overlay, format = "--overlay=%s")
    add_signing_arguments(args, signing, signed_files)
    ctx.actions.run(
        mnemonic = "SignNativeFiles",
        inputs = depset([input], transitive = [signing.inputs]),
        outputs = [overlay, signed_files],
        executable = tool,
        tools = tools,
        execution_requirements = SIGN_NATIVE_FILES_EXECUTION_REQUIREMENTS,
        arguments = [args],
        progress_message = progress_message,
    )
    check = check_native_files_signatures(
        ctx,
        signing,
        prefix + ".signatures",
        [struct(output = overlay, signed_files = signed_files)],
        tool,
        tools,
    )
    return struct(overlay = overlay, check = check)

def sign_pool(ctx, signing, manifest, files, prefix):
    """Declares the signing of the native files of a published plugin pool, which `dist plugin-repository` applies.

    One action selects the signing candidates of the pool: each native file and each native entry of a jar of the pool
    that carries no signature. A loose Windows file below a `*.framework/` directory is no candidate. The action writes
    the candidates into a zip under names from their content, and an index from each pool path to its candidate. It
    signs nothing. A `SignNativeFiles` action signs the candidates, and a check checks the signed overlay. A stamp, a
    code change or a ZKM seed changes the pool but not the candidates, so the remote cache keeps the signed overlay.

    Args:
        ctx: the context of a rule with `NATIVE_FILES_SIGNING_ATTRS` and the `_native_files` tool.
        signing: the `NativeFilesSigningInfo` of `native_files_signing_for`.
        manifest: the manifest of the pool, `ContextPluginInfo.manifest`.
        files: depset of File: each file and tree of the pool that the manifest names.
        prefix: the path prefix of the outputs, unique in the package.

    Returns:
        `struct(index, overlay, check)`: the candidate index, the signed overlay and the stamp of its check.
    """
    candidates = ctx.actions.declare_file(prefix + ".candidates.zip")
    index = ctx.actions.declare_file(prefix + ".candidates.tsv")
    args = ctx.actions.args()
    args.add(manifest, format = "--pool=%s")
    args.add(candidates, format = "--candidates=%s")
    args.add(index, format = "--candidate-index=%s")
    ctx.actions.run(
        mnemonic = "SelectNativeFileCandidates",
        inputs = depset([manifest], transitive = [files]),
        outputs = [candidates, index],
        executable = ctx.executable._native_files,
        tools = dist_tool_inputs(ctx.attr._native_files),
        arguments = [args],
        progress_message = "Selecting the unsigned native files of the pool %s of %%{label}" % manifest.basename,
    )
    signed = _sign_overlay(ctx, signing, "--candidates", candidates, prefix + ".signed", "Signing the native files of the pool %s of %%{label}" % manifest.basename)
    return struct(index = index, overlay = signed.overlay, check = signed.check)

_LOCAL_HOME_SIGNING_EXECUTION_REQUIREMENTS = {
    "block-network": "1",
    "no-remote-cache": "1",
    "no-remote-exec": "1",
}

def _runfile_path(ctx, file):
    path = file.short_path
    return path[3:] if path.startswith("../") else ctx.workspace_name + "/" + path

def sign_home(ctx, signing, home, home_path, prefix, runtime_files = None, resigned_mac_library_dirs = []):
    """Declares the signing of the native files of an installer home and materializes a replacement tree.

    One local action selects the unsigned native files below `home_path`. It selects loose Mach-O binaries, `.exe`,
    `.dll`, and `bin/**/*.ps1` files, and unsigned native entries inside `.jar` and `.egg` files, without following links or
    opening nested jars. Below a `*.framework/` directory, it selects only loose Mach-O binaries, because a Windows
    signature makes the signature of the framework invalid. It writes two content-addressed candidate zips:
    - `bin` (`bin/` and `MacOS/`): holds launchers whose bytes change on each build number;
    - `stable` (all other paths, such as `plugins/`, `lib/`, and `jbr/`, including `.jar` entries): stays stable across
      build numbers so the remote cache keeps its signed overlay.

    When `runtime_files` is provided, `home` is a local launch metadata directory (`local-layout.json`). Both selection
    and materialization resolve files directly from `runtime_files` without composing a full export.

    Each bucket gets its own `SignNativeFiles` and `CheckNativeFilesSignatures` actions. One local action materializes
    both signed overlays into a replacement tree directory for `intellij_components_dist`, rewriting each `.jar` that
    received signed entries.

    Args:
        ctx: the context of a rule with `NATIVE_FILES_SIGNING_ATTRS` and the `_native_files` tool.
        signing: the `NativeFilesSigningInfo` of `native_files_signing_for`.
        home: the declared output directory `IntellijDistInfo.home`.
        home_path: the exec path of the IDE home (`dist_home_path(info)`).
        prefix: the path prefix of the outputs, unique in the package.
        runtime_files: optional depset of `IntellijDistInfo.runtime_files` for a local launch input.
        resigned_mac_library_dirs: the directories of the home whose macOS libraries get a new signature even when another
            signer signed them.

    Returns:
        `struct(tree, checks)`: the replacement tree directory and the list of `CheckNativeFilesSignatures` stamps.
    """
    tool = ctx.executable._native_files
    tools = dist_tool_inputs(ctx.attr._native_files)
    stable_candidates = ctx.actions.declare_file(prefix + ".stable.candidates.zip")
    stable_index = ctx.actions.declare_file(prefix + ".stable.candidates.tsv")
    bin_candidates = ctx.actions.declare_file(prefix + ".bin.candidates.zip")
    bin_index = ctx.actions.declare_file(prefix + ".bin.candidates.tsv")
    tree = ctx.actions.declare_directory(prefix + ".overlay")
    select_args = ctx.actions.args()
    materialize_args = ctx.actions.args()
    materialize_args.add(tree.path, format = "--materialize-overlay=%s")
    if runtime_files != None:
        files = runtime_files.to_list()
        spec = ctx.actions.declare_file(prefix + ".home.json")
        ctx.actions.write(spec, json.encode({
            "layout": home_path + "/local-layout.json",
            "runfiles": {_runfile_path(ctx, file): file.path for file in files if not file.is_directory},
            "directoryRunfiles": {_runfile_path(ctx, file): file.path for file in files if file.is_directory},
        }))
        select_args.add(spec, format = "--home-spec=%s")
        materialize_args.add(spec, format = "--home-spec=%s")
        select_inputs = depset([spec, home], transitive = [runtime_files])
        select_requirements = _LOCAL_HOME_SIGNING_EXECUTION_REQUIREMENTS
    else:
        # The sandbox replaces each file of a directory with a link, and the selection skips the links of a home.
        select_requirements = _LOCAL_HOME_SIGNING_EXECUTION_REQUIREMENTS | {"no-sandbox": "1"}
        select_args.add(home_path, format = "--home=%s")
        materialize_args.add(home_path, format = "--home=%s")
        select_inputs = depset([home])
    select_args.add_all(resigned_mac_library_dirs, format_each = "--resign-mac-libraries=%s")
    select_args.add(stable_candidates, format = "--candidates=%s")
    select_args.add(stable_index, format = "--candidate-index=%s")
    select_args.add(bin_candidates, format = "--bin-candidates=%s")
    select_args.add(bin_index, format = "--bin-candidate-index=%s")
    ctx.actions.run(
        mnemonic = "SelectNativeFileCandidates",
        inputs = select_inputs,
        outputs = [stable_candidates, stable_index, bin_candidates, bin_index],
        executable = tool,
        tools = tools,
        execution_requirements = select_requirements,
        arguments = [select_args],
        progress_message = "Selecting the unsigned native files of %{label}",
    )
    stable = _sign_overlay(
        ctx,
        signing,
        "--candidates",
        stable_candidates,
        prefix + ".stable.signed",
        "Signing the stable native files of %{label}",
    )
    bin_signed = _sign_overlay(
        ctx,
        signing,
        "--candidates",
        bin_candidates,
        prefix + ".bin.signed",
        "Signing the launcher and bin native files of %{label}",
    )
    materialize_args.add(stable_index, format = "--candidate-index=%s")
    materialize_args.add(stable.overlay, format = "--overlay=%s")
    materialize_args.add(bin_index, format = "--candidate-index=%s")
    materialize_args.add(bin_signed.overlay, format = "--overlay=%s")
    ctx.actions.run(
        mnemonic = "MaterializeNativeFilesOverlay",
        inputs = depset([stable_index, stable.overlay, bin_index, bin_signed.overlay], transitive = [select_inputs]),
        outputs = [tree],
        executable = tool,
        tools = tools,
        execution_requirements = _LOCAL_HOME_SIGNING_EXECUTION_REQUIREMENTS,
        arguments = [materialize_args],
        progress_message = "Materializing the signed native files overlay of %{label}",
    )
    return struct(tree = tree, checks = [stable.check, bin_signed.check])

def _library_overlay_aspect_impl(target, ctx):
    signing = native_files_signing_for(ctx, "all", "")
    if not signing:
        return [_NO_OVERLAYS]
    transitive = []
    for name in _OVERLAY_ATTRS:
        value = getattr(ctx.rule.attr, name, None)
        if type(value) == "list":
            transitive += [dep[LibraryOverlayInfo].overlays for dep in value if LibraryOverlayInfo in dep]
    own = []
    if ctx.rule.kind in _LIBRARY_KINDS and JavaInfo in target:
        for jar in target[JavaInfo].runtime_output_jars:
            own.append(sign_library_jar(ctx, signing, jar, "%s.native_overlay/%s" % (ctx.label.name, jar.basename)))
    return [LibraryOverlayInfo(overlays = depset(own, transitive = transitive), signing = True)]

library_overlay_aspect = aspect(
    doc = """Signs the native entries of each library jar that stay in the jar, one `SignNativeFiles` action per jar.

The action belongs to the library target, so each consumer of the jar shares it: a content module jar, a platform jar
and a plugin jar take the same overlay. The packer writes the overlay entries in place of the jar entries. The jar and
the signing options key the action, so the remote cache keeps one overlay for each library version. Bazel does not know
at analysis time which jars hold native entries, so each library jar gets an action, and a jar without such an entry
gets an empty overlay. Without a signing client, the aspect declares nothing.""",
    implementation = _library_overlay_aspect_impl,
    attr_aspects = _OVERLAY_ATTRS,
    provides = [LibraryOverlayInfo],
    attrs = {
        "_native_files": attr.label(
            default = "//platform/build-scripts/bazel-rules:native_files",
            executable = True,
            cfg = "exec",
        ),
    } | NATIVE_FILES_SIGNING_ATTRS,
)

def library_overlays(label, targets, library_jars, excluded_jar = None):
    """The overlays of the packed library jars `library_jars`, from the `library_overlay_aspect` of `targets`.

    With signing on, a packed library jar without an overlay fails the analysis: its target is of a kind that
    `_LIBRARY_KINDS` does not name, or the consumer does not apply the aspect to it.

    Args:
        label: the label of the consumer, for the error text.
        targets: the library or module targets that carry `LibraryOverlayInfo`.
        library_jars: the library jars of the packing action.
        excluded_jar: the jar of the native library of the natives mode, or `None`. Its native tree holds the signed
            files, and the packer refuses its overlay.

    Returns:
        `struct(files, checks)`: the overlay of each jar path for `pack_jar`, and the stamps of the checks of these
        overlays, the validation outputs of the consumer.
    """
    signing = False
    by_path = {}
    for target in targets:
        info = target[LibraryOverlayInfo]
        signing = signing or info.signing
        for entry in info.overlays.to_list():
            by_path[entry.jar.path] = entry
    files = {}
    checks = []
    if not signing:
        return struct(files = files, checks = checks)
    for jar in library_jars:
        if excluded_jar != None and jar.path == excluded_jar.path:
            continue
        entry = by_path.get(jar.path)
        if entry == None:
            fail("%s: the library jar %s has no overlay of its signed native entries" % (label, jar.path))
        files[jar.path] = entry.overlay
        checks.append(entry.check)
    return struct(files = files, checks = checks)
