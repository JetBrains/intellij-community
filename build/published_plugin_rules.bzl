"""The rules of the plugins that the installers of a product publish: the plugin index and the plugin repository.

`published_plugins.bzl` declares the pools and the targets of these rules.
"""

load("//platform/build-scripts/bazel-rules:context_plugin_dir.bzl", "ContextPluginInfo")
load("//platform/build-scripts/bazel-rules:dist_plugin_stamps.bzl", "PLUGIN_STAMP_ATTRS", "default_compatible_build_range")
load("//platform/build-scripts/bazel-rules:native_files_signing.bzl", "NATIVE_FILES_SIGNING_ATTRS", "native_files_signing_for", "sign_pool")
load(":ide_generated_resources.bzl", "GeneratedResourceInfo")
load(":ide_installer_rules.bzl", "rlocation_path")

InstallerPluginSigningInfo = provider(
    doc = "The signed native files of the pools of an installer plugin index, for `dist plugin-repository --native-overlays`.",
    fields = {
        "overlays": """File: one `<pool label>\t<candidate index>\t<signed overlay>` line per pool, with the paths relative
        to the root of the pools. Empty without a signing client.""",
        "files": "depset of File: the candidate indexes and the signed overlays that `overlays` names.",
    },
)

HelpPluginInfo = provider(
    doc = "Optional offline help plugin directory for `ide_published_plugins`.",
    fields = {
        "dir": "Directory holding `<Product>Help.zip`, or None when the build has no help resources.",
        "repository_prefix": "Slash prefix inside the published plugin repository (such as `auto-uploading`), or empty when skipped.",
    },
)

PublishedPluginAdditionInfo = provider(
    doc = "Staged directory and explicit executable list for `ide_published_plugins.additions`.",
    fields = {
        "executables": "Optional text file listing relative paths inside `tree` that get mode 0755.",
        "tree": "Directory of files to place into the published plugin zip.",
    },
)

_PLUGIN_REPOSITORY_TOOL = "//build/dist-tools/bins/plugin-repository:plugin-repository"

def _bundle_icon_repo_path(file):
    if file.short_path.startswith("../"):
        repo_dir, rel = file.short_path[3:].split("/", 1)
        if repo_dir == "community" or repo_dir.startswith("community+"):
            return "community/" + rel
        return rel
    return file.short_path

def _published_plugins_resources(_os, _inputs):
    """`dist plugin-repository` zips the pools on about four threads, and it holds about 120 MiB."""
    return {"cpu": 4, "memory": 256}

