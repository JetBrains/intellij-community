"""The declarations of a split distribution: the platform set, the distribution and the launcher of a row.

Each half of the repository calls `intellij_dist_declarations` once with its own tables and re-exports the macros
of the result. The code here reads no table directly, so it names no target of the other half.

A community product is a key that both registries state with one product class. The community half plans it, and the
ultimate half writes no row of it. A distribution of a community product in the ultimate checkout composes the
community platform set and the community bundled plugins, with the additional plugins of its own rows. The ultimate
tables name the community products and the community tables in `community`, see `_community_product`.
"""

load("//platform/build-scripts/bazel-rules:content_module_jar.bzl", "dist_platform_jar")
load("//platform/build-scripts/bazel-rules:dist_archive_tree.bzl", "dist_archive_tree")
load("//platform/build-scripts/bazel-rules:dist_content.bzl", "dist_platform_content", "dist_platform_payload", "dist_plugin_content", "dist_runtime_content")
load("//platform/build-scripts/bazel-rules:dist_product_files.bzl", "MAC_APP_FILES", "build_txt_destination", "dist_launch_model", "dist_product_files", "home_file_output", "home_prefix", "mac_app_icon_roles", "product_info_destination", "vm_options_file_name")
load("//platform/build-scripts/bazel-rules:dist_runtime_module_repository.bzl", "dist_runtime_layout_parts", "dist_runtime_module_repository")
load("//platform/build-scripts/bazel-rules:intellij_dist.bzl", "intellij_components_dist", "intellij_packed_jars_component")
load("//platform/build-scripts/bazel-rules:library_metadata.bzl", "library_metadata")
load("//platform/build-scripts/bazel-rules/ij-ide-build-settings:defs.bzl", "ide_build_marker")
load(":dist_run_distributions.bzl", "run_distributions", "shared_distributions")
load(":download_rules.bzl", "ARCHIVE_CHECKSUMS_NAME", "EXECUTABLE_FILES_NAME", "EXECUTABLE_LIST_NAME", "LINK_FILES_NAME")
load(":host_platforms.bzl", "HOST_PLATFORMS", "platform_parts")
load(":intellij_dev.bzl", "dist_build_test", "export_vm_options", "intellij_dev_java_launcher_binary", "intellij_dist_config")

def _plugin_component_entries(platform_prefix, tier, entries):
    """Reads one tier of the generated component map as `struct(main_module, label, labels, ij_plugin)` entries.

    The map keys a plugin by its main module. The value is the label of the one component that serves every
    platform, a dict from a `HOST_PLATFORMS` entry to the component that serves it, or `struct(ij_plugin = label)` for
    a component that is the `ij_plugin` target of the plugin. Such a component serves every platform.
    """
    if type(entries) != "dict":
        fail("Generated dev-plugin component tier '%s/%s' must map main modules to labels" % (platform_prefix, tier))
    result = []
    for main_module, value in entries.items():
        if type(value) == "string":
            result.append(struct(main_module = main_module, label = value, labels = None, ij_plugin = False))
        elif type(value) == "dict":
            result.append(struct(main_module = main_module, label = "", labels = value, ij_plugin = False))
        elif type(value) == "struct":
            result.append(struct(main_module = main_module, label = value.ij_plugin, labels = None, ij_plugin = True))
        else:
            fail("Generated dev-plugin component '%s' in tier '%s/%s' must be a label, a platform-to-label dict or an ij_plugin struct" % (main_module, platform_prefix, tier))
    return result

# The two tiers of `tables.plugin_components[product]`, in the order the catalogue reads them.
_PLUGIN_COMPONENT_TIERS = ["bundled", "additional"]

def _community_product(tables, product):
    """The community tables when the community half plans `product`, else `None`.

    `tables.community` is `None` for the community half. For the ultimate half it is a struct with these fields:

    - `products`: the community products, `DIST_COMMUNITY_PRODUCTS` of the ultimate plan.
    - `plans`: the community `DIST_PLANS`.
    - `product(key)`: the community product entry, with its `platform_set`.
    - `build_package`: the package of the community platform sets, `@community//build`.
    - `bundled_components(product)`: the bundled tier of the community component map, with every label spelled for
      the ultimate checkout.
    - `product_mode(product)`: the mode of the community product `product`, its stamp class.
    """
    community = tables.community
    if community == None or product not in community.products:
        return None
    if product in tables.plans:
        fail("Product '%s' is a community product, and the plan of this half has a row of it; run plugin-model-tool" % product)
    return community

def _component_tiers(tables, platform_prefix):
    """The two tiers of the component map of one product, before the checks of `_plugin_component_catalogue`.

    For a community product, the bundled tier is the community one, and the own map states the additional tier only.
    """
    tiers = tables.plugin_components.get(platform_prefix)
    if tiers == None:
        fail("No generated dev-plugin components for product '%s'" % platform_prefix)
    if type(tiers) != "dict":
        fail("Generated dev-plugin components for '%s' must be a dict of tiers" % platform_prefix)
    community = _community_product(tables, platform_prefix)
    if community == None:
        return tiers
    if sorted(tiers.keys()) != ["additional"]:
        fail("Generated dev-plugin components for the community product '%s' must have exactly the tier ['additional'], found %s" % (
            platform_prefix,
            sorted(tiers.keys()),
        ))
    return {"bundled": community.bundled_components(platform_prefix), "additional": tiers["additional"]}

def _plugin_component_catalogue(tables, platform_prefix):
    """Returns the generated component map of one product after checking it.

    The map has two tiers, `bundled` and `additional`, each keyed by the plugin's main module. A plugin is in one tier
    only. It has one component label that serves every platform, or one label per `HOST_PLATFORMS` entry that has
    the plugin. The bundled tier of a community product is the community one, see `_component_tiers`.

    Each tier of the result is sorted by main module, so the order of the map has no effect on a distribution. A
    distribution composes its neutral entries, then its per-platform entries, then its `ij_plugin` entries.
    """
    tiers = _component_tiers(tables, platform_prefix)
    if sorted(tiers.keys()) != sorted(_PLUGIN_COMPONENT_TIERS):
        fail("Generated dev-plugin components for '%s' must have exactly the tiers %s, found %s" % (
            platform_prefix,
            _PLUGIN_COMPONENT_TIERS,
            sorted(tiers.keys()),
        ))
    if not tiers["bundled"]:
        fail("Generated dev-plugin components for '%s' name no bundled plugin" % platform_prefix)
    by_tier = {}
    modules = {}
    labels = {}
    for tier in _PLUGIN_COMPONENT_TIERS:
        entries = _plugin_component_entries(platform_prefix, tier, tiers[tier])
        by_tier[tier] = sorted(entries, key = lambda entry: entry.main_module)
        for entry in entries:
            main_module = entry.main_module
            label = entry.label
            platform_labels = entry.labels
            if not main_module or bool(label) == (platform_labels != None):
                fail("Invalid generated dev-plugin component in tier '%s/%s': %s" % (platform_prefix, tier, entry))
            entry_labels = [label]
            if platform_labels != None:
                if type(platform_labels) != "dict" or not platform_labels:
                    fail("Generated dev-plugin component '%s' of '%s' must map platforms to labels" % (main_module, platform_prefix))
                for platform in platform_labels:
                    if platform not in HOST_PLATFORMS:
                        fail("Generated dev-plugin component '%s' of '%s' names platform '%s', which is not one of %s" % (
                            main_module,
                            platform_prefix,
                            platform,
                            HOST_PLATFORMS,
                        ))
                entry_labels = platform_labels.values()
            if main_module in modules:
                fail("Plugin '%s' is both a bundled and an additional component of '%s'" % (main_module, platform_prefix))
            for entry_label in entry_labels:
                if not entry_label:
                    fail("Generated dev-plugin component '%s' of '%s' states an empty label" % (main_module, platform_prefix))
                if entry_label in labels:
                    fail("Generated component label '%s' is not unique for '%s'" % (entry_label, platform_prefix))
                labels[entry_label] = tier
            modules[main_module] = tier
    return struct(
        bundled = by_tier["bundled"],
        additional = by_tier["additional"],
        tiers = modules,
    )

def _product_descriptor(tables, product):
    """The label of the classpath descriptor that `dist_product_descriptor` writes for `product`.

    That is the descriptor of the plugin-classpath prefix, which the platform payload names. It embeds the descriptor of
    every content module, a scrambled one too, as the core plugin of the runtime module repository needs.
    """
    community = _community_product(tables, product)
    component_inputs = community.component_inputs if community != None else tables.component_inputs
    inputs = component_inputs.get(product, {}).get(tables.platform_lib_component)
    prefix = getattr(inputs, "plugin_classpath_prefix", "") if inputs else ""
    if not prefix.endswith(".plugin-classpath-prefix"):
        fail("The plan of '%s' names no product descriptor, so its runtime module repository has no core plugin descriptor" % product)
    descriptor = prefix.removesuffix(".plugin-classpath-prefix") + ".classpath.xml"
    return community.label(descriptor) if community != None else descriptor

def _plugin_variant_ranks(entries, platform):
    """The rank of each per-platform plugin of `entries` on `platform`, as `orderBundledPluginDescriptors` sorts them.

    A variant for one OS and architecture is `1`, and a variant for one OS is `2`. A variant serves one OS when its
    component serves the other architecture of that OS too. A plugin of every platform has no rank.
    """
    os = platform_parts(platform).os
    result = {}
    for entry in entries:
        if entry.labels == None or platform not in entry.labels:
            continue
        same_os = [other for other in HOST_PLATFORMS if other != platform and platform_parts(other).os == os]
        os_only = [other for other in same_os if entry.labels.get(other) == entry.labels[platform]]
        result[entry.main_module] = "2" if os_only else "1"
    return result

def _plugin_components(target_platform, entries, selected_modules = None):
    """Selects the generated components of the given catalogue entries.

    The result lists the neutral entries in entry order, then the per-platform entries in entry order. A neutral
    component is listed directly. A per-platform component takes the label of `target_platform` when one is set, and
    a `select` over the host platform otherwise. A per-platform plugin absent from a platform contributes nothing on
    that platform. `selected_modules` keeps the entries of the named main modules only.

    The label of an `ij_plugin` component goes to `ij_plugins` and not to `labels`, because a consumer reaches such a
    target without the stamp class transition. `modules` names every component.
    """
    if selected_modules != None:
        selected = {module: True for module in selected_modules}
        entries = [entry for entry in entries if entry.main_module in selected]

    neutral = [entry for entry in entries if entry.labels == None]
    per_platform = [entry for entry in entries if entry.labels != None]
    ij_plugins = [entry.label for entry in neutral if entry.ij_plugin]
    labels = [entry.label for entry in neutral if not entry.ij_plugin]
    modules = [entry.main_module for entry in neutral]
    if not per_platform:
        return struct(labels = labels, modules = modules, ij_plugins = ij_plugins)

    if target_platform:
        if target_platform not in HOST_PLATFORMS:
            fail("'%s' is not one of %s" % (target_platform, HOST_PLATFORMS))
        present = [entry for entry in per_platform if target_platform in entry.labels]
        return struct(
            labels = labels + [entry.labels[target_platform] for entry in present],
            modules = modules + [entry.main_module for entry in present],
            ij_plugins = ij_plugins,
        )

    def by_host(field):
        return select({
            "@community//build:host_" + platform: [
                entry.labels[platform] if field == "label" else getattr(entry, field)
                for entry in per_platform
                if platform in entry.labels
            ]
            for platform in HOST_PLATFORMS
        })

    return struct(
        labels = labels + by_host("label"),
        modules = modules + by_host("main_module"),
        ij_plugins = ij_plugins,
    )

