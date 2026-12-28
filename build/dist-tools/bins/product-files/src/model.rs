// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `ProductLaunchModel` of `ProductLaunchModel.kt`. The Kotlin encoder leaves out every field that holds its
//! default value, so a field with a Kotlin default takes that default here. A field without a Kotlin default is
//! required, because the encoder always writes it.
//!
//! The model has no `jbr17`, `xBootClassPathJarNames` or `cdsArchiveFileName`, because no launch model of the
//! distribution sets them. Thus the parser refuses a model that sets one as an unknown field.
//!
//! The model states each product fact once, and it states no fact of the application info and no build number. The
//! tool reads them from the declared sources, so the parser also refuses a model that states `version`, `versionSuffix`
//! or `linuxStartupWmClass`. The EAP flag decides the fatal error block of `idea.properties`, so the parser refuses its
//! old field `suffix` too. The tool appends the version to the data directory base name and reads the vendor from the
//! application info, so the parser refuses the old fields `dataDirectoryName`, `pathsSelector`, `vendorName` and
//! `settingsDir`.

use std::collections::{BTreeMap, HashMap};

use serde::{Deserialize, Serialize};

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct LaunchModel {
    pub product_code: String,
    pub env_var_base_name: String,
    /// The data directory name without the version. The tool appends `<major>.<minor main part>` of the application info.
    pub data_directory_base_name: String,
    pub min_required_java_version: i32,
    #[serde(default)]
    pub custom_properties: Vec<LaunchProperty>,
    #[serde(default)]
    pub flavors: Vec<String>,
    pub base_file_name: String,
    #[serde(default)]
    pub language_server: bool,
    pub launch: LaunchCommand,
    /// The JVM arguments of the frontend that a custom command names by [`JvmArgumentsRef::Frontend`].
    pub frontend_jvm_arguments: Option<JvmArguments>,
    #[serde(default)]
    pub custom_commands: Vec<CustomCommand>,
    pub vm_options: VmOptions,
    /// The vmoptions file of the embedded frontend, with the parts of `vm_options`. The `thinClient` command names it.
    pub frontend_vm_options: Option<VmOptions>,
    pub idea_properties: IdeaProperties,
    /// The facts of `Info.plist` of the macOS app. A product without a macOS app and a language server state none.
    pub mac_bundle: Option<MacBundle>,
    /// `ProductProperties.inspectCommandName`: the command of the inspection script of `bin`.
    #[serde(default = "default_inspect_command_name")]
    pub inspect_command_name: String,
    /// Whether the Windows `bin` has the batch scripts, `WindowsDistributionCustomizer.includeBatchLaunchers`.
    #[serde(default = "default_true")]
    pub windows_batch_launchers: bool,
    /// The template files that the distribution customizers declare, `ProductTemplateFile`.
    #[serde(default)]
    pub template_files: Vec<TemplateFile>,
    /// `ProductModulesLayout.prepareCustomPluginRepositoryForPublishedPlugins`: an installer build names the plugin
    /// repository of the build in the vmoptions file.
    #[serde(default = "default_true")]
    pub custom_plugin_repository: bool,
    /// The product code of the embedded frontend when it prepares the custom plugin repository, see
    /// `custom_plugin_repository`. The vmoptions file of the frontend names the repository of this code.
    pub frontend_plugin_repository_product_code: Option<String>,
    /// Optional Windows NSIS installer facts from `WindowsDistributionCustomizer` (consumed by `linux-archive nsis`).
    #[serde(default)]
    #[expect(dead_code, reason = "deserialized for strict schema compatibility; consumed by linux-archive")]
    pub windows_installer: Option<WindowsInstaller>,
}

/// `ProductWindowsInstaller`: scalar Windows NSIS installer facts from `WindowsDistributionCustomizer`.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
#[expect(dead_code, reason = "deserialized for strict schema compatibility; consumed by linux-archive")]
pub(crate) struct WindowsInstaller {
    #[serde(default)]
    pub file_associations: Vec<String>,
    #[serde(default = "default_true")]
    pub associate_ipr: bool,
    #[serde(default)]
    pub uninstall_feedback_url: Option<String>,
    #[serde(default)]
    pub full_name: Option<String>,
    #[serde(default)]
    pub alternative_full_name: Option<String>,
    #[serde(default)]
    pub install_dir_name: Option<String>,
    #[serde(default = "default_true")]
    pub publish_uninstaller: bool,
    #[serde(default)]
    pub use_big_nsis: bool,
}

