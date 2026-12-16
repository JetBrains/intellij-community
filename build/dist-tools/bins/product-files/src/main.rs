// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `product-files` renders the launch files of one product for one platform: `build.txt`, `bin/idea.properties`, the
//! vmoptions file, `product-info.json` and, for a product with an embedded frontend, the vmoptions file of the frontend.
//! On macOS, a product whose model states a `macBundle` also gets `Info.plist` and the `InfoPlist.strings` files of its app.
//! On Windows, the tool also writes the launchers that the caller names, patched with the version info and the icon of the
//! product. With the Marketplace list of broken plugins, the tool also writes `bin/brokenPlugins.db` for the build. An
//! installer also gets `product-info.json` of the home without the bundled runtime, whose launch has no `javaExecutablePath`.
//!
//! The input is the launch model that the distribution plan generator writes for the product (`ProductLaunchModel`
//! in `community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/productInfo`). The model states the facts
//! of the product code. The tool reads the rest from the application info of the product and from `build.txt`, so an
//! edit of the version, the suffix or the release date changes no generated file. A classic-loader launch also reads the
//! core classpath of the distribution for its boot class path. The files must be the files that the production writers
//! of the build scripts write, byte for byte. `DistProductLaunchModelTest` checks that for every split product and
//! every host platform.

mod broken_plugins;
mod builtin_modules;
mod home_files;
mod licenses;
mod mac;
mod model;
mod render;
mod windows;

use std::collections::{BTreeSet, HashMap};
use std::ffi::OsString;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::Context;
use appinfo::{ApplicationInfo, Replacement};

fn main() -> ExitCode {
    cli::main(run)
}

struct Options {
    model: PathBuf,
    platform: String,
    /// The `idea/<prefix>ApplicationInfo.xml` source of the product, before the marker replacement.
    application_info: PathBuf,
    /// `community/build.txt`. Its text without surrounding whitespace is the build number.
    build_number: PathBuf,
    /// The build date that the distribution pins. An EAP product without a release date takes it.
    build_date_seconds: i64,
    opened_packages: PathBuf,
    idea_properties: PathBuf,
    /// `community/bin/common.vmoptions`: the vmoptions lines of every product.
    common_vm_options: PathBuf,
    build_txt_out: PathBuf,
    idea_properties_out: PathBuf,
    vm_options_out: PathBuf,
    product_info_out: PathBuf,
    /// `product-info.json` of the home without the bundled runtime, for the installer artifacts without a runtime.
    product_info_without_runtime_out: Option<PathBuf>,
    /// The vmoptions file of the embedded frontend. It is required when the model states `frontendVmOptions`, and refused
    /// otherwise.
    frontend_vm_options_out: Option<PathBuf>,
    /// The application info of the host product of a frontend.
    host_application_info: Option<PathBuf>,
    /// The `lib/` jars of the core classpath, one name per line. It is required when the launch of the model states no
    /// `bootClassPathJarNames`, and refused otherwise.
    core_class_path_jar_names: Option<PathBuf>,
    /// `ProductProperties.appInfoXmlReplacements`, in their order.
    replacements: Vec<Replacement>,
    /// The files of the macOS app template, each below a `Contents` directory. See [`mac::template_relative_path`].
    mac_bundle_template: Vec<PathBuf>,
    /// The `Contents` directory that gets the rendered template files. It is required on macOS when the model states
    /// `macBundle`, and refused otherwise.
    mac_bundle_out: Option<PathBuf>,
    /// The icon of each `Contents/Resources/<name>` of a release build, keyed by the name.
    mac_bundle_icons: Vec<(String, PathBuf)>,
    /// The icon of each `Contents/Resources/<name>` of an EAP build, keyed by the name.
    mac_bundle_eap_icons: Vec<(String, PathBuf)>,
    /// The directory that gets the scripts, the readme, the template files and the icons of the home, at their home paths.
    home_files_out: Option<PathBuf>,
    /// The home paths that the rule declares below `home_files_out`. The rendered files and the icons must be these.
    home_files: Vec<String>,
    /// Each template by its key, see [`home_files::render_home_files`].
    templates: Vec<(String, PathBuf)>,
    /// The icon of each home path of a release build.
    home_icons: Vec<(String, PathBuf)>,
    /// The icon of each home path of an EAP build.
    home_eap_icons: Vec<(String, PathBuf)>,
    /// The short hash of the source commit, the first 13 characters of the commit hash, for the `source.git.revision`
    /// custom property of `product-info.json`. `Git.currentCommitShortHash` gives 13 characters too.
    git_revision: Option<String>,
    /// The artifacts URL of the build, without a final `/`, that the plugin repository of the product is below.
    plugin_repository_artifacts_url: Option<String>,
    /// The distribution composes the runtime module repository, as `BuildContext.generateRuntimeModuleRepository` says
    /// for an installer. The launch then names `modules/module-descriptors.dat`.
    runtime_module_repository: bool,
    /// The table of the third-party libraries of an installer product, `license/third-party-libraries.json`.
    third_party_libraries: Option<ThirdPartyLibraries>,
    /// The Windows launchers to write: the kind, the template of the launcher archive and the output file. The icon of the
    /// launchers is the Windows icon of the home, `bin/<base>.ico`, which the home icons name.
    windows_launchers: Vec<(windows::LauncherKind, PathBuf, PathBuf)>,
    /// The Windows launchers of the embedded frontend, which the host home holds beside its own.
    frontend_launchers: Option<FrontendLaunchers>,
    /// The base file name of the embedded frontend, from the plan of the frontend. The Linux home then holds the launcher
    /// script `bin/<name>.sh` of the frontend. It needs `home_files_out`.
    frontend_base_file_name: Option<String>,
    /// The file that the IDE command `listBundledPlugins` writes. `product-info.json` then states its lists, see
    /// [`builtin_modules`].
    builtin_modules: Option<PathBuf>,
    /// The Marketplace list of broken plugins and the `bin/brokenPlugins.db` that the tool writes from it, see
    /// [`broken_plugins`].
    broken_plugins: Option<(PathBuf, PathBuf)>,
}