# The `DevMainKt` property of a run configuration that asks for the runtime module repository. A row states it as an
# attribute, because the row composes another distribution. The plan generator (`distRunConfigurations.kt`) takes
# it out of `jvm_flags`.
_GENERATE_RUNTIME_MODULE_REPOSITORY_FLAG = "-Dintellij.build.generate.runtime.module.repository=true"

# `JetBrainsClientProperties.configureRootModuleForModularLoader` reads the property while the layout is built, so it
# changes the platform and the bundled plugins of a frontend. A split platform set is built without the row's flags,
# so a row states its root module as the `rootModule` of its own `build/dev-build.json` key instead.
_ROOT_MODULE_OVERRIDE_FLAG_PREFIX = "-Didea.jbclient.root.module.override="

# The JPS output directories below `out/` of the two halves. A dev launch builds no JPS output, so a launcher flag that
# names one names a file that no build writes. `distRunConfigurations.kt` refuses the same directories in a row.
_JPS_OUTPUT_DIRECTORIES = ["classes", "production", "test"]
_WORKSPACE_OUT = "{BUILD_WORKSPACE_DIRECTORY}/out/"

def _names_jps_output(flag):
    """Whether `flag` names a JPS output directory below `${BUILD_WORKSPACE_DIRECTORY}/out/`."""
    for rest in flag.split(_WORKSPACE_OUT)[1:]:
        segment = rest.partition("/")[0].partition(":")[0].partition(";")[0].partition(" ")[0].partition("\"")[0]
        if segment in _JPS_OUTPUT_DIRECTORIES:
            return True
    return False

# The component that provides the `lib/` jars the packer produces. The composer checks the exact set of composed
# kinds, so this name is part of the distribution's contract.
PACKED_JARS_COMPONENT = "platform_packed_content_modules"

# The component that places the platform's declared dist files: the files of the unpacked dev-launch archives that
# `PlatformLayout.withDistFiles` names, at their distribution paths. The generated plan states them per host platform.
# The component also places the native launcher files, which `_launcher_files` derives from the launch facts of the plan,
# and the files of the bundled runtime below `jbr/`.
PLATFORM_ASSETS_COMPONENT = "platform_assets"

def jbr_runtime_repository_label(platform):
    """The `files` filegroup of the unpacked production runtime of one [HOST_PLATFORMS] entry."""
    platform_parts(platform)
    return Label("@jbr_runtime_%s_extracted//:files" % platform)

def jbr_runtime_executable_list_label(platform):
    """The executable list of the repository of [jbr_runtime_repository_label], or `None` for a Windows platform.

    A Windows target gives a file no executable bit, so the collector does not read the list of a Windows runtime.
    """
    if platform_parts(platform).os == "windows":
        return None
    return Label("@jbr_runtime_%s_extracted//:%s" % (platform, EXECUTABLE_LIST_NAME))

def jbr_runtime_archive_checksums_label(platform):
    """The archive checksums JSON of the repository of [jbr_runtime_repository_label]."""
    platform_parts(platform)
    return Label("@jbr_runtime_%s_extracted//:%s" % (platform, ARCHIVE_CHECKSUMS_NAME))

# The unpacked launcher archive, and its spelling of the `platform_parts` tokens in `<OS>-<Arch>/`.
_LAUNCHER_REPOSITORY = "@launcher_extracted//:"
_LAUNCHER_ARCHIVE_OS = {"darwin": "macOS", "linux": "Linux", "windows": "Windows"}
_LAUNCHER_ARCHIVE_ARCH = {"aarch64": "AArch64", "x64": "X86_64"}

def _launcher_archive_directory(platform):
    """The directory of the launcher archive with the launchers of one host platform, with a trailing `/`."""
    parts = platform_parts(platform)
    return _LAUNCHER_REPOSITORY + _LAUNCHER_ARCHIVE_OS[parts.os] + "-" + _LAUNCHER_ARCHIVE_ARCH[parts.arch] + "/"

_MODEL_OS_NAMES = {"darwin": "macOS", "linux": "Linux", "windows": "Windows"}

def _launch_launcher(launch):
    """Returns the resolved launcher struct of `launch`, reading `baseFileName` and `languageServer` from `launch.model`."""
    launcher = getattr(launch, "launcher", None)
    return struct(
        base_file_name = (getattr(launcher, "base_file_name", None) if launcher else None) or launch.model["baseFileName"],
        language_server = getattr(launcher, "language_server", launch.model.get("languageServer", False)) if launcher else launch.model.get("languageServer", False),
        windows_gui = getattr(launcher, "windows_gui", True) if launcher else True,
        windows_console = getattr(launcher, "windows_console", True) if launcher else True,
        copies = getattr(launcher, "copies", {}) if launcher else {},
    )

def _launch_product_code(launch):
    return getattr(launch, "product_code", None) or launch.model.get("productCode")

def _launch_main_class(launch):
    return getattr(launch, "main_class", None) or launch.model["launch"]["mainClass"]

def _frontend_vmoptions(launch):
    explicit = getattr(launch, "frontend_vmoptions", None)
    if explicit != None:
        return explicit
    if launch.model.get("frontendVmOptions") == None:
        return None
    for cmd in launch.model.get("customCommands", []):
        if "thinClient" in cmd.get("commands", []):
            paths = cmd.get("vmOptionsFilePath", {})
            return {os: paths[os_name].rpartition("/")[2] for os, os_name in _MODEL_OS_NAMES.items()}
    fail("The launch model states frontendVmOptions, but no thinClient command names vmOptionsFilePath")

def expand_launch_model(model):
    """Expands compact Starlark fields of a launch model back into the JSON shape expected by `product-files`."""
    mac_bundle = model.get("macBundle")
    if mac_bundle == None or "fileAssociations" not in mac_bundle:
        return model
    expanded = [
        {"extension": entry} if type(entry) == "string" else entry
        for entry in mac_bundle["fileAssociations"]
    ]
    return dict(model, macBundle = dict(mac_bundle, fileAssociations = expanded))

def _windows_launchers(launcher):
    """The Windows launchers of a product, as `struct(kind, archive_file, path)` entries.

    `launcher` is the `launch.launcher` struct of a plan. `WindowsDistributionBuilder.buildWinLauncher` writes the GUI
    launcher `bin/<base>64.exe` and the console launcher `bin/<base>.exe`, each one when its flag is set. A language server
    adds no `64`. `archive_file` names the template in the launcher archive.
    """
    base = launcher.base_file_name
    launchers = []
    if launcher.windows_gui:
        launchers.append(struct(kind = "gui", archive_file = "xplat-launcher.exe", path = "bin/%s.exe" % (base if launcher.language_server else base + "64")))
    if launcher.windows_console:
        launchers.append(struct(kind = "console", archive_file = "xplat-launcher-win-con.exe", path = "bin/%s.exe" % base))
    return launchers

def _embedded_frontend_launchers(tables, plan):
    """The Windows launchers of the embedded frontend of `plan`, as `struct(product, plan, launchers)`, or `None`.

    `WindowsDistributionBuilder.copyFilesForOsDistribution` writes the launchers of the embedded frontend into the home
    of the product, with the build context of the frontend. `launchers` holds the `_windows_launchers` entries of the
    frontend. The plan names the frontend of a product with the runtime module repository, which every installer
    product has.
    """
    frontend = getattr(plan, "embedded_frontend", "")
    if not frontend:
        return None
    frontend_plan = _plan(tables, frontend)
    return struct(product = frontend, plan = frontend_plan, launchers = _windows_launchers(_launch_launcher(frontend_plan.launch)))

def _launcher_files(launcher, platform, windows_launcher_sources, frontend_launchers = []):
    """The native launcher files of one host platform, as `struct(source, path, executable)` entries.

    `launcher` is the `launch.launcher` struct of a plan. It states the base file name, the language server flag and the
    two Windows launcher flags of the product. The rule mirrors the OS builders of production packaging:

    - `LinuxDistributionBuilder.addNativeLauncher` places `bin/<base>`.
    - `MacDistributionBuilder.layoutMacApp` places `MacOS/<base>`, and `layoutMacCli` places `bin/<base>` for a language
      server.
    - `WindowsDistributionBuilder.buildWinLauncher` writes the launchers of `_windows_launchers`, and those of
      `frontend_launchers` for the embedded frontend. The product files action patches them, and
      `windows_launcher_sources` maps the path of each one to the output of that action.

    Every platform also gets the launcher license at `license/launcher-third-party-libraries.html`. The launchers of
    Linux and macOS are the archive bytes as they are.

    `launcher.copies` maps the OS token to the launcher copies of the customizers (`DistLauncherCopy`), each with the
    destination of its license copy. `copyDeclaredDistFiles` copies them the same way.
    """
    parts = platform_parts(platform)
    directory = _launcher_archive_directory(platform)
    base = launcher.base_file_name
    launchers = []
    if parts.os == "windows":
        for windows_launcher in _windows_launchers(launcher) + frontend_launchers:
            launchers.append((windows_launcher_sources[windows_launcher.path], windows_launcher.path))
    else:
        launchers.append((directory + "xplat-launcher", _posix_launcher(launcher, parts.os)))
    license = _LAUNCHER_REPOSITORY + "license/xplat-launcher-third-party-licenses.html"

    # `copyDeclaredDistFiles`: a copy of the launcher under another name, such as `bin/remote-dev-server`, with a copy of
    # the license. Windows copies the console launcher and adds `.exe`.
    for path, license_path in getattr(launcher, "copies", {}).get(parts.os, {}).items():
        if parts.os == "windows":
            launchers.append((directory + "xplat-launcher-win-con.exe", path + ".exe"))
        else:
            launchers.append((directory + "xplat-launcher", path))
        launchers.append((license, license_path))
    files = [struct(source = source, path = path, executable = source != license) for source, path in launchers]
    files.append(struct(source = license, path = "license/launcher-third-party-libraries.html", executable = False))
    return files

# The directory of the bundled runtime in a distribution home. On macOS the runtime is a bundle with `Contents/Home`.
_RUNTIME_DIRECTORY = "jbr"