def _ide_published_plugins_impl(ctx):
    out = ctx.actions.declare_directory(ctx.label.name)
    keymaps = ctx.files.keymaps
    keymap_directories = {file.dirname: True for file in keymaps}
    if len(keymap_directories) != 1:
        fail("The keymaps of %s are in %d directories, and the tool reads one" % (ctx.label, len(keymap_directories)), attr = "keymaps")
    if bool(ctx.file.bundle_manifest) != bool(ctx.file.bundle_text):
        fail("%s needs both the bundle manifest and its text, or neither" % ctx.label, attr = "bundle_manifest")
    arguments = ctx.actions.args()
    arguments.add(ctx.file.index, format = "--index=%s")

    # The pools are in the configuration of this target, so the bin directory holds their packages.
    arguments.add(ctx.bin_dir.path, format = "--root=%s")
    arguments.add(ctx.file._build_number, format = "--build-number=%s")

    arguments.add(default_compatible_build_range(ctx), format = "--compatible-build-range=%s")
    arguments.add(ctx.attr.product_code, format = "--product-code=%s")
    if ctx.file.autoupload:
        arguments.add(ctx.file.autoupload, format = "--autoupload=%s")
    arguments.add(keymap_directories.keys()[0], format = "--keymaps=%s")
    bundle_files = []
    if ctx.file.bundle_manifest:
        arguments.add(ctx.file.bundle_manifest, format = "--bundles=%s")
        icon_entries = {}
        for icon in ctx.files.bundle_icons:
            icon_entries[_bundle_icon_repo_path(icon)] = icon.path
        if icon_entries:
            for repo_path, exec_path in sorted(icon_entries.items()):
                arguments.add("--bundle-icon=%s=%s" % (repo_path, exec_path))
        else:
            arguments.add("--bundle-assets=.")
        bundle_files = [ctx.file.bundle_manifest, ctx.file.bundle_text]
    signing = ctx.attr.index[InstallerPluginSigningInfo]
    arguments.add(signing.overlays, format = "--native-overlays=%s")
    addition_inputs = []
    addition_entries = []
    addition_executables = []
    for target, selector in ctx.attr.additions.items():
        executables_file = None
        if PublishedPluginAdditionInfo in target:
            info = target[PublishedPluginAdditionInfo]
            tree = info.tree
            executables_file = info.executables
        elif GeneratedResourceInfo in target:
            tree = target[GeneratedResourceInfo].tree
        else:
            files = target[DefaultInfo].files.to_list()
            if len(files) != 1 or not files[0].is_directory:
                fail(
                    "Addition %s for %s must provide PublishedPluginAdditionInfo, GeneratedResourceInfo, or one directory, got %d file(s)" % (target.label, selector, len(files)),
                    attr = "additions",
                )
            tree = files[0]
        addition_inputs.append(tree)
        addition_entries.append((selector, tree.path))
        if executables_file != None:
            addition_inputs.append(executables_file)
            addition_executables.append((tree.path, executables_file.path))
    for selector, path in sorted(addition_entries):
        arguments.add("--add=%s=%s" % (selector, path))
    for dir_path, exec_path in sorted(addition_executables):
        arguments.add("--add-executables=%s=%s" % (dir_path, exec_path))
    extra_inputs = []
    if ctx.attr.help_plugin:
        help_info = ctx.attr.help_plugin[HelpPluginInfo]
        if help_info.dir != None:
            arguments.add("--extra-plugin-dir=%s=%s" % (help_info.repository_prefix, help_info.dir.path))
            extra_inputs.append(help_info.dir)
    arguments.add(out.path + "/repository", format = "--out=%s")
    arguments.add(out.path + "/plugins.tsv", format = "--manifest=%s")
    ctx.actions.run(
        executable = ctx.executable._plugin_repository,
        arguments = [arguments],
        inputs = depset(
            [ctx.file.index, ctx.file._build_number] + ctx.files.autoupload + bundle_files + keymaps + ctx.files.bundle_icons + addition_inputs + extra_inputs,
            transitive = [ctx.attr.pools[DefaultInfo].default_runfiles.files, signing.files],
        ),
        outputs = [out],
        # The layout is as large as the pools, and only the installer build on this host reads it. So no cache keeps a copy. A sandbox stages each file
        # of a directory tree, so it replaces the link of a macOS framework with a copy of the framework.
        execution_requirements = {"no-cache": "1", "no-remote-exec": "1", "no-sandbox": "1"},
        resource_set = _published_plugins_resources,
        mnemonic = "DistPublishedPlugins",
        progress_message = "Writing the published plugins %{label}",
    )
    return [DefaultInfo(files = depset([out]), runfiles = ctx.runfiles(files = [out]))]

ide_published_plugins = rule(
    doc = """The published plugins of the installers of a product: `dist plugin-repository` over the installer plugin index.

The output directory holds `repository/` and `plugins.tsv`. `repository/` has the layout of the plugin artifacts of the
build scripts: `<plugin directory>-<version>.zip` of each pool, its block map and hash, the keymap plugins, and
`plugins.xml`. The main jar of each zip states the version and the since and until range: the build number with the
version suffix of the stamps file of its pool, and the range of that file, else `EXACT` with
`ij_plugin_force_exact_build_compatibility` and `NEWER_WITH_SAME_BASELINE` without it. With a bundle manifest, the main index lists the plugin bundles, with descriptors in `repository/bundles/`.
A plugin of `autoupload` goes to `repository/auto-uploading/`. `plugins.tsv` names the
zip of each line of the index, so the installer build finds a zip that it signs. The build number is the text of
`ide_build_number_file`.""",
    implementation = _ide_published_plugins_impl,
    attrs = {
        "additions": attr.label_keyed_string_dict(
            doc = "Directories whose files go into published plugin zips, mapped to `<module>[@<platform>][:<subdir>]`.",
            allow_files = True,
        ),
        "autoupload": attr.label(
            doc = "The auto-upload list of the plugins that go to JetBrains Marketplace. Without it, only the keymap plugins go there.",
            allow_single_file = True,
        ),
        "bundle_icons": attr.label_list(doc = "The icons that the bundle manifest names.", allow_files = [".svg"]),
        "bundle_manifest": attr.label(doc = "The manifest of the plugin bundles, if the product has bundles.", allow_single_file = True),
        "bundle_text": attr.label(doc = "The texts of the plugin bundles, with `bundle_manifest`.", allow_single_file = True),
        "help_plugin": attr.label(
            doc = "Optional `ide_help_plugin` target published via `--extra-plugin-dir` when help resources are present.",
            providers = [HelpPluginInfo],
        ),
        "index": attr.label(
            doc = "The installer plugin index, with the signed native files of its pools.",
            mandatory = True,
            allow_single_file = True,
            providers = [InstallerPluginSigningInfo],
        ),
        "keymaps": attr.label(
            doc = "The keymap files of the keymap plugins.",
            default = Label("//platform/platform-resources:keymaps"),
            allow_files = [".xml"],
        ),
        "pools": attr.label(doc = "The pools of the index, with their runfiles.", mandatory = True),
        "product_code": attr.string(doc = "The product code of the product.", mandatory = True),
        "_plugin_repository": attr.label(default = Label(_PLUGIN_REPOSITORY_TOOL), executable = True, cfg = "exec"),
    } | PLUGIN_STAMP_ATTRS,
)

