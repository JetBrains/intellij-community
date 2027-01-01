"""The Bazel inputs of the installers of a product.

An installer target takes the content of each installer from zero-copy `resolved-layout.json` actions, see
`buildDistributionsFromBazelDist` of the build scripts. `ide_installer_targets` declares the inputs of one product, and
its target `<prefix>_installer_inputs` gives them to an installer target: a manifest with the files as its runfiles. The
system property `intellij.build.bazel.dist.inputs` of the installer target holds the `$(rlocationpath)` of the manifest,
and the manifest holds the `$(rlocationpath)` of each input:

- `exports`: for each platform (`ide_installer_platform`), the runtime module repository layout, `product-info.json` (with
  and without runtime), and the installers (`.tar.gz`, the snap packages, `.mac.zip` or the signed `.sit` with its
  notarization submission, `.win.zip`, Windows NSIS `.exe` / `Uninstall.exe`). Each installer has its published name, its
  checksums and its software bill of materials, see `ide_published_file_rules.bzl`;
- `crossPlatformZip`: optional cross-platform portable `.zip` built by `ide_cross_platform_zip` from all six
  `resolved-layout.json` manifests;
- `artifacts`: the artifact directory of `ide_installer_artifact_directory`, which the build publishes beside the
  installers;
- `publishedPluginProblems`: optional, the violations that `published_plugin_problems` finds in the published plugins;
- `publishedPlugins`: optional, the layout of the published plugins that `published_plugins` gives;
- `skippedSteps`: the steps that the flag `--//build:installer_skip_steps` skips. The build scripts fail when they do not
  skip a step of this list.

The flags of `installer_selection.bzl` select the platforms and the steps. An unselected input is absent from the graph.

A build of the installer target also runs the validation actions of each platform (`junk-files`, `plugin-versions` and, with native signing
on, `native-signatures` + signing probe) directly on `resolved-layout.json` without copying any `.dist` tree. On a macOS
platform, `archive-signatures` runs too.

The rules are in `ide_installer_rules.bzl`. `ide_installer_declarations` binds the macro to the generated tables of one half,
as `intellij_dist_declarations` does. `ide_installers.bzl` of each half holds the macro of that half.
"""

load("@bazel_skylib//lib:selects.bzl", "selects")
load("//platform/build-scripts/bazel-rules:dist_app_starter_run.bzl", "dist_app_starter_run")
load("//platform/build-scripts/bazel-rules:dist_installer_jars.bzl", "dist_installer_jars")
load("//platform/build-scripts/bazel-rules:dist_product_files.bzl", "dist_launch_model")
load(":host_platforms.bzl", "HOST_PLATFORMS", "host_select")
load(":ide_generated_resources.bzl", "ide_doc_authoring_assets", "ide_generated_resources")
load(
    ":ide_installer_rules.bzl",
    "ide_cross_platform_zip",
    "ide_external_plugin_component",
    "ide_filter_builtin_modules",
    "ide_installer_archive_signatures",
    "ide_installer_artifact_directory",
    "ide_installer_check_inputs",
    "ide_installer_inputs",
    "ide_installer_platform",
    "ide_linux_archive",
    "ide_signed_home_overlay",
    "ide_windows_installer",
    "ide_zip_archive",
    "is_linux_platform",
)
load(":ide_linux_snap_rules.bzl", "ide_linux_snap", "ide_linux_snaps")
load(":ide_mac_archive_rules.bzl", "ide_mac_sit")
load(":installer_selection.bzl", "MAC_ARCHIVE_PLATFORM_CONDITION", "selected_by_platform", "selected_by_step")
load(":intellij_dist_declarations.bzl", "expand_launch_model", "jbr_runtime_archive_checksums_label")
load(":maven_artifacts_rules.bzl", "maven_artifacts", "maven_artifacts_check")
load(":published_plugin_rules.bzl", "published_plugin_problems")
load(":sources_archive_rules.bzl", "sources_archive")

def installer_products(plans):
    """The products of `plans` with installers, each with `target_prefix` of its `installer_artifacts`, the prefix of its targets."""
    return {
        product: plan.installer_artifacts.target_prefix
        for product, plan in plans.items()
        if hasattr(plan, "installer_artifacts")
    }

def installer_target_prefix(plans, product):
    """The prefix of the installer targets of `product`. It fails for a product without an installer plan."""
    if product not in plans or not hasattr(plans[product], "installer_artifacts"):
        fail("%s has no installer plan: its plan states no installer_artifacts" % product)
    return plans[product].installer_artifacts.target_prefix