def _runtime_executables(platform):
    """The `unpacked_archive_executables` values of the bundled runtime of one host platform.

    The composer gives the executable bit only to a destination that this list names.
    """
    os = platform_parts(platform).os
    if os == "windows":
        return []

    # BundledRuntimeImpl.executableFilesPatterns
    if os == "darwin":
        # Production omits `jspawnhelper` on macOS. The archive gives it the executable bit, and `posix_spawn` needs it.
        return [_RUNTIME_DIRECTORY + "/Contents/Home/bin/", _RUNTIME_DIRECTORY + "/Contents/Home/lib/jspawnhelper"]
    return [_RUNTIME_DIRECTORY + "/bin/", _RUNTIME_DIRECTORY + "/lib/jexec", _RUNTIME_DIRECTORY + "/lib/jspawnhelper"]

def _runtime_excludes(platform, excluded_runtime_paths):
    """The `unpacked_archive_excludes` value of the bundled runtime of one host platform.

    `excluded_runtime_paths` of a plan is relative to the Java home, as `ProductProperties.excludedRuntimePaths` is.
    """
    home = _RUNTIME_DIRECTORY + ("/Contents/Home/" if platform_parts(platform).os == "darwin" else "/")
    return [home + path for path in excluded_runtime_paths]

def _runtime_executable_lists(platform):
    """The `unpacked_archive_executable_lists` value of the bundled runtime of one host platform.

    A Windows runtime has no executable list, so the collector does not check its files.
    """
    executable_list = jbr_runtime_executable_list_label(platform)
    return {_RUNTIME_DIRECTORY: executable_list} if executable_list else {}

# The component of `bin/idea.properties`, the vmoptions files, `product-info.json` and `build.txt`, which the product
# files action renders from the launch model of the product.
_PLATFORM_RESOURCES_COMPONENT = "platform_resources"

# The Marketplace list of broken plugins that a CI build provides. The product files action of an installer writes
# `bin/brokenPlugins.db` from it.
_BROKEN_PLUGINS = Label("@broken_plugins//:list")

# The OS tokens of `platform_parts`, one per launch of a product.
_OS_TOKENS = ["darwin", "linux", "windows"]

def _vm_options_file_name(launch, os):
    """The name of the main vmoptions file of `launch`, the `launch` struct of a plan, for the OS token `os`.

    The name follows from the launcher facts, see `vm_options_file_name`.
    """
    launcher = _launch_launcher(launch)
    return vm_options_file_name(os, launcher.base_file_name, launcher.language_server)

def _launch_destinations(plan, os):
    """The destinations of the launch files, as `struct(vm_options, product_info, build_txt, frontend_vm_options)`.

    `os` is an OS token of `platform_parts`. The `platform_resources` component places the files there. The native
    launcher of a row reads the main vmoptions file and `product-info.json` there. A vmoptions file is `bin/<name>`,
    with the name of `_vm_options_file_name`. `product_info_destination` and `build_txt_destination` state the paths of
    `product-info.json` and `build.txt`. `frontend_vm_options` is `None` for a product without an embedded frontend.
    """
    frontend_vmoptions = _frontend_vmoptions(plan.launch)
    language_server = _launch_launcher(plan.launch).language_server
    return struct(
        vm_options = "bin/" + _vm_options_file_name(plan.launch, os),
        product_info = product_info_destination(os, language_server),
        build_txt = build_txt_destination(os, language_server),
        frontend_vm_options = "bin/" + frontend_vmoptions[os] if frontend_vmoptions else None,
    )

def _posix_launcher(launcher, os):
    """The native launcher of a home of macOS or Linux: `MacOS/<base>` of a macOS app, else `bin/<base>`.

    `launcher` is the `launch.launcher` struct of a plan. A language server on macOS keeps `bin`, as `layoutMacCli` does.
    """
    if os == "darwin" and not launcher.language_server:
        return "MacOS/" + launcher.base_file_name
    return "bin/" + launcher.base_file_name

def _launcher_destinations(launcher):
    """The destination of the native launcher that a launch target starts, for each OS token.

    `launcher` is the `launch.launcher` struct of a plan. macOS and Linux start the launcher of `_posix_launcher`, the one
    that production places. Windows starts the console launcher, so `bazel run` keeps a console. A product without one
    starts its GUI launcher.
    """
    base = launcher.base_file_name
    if launcher.windows_console:
        windows = "bin/%s.exe" % base
    elif launcher.windows_gui:
        windows = "bin/%s.exe" % (base if launcher.language_server else base + "64")
    else:
        fail("The launcher '%s' has no Windows launcher" % base)
    return {"darwin": _posix_launcher(launcher, "darwin"), "linux": _posix_launcher(launcher, "linux"), "windows": windows}

def _env_var_base_name(launch, program_args):
    """The base of the variables that the native launcher reads for a row with `program_args`.

    The launcher selects a custom command from the first program argument. A command can state a base of its own, such
    as `JETBRAINS_CLIENT` for `ijLight`. Any other row gets the base of the product.
    """
    commands = getattr(launch, "command_env_var_base_names", None)
    if commands == None:
        commands = {}
        for cmd in launch.model.get("customCommands", []):
            base = cmd.get("envVarBaseName")
            if base:
                for name in cmd.get("commands", []):
                    commands[name] = base
    if program_args and program_args[0] in commands:
        return commands[program_args[0]]
    return getattr(launch, "env_var_base_name", None) or launch.model["envVarBaseName"]

def _component_suffix(component_name):
    """The target suffix of a platform component, `<platform set>_<suffix>`."""
    return component_name[len("platform_"):]

def _plan(tables, product):
    """The generated plan of `product`, or a failure that names the product. The plan of a community product is the community one."""
    community = _community_product(tables, product)
    plan = (community.plans if community != None else tables.plans).get(product)
    if plan == None:
        fail("No generated distribution plan for product '%s'" % product)
    return plan

def _product_mode(tables, product):
    """The mode of `product`, the stamp class its plugin components are configured with."""
    community = _community_product(tables, product)
    if community != None:
        return community.product_mode(product)
    return tables.product_mode(product)

def _platform_component_layout(tables, product):
    """The ordered platform components of one product, as `struct(suffix, component_name)` entries.

    `suffix` names the target, `<platform set>_<suffix>`. `component_name` is the composer's name for it. The order is
    the composition order: `platform_resources`, then the packed content-module jars, then the platform assets. This is
    the one owner of that list; the declaring macro and the label lookup both read it. Every product has the platform
    assets, because every product places the native launcher.
    """

    # A product without a plan fails here, with its name.
    _plan(tables, product)
    return [
        struct(suffix = _component_suffix(_PLATFORM_RESOURCES_COMPONENT), component_name = _PLATFORM_RESOURCES_COMPONENT),
        struct(suffix = PACKED_JARS_COMPONENT, component_name = PACKED_JARS_COMPONENT),
        struct(suffix = "assets", component_name = PLATFORM_ASSETS_COMPONENT),
    ]

def _has_runtime_module_repository(tables, product):
    """Whether the plan of `product` has the runtime module repository component.

    The generator states it for a product with a row that asks for the repository. `_platform_component_layout` never
    lists the component.
    """
    return getattr(_plan(tables, product), "runtime_module_repository", False)

def _modular_loader(tables, product):
    """Whether the generated plan says `product` starts through the modular loader, which reads the repository at every start."""
    return getattr(_plan(tables, product), "modular_loader", False)

def _platform_components(tables, product, runtime_module_repository = False, platform_set = None, package = None):
    """The platform component labels of one split product, for a distribution declared outside the build package.

    Returns `struct(components, component_names)` in composition order, with absolute labels into the package of the product.
    The product's platform set must be declared there through the platform set macro. For a community product, the
    labels name the community platform set in the community build package. With `runtime_module_repository`, or for a
    product the plan marks `modular_loader`, the list ends with the `platform_runtime_module_repository` component; a
    product whose plan has none fails.

    `platform_set` is the `name` of a platform set that the platform set macro declares for another target platform.
    It defaults to the entry's `platform_set`. `package` is the package that declares `platform_set`. It defaults to the
    package of the product.
    """
    community = _community_product(tables, product)
    if community != None and platform_set == None:
        build_package = community.build_package
    else:
        build_package = package or tables.product_package(product)
    platform_set = platform_set or (community.product if community != None else tables.product)(product).platform_set
    layout = _platform_component_layout(tables, product)
    components = ["%s:%s_%s" % (build_package, platform_set, entry.suffix) for entry in layout]
    component_names = [entry.component_name for entry in layout]
    if runtime_module_repository or _modular_loader(tables, product):
        if not _has_runtime_module_repository(tables, product):
            fail("The generated distribution plan of '%s' has no runtime module repository component: no run configuration of the product asks for one" % product)
        components.append("%s:%s_%s" % (build_package, platform_set, _component_suffix(tables.runtime_module_repository_component)))
        component_names.append(tables.runtime_module_repository_component)
    return struct(
        components = components,
        component_names = component_names,
    )

def _residual_jars(tables, product):
    """The residual `lib/` jars of the platform of `product`, by destination."""
    community = _community_product(tables, product)
    component_inputs = community.component_inputs if community != None else tables.component_inputs
    return getattr(component_inputs[product][tables.platform_lib_component], "residual_jars", {})

def _residual_jar_target_name(platform_set, destination):
    """The name of the `dist_platform_jar` target of the residual jar at `destination` in the platform set `platform_set`.

    A destination can name a subdirectory of `lib/`, and a target name cannot hold a `/`.
    """
    return platform_set + "_platform_jar_" + destination.replace("/", "_")