fn default_inspect_command_name() -> String {
    "inspect".to_owned()
}

const fn default_true() -> bool {
    true
}

/// One `ProductTemplateFile`: a text file of the home of the OSes of `os` that a template renders.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct TemplateFile {
    /// The `OsFamily.osName` of each OS that the file serves.
    pub os: Vec<String>,
    /// The path of the template relative to the root of its repository. The caller passes the text by this key.
    pub template: String,
    pub path: String,
    pub marker: String,
    /// Each placeholder name and the fact that replaces it.
    pub values: BTreeMap<String, TemplateValue>,
    pub line_separator: String,
    #[serde(default)]
    pub executable: bool,
}

/// `DistTemplateValue`: a fact of the product that a template file states.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub(crate) enum TemplateValue {
    FullProductName,
    BaseFileName,
    LauncherScriptName,
    SystemSelector,
    ProductCode,
    EnvVarBaseName,
    DefaultXmx,
}

/// `ProductMacBundle`: the `MacDistributionCustomizer` facts that `Info.plist` states.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct MacBundle {
    pub bundle_identifier: String,
    #[serde(rename = "minOSXVersion")]
    pub min_osx_version: String,
    #[serde(default)]
    pub url_schemes: Vec<String>,
    #[serde(default)]
    pub associate_ipr: bool,
    #[serde(default)]
    pub file_associations: Vec<MacFileAssociation>,
    /// The XML text after the other document types, as the customizer states it.
    #[serde(default)]
    pub additional_doc_types: String,
    /// Optional macOS `.app` root directory name overriding `ApplicationInfo.xml` (consumed by `linux-archive zip`).
    #[serde(default)]
    #[expect(dead_code, reason = "deserialized for strict schema compatibility; consumed by linux-archive")]
    pub root_directory_name: Option<String>,
    /// The root directory name of an EAP build (consumed by `linux-archive zip`).
    #[serde(default)]
    #[expect(dead_code, reason = "deserialized for strict schema compatibility; consumed by linux-archive")]
    pub eap_root_directory_name: Option<String>,
}

/// One file association of the macOS app. An association without an icon file shows the icon of the app.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct MacFileAssociation {
    pub extension: String,
    pub icon_file_name: Option<String>,
}

/// A custom property. `product-info.json` writes it with the same fields.
#[derive(Debug, Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct LaunchProperty {
    pub key: String,
    pub value: String,
}