/// The Windows launchers of the embedded frontend of a product, as `WindowsDistributionBuilder.copyFilesForOsDistribution`
/// writes them with the build context of the frontend.
struct FrontendLaunchers {
    /// The application info source of the frontend. The application info of the product is its host.
    application_info: PathBuf,
    /// `ProductProperties.appInfoXmlReplacements` of the frontend, in their order.
    replacements: Vec<Replacement>,
    /// The product code of the frontend, such as `JBC`.
    product_code: String,
    /// The kind, the template of the launcher archive and the output file of each launcher.
    launchers: Vec<(windows::LauncherKind, PathBuf, PathBuf)>,
    /// The `.ico` file of the launchers of a release build.
    icon: PathBuf,
    /// The `.ico` file of the launchers of an EAP build.
    eap_icon: PathBuf,
}

/// Reads the `<template>`/`<out>` option pairs of the GUI and the console launcher, with the option prefix `prefix`.
fn take_launchers(options: &mut cli::Options, prefix: &str) -> anyhow::Result<Vec<(windows::LauncherKind, PathBuf, PathBuf)>> {
    let mut launchers = Vec::new();
    for (kind, name) in [(windows::LauncherKind::Gui, "gui"), (windows::LauncherKind::Console, "console")] {
        let template_option = format!("--{prefix}{name}-launcher");
        let out_option = format!("--{prefix}{name}-launcher-out");
        match (take_path(options, &template_option)?, take_path(options, &out_option)?) {
            (Some(template), Some(out)) => launchers.push((kind, template, out)),
            (None, None) => {}
            _ => anyhow::bail!("{template_option} and {out_option} go together"),
        }
    }
    Ok(launchers)
}

/// Reads an optional option that must not be empty.
fn take_path(options: &mut cli::Options, name: &str) -> anyhow::Result<Option<PathBuf>> {
    match options.take(name)? {
        Some(value) if value.is_empty() => anyhow::bail!("{name} must not be empty"),
        value => Ok(value.map(PathBuf::from)),
    }
}

/// The table of the third-party libraries and the two files that the tool writes from it.
struct ThirdPartyLibraries {
    /// The keys of the entries of the product, see [`licenses::resolve`].
    table: PathBuf,
    /// The entries of all installer products, each one once, by key.
    catalog: PathBuf,
    /// The `.iml` files and the project library files that declare the libraries that the table names in place of a version.
    declarations: Vec<PathBuf>,
    /// The license entries of the prepared layout asset sources that the tool adds to the table.
    license_entries: Vec<PathBuf>,
    html_out: PathBuf,
    json_out: PathBuf,
}