def _platform_set(tables, product, name, target_platform, visibility, installer = False, builtin_modules = None, license_entries = []):
    """The platform set of one split product. The factory result documents it as `platform_set`."""
    community = _community_product(tables, product)
    if community != None and not installer:
        fail("Product '%s' is a community product, so the community half declares its platform set; compose it through platform_components" % product)
    from_half = community.label if community != None else (lambda label: label)
    half_build_package = community.build_package if community != None else tables.build_package
    half_case_safe_names = community.case_safe_names if community != None else tables.case_safe_names
    half_component_inputs = community.component_inputs if community != None else tables.component_inputs
    half_platform_jar_orders = community.platform_jar_orders if community != None else tables.platform_jar_orders
    half_application_infos = community.application_infos if community != None else tables.application_infos
    name = name or (community.product if community != None else tables.product)(product).platform_set
    plan = _plan(tables, product)
    if installer and not (_has_runtime_module_repository(tables, product) and hasattr(plan, "installer_artifacts")):
        fail("The generated distribution plan of '%s' is no installer plan: set `installer` of its `SplitDistribution` and run the plan generator" % product)
    if installer and not target_platform:
        fail("Only a platform set of a target platform is the set of an installer; the host set of '%s' composes the repository for the rows that ask" % product)
    if builtin_modules and not installer:
        fail("Only the platform set of an installer takes `builtin_modules`; '%s' is no installer set" % name)
    if license_entries and not installer:
        fail("Only the platform set of an installer takes `license_entries`; '%s' is no installer set" % name)

    # The product files target of the installer export, and the files of it that replace the ones of the set, by
    # destination: `replacement_files` of the export. `product_files_component` fills both.
    installer_product_files = []
    installer_replacement_files = {}

    def per_platform(value_of):
        # `value_of` the target platform, or a `select` of it over the host platforms when the set has no target platform.
        if target_platform:
            return value_of(target_platform)
        return select({"@community//build:host_" + platform: value_of(platform) for platform in HOST_PLATFORMS})

    # The packing targets of the `lib/` jars. The `dist_platform_payload` target below reads them once and answers
    # every consumer from one provider, so the component that composes the jars in, the runtime module repository and
    # the reference target cannot disagree.
    platform_lib_payload = community.platform_lib_payload(product) if community != None else tables.platform_lib_payload(product)

    # The `plugins/plugin-classpath.txt` prefix that `dist_product_descriptor` writes. The packed-jars component
    # carries it to the composer.
    plugin_classpath_prefix = from_half(half_component_inputs[product][tables.platform_lib_component].plugin_classpath_prefix)

    def frontend_only_components():
        # The components of the plugins that only the embedded frontend bundles, and the frontend itself, which is a
        # frontend-only plugin of the product. The components are the ones of the frontend product. A product without an
        # embedded frontend has none.
        frontend = getattr(plan, "embedded_frontend", "")
        if not frontend:
            return None
        bundled = {entry.main_module: True for entry in _plugin_component_catalogue(tables, product).bundled}
        entries = _plugin_component_catalogue(tables, frontend).bundled
        return _plugin_components(target_platform, entries, selected_modules = [entry.main_module for entry in entries if entry.main_module not in bundled])

    def runtime_module_repository_component():
        # The runtime module repository from Bazel facts, see `dist_runtime_module_repository`. The component places
        # its two files in `modules/`. Returns the label of the component.
        catalogue = _plugin_component_catalogue(tables, product)
        repository = name + "_runtime_module_repository_files"
        bundled_components = _plugin_components(target_platform, catalogue.bundled)
        dist_runtime_layout_parts(
            name = repository + "_parts",
            plugins = bundled_components.labels,
            ij_plugins = bundled_components.ij_plugins,
            stamp_class = _product_mode(tables, product),
            tags = ["manual"],
        )

        # The embedded frontend is a frontend-only plugin of the product, and so are the plugins that only the frontend
        # bundles. Their components are the frontend product's. The parts target configures them for the mode of this
        # product through `stamp_class`, because the repository of this product lists them.
        frontend_attrs = {}
        frontend = getattr(plan, "embedded_frontend", "")
        if frontend:
            frontend_order = tables.platform_jar_orders[frontend]
            frontend_components = frontend_only_components()
            dist_runtime_layout_parts(
                name = repository + "_frontend_parts",
                plugins = frontend_components.labels,
                ij_plugins = frontend_components.ij_plugins,
                stamp_class = _product_mode(tables, product),
                tags = ["manual"],
            )
            frontend_attrs = {
                "frontend_platform_payload": "%s:%s_platform_payload" % (tables.product_package(frontend), tables.product(frontend).platform_set),
                "frontend_core_module": tables.plans[frontend].application_info_module,
                "frontend_core_descriptor": _product_descriptor(tables, frontend),
                "frontend_first_jars": frontend_order.first,
                "frontend_last_jars": frontend_order.last,
                "frontend_plugins": ":" + repository + "_frontend_parts",
            }
        order = half_platform_jar_orders[product]
        dist_runtime_module_repository(
            name = repository,
            plugin_variant_ranks = per_platform(lambda platform: _plugin_variant_ranks(catalogue.bundled, platform)),
            platform_payload = ":" + name + "_platform_payload",
            core_module = plan.application_info_module,
            core_descriptor = _product_descriptor(tables, product),
            first_jars = order.first,
            last_jars = order.last,
            plugins = ":" + repository + "_parts",
            ide_properties = [":%s_product_files/idea.properties" % name],
            tags = ["manual"],
            **frontend_attrs
        )
        component = name + "_" + _component_suffix(tables.runtime_module_repository_component)
        intellij_packed_jars_component(
            name = component,
            visibility = visibility,
            tags = ["manual"],
            collector = tables.collector,
            component_name = tables.runtime_module_repository_component,
            platform_prefix = product,
            target_platform = target_platform,
            files = {
                "modules/module-descriptors.dat": ":%s.home/modules/module-descriptors.dat" % repository,
                "modules/module-descriptors.jar": ":%s.home/modules/module-descriptors.jar" % repository,
            },
        )
        return ":" + component

    def packed_jars_component():
        # The `content_module_jar` targets of the payload and one `dist_platform_jar` target per residual jar. The
        # component composes their jars in, and the reference target packs the same jars and nothing else.
        residual_jars = []
        residual_jar_targets = {}
        for destination, jar in _residual_jars(tables, product).items():
            # Two destinations that differ only in a separator would collapse to one target, which Bazel reports as a
            # duplicate rule in a generated file - so name the pair here, where the destinations are still readable.
            target_name = _residual_jar_target_name(name, destination)
            if target_name in residual_jar_targets:
                fail("%s and %s both need the target '%s'" % (residual_jar_targets[target_name], destination, target_name))
            residual_jar_targets[target_name] = destination
            dist_platform_jar(
                name = target_name,
                relative_output_file = destination,
                modules = [from_half(m) for m in getattr(jar, "modules", [])],
                libraries = [from_half(l) for l in getattr(jar, "libraries", [])],
                # The application-info module jar: the product descriptor and the stamped application info.
                patches = {from_half(k): v for k, v in getattr(jar, "patches", {}).items()},
                patched_module = getattr(jar, "patched_module", ""),
            )
            residual_jars.append(":" + target_name)

        # A content module jar whose native library carries native files has a tree per platform. The payload takes
        # the tree of the one platform the set is for, chosen the way `_native_bin_files` chooses the OS of `bin/`.
        dist_platform_payload(
            name = name + "_platform_payload",
            packed = platform_lib_payload.packed + residual_jars,
            # The packed jars the module system loads. The payload puts every other direct child of `lib/` on the core
            # classpath.
            module_system_loaded = platform_lib_payload.module_system_loaded,
            native_platform = per_platform(lambda platform: platform),
        )

        intellij_packed_jars_component(
            name = name + "_" + PACKED_JARS_COMPONENT,
            visibility = visibility,
            collector = tables.collector,
            component_name = PACKED_JARS_COMPONENT,
            platform_prefix = product,
            target_platform = target_platform,
            platform_payload = ":" + name + "_platform_payload",
            plugin_classpath_prefix = plugin_classpath_prefix,
        )

    def product_files_component():
        # `build.txt`, `bin/idea.properties`, the vmoptions file and `product-info.json`. A product with an embedded
        # frontend also gets the vmoptions file of the frontend. The product files action renders them from the launch
        # model the plan generator writes for the product, so the component reads no project model and starts no JVM.
        # The action reads the application info sources and `build.txt` for the version, the names and the build number.
        # The rendered files have fixed names, and the component maps each one to its path in the distribution.
        # `_launch_destinations` states the paths of the vmoptions files, `product-info.json` and `build.txt`.
        # The component also declares the main class of the launch model. A classic-loader launch takes its boot class
        # path from the core classpath of the platform payload. A modular-loader launch states `platform-loader.jar`
        # in the model.
        files = name + "_product_files"
        frontend_vmoptions = _frontend_vmoptions(plan.launch)

        # The macOS app: `Info.plist`, the strings files and the icons that the action writes. The plan states the icons
        # for a product with an app. A product without one gets no macOS app files.
        mac_bundle = getattr(plan.launch, "mac_bundle", None)
        mac_app_paths = MAC_APP_FILES + ["Resources/" + name for name in mac_bundle.icons] if mac_bundle else []
        mac_app_files = {path: "%s/Contents/%s" % (files, path) for path in mac_app_paths}

        def on_mac(platform, value, other):
            return value if mac_bundle and platform_parts(platform).os == "darwin" else other

        # The scripts, the readme, the template files and the icons of the home, which the action renders for the OS of the
        # platform. A set for an explicit target platform declares the files of its OS. A set of the host platforms
        # declares the files of every OS, and the rule writes those of the other OSes empty.
        home_files = getattr(plan.launch, "home_files", {})
        home_icons = getattr(plan.launch, "icons", {})

        # The embedded frontend: its Windows launchers take its application info, its product code and its Windows icon.
        # `LinuxDistributionBuilder.copyFilesForOsDistribution` also writes its launcher script into the Linux home. The
        # base file name of the script comes from the plan of the frontend.
        frontend = _embedded_frontend_launchers(tables, plan)
        frontend_base_file_name = _launch_launcher(frontend.plan.launch).base_file_name if frontend else None

        def home_paths(os):
            paths = dict(home_files.get(os, {}))
            if frontend_base_file_name and os == "linux":
                paths["bin/%s.sh" % frontend_base_file_name] = True
            return paths | {path: False for path in home_icons.get(os, {})}

        home_oses = [platform_parts(target_platform).os] if target_platform else _OS_TOKENS
        has_home_outputs = len([path for os in home_oses for path in home_paths(os)]) > 0

        def home_icon_roles(platform):
            roles = {}
            for path, labels in home_icons.get(platform_parts(platform).os, {}).items():
                for role, label in [("release", from_half(labels.release)), ("eap", from_half(labels.eap))]:
                    roles[label] = roles[label] + "," + role + ":" + path if label in roles else role + ":" + path
            return roles

        # The Windows launchers that the action patches, below `<files>/` at their paths in the distribution. The launcher
        # archive gives the template on a Windows platform only, so the action writes the outputs empty on another one. The
        # icon of the launchers is the Windows icon of the home, `bin/<base>.ico` of `icons`.
        windows_launchers = {entry.kind: entry for entry in _windows_launchers(_launch_launcher(plan.launch))}

        def windows_template(kind, launchers = windows_launchers):
            entry = launchers.get(kind)
            if entry == None:
                return None
            return per_platform(lambda platform: _launcher_archive_directory(platform) + entry.archive_file if platform_parts(platform).os == "windows" else None)

        def windows_out(kind, files, launchers = windows_launchers):
            entry = launchers.get(kind)
            return "%s/%s" % (files, entry.path) if entry else None

        frontend_launchers = {entry.kind: entry for entry in frontend.launchers} if frontend else {}
        frontend_icon = None
        frontend_info = None
        if frontend_launchers:
            frontend_icon_path = "bin/%s.ico" % _launch_launcher(frontend.plan.launch).base_file_name
            frontend_icon = getattr(frontend.plan.launch, "icons", {}).get("windows", {}).get(frontend_icon_path)
            if frontend_icon == None:
                fail("%s: the plan of the embedded frontend %s names no Windows icon %s" % (product, frontend.product, frontend_icon_path))
            frontend_info = tables.application_infos[frontend.product]

        application_info = half_application_infos[product]
        mac_bundle_icons = {
            icon_name: struct(release = from_half(labels.release), eap = from_half(labels.eap))
            for icon_name, labels in mac_bundle.icons.items()
        } if mac_bundle else {}

        launch_model_target = name + "_launch_model"
        dist_launch_model(
            name = launch_model_target,
            out = name + ".launch.json",
            content = json.encode_indent(expand_launch_model(plan.launch.model), indent = "  ") + "\n",
            tags = ["manual"],
        )

        # The attributes of the product files target whose outputs are below `files`.
        def product_files_attrs(files):
            host_app_info = getattr(application_info, "host", None)
            return dict(
                tags = ["manual"],
                model = ":" + launch_model_target,
                application_info = from_half(application_info.source),
                host_application_info = from_half(host_app_info) if host_app_info else None,
                replacements = [from_half(r) for r in getattr(application_info, "replacements", [])],
                idea_properties = from_half(plan.launch.idea_properties),
                platform = per_platform(lambda platform: platform),
                build_txt = files + "/build.txt",
                idea_properties_out = files + "/idea.properties",
                vmoptions = files + "/vmoptions",
                product_info = files + "/product-info.json",
                product_info_without_runtime = files + "/product-info-without-runtime.json" if installer else None,
                frontend_vmoptions = files + "/frontend.vmoptions" if frontend_vmoptions else None,
                platform_payload = None if _modular_loader(tables, product) else ":" + name + "_platform_payload",
                runtime_module_repository = installer,
                library_metadata = ":" + library_metadata_target if installer else None,
                license_entries = [from_half(e) for e in getattr(plan, "third_party_license_entries", [])] + license_entries if installer else [],
                third_party_libraries_html = files + "/third-party-libraries.html" if installer else None,
                third_party_libraries_json = files + "/third-party-libraries.json" if installer else None,
                mac_app_files = ["%s/Contents/%s" % (files, path) for path in mac_app_paths],
                mac_app_template = per_platform(lambda platform: on_mac(platform, Label("//platform/build-scripts:mac_app_template"), None)),
                mac_app_icons = per_platform(lambda platform: on_mac(platform, mac_app_icon_roles(mac_bundle_icons) if mac_bundle else {}, {})),
                home_files = [home_file_output(files, os, path) for os in home_oses for path in home_paths(os)],
                templates = {from_half(label): key for key, label in getattr(plan.launch, "templates", {}).items()},
                home_icons = per_platform(home_icon_roles) if has_home_outputs else {},
                windows_gui_launcher = windows_template("gui"),
                windows_gui_launcher_out = windows_out("gui", files),
                windows_console_launcher = windows_template("console"),
                windows_console_launcher_out = windows_out("console", files),
                frontend_windows_gui_launcher = windows_template("gui", frontend_launchers),
                frontend_windows_gui_launcher_out = windows_out("gui", files, frontend_launchers),
                frontend_windows_console_launcher = windows_template("console", frontend_launchers),
                frontend_windows_console_launcher_out = windows_out("console", files, frontend_launchers),
                frontend_application_info = frontend_info.source if frontend_info else None,
                frontend_replacements = getattr(frontend_info, "replacements", []) if frontend_info else [],
                frontend_product_code = _launch_product_code(frontend.plan.launch) if frontend_info else "",
                frontend_base_file_name = frontend_base_file_name,
                frontend_windows_launcher_icon = frontend_icon.release if frontend_icon else None,
                frontend_windows_launcher_eap_icon = frontend_icon.eap if frontend_icon else None,
            )

        # An installer gets `bin/brokenPlugins.db` when a CI build provides the Marketplace list. Else the group is empty.
        broken_plugins = files + "_broken_plugins"
        dist_product_files(
            name = files,
            broken_plugins = _BROKEN_PLUGINS if installer else None,
            installer_stamps = installer and not builtin_modules,
            **product_files_attrs(files)
        )
        if installer:
            native.filegroup(name = broken_plugins, srcs = [":" + files], output_group = "broken_plugins", tags = ["manual"])

        # The installer export takes `product-info.json` with the built-in modules of `listBundledPlugins` from a second
        # target. The run of the lister reads the distribution of this set, so this set cannot place that file itself.
        # The second target also states the source revision and the plugin repository of the build. The IDE runs read the
        # distribution of this set, and without the two values an unchanged distribution keeps the keys of the runs.
        if builtin_modules:
            installer_files = name + "_installer_product_files"
            dist_product_files(name = installer_files, builtin_modules = builtin_modules, **product_files_attrs(installer_files))
            destinations = _launch_destinations(plan, platform_parts(target_platform).os)
            installer_replacement_files[destinations.product_info] = ":%s/product-info.json" % installer_files
            installer_replacement_files[destinations.vm_options] = ":%s/vmoptions" % installer_files
            if destinations.frontend_vm_options:
                installer_replacement_files[destinations.frontend_vm_options] = ":%s/frontend.vmoptions" % installer_files
        if installer:
            installer_product_files.append(installer_files if builtin_modules else files)

        def placed(platform):
            destinations = _launch_destinations(plan, platform_parts(platform).os)
            result = {
                destinations.build_txt: ":%s/build.txt" % files,
                "bin/idea.properties": ":%s/idea.properties" % files,
                destinations.vm_options: ":%s/vmoptions" % files,
                destinations.product_info: ":%s/product-info.json" % files,
            }
            if destinations.frontend_vm_options:
                result[destinations.frontend_vm_options] = ":%s/frontend.vmoptions" % files
            if on_mac(platform, True, False):
                for path, output in mac_app_files.items():
                    result[path] = ":" + output
            os = platform_parts(platform).os
            for path, executable in home_paths(os).items():
                if not executable:
                    result[path] = ":" + home_file_output(files, os, path)
            if installer:
                result["license/third-party-libraries.html"] = ":%s/third-party-libraries.html" % files
                result["license/third-party-libraries.json"] = ":%s/third-party-libraries.json" % files
            return result

        def placed_executables(platform):
            os = platform_parts(platform).os
            return {path: ":" + home_file_output(files, os, path) for path, executable in home_paths(os).items() if executable}

        # `lib/build-marker-<product code>-<build number>` of a Linux distribution, with the `ide_build_number` flag only.
        # The plan generator loads this package before it writes the product code, so a plan without it gets no marker.
        build_marker = files + "_build_marker"
        product_code = _launch_product_code(plan.launch)
        if product_code:
            ide_build_marker(name = build_marker, product_code = product_code, tags = ["manual"])

        def directory_files(platform):
            result = {"lib": ":" + build_marker} if product_code and platform_parts(platform).os == "linux" else {}
            if installer:
                result["bin"] = ":" + broken_plugins
            return result

        intellij_packed_jars_component(
            name = name + "_" + _component_suffix(_PLATFORM_RESOURCES_COMPONENT),
            visibility = visibility,
            tags = ["manual"],
            collector = tables.collector,
            component_name = _PLATFORM_RESOURCES_COMPONENT,
            platform_prefix = product,
            target_platform = target_platform,
            files = per_platform(placed),
            executable_files = per_platform(placed_executables),
            directory_files = per_platform(directory_files),
            main_class = _launch_main_class(plan.launch),
        )

    def assets_component():
        # The generated plan states each file as `struct(source, path, executable)` per host platform, and
        # `_launcher_files` adds the launcher files in the same shape. The rule takes the files as two path-to-label
        # dicts, one per executable bit. The path is the key, so one source can go to two paths. The bundled runtime goes
        # in as an unpacked archive, and the rule refuses a runtime file at the path of an explicit asset.
        # The product files action patches the Windows launchers, see `product_files_component`.
        frontend = _embedded_frontend_launchers(tables, plan)
        frontend_launchers = frontend.launchers if frontend else []
        launcher = _launch_launcher(plan.launch)
        windows_launcher_sources = {
            entry.path: ":%s_product_files/%s" % (name, entry.path)
            for entry in _windows_launchers(launcher) + frontend_launchers
        }

        def platform_files(platform):
            launchers = _launcher_files(launcher, platform, windows_launcher_sources, frontend_launchers)
            assets = [
                struct(source = from_half(entry.source), path = entry.path, executable = entry.executable)
                for entry in getattr(plan, "platform_assets", {}).get(platform, [])
            ]
            entries = assets + launchers
            paths = {}
            for entry in entries:
                if entry.path in paths:
                    fail("%s: two platform assets of %s go to '%s'" % (product, platform, entry.path))
                paths[entry.path] = True
            return entries

        def asset_files(entries, executable):
            return {entry.path: entry.source for entry in entries if entry.executable == executable}

        def selected(executable):
            return per_platform(lambda platform: asset_files(platform_files(platform), executable))

        # The generated plan states each archive tree as `struct(repository, directory, includes, executables)` per host
        # platform: the files of an unpacked archive that an `archive-tree` asset of the platform layout selects, or that a
        # product archive tree of a bundled plugin selects for the product, which states `allow_empty = True`. A Windows
        # target reads no executable list, as for the runtime.
        archive_trees = {}
        platform_archives_map = getattr(plan, "platform_archives", {})
        for platform in [target_platform] if target_platform else HOST_PLATFORMS:
            trees = {}
            for index, tree in enumerate(platform_archives_map.get(platform, [])):
                tree_name = "%s_archive_tree_%s_%d" % (name, platform, index)
                repository = "@%s//:" % tree.repository
                listed = platform_parts(platform).os != "windows"
                dist_archive_tree(
                    name = tree_name,
                    tags = ["manual"],
                    files = repository + "files",
                    executable_files = repository + EXECUTABLE_FILES_NAME if listed else None,
                    link_files = repository + LINK_FILES_NAME if listed else None,
                    executable_list = repository + EXECUTABLE_LIST_NAME if listed else None,
                    includes = tree.includes,
                    executables = tree.executables,
                    allow_empty = getattr(tree, "allow_empty", False),
                )
                trees[":" + tree_name] = tree.directory
            archive_trees[platform] = trees

        intellij_packed_jars_component(
            name = name + "_assets",
            visibility = visibility,
            tags = ["manual"],
            collector = tables.collector,
            component_name = PLATFORM_ASSETS_COMPONENT,
            platform_prefix = product,
            target_platform = target_platform,
            files = selected(False),
            executable_files = selected(True),
            unpacked_archives = per_platform(lambda platform: {jbr_runtime_repository_label(platform): _RUNTIME_DIRECTORY}),
            unpacked_archive_excludes = per_platform(lambda platform: _runtime_excludes(platform, getattr(plan, "excluded_runtime_paths", []))),
            unpacked_archive_executables = per_platform(_runtime_executables),
            unpacked_archive_executable_lists = per_platform(_runtime_executable_lists),
            archive_trees = per_platform(lambda platform: archive_trees[platform]),
        )

    # The Maven data and the licenses of the libraries of the product. The installer renders the license files from it.
    # Every other set has the target too, because the build scripts write the installers of such a product.
    library_metadata_target = name + "_library_metadata"
    library_content = library_metadata_target + "_content"
    bundled_components = _plugin_components(target_platform, _plugin_component_catalogue(tables, product).bundled)
    frontend_components = frontend_only_components()
    dist_plugin_content(
        name = library_content,
        plugins = bundled_components.labels + (frontend_components.labels if frontend_components else []),
        ij_plugins = bundled_components.ij_plugins + (frontend_components.ij_plugins if frontend_components else []),
        deps = [":" + name + "_platform_payload"],
        stamp_class = _product_mode(tables, product),
        tags = ["manual"],
    )
    library_metadata(
        name = library_metadata_target,
        visibility = visibility,
        content = ":" + library_content,
        licenses = half_build_package + "/library-licenses",
        product = product,
        tags = ["manual"],
    )

    # Declared in the layout's order, which is the composition order the returned lists state.
    layout = _platform_component_layout(tables, product)
    for entry in layout:
        if entry.component_name == _PLATFORM_RESOURCES_COMPONENT:
            product_files_component()
        elif entry.component_name == PACKED_JARS_COMPONENT:
            packed_jars_component()
        elif entry.component_name == PLATFORM_ASSETS_COMPONENT:
            assets_component()
        else:
            fail("Platform component layout of '%s' names the unknown component '%s'" % (product, entry.component_name))

    # Declared after the layout and returned apart from it: only a row that asks for the runtime module repository
    # composes the component. Every row is a host row, so a set for an explicit target platform declares it only for a
    # product that needs it at every start.
    repository_component = None
    if _has_runtime_module_repository(tables, product) and (not target_platform or installer or _modular_loader(tables, product)):
        repository_component = runtime_module_repository_component()

    return struct(
        components = [":" + name + "_" + entry.suffix for entry in layout],
        component_names = [entry.component_name for entry in layout],
        runtime_module_repository = repository_component,
        installer_product_info = ":%s/product-info.json" % installer_product_files[0] if installer_product_files else None,
        installer_product_info_without_runtime = ":%s/product-info-without-runtime.json" % installer_product_files[0] if installer_product_files else None,
        installer_replacement_files = installer_replacement_files,
    )