def _published_plugin_problems_resources(_os, _inputs):
    """The limits that the JVM flags of `published_plugin_validator` set."""
    return {"cpu": 8, "memory": 2048}

def _published_plugin_problems_impl(ctx):
    plugins = ctx.file.published_plugins
    out = ctx.actions.declare_file(ctx.label.name + ".json")
    arguments = ctx.actions.args()
    arguments.add(plugins.path, format = "--published-plugins=%s")
    arguments.add(out, format = "--out=%s")
    ctx.actions.run(
        executable = ctx.executable._validator,
        arguments = [arguments],
        inputs = [plugins],
        outputs = [out],
        # The input is as large as all published plugins, and only the installer build on this host has it.
        execution_requirements = {"no-cache": "1", "no-remote-exec": "1", "no-sandbox": "1"},
        resource_set = _published_plugin_problems_resources,
        mnemonic = "DistPublishedPluginProblems",
        progress_message = "Validating the published plugins %{label}",
    )
    return [DefaultInfo(files = depset([out]), runfiles = ctx.runfiles(files = [out]))]

published_plugin_problems = rule(
    doc = """Checks each zip of `ide_published_plugins` with the rules of JetBrains Marketplace and of the product.

The output is a JSON list of the violations. A violation does not fail the action, because the build scripts report it to
TeamCity as a build problem that a person can mute.""",
    implementation = _published_plugin_problems_impl,
    attrs = {
        "published_plugins": attr.label(doc = "The `ide_published_plugins` target.", mandatory = True, allow_single_file = True),
        # The installer binary has the same build scripts in this configuration, so the `exec` configuration would compile them again.
        "_validator": attr.label(default = Label("//platform/build-scripts:published_plugin_validator"), executable = True, cfg = "target"),
    },
)

def _ide_plugin_bundles_test_impl(ctx):
    tool = ctx.executable._plugin_repository
    icon_entries = {}
    for icon in ctx.files.bundle_icons:
        icon_entries[_bundle_icon_repo_path(icon)] = rlocation_path(ctx, icon)
    icon_args = [
        '  --bundle-icon="%s=$(resolve_runfile "%s")"' % (repo_path, rloc)
        for repo_path, rloc in sorted(icon_entries.items())
    ]
    lines = [
        "#!/usr/bin/env bash",
        "set -euo pipefail",
        "",
        "resolve_runfile() {",
        '  local path="$1"',
        '  if [[ -n "${RUNFILES_DIR:-}" && -e "$RUNFILES_DIR/$path" ]]; then',
        '    printf \'%s\\n\' "$RUNFILES_DIR/$path"',
        '  elif [[ -n "${TEST_SRCDIR:-}" && -e "$TEST_SRCDIR/$path" ]]; then',
        '    printf \'%s\\n\' "$TEST_SRCDIR/$path"',
        '  elif [[ -e "$path" ]]; then',
        '    printf \'%s\\n\' "$path"',
        "  else",
        '    printf \'Cannot resolve runfile: %s\\n\' "$path" >&2',
        "    exit 1",
        "  fi",
        "}",
        "",
        '"$(resolve_runfile "%s")" \\' % rlocation_path(ctx, tool),
        "  --check-bundles \\",
    ]
    if icon_args:
        lines.append('  --bundles="$(resolve_runfile "%s")" \\' % rlocation_path(ctx, ctx.file.bundle_manifest))
        for i, arg in enumerate(icon_args):
            suffix = " \\" if i + 1 < len(icon_args) else ""
            lines.append(arg + suffix)
    else:
        lines.append('  --bundles="$(resolve_runfile "%s")"' % rlocation_path(ctx, ctx.file.bundle_manifest))
    test_script = ctx.actions.declare_file(ctx.label.name)
    ctx.actions.write(
        output = test_script,
        is_executable = True,
        content = "\n".join(lines) + "\n",
    )
    runfiles = ctx.runfiles(files = [tool, ctx.file.bundle_manifest, ctx.file.bundle_text] + ctx.files.bundle_icons)
    runfiles = runfiles.merge(ctx.attr._plugin_repository[DefaultInfo].default_runfiles)
    return [DefaultInfo(executable = test_script, runfiles = runfiles)]