/// Reads each `<name>=<path>` value of `option`.
fn parse_icons(option: &str, values: Vec<String>) -> anyhow::Result<Vec<(String, PathBuf)>> {
    values
        .into_iter()
        .map(|value| match value.split_once('=') {
            Some((name, path)) if !name.is_empty() && !path.is_empty() => Ok((name.to_owned(), PathBuf::from(path))),
            _ => anyhow::bail!("{option} is not <name>=<path>: {value:?}"),
        })
        .collect()
}

/// Runs the tool and returns the exit code: 2 for a usage error, 1 for a render error. A run that succeeds writes nothing.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let Some(options) = cli::ok_or_report(errors, parse_options(args)) else {
        return 2;
    };
    match cli::ok_or_report(errors, render_to_files(&options)) {
        Some(()) => 0,
        None => 1,
    }
}

/// Reads the options. Every option but `--frontend-vmoptions-out`, `--host-application-info`,
/// `--core-classpath-jar-names`, `--replacement`, `--mac-bundle-template`, `--mac-bundle-out`, `--git-revision`,
/// `--plugin-repository-artifacts-url`, `--runtime-module-repository`, `--builtin-modules`, the two `--broken-plugins`
/// options, the four `--third-party-libraries` options, `--library-declaration` and `--license-entries` is required, and the
/// first missing one fails in this order. A request can state `--replacement`, `--mac-bundle-template`,
/// `--library-declaration` and `--license-entries` more than once. A replacement is `KEY=VALUE`.
fn parse_options(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Options> {
    let mut options = cli::parse(args)?;
    let model = options.require("--model")?.into();
    let platform = options.require("--platform")?;
    let application_info = options.require("--application-info")?.into();
    let build_number = options.require("--build-number")?.into();
    let build_date_seconds = options.require("--build-date-seconds")?;
    let opened_packages = options.require("--opened-packages")?.into();
    let idea_properties = options.require("--idea-properties")?.into();
    let common_vm_options = options.require("--common-vmoptions")?.into();
    let build_txt_out = options.require("--build-txt-out")?.into();
    let idea_properties_out = options.require("--idea-properties-out")?.into();
    let vm_options_out = options.require("--vmoptions-out")?.into();
    let product_info_out = options.require("--product-info-out")?.into();
    let product_info_without_runtime_out = match options.take("--product-info-without-runtime-out")? {
        Some(value) if value.is_empty() => anyhow::bail!("--product-info-without-runtime-out must not be empty"),
        value => value.map(PathBuf::from),
    };
    let frontend_vm_options_out = match options.take("--frontend-vmoptions-out")? {
        Some(value) if value.is_empty() => anyhow::bail!("--frontend-vmoptions-out must not be empty"),
        value => value.map(PathBuf::from),
    };
    let host_application_info = match options.take("--host-application-info")? {
        Some(value) if value.is_empty() => anyhow::bail!("--host-application-info must not be empty"),
        value => value.map(PathBuf::from),
    };
    let core_class_path_jar_names = match options.take("--core-classpath-jar-names")? {
        Some(value) if value.is_empty() => anyhow::bail!("--core-classpath-jar-names must not be empty"),
        value => value.map(PathBuf::from),
    };
    let replacements = Replacement::parse_all(&options.take_all("--replacement")?)?;
    let mac_bundle_template: Vec<PathBuf> = options.take_all("--mac-bundle-template")?.into_iter().map(PathBuf::from).collect();
    let mac_bundle_out = match options.take("--mac-bundle-out")? {
        Some(value) if value.is_empty() => anyhow::bail!("--mac-bundle-out must not be empty"),
        value => value.map(PathBuf::from),
    };
    let mac_bundle_icons = parse_icons("--mac-bundle-icon", options.take_all("--mac-bundle-icon")?)?;
    let mac_bundle_eap_icons = parse_icons("--mac-bundle-eap-icon", options.take_all("--mac-bundle-eap-icon")?)?;
    let home_files_out = match options.take("--home-files-out")? {
        Some(value) if value.is_empty() => anyhow::bail!("--home-files-out must not be empty"),
        value => value.map(PathBuf::from),
    };
    let home_files = options.take_all("--home-file")?;
    let templates = parse_icons("--template", options.take_all("--template")?)?;
    let home_icons = parse_icons("--home-icon", options.take_all("--home-icon")?)?;
    let home_eap_icons = parse_icons("--home-eap-icon", options.take_all("--home-eap-icon")?)?;
    let git_revision = match options.take("--git-revision")? {
        Some(value) => Some(short_git_revision(&value)?),
        None => None,
    };
    let plugin_repository_artifacts_url = options.take("--plugin-repository-artifacts-url")?;
    let runtime_module_repository = options.flag("--runtime-module-repository")?;
    let declarations: Vec<PathBuf> = options.take_all("--library-declaration")?.into_iter().map(PathBuf::from).collect();
    let license_entries: Vec<PathBuf> = options.take_all("--license-entries")?.into_iter().map(PathBuf::from).collect();
    let third_party_libraries = match (
        options.take("--third-party-libraries")?,
        options.take("--third-party-libraries-catalog")?,
        options.take("--third-party-libraries-html-out")?,
        options.take("--third-party-libraries-json-out")?,
    ) {
        (Some(table), Some(catalog), Some(html_out), Some(json_out))
            if !table.is_empty() && !catalog.is_empty() && !html_out.is_empty() && !json_out.is_empty() =>
        {
            Some(ThirdPartyLibraries {
                table: table.into(),
                catalog: catalog.into(),
                declarations,
                license_entries,
                html_out: html_out.into(),
                json_out: json_out.into(),
            })
        }
        (None, None, None, None) if declarations.is_empty() && license_entries.is_empty() => None,
        (None, None, None, None) => anyhow::bail!("--library-declaration and --license-entries need --third-party-libraries"),
        _ => anyhow::bail!(
            "--third-party-libraries, --third-party-libraries-catalog, --third-party-libraries-html-out and \
             --third-party-libraries-json-out go together and must not be empty"
        ),
    };
    let windows_launchers = take_launchers(&mut options, "windows-")?;
    let frontend_launcher_list = take_launchers(&mut options, "frontend-windows-")?;
    let frontend_application_info = take_path(&mut options, "--frontend-application-info")?;
    let frontend_replacements = Replacement::parse_all(&options.take_all("--frontend-replacement")?)?;
    let frontend_product_code = options.take("--frontend-product-code")?;
    let frontend_icon = take_path(&mut options, "--frontend-windows-icon")?;
    let frontend_eap_icon = take_path(&mut options, "--frontend-windows-eap-icon")?;
    let frontend_base_file_name = options.take("--frontend-base-file-name")?;
    let builtin_modules = take_path(&mut options, "--builtin-modules")?;
    let broken_plugins = match (
        take_path(&mut options, "--broken-plugins")?,
        take_path(&mut options, "--broken-plugins-out")?,
    ) {
        (Some(list), Some(out)) => Some((list, out)),
        (None, None) => None,
        _ => anyhow::bail!("--broken-plugins and --broken-plugins-out go together"),
    };
    options.finish()?;
    let frontend_launchers = match (frontend_application_info, frontend_product_code, frontend_icon, frontend_eap_icon) {
        (Some(application_info), Some(product_code), Some(icon), Some(eap_icon))
            if !frontend_launcher_list.is_empty() && !product_code.is_empty() =>
        {
            Some(FrontendLaunchers {
                application_info,
                replacements: frontend_replacements,
                product_code,
                launchers: frontend_launcher_list,
                icon,
                eap_icon,
            })
        }
        (None, None, None, None) if frontend_launcher_list.is_empty() && frontend_replacements.is_empty() => None,
        _ => anyhow::bail!(
            "a frontend Windows launcher, --frontend-application-info, --frontend-product-code, --frontend-windows-icon and \
             --frontend-windows-eap-icon go together"
        ),
    };
    if home_files_out.is_none() && !(home_files.is_empty() && templates.is_empty() && home_icons.is_empty() && home_eap_icons.is_empty()) {
        anyhow::bail!("--home-file, --template, --home-icon and --home-eap-icon need --home-files-out");
    }
    match &frontend_base_file_name {
        Some(name) if name.is_empty() => anyhow::bail!("--frontend-base-file-name must not be empty"),
        Some(_) if home_files_out.is_none() => anyhow::bail!("--frontend-base-file-name needs --home-files-out"),
        _ => {}
    }
    if let Some(url) = &plugin_repository_artifacts_url {
        // `customPluginRepositoryOptions` refuses an insecure artifact server.
        if url.is_empty() || url.starts_with("http:") || url.ends_with('/') {
            anyhow::bail!(
                "--plugin-repository-artifacts-url must be a URL that does not start with http: and does not end with /: {url:?}"
            );
        }
    }
    if mac_bundle_out.is_some() == mac_bundle_template.is_empty() {
        anyhow::bail!("--mac-bundle-out and --mac-bundle-template go together");
    }
    if mac_bundle_out.is_none() && !(mac_bundle_icons.is_empty() && mac_bundle_eap_icons.is_empty()) {
        anyhow::bail!("--mac-bundle-icon and --mac-bundle-eap-icon need --mac-bundle-out");
    }
    let Ok(build_date_seconds) = build_date_seconds.parse::<i64>() else {
        anyhow::bail!("--build-date-seconds is not a number of seconds: {build_date_seconds:?}");
    };
    Ok(Options {
        model,
        platform,
        application_info,
        build_number,
        build_date_seconds,
        opened_packages,
        idea_properties,
        common_vm_options,
        build_txt_out,
        idea_properties_out,
        vm_options_out,
        product_info_out,
        product_info_without_runtime_out,
        frontend_vm_options_out,
        host_application_info,
        core_class_path_jar_names,
        replacements,
        mac_bundle_template,
        mac_bundle_out,
        mac_bundle_icons,
        mac_bundle_eap_icons,
        home_files_out,
        home_files,
        templates,
        home_icons,
        home_eap_icons,
        git_revision,
        plugin_repository_artifacts_url,
        runtime_module_repository,
        third_party_libraries,
        windows_launchers,
        frontend_launchers,
        frontend_base_file_name,
        builtin_modules,
        broken_plugins,
    })
}

fn read_text(file: &Path) -> anyhow::Result<String> {
    std::fs::read_to_string(file).with_context(|| format!("cannot read {}", file.display()))
}

/// Reads the build number of `build.txt`, without surrounding whitespace. An empty build number fails.
fn read_build_number(file: &Path) -> anyhow::Result<String> {
    let build_number = read_text(file)?.trim().to_owned();
    if build_number.is_empty() {
        anyhow::bail!("the build number is empty: {}", file.display());
    }
    Ok(build_number)
}

/// Reads the core classpath file: one `lib/`-relative jar name per line. An empty line and an empty list fail.
fn read_core_class_path(file: &Path) -> anyhow::Result<Vec<String>> {
    let text = read_text(file)?;
    let names: Vec<String> = text.lines().map(str::to_owned).collect();
    if names.is_empty() {
        anyhow::bail!("the core classpath names no jar: {}", file.display());
    }
    if names.iter().any(String::is_empty) {
        anyhow::bail!("the core classpath has an empty line: {}", file.display());
    }
    Ok(names)
}

/// The first 13 characters of a commit hash, as `git rev-parse --short=13` gives them. A value with fewer than 13
/// characters or with a character that is no lowercase hex digit fails.
fn short_git_revision(value: &str) -> anyhow::Result<String> {
    if value.len() < 13 || !value.bytes().all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)) {
        anyhow::bail!("--git-revision must be a commit hash of at least 13 lowercase hex digits: {value:?}");
    }
    Ok(value[..13].to_owned())
}