def _declare_components_dist(
        tables,
        name,
        visibility,
        platform_components,
        platform_component_names,
        product,
        additional_modules,
        target_platform,
        create_local_launch,
        catalogue,
        export_attrs = {},
        export_visibility = None,
        layout_only = False,
        local_launch_only = False):
    """Declares the distribution `name` and, with `create_local_launch`, `<name>_launch` over `catalogue`.

    `catalogue` is `_plugin_component_catalogue(tables, product)`. A caller that declares several distributions of one
    product reads it once and passes it to each. `export_attrs` holds the attributes that only the export takes: the
    sibling vmoptions attributes of `export_vm_options` in `intellij_dev.bzl`. `export_visibility`, when set, is the
    visibility of the export instead of `visibility`.
    """
    bundled_components = _plugin_components(target_platform, catalogue.bundled)

    # The distribution composes every bundled component, and the additional components its `additional_modules`
    # name. A bundled module that `additional_modules` also names is composed once, as a bundled component.
    #
    # Only the assembly is split this way. What the distribution *declares* it contains stays the whole
    # `additional_modules` below, because that is what a consumer compares its own needs against: a claimed
    # module is in the distribution just as much as an unclaimed one, and declaring only the unclaimed ones
    # once made every AIR UI lane refuse to launch over a plugin that was sitting in the IDE.
    additional_component_modules = []
    for module in additional_modules:
        tier = catalogue.tiers.get(module)
        if tier == None:
            fail("Additional plugin module '%s' of %s has no generated component" % (module, name))
        if tier == "bundled":
            continue
        additional_component_modules.append(module)
    additional_components = _plugin_components(
        target_platform,
        catalogue.additional,
        selected_modules = additional_component_modules,
    )

    # The plugin components are declared apart from the platform components: the dist rule configures them for the
    # product, and the platform components keep their configuration. Every plugin of the distribution is a component.
    components = platform_components
    plugin_components = bundled_components.labels + additional_components.labels

    # The component name of a plugin component is its main module (`component_name` in `dev_plugin_component`).
    expect_components = (
        platform_component_names +
        (bundled_components.modules + additional_components.modules)
    )

    # The export and the local launch share the home prefix, so the runfiles home of a row has the layout of the
    # export.
    prefix = _home_prefix(_plan(tables, product), target_platform)
    export_attrs = export_attrs | _class_file_check_attrs(tables, product)
    if local_launch_only:
        modes = [True]
    elif create_local_launch:
        modes = [False, True]
    else:
        modes = [False]
    for local_launch in modes:
        intellij_components_dist(
            name = name + ("_launch" if local_launch else ""),
            visibility = visibility if local_launch or export_visibility == None else export_visibility,
            tags = ["manual"],
            composer = tables.composer,
            components = components,
            platform_prefix = product,
            plugin_components = plugin_components,
            ij_plugin_components = bundled_components.ij_plugins + additional_components.ij_plugins,
            stamp_class = _product_mode(tables, product),
            expect_components = expect_components,
            additional_modules = additional_modules,
            bundled_modules = bundled_components.modules,
            local_launch = local_launch,
            layout_only = layout_only and not local_launch,
            home_prefix = prefix,
            **({} if local_launch else export_attrs)
        )