ide_plugin_bundles_test = rule(
    doc = "Validates a plugin bundles manifest, its sibling `.properties` file, and every referenced `iconSvg` in the Bazel sandbox.",
    implementation = _ide_plugin_bundles_test_impl,
    test = True,
    attrs = {
        "bundle_icons": attr.label_list(doc = "The icons available to the bundle manifest.", allow_files = [".svg"]),
        "bundle_manifest": attr.label(doc = "The plugin bundles JSON manifest.", mandatory = True, allow_single_file = [".json"]),
        "bundle_text": attr.label(doc = "The sibling `.properties` file of `bundle_manifest`.", mandatory = True, allow_single_file = [".properties"]),
        "_plugin_repository": attr.label(default = Label(_PLUGIN_REPOSITORY_TOOL), executable = True, cfg = "target"),
    },
)

def _bin_path(ctx, file):
    """The path of the generated `file` below the bin directory, the root of the pools."""
    return file.path.removeprefix(ctx.bin_dir.path + "/")

def _installer_plugin_index_impl(ctx):
    rows = {}
    pools = {}
    for pool, platform in [(pool, "") for pool in ctx.attr.pools] + ctx.attr.platform_pools.items():
        if ctx.attr.community_only:
            for component_label in pool[ContextPluginInfo].component_labels:
                if not component_label.repo_name:
                    fail("Community installer plugin pool %s references non-@community component %s" % (pool.label, component_label), attr = "pools")

        # The tool reads the label as the directory of the pool below the bin directory, so a pool of an external repository
        # has the path of its repository in the label.
        root = pool.label.workspace_root
        label = "//%s%s:%s" % (root + "/" if root else "", pool.label.package, pool.label.name)
        pools[label] = pool
        for module, directory in pool[ContextPluginInfo].directories.items():
            key = (module, platform)
            if key in rows:
                fail("Two pools have the main module %s for the platform '%s'" % (module, platform), attr = "pools")
            rows[key] = "%s\t%s\t%s\t%s\n" % (module, directory, label, platform)
    index = ctx.actions.declare_file(ctx.label.name + ".tsv")
    ctx.actions.write(index, "".join([rows[key] for key in sorted(rows)]))

    # Each pool gets its signed native files. The macOS and the Windows files of a pool of any platform are signed, as
    # the build scripts sign each published plugin.
    signing = native_files_signing_for(ctx, "all", "")
    lines = []
    signed_files = []
    checks = []
    if signing:
        for label in sorted(pools):
            pool = pools[label]
            info = pool[ContextPluginInfo]
            signed = sign_pool(ctx, signing, info.manifest, pool[DefaultInfo].files, "%s.native/%s" % (ctx.label.name, pool.label.name))
            lines.append("%s\t%s\t%s\n" % (label, _bin_path(ctx, signed.index), _bin_path(ctx, signed.overlay)))
            signed_files += [signed.index, signed.overlay]
            checks.append(signed.check)
    overlays = ctx.actions.declare_file(ctx.label.name + ".native-overlays.tsv")
    ctx.actions.write(overlays, "".join(lines))
    return [
        DefaultInfo(files = depset([index])),
        InstallerPluginSigningInfo(overlays = overlays, files = depset([overlays] + signed_files)),
        OutputGroupInfo(_validation = depset(checks)),
    ]

installer_plugin_index = rule(
    doc = """The plugin index `<name>.tsv` of the plugins that the installers of a product publish.

The file has one `<main module>\t<plugin directory>\t<pool label>\t<platform>` line per published zip, in module and
platform order. The platform is empty for a pool that every installer publishes, and names the target platform for a
pool of one platform. The index has no runfiles.

With a signing client, each pool also gets its signed native files, see `sign_pool`, and the check of each signed
overlay is a validation output. `InstallerPluginSigningInfo` names them for `dist plugin-repository`.""",
    implementation = _installer_plugin_index_impl,
    attrs = NATIVE_FILES_SIGNING_ATTRS | {
        "_native_files": attr.label(
            default = Label("//platform/build-scripts/bazel-rules:native_files"),
            executable = True,
            cfg = "exec",
        ),
        "community_only": attr.bool(
            default = False,
            doc = "When true, fail analysis if any pool references a plugin component outside @community.",
        ),
        "platform_pools": attr.label_keyed_string_dict(
            doc = "The `context_plugin_dir` of one target platform of a plugin, to that platform.",
            providers = [ContextPluginInfo],
        ),
        "pools": attr.label_list(
            doc = "The `context_plugin_dir` targets of the plugins that one zip serves on every platform.",
            mandatory = True,
            providers = [ContextPluginInfo],
        ),
    },
)