fn render_to_files(options: &Options) -> anyhow::Result<()> {
    let model_text = std::fs::read(&options.model).with_context(|| format!("cannot read {}", options.model.display()))?;
    let mut model = model::parse_launch_model(&model_text).with_context(|| options.model.display().to_string())?;
    if options.runtime_module_repository {
        // `productJvmArguments` with `generateRuntimeModuleRepository`. The model states the facts of a distribution
        // without the repository.
        model.launch.jvm_arguments.runtime_module_repository = true;
    }
    let target = render::parse_platform(&options.platform)?;
    let application_info = ApplicationInfo::load(
        &options.application_info,
        &options.replacements,
        options.host_application_info.as_deref(),
        options.build_date_seconds,
    )?;
    let build_number = read_build_number(&options.build_number)?;
    let build_date = appinfo::format_build_date_time(options.build_date_seconds);
    let opened_packages = read_text(&options.opened_packages)?;
    // The base file that the model names by `languageServerBase`. The caller passes it, so an action reads only its
    // own base file.
    let idea_properties = read_text(&options.idea_properties)?;
    let common_vm_options = read_text(&options.common_vm_options)?;
    let core_class_path = match (&options.core_class_path_jar_names, &model.launch.boot_class_path_jar_names) {
        (Some(file), None) => Some(read_core_class_path(file)?),
        (None, Some(_)) => None,
        (None, None) => anyhow::bail!(
            "{} states no bootClassPathJarNames of the launch, so --core-classpath-jar-names is required",
            options.model.display()
        ),
        (Some(_), Some(_)) => anyhow::bail!(
            "--core-classpath-jar-names is set, but {} states the bootClassPathJarNames of the launch",
            options.model.display()
        ),
    };
    let builtin_modules = match &options.builtin_modules {
        Some(file) => {
            let text = std::fs::read(file).with_context(|| format!("cannot read {}", file.display()))?;
            Some(builtin_modules::parse_builtin_modules(&text).with_context(|| file.display().to_string())?)
        }
        None => None,
    };
    let product = render::Product {
        model: &model,
        application_info: &application_info,
        build_number: &build_number,
        build_date: &build_date,
        core_class_path: core_class_path.as_deref(),
        git_revision: options.git_revision.as_deref(),
        plugin_repository_artifacts_url: options.plugin_repository_artifacts_url.as_deref(),
        builtin_modules: builtin_modules.as_ref(),
    };
    let files = render::render_launch_files(&product, target, &opened_packages, &idea_properties, &common_vm_options)
        .with_context(|| options.model.display().to_string())?;
    let mut outputs = vec![
        (&options.build_txt_out, &files.build_txt),
        (&options.idea_properties_out, &files.idea_properties),
        (&options.vm_options_out, &files.vm_options),
        (&options.product_info_out, &files.product_info),
    ];
    if let Some(path) = &options.product_info_without_runtime_out {
        outputs.push((path, &files.product_info_without_runtime));
    }
    match (&options.frontend_vm_options_out, &files.frontend_vm_options) {
        (Some(path), Some(content)) => outputs.push((path, content)),
        (None, None) => {}
        (None, Some(_)) => anyhow::bail!(
            "{} states frontendVmOptions, so --frontend-vmoptions-out is required",
            options.model.display()
        ),
        (Some(_), None) => anyhow::bail!(
            "--frontend-vmoptions-out is set, but {} states no frontendVmOptions",
            options.model.display()
        ),
    }
    let (mac_bundle, mac_icons) = match (&model.mac_bundle, target.os == render::OS_MAC, &options.mac_bundle_out) {
        (Some(bundle), true, Some(directory)) => {
            let template = read_mac_template(&options.mac_bundle_template)?;
            let files = mac::render_mac_bundle(&product, bundle, target, options.build_date_seconds, &template)
                .with_context(|| options.model.display().to_string())?;
            let icons = mac::select_icons(
                &options.mac_bundle_icons,
                &options.mac_bundle_eap_icons,
                application_info.is_eap,
                &model.base_file_name,
            )?;
            (
                files
                    .into_iter()
                    .map(|(relative_path, content)| (directory.join(relative_path), content))
                    .collect(),
                icons
                    .into_iter()
                    .map(|(name, source)| (directory.join("Resources").join(name), source.to_path_buf()))
                    .collect(),
            )
        }
        (None, _, None) | (Some(_), false, None) => (Vec::new(), Vec::new()),
        (Some(_), true, None) => anyhow::bail!(
            "{} states macBundle, so --mac-bundle-out is required on {}",
            options.model.display(),
            options.platform
        ),
        (None, _, Some(_)) => anyhow::bail!("--mac-bundle-out is set, but {} states no macBundle", options.model.display()),
        (Some(_), false, Some(_)) => anyhow::bail!("--mac-bundle-out is set, but {} is not a macOS platform", options.platform),
    };
    // `createBuildThirdPartyLibraryListJob`: the JSON and the HTML of the table, with the versions of the declarations.
    let licenses = match &options.third_party_libraries {
        Some(libraries) => {
            let declarations = libraries
                .declarations
                .iter()
                .map(|file| Ok((file.clone(), read_text(file)?)))
                .collect::<anyhow::Result<Vec<_>>>()?;
            let license_entries = libraries
                .license_entries
                .iter()
                .map(|file| Ok((file.clone(), read_text(file)?)))
                .collect::<anyhow::Result<Vec<_>>>()?;
            let licenses = licenses::resolve(&read_text(&libraries.catalog)?, &read_text(&libraries.table)?)
                .and_then(|table| licenses::render_table(&table, &declarations, &license_entries))
                .with_context(|| libraries.table.display().to_string())?;
            Some((libraries, licenses))
        }
        None => None,
    };
    if let Some((libraries, licenses)) = &licenses {
        outputs.push((&libraries.json_out, &licenses.json));
        outputs.push((&libraries.html_out, &licenses.html));
    }
    for (path, content) in outputs {
        std::fs::write(path, content).with_context(|| format!("cannot write {}", path.display()))?;
    }
    if let Some((list, out)) = &options.broken_plugins {
        let json = std::fs::read(list).with_context(|| format!("cannot read {}", list.display()))?;
        // `build.txt` holds the full build number, which the IDE compares with the build of the file.
        let data = broken_plugins::render_broken_plugins(&json, &files.build_txt).with_context(|| list.display().to_string())?;
        std::fs::write(out, data).with_context(|| format!("cannot write {}", out.display()))?;
    }
    for (path, content) in &mac_bundle {
        fscopy::write_with_parents(path, content.as_ref())?;
    }
    for (path, source) in &mac_icons {
        let bytes = std::fs::read(source).with_context(|| format!("cannot read {}", source.display()))?;
        std::fs::write(path, bytes).with_context(|| format!("cannot write {}", path.display()))?;
    }
    if let Some(directory) = &options.home_files_out {
        let opened_packages = render::opened_packages(&opened_packages, target.os)?;
        let facts = home_files::HomeFacts {
            product: &product,
            target,
            vm_options: &files.vm_options,
            frontend_vm_options: files.frontend_vm_options.as_deref(),
            frontend_base_file_name: options.frontend_base_file_name.as_deref(),
            opened_packages: &opened_packages,
        };
        write_home_files(options, &facts, directory).with_context(|| options.model.display().to_string())?;
    }
    if !options.windows_launchers.is_empty() || options.frontend_launchers.is_some() {
        if target.os != render::OS_WINDOWS {
            anyhow::bail!(
                "a Windows launcher is requested, but {} is not a Windows platform",
                options.platform
            );
        }
        let launcher_product = windows::LauncherProduct {
            application_info: &application_info,
            product_code: &model.product_code,
            build_number: &build_number,
            build_date_seconds: options.build_date_seconds,
        };
        write_windows_launchers(options, &launcher_product, &model).with_context(|| options.model.display().to_string())?;
        if let Some(frontend) = &options.frontend_launchers {
            write_frontend_launchers(options, frontend, &build_number).with_context(|| frontend.application_info.display().to_string())?;
        }
    }
    Ok(())
}