def _declare_product_content(tables, name, product, additional_modules, test_deps, visibility):
    """Declares `name`, the raw jars of `product` and of `additional_modules`, as `dist_plugin_content`.

    A dev-build test assembles the product in its own JVM from raw jars, so it names this target in `data` instead of
    every target of the repository. The content is the platform of the product, the components that a distribution of
    the product with `additional_modules` composes, and the runtime jars of `test_deps`. A module of `additional_modules`
    without a component, such as the test plugin, takes its jars from `test_deps`. A community product fails: the
    community half declares its platform set.
    """
    if _community_product(tables, product) != None:
        fail("%s: product '%s' is a community product, and the product content of a dev-build test supports only the products of this half" % (name, product))
    catalogue = _plugin_component_catalogue(tables, product)
    bundled = _plugin_components("", catalogue.bundled)
    additional = _plugin_components(
        "",
        catalogue.additional,
        selected_modules = [module for module in additional_modules if catalogue.tiers.get(module) == "additional"],
    )

    # The packed targets of the platform payload, as `packed_jars_component` of `_platform_set` names them: the
    # `content_module_jar` targets and one `dist_platform_jar` target per residual jar.
    platform_set = tables.product(product).platform_set
    packed = tables.platform_lib_payload(product).packed + [
        "%s:%s" % (tables.product_package(product), _residual_jar_target_name(platform_set, destination))
        for destination in _residual_jars(tables, product)
    ]
    dist_platform_content(
        name = name + "_platform",
        packed = packed,
        tags = ["manual"],
    )
    deps = [":" + name + "_platform"]
    if test_deps:
        dist_runtime_content(
            name = name + "_test",
            testonly = True,
            deps = test_deps,
            tags = ["manual"],
        )
        deps.append(":" + name + "_test")
    dist_plugin_content(
        name = name,
        visibility = visibility,
        testonly = bool(test_deps),
        plugins = bundled.labels + additional.labels,
        ij_plugins = bundled.ij_plugins + additional.ij_plugins,
        deps = deps,
        stamp_class = _product_mode(tables, product),
        tags = ["manual"],
    )

def _class_file_check_attrs(tables, product):
    """The attributes of the class file check of each export of `product`, or none.

    `tables.class_file_check`, when the half states it, is `struct(checker, rules)`: the label of the check tool, and
    the rule files of each product that has them.
    """
    check = getattr(tables, "class_file_check", None)
    rules = check.rules.get(product) if check else None
    if not rules:
        return {}
    return {"class_file_checker": check.checker, "class_file_rules": rules}

def _home_prefix(plan, target_platform):
    """The `home_prefix` of a distribution of `plan`: for `target_platform`, or a `select` over the host platforms.

    `home_prefix` of `dist_product_files.bzl` states the rule. It is `Contents` for a macOS app.
    """
    language_server = _launch_launcher(plan.launch).language_server
    if target_platform:
        return home_prefix(platform_parts(target_platform).os, language_server)
    return select({
        "@community//build:host_" + platform: home_prefix(platform_parts(platform).os, language_server)
        for platform in HOST_PLATFORMS
    })

def _check_plan(tables, name, product):
    """Fails when the generated plan cannot serve the launcher `name` of `product`.

    The one place a run configuration reads the generator's switch. The split distributions of a generator half
    write a plan entry for a listed product and nothing for the others. A community product has its plan entry in the
    community half. The message names the recipe: the map to edit and the tool run that writes the plan. The generator
    stops on a module that a run configuration names and that it cannot plan. A module outside the plugin components of
    the product fails in the distribution macro.
    """
    if _community_product(tables, product) == None and product not in tables.plans:
        fail("%s: product '%s' has no generated distribution plan; add it to the split distributions of its generator half and run plugin-model-tool" % (name, product))

def _declare_run_distribution(tables, name, product, additional_modules, runtime_module_repository, catalogue, visibility, export_visibility = None):
    """The distribution of one or more launchers: the self-contained `<name>_dist` and the local launch `<name>_dist_launch`.

    `<name>_dist_ide_config` is the config file of `<name>_dist`, and `<name>_dist_launch_ide_config` the one of the launch, for `$(rlocationpath ...)`. A test that declares both
    in `data` runs on the distribution, see `PrebuiltDevDistRunner`. `export_visibility`, when set, is the visibility
    of the two instead of `visibility`.

    A row starts over the placement of `_dist_launch`, and on Windows over the home of `_dist`. A distribution with
    `runtime_module_repository` composes the `platform_runtime_module_repository` component of its product, which
    places the `modules/` files of `dist_runtime_module_repository`.

    The export `<name>_dist.dist` gets the sibling vmoptions file `<name>_dist.dist.vmoptions`. A bare start of the
    export through the native launcher keeps its data in `out/dev-data/<name>_dist`. On macOS the home of the export is
    `<name>_dist.dist/Contents`. The launcher strips that level, so it finds the file on macOS too. The file names the
    runtime module repository of a classic-loader export that has one. A modular-loader launch states it in
    `product-info.json`.
    """
    _check_plan(tables, name, product)
    platform = _platform_components(tables, product, runtime_module_repository = runtime_module_repository)
    _declare_components_dist(
        tables = tables,
        name = name + "_dist",
        visibility = visibility,
        platform_components = platform.components,
        platform_component_names = platform.component_names,
        product = product,
        additional_modules = additional_modules,
        target_platform = "",
        create_local_launch = True,
        catalogue = catalogue,
        export_attrs = export_vm_options(
            name + "_dist",
            runtime_module_repository = runtime_module_repository and not _modular_loader(tables, product),
        ),
        export_visibility = export_visibility,
    )
    intellij_dist_config(
        name = name + "_dist_ide_config",
        dist = ":" + name + "_dist",
        visibility = visibility if export_visibility == None else export_visibility,
    )
    intellij_dist_config(
        name = name + "_dist_launch_ide_config",
        dist = ":" + name + "_dist_launch",
        visibility = visibility if export_visibility == None else export_visibility,
    )