def _linux_root_directory(names):
    release = getattr(names, "linux_release_root_directory", None)
    if not release:
        return names.linux_root_directory
    return select({
        Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_release"): release,
        "//conditions:default": names.linux_root_directory,
    })

def installer_base_name(names):
    """The start of the published name of each installer, see `InstallerArtifactNames` of `distPlanGenerator.kt`."""
    base_name = names.base_name
    release = getattr(names, "release_base_name", None)
    if release:
        base_name = select({
            Label("//platform/build-scripts/bazel-rules/ij-ide-build-settings:ide_release"): release,
            "//conditions:default": names.base_name,
        })
    checked_suffix = getattr(names, "checked_name_suffix", None)
    return base_name + selected_by_step("installer_checked_build", checked_suffix, empty = "") if checked_suffix else base_name

def _artifact_files(prefix, plan, product_files):
    return {
        ":%s_builtin_modules" % prefix: plan.launch.model["productCode"] + "-builtinModules.json",
        product_files + "/third-party-libraries.html": "third-party-libraries.html",
        product_files + "/third-party-libraries.json": "third-party-libraries.json",
    }

def _ide_installer_targets(
        tables,
        product,
        dist_name,
        platform_sets,
        export_platforms,
        searchable_options_libraries,
        searchable_options_libraries_dir,
        build_searchable_options,
        searchable_options_condition,
        generated_resources,
        extra_plugins,
        extra_platform_components,
        extra_license_entries,
        builtin_modules_filter,
        extra_artifact_files,
        extra_artifact_trees,
        scrambled_jars,
        published_plugins,
        windows_installer,
        build_cross_platform_zip,
        build_mac_zip_without_runtime,
        build_windows_zip_without_runtime,
        resigned_mac_library_dirs,
        sources_archive_attrs,
        maven_artifacts_attrs,
        step_artifact_files,
        visibility):
    """Declares the targets of `ide_installer_targets` of `ide_installer_declarations`."""
    if "//" + native.package_name() != tables.product_package(product):
        fail("ide_installer_targets declares the targets of %s in %s" % (product, tables.product_package(product)))
    prefix = installer_target_prefix(tables.plans, product)
    if dist_name == None:
        dist_name = prefix
    if platform_sets == None:
        platform_sets = {platform: "%s_platform_%s" % (prefix, platform) for platform in HOST_PLATFORMS}
    if "linux_x64" not in platform_sets:
        fail("The installers of %s need the Linux x64 platform: the installer check reads its archive" % product)
    plan = tables.plans[product]

    installer_sets = {
        platform: tables.platform_set(
            name = platform_set,
            builtin_modules = ":%s_builtin_modules" % prefix,
            installer = True,
            license_entries = extra_license_entries,
            product = product,
            target_platform = platform,
        )
        for platform, platform_set in platform_sets.items()
    }
    platform_components = {
        platform: tables.platform_components(
            package = tables.product_package(product),
            platform_set = platform_set,
            product = product,
            runtime_module_repository = True,
        )
        for platform, platform_set in platform_sets.items()
    }
    application_info = tables.application_info(product)
    launch_model_target = prefix + "_launch_model"
    dist_launch_model(
        name = launch_model_target,
        out = prefix + ".launch.json",
        content = json.encode_indent(expand_launch_model(plan.launch.model), indent = "  ") + "\n",
        tags = ["manual"],
    )

    extra_plugin_components = {platform: struct(components = [], names = []) for platform in platform_sets}
    for plugin_suffix, files_label in sorted(extra_plugins.items()):
        component_name = "external_plugin_" + plugin_suffix
        for platform in platform_sets:
            target_name = "%s_extra_plugin_%s_%s" % (prefix, plugin_suffix, platform)
            ide_external_plugin_component(
                name = target_name,
                component_name = component_name,
                files = files_label,
                target_platform = platform,
                tags = ["manual"],
            )
            extra_plugin_components[platform].components.append(":" + target_name)
            extra_plugin_components[platform].names.append(component_name)

    # One host runnable distribution for `traverseUI`, `listBundledPlugins`, generated resources, and doc authoring.
    tables.components_dist(
        name = "%s_dist_host" % dist_name,
        platform_component_names = host_select(
            lambda platform: platform_components[platform].component_names +
                             extra_plugin_components[platform].names +
                             extra_platform_components.get(platform, struct(components = [], names = [])).names,
        ),
        platform_components = host_select(
            lambda platform: platform_components[platform].components +
                             extra_plugin_components[platform].components +
                             extra_platform_components.get(platform, struct(components = [], names = [])).components,
        ),
        product = product,
        target_platform = "",
    )

    for platform, components in platform_components.items():
        platform_extra = extra_platform_components.get(platform, struct(components = [], names = []))
        need_export = platform in export_platforms
        tables.components_dist(
            name = "%s_dist_%s" % (dist_name, platform),
            # Metadata-only `_launch` for searchable options, native signing, and ZKM (no `.dist` copy unless requested).
            create_local_launch = need_export,
            local_launch_only = not need_export,
            platform_component_names = components.component_names + extra_plugin_components[platform].names + platform_extra.names,
            platform_components = components.components + extra_plugin_components[platform].components + platform_extra.components,
            product = product,
            target_platform = platform,
        )

    # The data names the OS and the architecture of the host, see `dist_app_starter_run.bzl`.
    if build_searchable_options:
        dist_app_starter_run(
            name = prefix + "_searchable_options",
            command = [
                "traverseUI",
                "@OUT@",
                "true",
            ],
            dist = ":%s_dist_host" % dist_name,
            launcher = plan.launch.model["baseFileName"],
            libraries = searchable_options_libraries,
            libraries_dir = searchable_options_libraries_dir,
            properties = {"idea.l10n.keys": "only"},
            tags = ["manual"],
        )
    if builtin_modules_filter != None:
        dist_app_starter_run(
            name = prefix + "_builtin_modules_raw",
            out = prefix + "_builtin_modules_raw.json",
            command = [
                "listBundledPlugins",
                "@OUT@",
            ],
            dist = ":%s_dist_host" % dist_name,
            launcher = plan.launch.model["baseFileName"],
            tags = ["manual"],
        )
        ide_filter_builtin_modules(
            name = prefix + "_builtin_modules",
            allowed_plugin_aliases = builtin_modules_filter.get("allowed_plugin_aliases", []),
            clear_file_extensions = builtin_modules_filter.get("clear_file_extensions", False),
            out = prefix + "_builtin_modules.json",
            src = ":%s_builtin_modules_raw" % prefix,
            tags = ["manual"],
        )
    else:
        dist_app_starter_run(
            name = prefix + "_builtin_modules",
            out = prefix + "_builtin_modules.json",
            command = [
                "listBundledPlugins",
                "@OUT@",
            ],
            dist = ":%s_dist_host" % dist_name,
            launcher = plan.launch.model["baseFileName"],
            tags = ["manual"],
        )

    generated = ide_generated_resources(
        prefix = prefix,
        dist_name = dist_name,
        launcher = plan.launch.model["baseFileName"],
        platforms = list(platform_sets.keys()),
        resources = generated_resources,
    )

    if searchable_options_condition:
        # A `select` takes one condition, and this one joins the condition of the product with the step of the build.
        searchable_options_provided = prefix + "_searchable_options_provided"
        selects.config_setting_group(
            name = searchable_options_provided,
            match_all = [searchable_options_condition, Label("//build:installer_searchable_options")],
        )
        searchable_options = select({
            ":" + searchable_options_provided: ":%s_searchable_options" % prefix,
            "//conditions:default": None,
        })
    else:
        searchable_options = selected_by_step("installer_searchable_options", ":%s_searchable_options" % prefix)

    mac_sit_targets = {
        platform: [":%s_installer_mac_sit_%s" % (prefix, platform)] +
                  ([":%s_installer_mac_sit_without_runtime_%s" % (prefix, platform)] if build_mac_zip_without_runtime else [])
        for platform in platform_sets
        if platform.startswith("darwin_")
    }

    # The archives of the other platforms wait for these ones, see `signed_mac_zips`.
    first_mac_archives = selected_by_platform(mac_sit_targets, condition = MAC_ARCHIVE_PLATFORM_CONDITION, empty = [])

    snaps = getattr(plan.installer_artifacts, "snaps", {})
    if snaps:
        ide_linux_snaps(
            name = prefix + "_installer_snaps",
            application_info = application_info.source,
            base_file_name = plan.launch.model["baseFileName"],
            dists = selected_by_platform(
                {
                    platform: {platform: ":%s_installer_layout_%s" % (dist_name, platform)}
                    for platform in platform_sets
                    if is_linux_platform(platform)
                },
                empty = {},
            ),
            mac_archives = first_mac_archives,
            snaps = snaps,
            tags = ["manual"],
            visibility = visibility,
        )
    for platform, platform_set in platform_sets.items():
        platform_extra = extra_platform_components.get(platform, struct(components = [], names = []))
        dist_installer_jars(
            name = "%s_installer_jars_%s" % (prefix, platform),
            application_info_module = plan.application_info_module,
            # The late content goes into the scrambled jars, which replace their component jars.
            bases = scrambled_jars,
            dist = ":%s_dist_%s_launch" % (dist_name, platform),
            layout = ":%s_runtime_module_repository_files.runtime-module-repository-layout.json" % platform_set,
            options = searchable_options if build_searchable_options else None,
            tags = ["manual"],
        )
        ide_signed_home_overlay(
            name = "%s_installer_signed_home_%s" % (prefix, platform),
            dist = ":%s_dist_%s_launch" % (dist_name, platform),
            resigned_mac_library_dirs = resigned_mac_library_dirs if platform.startswith("darwin_") else [],
            tags = ["manual"],
        )
        installer_component_names = platform_components[platform].component_names + extra_plugin_components[platform].names + platform_extra.names + generated[platform].names
        installer_components = platform_components[platform].components + extra_plugin_components[platform].components + platform_extra.components + generated[platform].components
        installer_replacement_trees = [":%s_installer_jars_%s" % (prefix, platform)] + select({
            Label("//platform/build-scripts/bazel-rules:native_files_signing_disabled"): [],
            "//conditions:default": [":%s_installer_signed_home_%s" % (prefix, platform)],
        })

        # Zero-copy resolved layout with overlays applied directly (no `.dist` copy).
        layout_target = "%s_installer_layout_%s" % (dist_name, platform)
        tables.components_dist(
            name = layout_target,
            layout_only = True,
            platform_component_names = installer_component_names,
            platform_components = installer_components,
            product = product,
            replacement_files = installer_sets[platform].installer_replacement_files | getattr(platform_extra, "replacement_files", {}),
            replacement_trees = installer_replacement_trees,
            target_platform = platform,
        )

        linux_archive_target = None
        snap_targets = {}
        mac_sit_target = None
        mac_sit_no_runtime_target = None
        mac_zip_target = None
        mac_zip_no_runtime_target = None
        win_zip_target = None
        win_zip_no_runtime_target = None
        win_exe_target = None

        if is_linux_platform(platform):
            linux_archive_target = ":%s_installer_linux_archive_%s" % (prefix, platform)
            ide_linux_archive(
                name = "%s_installer_linux_archive_%s" % (prefix, platform),
                dist = ":" + layout_target,
                mac_archives = first_mac_archives,
                root_directory = _linux_root_directory(plan.installer_artifacts),
                tags = ["manual"],
                visibility = visibility,
            )
            for snap_name in snaps:
                snap_target = "%s_installer_snap_%s_%s" % (prefix, snap_name, platform)
                snap_targets[snap_name] = ":" + snap_target
                ide_linux_snap(
                    name = snap_target,
                    platform = platform,
                    snap_name = snap_name,
                    snaps = ":%s_installer_snaps" % prefix,
                    tags = ["manual"],
                    visibility = visibility,
                )
        elif platform.startswith("windows_"):
            win_zip_target = ":%s_installer_win_zip_%s" % (prefix, platform)
            ide_zip_archive(
                name = "%s_installer_win_zip_%s" % (prefix, platform),
                dist = ":" + layout_target,
                mac_archives = first_mac_archives,
                tags = ["manual"],
                visibility = visibility,
            )
            if build_windows_zip_without_runtime:
                win_zip_no_runtime_target = ":%s_installer_win_zip_without_runtime_%s" % (prefix, platform)
                ide_zip_archive(
                    name = "%s_installer_win_zip_without_runtime_%s" % (prefix, platform),
                    dist = ":" + layout_target,
                    mac_archives = first_mac_archives,
                    without_runtime = installer_sets[platform].installer_product_info_without_runtime,
                    tags = ["manual"],
                    visibility = visibility,
                )
            if windows_installer != None:
                win_exe_target = ":%s_installer_win_exe_%s" % (prefix, platform)
                ide_windows_installer(
                    name = "%s_installer_win_exe_%s" % (prefix, platform),
                    application_info = application_info.source,
                    arch = platform.removeprefix("windows_"),
                    custom_nsi_files = windows_installer.get("custom_nsi_files", []),
                    dist = ":" + layout_target,
                    images = windows_installer["images"],
                    launch_model = ":" + launch_model_target,
                    mac_archives = first_mac_archives,
                    nsis = Label("@nsisbi_extracted//:files") if windows_installer.get("use_big_nsis", False) else Label("@nsis_extracted//:files"),
                    publish_uninstaller = windows_installer.get("publish_uninstaller", True),
                    system_selector = windows_installer.get("system_selector", ""),
                    win_zip = win_zip_target,
                    tags = ["manual"],
                    visibility = visibility,
                )
        elif platform.startswith("darwin_"):
            mac_zip_root_kwargs = {
                "launch_model": ":" + launch_model_target,
                "mac_application_info": getattr(application_info, "host", None) or application_info.source,
            }
            mac_zip_target = ":%s_installer_mac_zip_%s" % (prefix, platform)
            ide_zip_archive(
                name = "%s_installer_mac_zip_%s" % (prefix, platform),
                dist = ":" + layout_target,
                tags = ["manual"],
                visibility = visibility,
                **mac_zip_root_kwargs
            )
            mac_sit_target = ":%s_installer_mac_sit_%s" % (prefix, platform)
            ide_mac_sit(
                name = "%s_installer_mac_sit_%s" % (prefix, platform),
                mac_zip = mac_zip_target,
                tags = ["manual"],
                visibility = visibility,
            )
            if build_mac_zip_without_runtime:
                mac_zip_no_runtime_target = ":%s_installer_mac_zip_without_runtime_%s" % (prefix, platform)
                ide_zip_archive(
                    name = "%s_installer_mac_zip_without_runtime_%s" % (prefix, platform),
                    dist = ":" + layout_target,
                    without_runtime = installer_sets[platform].installer_product_info_without_runtime,
                    tags = ["manual"],
                    visibility = visibility,
                    **mac_zip_root_kwargs
                )
                mac_sit_no_runtime_target = ":%s_installer_mac_sit_without_runtime_%s" % (prefix, platform)
                ide_mac_sit(
                    name = "%s_installer_mac_sit_without_runtime_%s" % (prefix, platform),
                    mac_zip = mac_zip_no_runtime_target,
                    tags = ["manual"],
                    visibility = visibility,
                )

        archive_signatures_target = None
        if platform.startswith("darwin_"):
            archive_signatures_target = "%s_installer_archive_signatures_%s" % (prefix, platform)
            ide_installer_archive_signatures(
                name = archive_signatures_target,
                dist = ":" + layout_target,
                tags = ["manual"],
                visibility = visibility,
            )

        ide_installer_platform(
            name = "%s_installer_platform_%s" % (prefix, platform),
            application_info = application_info.source,
            archive_signatures = archive_signatures_target,
            base_name = installer_base_name(plan.installer_artifacts),
            content = ":%s_runtime_module_repository_files.runtime-module-repository-layout.json" % platform_set,
            dist = ":" + layout_target,
            download_url = getattr(plan.installer_artifacts, "download_url", None),
            host_application_info = getattr(application_info, "host", None),
            library_metadata = ":%s_library_metadata" % platform_set,
            linux_archive = linux_archive_target,
            mac_sit = selected_by_step("installer_mac_zip", mac_sit_target) if mac_sit_target else None,
            mac_sit_without_runtime = selected_by_step("installer_mac_zip", mac_sit_no_runtime_target) if mac_sit_no_runtime_target else None,
            mac_zip = selected_by_step("installer_mac_zip", mac_zip_target) if mac_zip_target else None,
            mac_zip_without_runtime = selected_by_step("installer_mac_zip", mac_zip_no_runtime_target) if mac_zip_no_runtime_target else None,
            platform = platform,
            product_code = plan.launch.model["productCode"],
            product_info = installer_sets[platform].installer_product_info,
            product_info_without_runtime = installer_sets[platform].installer_product_info_without_runtime,
            runtime_checksums = jbr_runtime_archive_checksums_label(platform),
            snaps = selected_by_step("installer_linux_snaps", snap_targets, empty = {}) if snap_targets else {},
            windows_installer = selected_by_step("installer_windows_exe", win_exe_target) if win_exe_target else None,
            windows_zip = win_zip_target,
            windows_zip_suffix = getattr(plan.installer_artifacts, "windows_zip_suffix", None),
            windows_zip_without_runtime = win_zip_no_runtime_target,
            windows_zip_without_runtime_suffix = getattr(plan.installer_artifacts, "windows_zip_without_runtime_suffix", None),
            tags = ["manual"],
            visibility = visibility,
        )

    cross_platform_zip_target = None
    if build_cross_platform_zip:
        cross_platform_zip_target = ":%s_installer_cross_platform_zip" % prefix
        ide_cross_platform_zip(
            name = "%s_installer_cross_platform_zip" % prefix,
            dependencies = tables.dependencies,
            launch_model = ":" + launch_model_target,
            platforms = {platform: ":%s_installer_platform_%s" % (prefix, platform) for platform in platform_sets},
            tags = ["manual"],
            visibility = visibility,
        )

    # The artifact directories. The third-party table is the same in each platform set, so a directory takes it from
    # the set of the host.
    artifact_files = host_select(lambda platform: _artifact_files(prefix, plan, ":%s_product_files" % platform_sets[platform]))
    published_files = dict(extra_artifact_files)
    if getattr(plan.installer_artifacts, "doc_authoring_assets", False):
        published_files.update(ide_doc_authoring_assets(
            prefix = prefix,
            dist_name = dist_name,
            launcher = plan.launch.model["baseFileName"],
            product_code = plan.launch.model["productCode"],
        ))
    if sources_archive_attrs != None:
        sources_archive(
            name = prefix + "_installer_sources_archive",
            platforms = selected_by_platform(
                {platform: {platform: ":%s_installer_platform_%s" % (prefix, platform)} for platform in platform_sets},
                empty = {},
            ),
            tags = ["manual"],
            visibility = visibility,
            **sources_archive_attrs
        )
        step_artifact_files = step_artifact_files | {
            "installer_sources_archive": {":%s_installer_sources_archive" % prefix: plan.installer_artifacts.base_name + "-sources.zip"},
        }
    artifact_trees = extra_artifact_trees
    if maven_artifacts_attrs != None:
        maven_artifacts(
            name = prefix + "_installer_maven_artifacts",
            tags = ["manual"],
            visibility = visibility,
            **maven_artifacts_attrs
        )
        maven_artifacts_check(
            name = prefix + "_installer_maven_artifacts_check",
            artifacts = ":%s_installer_maven_artifacts" % prefix,
            tags = ["manual"],
            visibility = visibility,
        )
        artifact_trees = artifact_trees + selected_by_step(
            "installer_maven_artifacts",
            [":%s_installer_maven_artifacts" % prefix],
            empty = [],
        )
    selected_files = host_select(
        lambda platform: _artifact_files(prefix, plan, ":%s_product_files" % platform_sets[platform]) | published_files,
    )
    for condition, files in step_artifact_files.items():
        selected_files = selected_files | selected_by_step(condition, files, empty = {})
    ide_installer_artifact_directory(
        name = prefix + "_installer_artifacts",
        files = selected_files,
        trees = artifact_trees,
        tags = ["manual"],
        visibility = visibility,
    )
    ide_installer_artifact_directory(
        name = prefix + "_installer_local_artifacts",
        files = artifact_files,
        tags = ["manual"],
        visibility = visibility,
    )

    published_plugin_problems_target = None
    if published_plugins:
        published_plugin_problems_target = prefix + "_installer_published_plugin_problems"
        published_plugin_problems(
            name = published_plugin_problems_target,
            published_plugins = published_plugins,
            tags = ["manual"],
            visibility = visibility,
        )

    # The inputs of an installer target of the selected platforms with the published plugins, and of a local installer target
    # of the host platform without them.
    ide_installer_inputs(
        name = prefix + "_installer_inputs",
        artifacts = ":%s_installer_artifacts" % prefix,
        cross_platform_zip = selected_by_step("installer_cross_platform_zip", cross_platform_zip_target) if cross_platform_zip_target else None,
        platforms = selected_by_platform(
            {platform: {platform: ":%s_installer_platform_%s" % (prefix, platform)} for platform in platform_sets},
            empty = {},
        ),
        published_plugin_problems = selected_by_step(
            "installer_published_plugin_problems",
            ":" + published_plugin_problems_target,
        ) if published_plugin_problems_target else None,
        published_plugins = selected_by_step("installer_published_plugins", published_plugins) if published_plugins else None,
        tags = ["manual"],
        visibility = visibility,
    )
    ide_installer_inputs(
        name = prefix + "_installer_local_inputs",
        artifacts = ":%s_installer_local_artifacts" % prefix,
        platforms = host_select(lambda platform: {platform: ":%s_installer_platform_%s" % (prefix, platform)}),
        tags = ["manual"],
        visibility = visibility,
    )
    ide_installer_check_inputs(
        name = prefix + "_installer_check_inputs",
        archive_platform = ":%s_installer_platform_linux_x64" % prefix,
        archive_signatures = [
            ":%s_installer_archive_signatures_%s" % (prefix, platform)
            for platform in platform_sets
            if platform.startswith("darwin_")
        ],
        artifacts = ":%s_installer_local_artifacts" % prefix,
        layouts = {platform: ":%s_installer_layout_%s" % (dist_name, platform) for platform in platform_sets},
        product = product,
        published_plugins = published_plugins,
        tags = ["manual"],
        visibility = visibility,
    )