/// Patches each of `launchers` for `product` with the icon `icon`, and writes it.
fn patch_windows_launchers(
    launchers: &[(windows::LauncherKind, PathBuf, PathBuf)],
    product: &windows::LauncherProduct<'_>,
    icon: Option<(&[u8], u32)>,
) -> anyhow::Result<()> {
    for (kind, template, out) in launchers {
        let file_name = out
            .file_name()
            .and_then(|name| name.to_str())
            .with_context(|| format!("the launcher output {} has no file name", out.display()))?;
        let strings = windows::launcher_strings(product, *kind, file_name)?;
        let template_bytes = std::fs::read(template).with_context(|| format!("cannot read {}", template.display()))?;
        let launcher = windows::patch_launcher(&template_bytes, &strings, icon)
            .with_context(|| format!("cannot patch the launcher {}", template.display()))?;
        fscopy::write_with_parents(out, &launcher)?;
    }
    Ok(())
}

/// Writes the Windows launchers of the embedded frontend.
///
/// The build context of the frontend reads the application info of the frontend with the overrides of the product, its
/// host, as the product files of a frontend product do. The frontend takes its product code and the icon of the variant
/// of its EAP flag, `locateIcoFileForWindowsLauncher` of a frontend product.
fn write_frontend_launchers(options: &Options, frontend: &FrontendLaunchers, build_number: &str) -> anyhow::Result<()> {
    let application_info = ApplicationInfo::load(
        &frontend.application_info,
        &frontend.replacements,
        Some(&options.application_info),
        options.build_date_seconds,
    )?;
    let icon = if application_info.is_eap {
        &frontend.eap_icon
    } else {
        &frontend.icon
    };
    let icon = std::fs::read(icon).with_context(|| format!("cannot read {}", icon.display()))?;
    let product = windows::LauncherProduct {
        application_info: &application_info,
        product_code: &frontend.product_code,
        build_number,
        build_date_seconds: options.build_date_seconds,
    };
    patch_windows_launchers(&frontend.launchers, &product, Some((&icon, windows::ICON_ID)))
}