def _check_before_run(tables, name, jvm_flags, compile_clion_backend_before_run):
    """Checks the before-run step of a row with the `check_before_run` hook of the tables.

    No launcher runs the step. A developer runs it as a target of its own. Without the hook, a row that asks for the step
    fails.
    """
    if tables.check_before_run != None:
        tables.check_before_run(name, jvm_flags, compile_clion_backend_before_run)
    elif compile_clion_backend_before_run:
        fail("%s: compile_clion_backend_before_run needs the check_before_run hook, and the tables of this half have none" % name)

def _declare_run_launcher(
        tables,
        name,
        distribution,
        product,
        additional_modules,
        runtime_module_repository,
        jvm_flags,
        env,
        data,
        program_args,
        compile_clion_backend_before_run,
        visibility):
    """The launcher `name`, the launcher over the distribution `_declare_run_distribution` declared as `distribution`.

    The row is an `intellij_dev_java_launcher` over `<distribution>_dist_launch`, on every OS. It starts the native
    launcher of the generation with the variables of `_env_var_base_name`. Its vmoptions file names the runtime module
    repository under the rule of `export_vm_options`.
    """
    for flag in jvm_flags:
        if flag.startswith("-Dadditional.modules="):
            fail("%s: pass the modules of '%s' as additional_modules, not in jvm_flags" % (name, flag))
        if flag == _GENERATE_RUNTIME_MODULE_REPOSITORY_FLAG:
            fail("%s: state '%s' as the attribute of intellij_dev_run_configuration, not in jvm_flags" % (name, flag))
        if flag.startswith(_ROOT_MODULE_OVERRIDE_FLAG_PREFIX):
            fail("%s: state the root module as `rootModule` of a build/dev-build.json key, not as '%s'" % (name, flag))
        if _names_jps_output(flag):
            fail(("%s: '%s' names a JPS output below out/, which a dev launch does not build. State a file of the " +
                  "distribution, such as runtime_module_repository = True for the runtime module repository, or a path " +
                  "outside out/classes, out/production and out/test") % (name, flag))

    _check_before_run(tables, name, jvm_flags, compile_clion_backend_before_run)
    if tables.launcher_jvm_flags != None:
        jvm_flags = tables.launcher_jvm_flags(product, additional_modules, jvm_flags)
    if getattr(tables, "launcher_data", None) != None:
        data = tables.launcher_data(product, additional_modules, data)

    plan = _plan(tables, product)
    destinations = {os: _launch_destinations(plan, os) for os in _OS_TOKENS}
    intellij_dev_java_launcher_binary(
        name = name,
        visibility = visibility,
        dist = "//%s:%s_dist_launch" % (native.package_name(), distribution),
        vm_options = {os: destination.vm_options for os, destination in destinations.items()},
        product_info = {os: destination.product_info for os, destination in destinations.items()},
        launcher = _launcher_destinations(_launch_launcher(plan.launch)),
        env_var_base_name = _env_var_base_name(plan.launch, program_args),
        runtime_module_repository = runtime_module_repository and not _modular_loader(tables, product),
        jvm_flags = jvm_flags,
        env = env,
        data = data,
        program_args = program_args,
    )

def _launch_assembles_test(name, rows, tags):
    """A `dist_build_test` that builds the launchers of `rows`. The factory result documents it as `launch_assembles_test`."""
    dist_build_test(
        name = name,
        tags = tags,
        targets = rows,
    )

def _dist_distributions_index_impl(ctx):
    out = ctx.actions.declare_file(ctx.attr.out)
    ctx.actions.write(output = out, content = ctx.attr.content)
    return [DefaultInfo(files = depset([out]), runfiles = ctx.runfiles(files = [out]))]

_dist_distributions_index = rule(
    implementation = _dist_distributions_index_impl,
    doc = "Writes the dev distribution index (`dist-distributions.json`) from generated Starlark tables.",
    attrs = {
        "out": attr.string(mandatory = True),
        "content": attr.string(mandatory = True),
    },
)

def _dist_distributions_index_json(tables, rows, catalogues):
    """Synthesizes `dist-distributions.json` from `DEV_RUN_CONFIGURATIONS`, `DIST_PLUGIN_COMPONENTS`, and `DIST_PLANS`."""
    groups = run_distributions(rows)
    distributions = []
    shared_by_product = shared_distributions(rows)
    for name in sorted(groups.keys()):
        group = groups[name]
        additional = list(group.additional_modules)
        rmr = group.runtime_module_repository
        product = group.product
        distributions.append({
            "name": name,
            "label": "%s:%s_dist" % (tables.build_package, name),
            "product": product,
            "additionalModules": additional,
            "runtimeModuleRepository": rmr,
        })

    products = {}
    for product in shared_by_product:
        catalogue = catalogues[product]
        bundled_modules = []
        platform_bundled = {}
        for entry in catalogue.bundled:
            if entry.labels == None or len(entry.labels) == len(HOST_PLATFORMS):
                bundled_modules.append(entry.main_module)
            else:
                platform_bundled[entry.main_module] = sorted(entry.labels.keys())
        products[product] = {
            "bundledModules": sorted(bundled_modules),
            "platformBundledModules": {m: platform_bundled[m] for m in sorted(platform_bundled.keys())},
            "modularLoader": _modular_loader(tables, product),
            "shared": shared_by_product[product],
        }

    return json.encode_indent(
        {
            "generatedBy": "//%s:dist_distributions_index" % native.package_name(),
            "products": products,
            "distributions": distributions,
        },
        indent = "    ",
    ) + "\n"

def product_aliases(package, names, visibility = None):
    """An alias in this package of each target of `names` in the package of a product."""
    for name in names:
        native.alias(
            name = name,
            actual = "%s:%s" % (package, name),
            tags = ["manual"],
            visibility = visibility,
        )

def _run_configurations(tables, rows):
    """The launchers of `DEV_RUN_CONFIGURATIONS`. The factory result documents it as `run_configurations`."""
    groups = run_distributions(rows)
    package = "//" + native.package_name()
    catalogues = {}

    catalogue_of = lambda product: catalogues.get(product) or _plugin_component_catalogue(tables, product)
    for distribution, group in groups.items():
        product_package = tables.product_package(group.product)
        if product_package == package:
            catalogues[group.product] = catalogue_of(group.product)
            _declare_run_distribution(
                tables = tables,
                name = distribution,
                product = group.product,
                additional_modules = list(group.additional_modules),
                runtime_module_repository = group.runtime_module_repository,
                catalogue = catalogues[group.product],
                visibility = None,
                # A test target declares the export and its config file, see `PrebuiltDevDistRunner`.
                export_visibility = ["//visibility:public"],
            )
        elif package == tables.build_package:
            product_aliases(
                product_package,
                [distribution + suffix for suffix in ["_dist", "_dist_ide_config", "_dist_launch", "_dist_launch_ide_config"]],
                visibility = ["//visibility:public"],
            )
    if package != tables.build_package:
        return

    # A launcher is a target of `build_package` and not an alias. Monorepo DevKit and the Bazel plugin have their own release
    # cycles, and they find `<launcher>.launch.json` and the runfiles of a launcher by the package of its label.
    for distribution, group in groups.items():
        for name in group.names:
            row = rows[name]
            _declare_run_launcher(
                tables = tables,
                name = name,
                distribution = distribution,
                product = group.product,
                additional_modules = group.additional_modules,
                runtime_module_repository = group.runtime_module_repository,
                jvm_flags = getattr(row, "jvm_flags", []),
                env = getattr(row, "env", {}),
                data = [],
                program_args = getattr(row, "program_args", []),
                compile_clion_backend_before_run = getattr(row, "compile_clion_backend_before_run", False),
                visibility = None,
            )
        catalogues[group.product] = catalogue_of(group.product)
    _dist_distributions_index(
        name = "dist_distributions_index",
        out = "dist-distributions.json",
        content = _dist_distributions_index_json(tables, rows, catalogues),
        visibility = ["//visibility:public"],
    )

def _run_configuration(
        tables,
        name,
        visibility,
        product,
        additional_modules,
        jvm_flags,
        env,
        data,
        program_args,
        generate_runtime_module_repository,
        compile_clion_backend_before_run):
    """One hand-written launcher over a distribution of its own. The factory result documents it as `run_configuration`."""
    _declare_run_distribution(
        tables = tables,
        name = name,
        product = product,
        additional_modules = additional_modules,
        runtime_module_repository = generate_runtime_module_repository,
        catalogue = _plugin_component_catalogue(tables, product),
        visibility = visibility,
    )
    _declare_run_launcher(
        tables = tables,
        name = name,
        distribution = name,
        product = product,
        additional_modules = additional_modules,
        runtime_module_repository = generate_runtime_module_repository,
        jvm_flags = jvm_flags,
        env = env,
        data = data,
        program_args = program_args,
        compile_clion_backend_before_run = compile_clion_backend_before_run,
        visibility = visibility,
    )

_RUN_CONFIGURATION_DOC = """One dev launcher written by hand, `bazel run //<package>:<name>`, over a distribution of its own.

    It declares what `run_configurations` declares for one generated row: the distribution `<name>_dist` with
    `<name>_dist_launch`, and `<name>`, an `intellij_dev_java_launcher` over it. The rows of `.idea/runConfigurations`
    do not use this macro:
    `dev_server_run_configurations.bzl` passes them to `run_configurations`, which lets rows share a distribution.

    A launcher the generated plan cannot serve fails at load time (`check_plan`): a product that the split
    distributions of its generator half do not name. A module of `additional_modules` without a
    generated component fails in the distribution macro.
    """