/// The parts of the vmoptions file of a release build: `memory`, the common lines, `product`, then the lines of the OS.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct VmOptions {
    pub memory: Vec<String>,
    /// The multi-routing file system lines, then the additional lines of the product.
    #[serde(default)]
    pub product: Vec<String>,
    /// The lines of each OS, keyed by `OsFamily.osName`. An OS without an entry adds no line.
    #[serde(default)]
    pub os: HashMap<String, Vec<String>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct LaunchCommand {
    pub main_class: String,
    /// The boot class path of a modular-loader launch. `None` is a classic-loader launch. The tool derives its list from
    /// the core classpath of the distribution.
    pub boot_class_path_jar_names: Option<Vec<String>>,
    pub jvm_arguments: JvmArguments,
    pub stdio_redirect_arg: Option<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct CustomCommand {
    pub commands: Vec<String>,
    /// The vmoptions file of the command, keyed by `OsFamily.osName`. A command with no entry names none.
    #[serde(default)]
    pub vm_options_file_path: HashMap<String, String>,
    /// The own boot class path of the command, such as the one of a frontend command.
    #[serde(default)]
    pub boot_class_path_jar_names: Vec<String>,
    /// The jars after the boot class path of the launch. A command states this list or `boot_class_path_jar_names`.
    #[serde(default)]
    pub additional_boot_class_path_jar_names: Vec<String>,
    /// The block of JVM arguments that the command renders.
    pub jvm_arguments: Option<JvmArgumentsRef>,
    /// Renders `jvm_arguments` the way Qodana starts: without the multi-routing file system.
    #[serde(default)]
    pub qodana: bool,
    #[serde(default)]
    pub mac_jvm_arguments: Vec<String>,
    /// The tool replaces [`BUILD_NUMBER_TOKEN`] and [`BUILD_DATE_TOKEN`] in each argument with the build number and the pinned build date.
    #[serde(default)]
    pub extra_jvm_arguments: Vec<String>,
    pub main_class: Option<String>,
    /// A command that states it also states the data directory name of the product.
    pub env_var_base_name: Option<String>,
}

/// The text in an extra JVM argument of a custom command that the tool replaces with the build number.
pub(crate) const BUILD_NUMBER_TOKEN: &str = "@@build_number@@";

/// The text in an extra JVM argument of a custom command that the tool replaces with the pinned build date in UTC.
pub(crate) const BUILD_DATE_TOKEN: &str = "@@build_date@@";

/// The block of JVM arguments that a custom command renders.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) enum JvmArgumentsRef {
    /// The JVM arguments of the main launch.
    Launch,
    /// The JVM arguments of the frontend.
    Frontend,
}

/// The JVM argument facts of a launch. A missing field takes its Kotlin default, which [`Default`] states.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", default, deny_unknown_fields)]
#[expect(clippy::struct_excessive_bools, reason = "each field is one JVM switch of the product model")]
pub(crate) struct JvmArguments {
    pub multi_routing_file_system: bool,
    pub class_loader: Option<String>,
    /// The JNA native tree relative to the IDE home, when the product bundles the JNA plugin.
    pub jna_native_dir: Option<String>,
    /// The pty4j native tree relative to the IDE home, when the product bundles the pty4j plugin.
    pub pty4j_native_dir: Option<String>,
    /// The Skiko native tree relative to the IDE home, when the product bundles the Skiko plugin.
    pub skiko_native_dir: Option<String>,
    pub runtime_module_repository: bool,
    pub root_module: Option<String>,
    pub product_mode: Option<String>,
    pub platform_prefix: Option<String>,
    pub additional: Vec<String>,
    pub splash: bool,
    pub native_access: bool,
}

impl Default for JvmArguments {
    /// The defaults of `ProductJvmArguments`.
    fn default() -> Self {
        Self {
            multi_routing_file_system: true,
            class_loader: Some("com.intellij.util.lang.PathClassLoader".to_owned()),
            jna_native_dir: None,
            pty4j_native_dir: None,
            skiko_native_dir: None,
            runtime_module_repository: false,
            root_module: None,
            product_mode: None,
            platform_prefix: None,
            additional: Vec::new(),
            splash: false,
            native_access: true,
        }
    }
}

/// The parts of `bin/idea.properties`: the base file, then each addition after a newline, with `@@settings_dir@@`
/// replaced by the data directory base name, then the fatal error block when `fatal_error_notification` is set.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct IdeaProperties {
    /// The base file is `language-server/build/idea.properties`, not `community/bin/idea.properties`. The caller
    /// passes the base file, so this tool does not read the flag.
    #[serde(default)]
    #[expect(dead_code, reason = "the caller picks the base file by this field")]
    pub language_server_base: bool,
    #[serde(default)]
    pub additions: Vec<String>,
    /// Appends the fatal error block, whose text follows the EAP flag of the application info.
    #[serde(default)]
    pub fatal_error_notification: bool,
    /// The custom properties of the macOS customizer as `<key>=<value>`, which macOS appends after its own lines.
    #[serde(default)]
    pub mac_additions: Vec<String>,
}

pub(crate) fn parse_launch_model(text: &[u8]) -> anyhow::Result<LaunchModel> {
    serde_json::from_slice(text).map_err(|error| anyhow::anyhow!("cannot read the launch model: {error}"))
}