def ide_installer_declarations(tables):
    """Binds `ide_installer_targets` to the generated tables of one half. Call it once at load time of a `.bzl` file.

    `tables` is a struct with these fields:

    - `plans`: the generated plan of each product.
    - `application_info(product)`: `struct(source, host)` with the labels of the application info, where `host` is optional.
    - `product_package(product)`: the package that declares the targets of `product`.
    - `platform_set`, `platform_components`, `components_dist`: the values of `intellij_dist_declarations`.
    - `dependencies`: the property files that `dependencies.txt` of the cross-platform zip joins, in order.

    Returns a struct with the macro `ide_installer_targets`.
    """

    def ide_installer_targets(
            product,
            dist_name = None,
            platform_sets = None,
            export_platforms = [],
            searchable_options_libraries = [],
            searchable_options_libraries_dir = None,
            build_searchable_options = True,
            searchable_options_condition = None,
            generated_resources = [],
            extra_plugins = {},
            extra_platform_components = {},
            extra_license_entries = [],
            builtin_modules_filter = None,
            extra_artifact_files = {},
            extra_artifact_trees = [],
            scrambled_jars = [],
            published_plugins = None,
            windows_installer = None,
            build_cross_platform_zip = False,
            build_mac_zip_without_runtime = False,
            build_windows_zip_without_runtime = False,
            resigned_mac_library_dirs = [],
            sources_archive_attrs = None,
            maven_artifacts_attrs = None,
            step_artifact_files = {},
            visibility = None):
        """Declares the inputs of the installers of one product in the package of the product.

        - The installer platform set of each platform: the name that `platform_sets` gives, with the built-in modules.
        - `<dist_name>_dist_<platform>` with its local launch `_launch`, the distribution of each platform. The launch
          metadata states the modes and the links of the installer export too, as both compose the same components.
        - `<prefix>_searchable_options` and `<prefix>_builtin_modules`, the IDE runs of `traverseUI` and
          `listBundledPlugins` on the distribution of the host, as production runs them on the build agent.
        - `<prefix>_installer_jars_<platform>` and `<prefix>_installer_layout_<platform>`, the layout-only installer
          distribution: the distribution with the searchable options in its jars, the version and the range in the main jar
          of each bundled plugin, and the built-in modules in its
          `product-info.json`, emitted as a zero-copy `resolved-layout.json` manifest. `scrambled_jars` replace their component
          jars.
        - `<prefix>_installer_platform_<platform>`, the unified `ide_installer_platform` target collecting the platform's
          resolved layout, runtime module repository layout, precomputed `jar-checksums.json`, `product-info.json` (with
          and without runtime), runtime checksums, and platform archives (`.tar.gz`, `.mac.zip`, `.sit`, `.win.zip`, Windows
          NSIS `.exe` / `Uninstall.exe`).
        - `<prefix>_installer_snap_<name>_<platform>`, a snap package of a Linux platform for each `snaps` in
          `installer_artifacts` of the plan, see `ide_linux_snap`. Only `--//build:installer_snaps` adds it to the installers.
          One action of `<prefix>_installer_snaps` writes the snaps of every selected platform.
        - `<prefix>_installer_mac_sit_<platform>`, the signed and notarized archive of a macOS platform, see `ide_mac_sit`.
        - `<prefix>_installer_archive_signatures_<platform>`, the check of the archives of a macOS platform for unsigned files.
        - `<prefix>_installer_artifacts` and `<prefix>_installer_local_artifacts`, the artifact directory of the target
          with and without the published plugins. With `doc_authoring_assets` in `installer_artifacts` of the plan, the
          directory with the published plugins holds the doc authoring assets of `ide_doc_authoring_assets`.
        - `<prefix>_installer_inputs`, the `ide_installer_inputs` of an installer target of every platform, with the
          published plugins. The flags of `installer_selection.bzl` reduce it to the selected platforms and steps.
          `<prefix>_installer_local_inputs` names the host platform alone, without the published plugins, for a local
          installer target.
        - `<prefix>_installer_check_inputs`, the `ide_installer_check_inputs` of the installer check of the product.

        An installer target takes the inputs target as its data, and the `$(rlocationpath)` of it as the system property
        `intellij.build.bazel.dist.inputs`. The product must have an installer plan, and `<prefix>` is `target_prefix` of
        its `installer_artifacts`. The IDE runs start the native launcher
        of the plan. The application info module of the plan gets the options of
        `com.intellij`. Every target is `manual`.

        Args:
            product: the `build/dev-build.json` key of the product, a product with an installer plan.
            dist_name: the prefix of the names of the distributions.
            platform_sets: the name of the installer platform set of each platform of the installers.
            searchable_options_libraries: the libraries that the run of `traverseUI` loads on Linux, see `dist_app_starter_run`.
            searchable_options_libraries_dir: optional directory of `searchable_options_libraries` outside the home.
            searchable_options_condition: optional label of the `config_setting` that `traverseUI` needs. In a build without it,
                the installers have no searchable options.
            generated_resources: the generated resources of the bundled plugins, see `ide_generated_resources`. Their
                components go into each platform's resolved installer layout.
            extra_license_entries: the files with the license entries of `extra_platform_components`, a list or a `select`. The
                table of the third-party libraries gets them, see `license_entries` of `dist_product_files`.
            extra_artifact_files: more files of the artifact directory with the published plugins, by label, with the
                artifact name of each.
            extra_artifact_trees: directories whose files that artifact directory also holds, a list or a `select`.
            scrambled_jars: the trees of scrambled jars that replace jars of the home, a list or a `select`.
            published_plugins: optional label of the layout of the published plugins.
            windows_installer: optional dict configuring `ide_windows_installer` targets for Windows platforms
                (Bazel labels `images`, optional `custom_nsi_files`, and optional analysis-time flags `publish_uninstaller` / `use_big_nsis`;
                scalar NSIS settings come from `launch.model` of the plan synthesized by `dist_launch_model`).
            build_cross_platform_zip: whether to also build a cross-platform portable `.zip` in Bazel via `ide_cross_platform_zip`.
            build_mac_zip_without_runtime: whether to also build without-runtime `.mac.zip` targets in Bazel.
            build_windows_zip_without_runtime: whether to also build without-runtime `.win.zip` targets in Bazel.
            resigned_mac_library_dirs: the directories of the macOS home whose libraries get the JetBrains signature even when
                another signer signed them, as the notarization of such a library needs.
            sources_archive_attrs: the arguments of `sources_archive` for a product whose build publishes the open sources, `{}` for
                the community sources alone. The artifact directory with the published plugins then holds the archive.
            maven_artifacts_attrs: the arguments of `maven_artifacts` for a product whose build publishes its modules. The artifact
                directory with the published plugins then holds the two repositories. `<prefix>_installer_maven_artifacts_check`
                finds a module that no repository can have.
            step_artifact_files: more files of the artifact directory with the published plugins for a build that does not
                skip their step. The keys are conditions of `selected_by_step`, and a value is as in `extra_artifact_files`.
            visibility: the visibility of the inputs targets and of the targets that they name.
        """
        _ide_installer_targets(
            tables,
            product = product,
            dist_name = dist_name,
            platform_sets = platform_sets,
            export_platforms = export_platforms,
            searchable_options_libraries = searchable_options_libraries,
            searchable_options_libraries_dir = searchable_options_libraries_dir,
            build_searchable_options = build_searchable_options,
            searchable_options_condition = searchable_options_condition,
            generated_resources = generated_resources,
            extra_plugins = extra_plugins,
            extra_platform_components = extra_platform_components,
            extra_license_entries = extra_license_entries,
            builtin_modules_filter = builtin_modules_filter,
            extra_artifact_files = extra_artifact_files,
            extra_artifact_trees = extra_artifact_trees,
            scrambled_jars = scrambled_jars,
            published_plugins = published_plugins,
            windows_installer = windows_installer,
            build_cross_platform_zip = build_cross_platform_zip,
            build_mac_zip_without_runtime = build_mac_zip_without_runtime,
            build_windows_zip_without_runtime = build_windows_zip_without_runtime,
            resigned_mac_library_dirs = resigned_mac_library_dirs,
            sources_archive_attrs = sources_archive_attrs,
            maven_artifacts_attrs = maven_artifacts_attrs,
            step_artifact_files = step_artifact_files,
            visibility = visibility,
        )

    return struct(ide_installer_targets = ide_installer_targets)