_RUN_CONFIGURATION_ATTRS = {
    "product": attr.string(mandatory = True, configurable = False, doc = "The build/dev-build.json key of the product; for a frontend, the base product's key plus 'JetBrainsClient'; for a frontend debug wrapper, a key with a `rootModule`."),
    "additional_modules": attr.string_list(default = [], configurable = False, doc = "Plugin modules included on top of the product's own, the -Dadditional.modules of a run configuration."),
    "jvm_flags": attr.string_list(default = [], configurable = False, doc = "Additional JVM flags, without -Dadditional.modules and without the two properties the boolean attributes state."),
    "env": attr.string_dict(default = {}, configurable = False, doc = "Environment variables to set when running the launcher."),
    "data": attr.label_list(default = [], doc = "Extra data dependencies of the launcher."),
    "program_args": attr.string_list(default = [], configurable = False, doc = "Program arguments of the launcher."),
    "generate_runtime_module_repository": attr.bool(default = False, configurable = False, doc = "The -Dintellij.build.generate.runtime.module.repository=true of a run configuration. The distribution composes the `platform_runtime_module_repository` component of its product."),
    "compile_clion_backend_before_run": attr.bool(default = False, configurable = False, doc = "The before-run step of a run configuration. The `check_before_run` hook of the tables checks it, and no launcher runs it. Without the hook, the attribute fails."),
}

_COMPONENTS_DIST_ATTRS = {
    "additional_modules": attr.string_list(default = [], configurable = False, doc = "Plugin modules included on top of the product's own, as -Dadditional.modules is for a dev launch."),
    "create_local_launch": attr.bool(default = False, configurable = False, doc = "Also declare a metadata-only target with the _launch suffix."),
    "layout_only": attr.bool(default = False, configurable = False, doc = "Compose resolved-layout.json with replacements applied without copying a .dist export."),
    "local_launch_only": attr.bool(default = False, configurable = False, doc = "Declare only the metadata-only <name>_launch target without a full .dist export."),
    "platform_component_names": attr.string_list(mandatory = True, doc = "The names of [platform_components], for the composer's completeness check."),
    "platform_components": attr.label_list(mandatory = True, doc = "Reusable ordered platform components for this product and target platform."),
    "product": attr.string(mandatory = True, configurable = False, doc = "The build/dev-build.json key of the product, e.g. 'idea'; it keys the generated components and the product info."),
    "target_platform": attr.string(default = "", configurable = False, doc = "The HOST_PLATFORMS key to assemble for, e.g. 'linux_aarch64'; empty means the host platform."),
    "replacement_files": attr.string_keyed_label_dict(default = {}, configurable = False, doc = "`replacement_files` of the export, see `intellij_components_dist`."),
    "replacement_trees": attr.label_list(default = [], doc = "`replacement_trees` of the export, see `intellij_components_dist`."),
}

def intellij_dist_declarations(tables):
    """Binds the declarations of a split distribution to the generated tables of one half.

    Call it once at load time of a `.bzl` file, and assign each macro of the result to a global of that file. Bazel
    names the symbolic macro `run_configuration` after that global.

    `tables` is a struct with these fields:

    - `plans`: the generated plan table, keyed by product.
    - `case_safe_names`: the case-safe name of each product whose name differs from its key. A generated
      file of the product uses this name.
    - `platform_jar_orders`: the generated platform jar orders, keyed by product. Each entry is `struct(first, last)`,
      the platform jars before and after the sorted range.
    - `application_infos`: the generated application info sources, keyed by product. Each entry is
      `struct(source, host, replacements)`, where `host` and `replacements` are present only when set.
    - `component_inputs`: the generated input table, keyed by product.
    - `plugin_components`: the generated component catalogue, keyed by product.
    - `product(key)`: the product entry, with its `platform_set`. It fails for an unknown product.
    - `platform_lib_component`, `runtime_module_repository_component`: the payload names of the input tables.
    - `platform_lib_payload(product)`: the `struct(packed, module_system_loaded)` of the packing targets of the `lib/`
      jars, as `packed_labels` returns it.
    - `collector`, `composer`: the labels of the shared tools.
    - `build_package`: the package with the entry points of the half, for example `//build`.
    - `product_package(product)`: the package that declares the targets of `product`. `build_package` has the
      launcher and an alias of each distribution of a product with another package.
    - `product_mode(product)`: the mode of `product`, its stamp class.
    - `launcher_jvm_flags(product, additional_modules, jvm_flags)`: the `jvm_flags` of a launcher, or `None`.
    - `check_before_run(name, jvm_flags, compile_clion_backend_before_run)`: checks the before-run step of a row, or
      `None`. No launcher runs the step.
    - `community`: the community products and the community tables that a distribution of one reads, or `None`.
      See `_community_product` for the fields.
    - `class_file_check`: optional, `struct(checker, rules)`. See `_class_file_check_attrs`.

    Returns a struct of the macros and the helpers below.
    """

    def platform_set(product, name = None, target_platform = "", visibility = None, installer = False, builtin_modules = None, license_entries = []):
        """The platform set of one split product: its components for one target platform, which its distributions share.

        `product` is the `build/dev-build.json` key and a product entry. The community rules take it as `platform_prefix`.
        `name` defaults to the entry's `platform_set`. A second set of the same product for another target platform
        names it. `visibility` is the visibility of every component of the set. A community product fails: the
        community half declares its set, and a distribution of it reads the set through `platform_components`.

        The set declares only what a distribution composes.

        Returns a struct of the component labels in composition order. `runtime_module_repository` is the label of the
        `platform_runtime_module_repository` component when the plan has one, else `None`. It is kept out of
        `components`: only a row that asks for the repository composes it, or every row of a product the plan marks
        `modular_loader`. A set with a `target_platform` has none unless the product is `modular_loader`, because every
        row is a host row.

        A set of an installer platform states `installer`. It has the runtime module repository, as
        `BuildContext.generateRuntimeModuleRepository` gives every installer one, and its `product-info.json` names the
        repository, so every distribution of the set must compose it. Its product files also hold
        `license/third-party-libraries.{html,json}`, as `createBuildThirdPartyLibraryListJob` writes them.
        `license_entries` adds license entries that the plan does not know. It is a list or a `select`, see
        `dist_product_files`.

        `builtin_modules`, for an installer set only, is the output of `listBundledPlugins`. The set then declares its
        launch files a second time. The second `product-info.json` has these lists and the source revision, and the second
        vmoptions files have the plugin repository of the build. The files of the set itself state none of the three, so
        an IDE run of its distribution does not depend on them.
        `installer_replacement_files` of the result maps the destinations of these files to them. The installer export
        takes it in `replacement_files`.
        `installer_product_info` and `installer_product_info_without_runtime` of the result are `product-info.json` of
        that export with and without the bundled runtime, for an installer set only, else `None`.
        """
        return _platform_set(tables, product, name, target_platform, visibility, installer, builtin_modules, license_entries)

    def platform_components(product, runtime_module_repository = False, platform_set = None, package = None):
        """The platform component labels of one split product. See `_platform_components`."""
        return _platform_components(
            tables,
            product,
            runtime_module_repository = runtime_module_repository,
            platform_set = platform_set,
            package = package,
        )

    def declare_components_dist(
            name,
            visibility,
            platform_components,
            platform_component_names,
            product,
            additional_modules,
            target_platform,
            create_local_launch,
            catalogue,
            export_attrs = {},
            layout_only = False,
            local_launch_only = False):
        """Declares the distribution `name` and, with `create_local_launch`, `<name>_launch` over `catalogue`."""
        _declare_components_dist(
            tables = tables,
            name = name,
            visibility = visibility,
            platform_components = platform_components,
            platform_component_names = platform_component_names,
            product = product,
            additional_modules = additional_modules,
            target_platform = target_platform,
            create_local_launch = create_local_launch,
            catalogue = catalogue,
            export_attrs = export_attrs,
            layout_only = layout_only,
            local_launch_only = local_launch_only,
        )

    def check_plan(name, product):
        """Fails when the generated plan cannot serve the launcher `name` of `product`. See `_check_plan`."""
        _check_plan(tables, name, product)

    def run_configurations(rows):
        """The launchers of `DEV_RUN_CONFIGURATIONS`, the rows the plan generator writes into `dev_server_run_configurations.bzl`.

        `rows` maps a launcher name to `struct(product, distribution, additional_modules?, jvm_flags?, program_args?,
        env?, runtime_module_repository?, compile_clion_backend_before_run?)`. Rows with the same product,
        `additional_modules` and `runtime_module_repository` share one distribution, which the generator names in
        `distribution`, and each row is one launcher over it. A launch-time flag therefore never splits a distribution,
        and two rows of one product compose once. The plugin catalogue of a product is read once for all its
        distributions.

        A call declares the distributions of the products of its package. A call in `build_package` also declares the launcher
        of every row, an alias of each distribution of another package, and the distribution index.
        """
        _run_configurations(tables, rows)

    def launch_assembles_test(name, rows, tags = []):
        """A `dist_build_test` `name` that builds the launchers of `rows`, labels of rows of this package or another one."""
        _launch_assembles_test(name, rows, tags)

    def run_configuration_impl(
            name,
            visibility,
            product,
            additional_modules,
            jvm_flags,
            env,
            data,
            program_args,
            generate_runtime_module_repository,
            compile_clion_backend_before_run):
        _run_configuration(
            tables,
            name = name,
            visibility = visibility,
            product = product,
            additional_modules = additional_modules,
            jvm_flags = jvm_flags,
            env = env,
            data = data,
            program_args = program_args,
            generate_runtime_module_repository = generate_runtime_module_repository,
            compile_clion_backend_before_run = compile_clion_backend_before_run,
        )

    def components_dist_impl(
            name,
            visibility,
            platform_components,
            platform_component_names,
            product,
            additional_modules,
            target_platform,
            create_local_launch,
            layout_only,
            local_launch_only,
            replacement_files,
            replacement_trees):
        declare_components_dist(
            name = name,
            visibility = visibility,
            platform_components = platform_components,
            platform_component_names = platform_component_names,
            product = product,
            additional_modules = additional_modules,
            target_platform = target_platform,
            create_local_launch = create_local_launch,
            layout_only = layout_only,
            local_launch_only = local_launch_only,
            catalogue = _plugin_component_catalogue(tables, product),
            export_attrs = {"replacement_files": replacement_files, "replacement_trees": replacement_trees},
        )

    return struct(
        platform_set = platform_set,
        platform_components = platform_components,
        components_dist = macro(
            doc = "Assembles the distribution of a product as a Bazel output.",
            implementation = components_dist_impl,
            attrs = _COMPONENTS_DIST_ATTRS,
        ),
        declare_components_dist = declare_components_dist,
        check_plan = check_plan,
        run_configurations = run_configurations,
        launch_assembles_test = launch_assembles_test,
        run_configuration = macro(
            doc = _RUN_CONFIGURATION_DOC,
            implementation = run_configuration_impl,
            attrs = _RUN_CONFIGURATION_ATTRS,
        ),
        distribution_groups = run_distributions,
        plugin_component_catalogue = lambda product: _plugin_component_catalogue(tables, product),
        product_content = lambda name, product, additional_modules, test_deps = [], visibility = None: _declare_product_content(
            tables,
            name = name,
            product = product,
            additional_modules = additional_modules,
            test_deps = test_deps,
            visibility = visibility,
        ),
    )