/// Writes each Windows launcher of `options` for `product`.
///
/// The icon is the Windows icon of the home, `bin/<base>.ico`, in the variant of the EAP flag, as
/// `locateIcoFileForWindowsLauncher` gives one file for both. A language server has no icon of the home, and its launchers
/// keep the icon of the template. Any other product needs the icon.
fn write_windows_launchers(options: &Options, product: &windows::LauncherProduct<'_>, model: &model::LaunchModel) -> anyhow::Result<()> {
    if options.windows_launchers.is_empty() {
        return Ok(());
    }
    let icon_path = format!("bin/{}.ico", model.base_file_name);
    let icons = if product.application_info.is_eap {
        &options.home_eap_icons
    } else {
        &options.home_icons
    };
    let icon = match icons.iter().find(|(path, _)| *path == icon_path) {
        Some((_, source)) => Some(std::fs::read(source).with_context(|| format!("cannot read {}", source.display()))?),
        None if model.language_server => None,
        None => anyhow::bail!("the Windows launchers need the home icon {icon_path}, which the home icons do not name"),
    };
    patch_windows_launchers(
        &options.windows_launchers,
        product,
        icon.as_deref().map(|icon| (icon, windows::ICON_ID)),
    )
}

/// Renders the scripts, the readme and the template files of the home, picks each icon by the EAP flag, checks that they
/// are the declared home files, and writes them below `directory`.
fn write_home_files(options: &Options, facts: &home_files::HomeFacts<'_>, directory: &Path) -> anyhow::Result<()> {
    let templates = options
        .templates
        .iter()
        .map(|(key, path)| Ok((key.clone(), read_text(path)?)))
        .collect::<anyhow::Result<HashMap<_, _>>>()?;
    let rendered = home_files::render_home_files(facts, &templates)?;
    let is_eap = facts.product.application_info.is_eap;
    let icons = if is_eap { &options.home_eap_icons } else { &options.home_icons };
    let svg = format!("bin/{}.svg", facts.product.model.base_file_name);
    // `product-info.json` names the icon by the application info. A product whose icon file is missing gets no icon.
    if icons.iter().any(|(path, _)| *path == svg) && facts.product.application_info.svg_icon.is_none() {
        anyhow::bail!("{svg} is an icon of the home, but the application info names no SVG icon");
    }
    let found: BTreeSet<&str> = rendered
        .keys()
        .map(String::as_str)
        .chain(icons.iter().map(|(path, _)| path.as_str()))
        .collect();
    let declared: BTreeSet<&str> = options.home_files.iter().map(String::as_str).collect();
    if found != declared {
        anyhow::bail!("the home files are {found:?}, but the rule declares {declared:?}");
    }
    for (path, file) in &rendered {
        fscopy::write_with_parents(&directory.join(path), file.text.as_bytes())?;
    }
    for (path, source) in icons {
        let bytes = std::fs::read(source).with_context(|| format!("cannot read {}", source.display()))?;
        fscopy::write_with_parents(&directory.join(path), &bytes)?;
    }
    Ok(())
}

/// Reads each template file with its path below `Contents`.
fn read_mac_template(files: &[PathBuf]) -> anyhow::Result<Vec<mac::TemplateFile>> {
    files
        .iter()
        .map(|file| {
            Ok(mac::TemplateFile {
                relative_path: mac::template_relative_path(&file.display().to_string())?,
                text: read_text(file)?,
            })
        })
        .collect()
}

#[cfg(test)]
mod tests;
