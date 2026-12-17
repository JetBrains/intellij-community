// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `update-ide`: installs a configured IDE distribution into an IDE home, with a local repository of the other
//! plugins.
//!
//! The first Bazel build makes the plugin index, which maps each plugin directory to the label of its context plugin
//! pool. The second build makes the distribution, its local launch and the selected pools. Then the updater writes the
//! repository and stages a copy of the export with the modes of the local layout. Two renames replace the home. With
//! `--stage-only` a copy of the updater does the renames later, when the restarter of the IDE runs it.
//!
//! Without arguments in a terminal, the dialog of [`interactive`] asks for the home and the plugins.

mod ide_paths;
pub(crate) mod interactive;
mod repository;
mod stage;
mod user_plugins;

use std::fs::{self, File, OpenOptions};
use std::io::Write as _;
use std::path::{Component, Path, PathBuf};
use std::sync::Mutex;

use anyhow::{Context as _, Result, bail};
use component::layout::{FINGERPRINT_FILE, LOCAL_LAYOUT_FILE, read_layout};
use serde::{Deserialize, Serialize};

use crate::bazel::{DEFAULT_OUTPUT_GROUP, Workspace, join_slash};
use crate::update::ide_paths::{Env, IdePaths};
use crate::update::interactive::menu::Tone;
use crate::update::repository::{check_old_repository, write_repository};
use crate::update::user_plugins::{StagedPlugins, Target, choose_target, installed_plugin_dirs};
use homearchive::home::{self, ExportLinks, HomePlan, Metadata};
use pluginrepo::plugin_repository::{self, EXECUTABLES_SUFFIX, MANIFEST_SUFFIX, PoolFiles, STAMPS_SUFFIX, uri_path};
pub(crate) use pluginrepo::plugin_repository::{IndexRow, read_plugin_index};

pub(crate) const USAGE: &str = "usage: dist update-ide --home=<dir> [--products=<file>] [--product=<key>] [--plugin=<plugin directory>]...
                           [--all-plugins] [--repository=<dir>] [--stage-only --result=<file>] [--log=<file>]
       dist update-ide [--products=<file>] [--last]
       <staged binary> update-ide --apply-staged --home=<dir> [--log=<file>]

Builds a configured IDE distribution with its internal plugins, and installs it into an IDE home. Each path is
absolute, because the wrapper runs the tool in the repository root.

Without arguments in a terminal, a dialog lists the homes of the configured products, asks for the home and the
plugins, and remembers them in out/update-from-sources/update-ide.json. It waits until the IDE of the home stops,
replaces the home, and asks which IDE to start. With --last, the dialog asks no question: it takes the saved home and
plugins, and starts the updated IDE.

  --products=<file>     the JSON file of products; defaults to DIST_UPDATE_PRODUCTS
  --home=<dir>          the IDE home: <X>.app/Contents on macOS, the home directory elsewhere. It can be absent, and
                        its parent directory must be writable
  --product=<key>       a product key from the products file. By default, the product of the existing home, and the
                        first configured product for an absent home. The updater refuses an existing home of another
                        product
  --plugin=<dir>        a plugin directory to put into the local plugin repository, repeatable. A name that the plugin
                        index does not have is skipped and reported
  --all-plugins         every plugin of the plugin index
  --repository=<dir>    the local plugin repository; defaults to the product's configured defaultRepository. It exists
                        only when a plugin is selected, and the vmoptions file of the home then names its plugins.xml
  --stage-only          stage the home and a copy of this binary, and leave the renames to the apply step
  --result=<file>       with --stage-only, the JSON answer: apply, repository, skippedPlugins and fingerprint
  --log=<file>          also append the progress lines and the error to this file
  --apply-staged        rename the home to <base>.update-ide-old and the staged home to the home, then remove
                        <base>.update-ide-old

<base> is the .app on macOS and the home elsewhere.";

/// The environment variable that names the products JSON file when `--products` is absent.
pub(crate) const PRODUCTS_ENV: &str = "DIST_UPDATE_PRODUCTS";
/// The version of the products JSON file.
const PRODUCTS_CONFIG_VERSION: u32 = 1;

/// The output groups of a context plugin pool that the repository reads.
const MANIFEST_GROUP: &str = "context_plugin_manifest";
const EXECUTABLES_GROUP: &str = "context_plugin_executables";
const STAMPS_GROUP: &str = "context_plugin_stamps";
/// The dev marker that a dev launch adds and the packaging must not state.
pub(crate) const DEV_MARKER: &str = "-Didea.use.dev.build.server=true";
/// The property that names the local plugin repository, `RepositoryHelper.CUSTOM_BUILT_IN_PLUGIN_REPOSITORY_PROPERTY`.
pub(crate) const REPOSITORY_PROPERTY: &str = "-Dintellij.plugins.custom.built.in.repository.url=";
/// The version of the result file.
const RESULT_VERSION: u32 = 1;

/// One product entry loaded from the external products JSON file.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Product {
    /// The value of `--product` and the key in `SavedChoice.homes`.
    pub(crate) key: String,
    /// The display name in the dialog and error messages.
    pub(crate) name: String,
    /// The `productCode` values of `product-info.json` of a home of this product.
    pub(crate) product_codes: Vec<String>,
    /// The Bazel label of the distribution target.
    pub(crate) dist_target: String,
    /// The Bazel label of the local launch target.
    pub(crate) launch_target: String,
    /// The Bazel label of the plugin index target.
    pub(crate) plugin_index_target: String,
    /// The default local plugin repository path, relative to the repository root.
    pub(crate) default_repository: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProductsFile {
    version: u32,
    products: Vec<Product>,
}

/// The ordered table of products that `update-ide` can install. The first product is the default for an absent home.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct ProductCatalog {
    products: Vec<Product>,
}

impl ProductCatalog {
    /// Reads and validates a products JSON file from disk.
    pub(crate) fn load(path: &Path) -> Result<Self> {
        let bytes = fs::read(path).with_context(|| format!("cannot read products config {}", path.display()))?;
        Self::parse(&bytes).with_context(|| format!("invalid products config {}", path.display()))
    }

    /// Loads the catalog from `--products` when provided, else from [`PRODUCTS_ENV`].
    pub(crate) fn load_default(flag: Option<&Path>) -> Result<Self> {
        if let Some(path) = flag {
            return Self::load(path);
        }
        let Some(path) = std::env::var_os(PRODUCTS_ENV).filter(|value| !value.is_empty()) else {
            bail!("--products=<file> or {PRODUCTS_ENV} is required");
        };
        Self::load(Path::new(&path))
    }

    /// Parses and validates a products JSON document.
    pub(crate) fn parse(bytes: &[u8]) -> Result<Self> {
        let file: ProductsFile = serde_json::from_slice(bytes)?;
        if file.version != PRODUCTS_CONFIG_VERSION {
            bail!(
                "unsupported products config version {}, expected {PRODUCTS_CONFIG_VERSION}",
                file.version
            );
        }
        if file.products.is_empty() {
            bail!("products config must list at least one product");
        }
        let mut keys = Vec::with_capacity(file.products.len());
        let mut codes = Vec::new();
        for product in &file.products {
            for (field, value) in [
                ("key", &product.key),
                ("name", &product.name),
                ("distTarget", &product.dist_target),
                ("launchTarget", &product.launch_target),
                ("pluginIndexTarget", &product.plugin_index_target),
                ("defaultRepository", &product.default_repository),
            ] {
                if value.trim().is_empty() {
                    bail!("product entry has an empty {field}");
                }
            }
            if product.product_codes.is_empty() || product.product_codes.iter().any(|code| code.trim().is_empty()) {
                bail!("product '{}' must list at least one non-empty productCode", product.key);
            }
            if keys.contains(&product.key) {
                bail!("duplicate product key '{}'", product.key);
            }
            keys.push(product.key.clone());
            for code in &product.product_codes {
                if codes.contains(code) {
                    bail!("duplicate productCode '{code}' in product '{}'", product.key);
                }
                codes.push(code.clone());
            }
        }
        Ok(Self { products: file.products })
    }

    /// All configured products in display order.
    pub(crate) fn all(&self) -> &[Product] {
        &self.products
    }

    /// The default product for an absent home when `--product` is omitted.
    pub(crate) fn default_product(&self) -> &Product {
        &self.products[0]
    }

    /// Finds a product by its `--product` key.
    pub(crate) fn by_key(&self, key: &str) -> Option<&Product> {
        self.products.iter().find(|product| product.key == key)
    }

    /// Finds the product owning a `productCode`, or `None` for another IDE.
    pub(crate) fn of_code(&self, code: &str) -> Option<&Product> {
        self.products
            .iter()
            .find(|product| product.product_codes.iter().any(|known| known == code))
    }

    /// Formats the product keys as `"a"`, `"a or b"`, or `"a, b or c"`.
    pub(crate) fn keys_list(&self) -> String {
        join_or(self.products.iter().map(|product| product.key.as_str()))
    }

    /// Formats the product names as `"A"`, `"A or B"`, or `"A, B or C"`.
    pub(crate) fn names_list(&self) -> String {
        join_or(self.products.iter().map(|product| product.name.as_str()))
    }
}

fn join_or<'a>(items: impl Iterator<Item = &'a str>) -> String {
    let values: Vec<&str> = items.collect();
    match values.as_slice() {
        [] => String::new(),
        [only] => (*only).to_owned(),
        [rest @ .., last] => format!("{} or {last}", rest.join(", ")),
    }
}

/// The two forms of the command.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum UpdateCommand {
    Install(InstallOptions),
    ApplyStaged { home: PathBuf, log: Option<PathBuf> },
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub(crate) struct InstallOptions {
    pub(crate) home: PathBuf,
    /// `None` without `--product`: the product of the existing home, else the first product of the catalog.
    pub(crate) product: Option<String>,
    pub(crate) plugins: Vec<String>,
    pub(crate) all_plugins: bool,
    /// Builds the plugins of the index that the user plugins directory of the existing home holds, and stages them to
    /// replace the installed ones. Only the dialog sets it.
    pub(crate) installed_plugins: bool,
    pub(crate) repository: Option<PathBuf>,
    /// `Some` with `--stage-only`: the result file.
    pub(crate) result: Option<PathBuf>,
    pub(crate) log: Option<PathBuf>,
}

impl UpdateCommand {
    /// Reads the options of `update-ide`, loading the product catalog only when installing. The caller refuses the
    /// options that remain.
    pub(crate) fn parse_with(
        options: &mut cli::Options,
        load_catalog: impl FnOnce() -> Result<ProductCatalog>,
    ) -> Result<(Self, Option<ProductCatalog>)> {
        let apply = options.flag("--apply-staged")?;
        let home = absolute(options, "--home")?.context("--home is required")?;
        let log = absolute(options, "--log")?;
        let product_key = options.take("--product")?;
        let plugins = options.take_all("--plugin")?;
        let all_plugins = options.flag("--all-plugins")?;
        let repository = absolute(options, "--repository")?;
        let stage_only = options.flag("--stage-only")?;
        let result = absolute(options, "--result")?;
        if apply {
            if product_key.is_some() || !plugins.is_empty() || all_plugins || repository.is_some() || stage_only || result.is_some() {
                bail!("--apply-staged takes only --home and --log");
            }
            return Ok((Self::ApplyStaged { home, log }, None));
        }
        if stage_only != result.is_some() {
            bail!("--stage-only and --result go together");
        }
        if let Some(empty) = plugins.iter().find(|plugin| plugin.is_empty() || plugin.contains(['/', '\\'])) {
            bail!("--plugin={empty} is not a plugin directory name");
        }
        let catalog = load_catalog()?;
        let product = product_key
            .map(|value| {
                catalog
                    .by_key(&value)
                    .map(|product| product.key.clone())
                    .with_context(|| format!("--product={value} is not {}", catalog.keys_list()))
            })
            .transpose()?;
        Ok((
            Self::Install(InstallOptions {
                home,
                product,
                plugins,
                all_plugins,
                installed_plugins: false,
                repository,
                result,
                log,
            }),
            Some(catalog),
        ))
    }

    /// Reads the options of `update-ide` against a fixed catalog, for tests.
    #[cfg(test)]
    pub(crate) fn parse(options: &mut cli::Options, catalog: &ProductCatalog) -> Result<Self> {
        Self::parse_with(options, || Ok(catalog.clone())).map(|(command, _)| command)
    }

    const fn log(&self) -> Option<&PathBuf> {
        match self {
            Self::Install(options) => options.log.as_ref(),
            Self::ApplyStaged { log, .. } => log.as_ref(),
        }
    }
}

/// Returns the value of a path option, and refuses an empty or a relative path.
fn absolute(options: &mut cli::Options, name: &str) -> Result<Option<PathBuf>> {
    let Some(value) = options.take(name)? else {
        return Ok(None);
    };
    let path = PathBuf::from(&value);
    if value.is_empty() || !path.is_absolute() {
        bail!("{name}={value} is not an absolute path. The wrapper runs the tool in the repository root");
    }
    if !is_plain(&path) {
        bail!("{name}={value} must not hold . or .. and must end with a name");
    }
    Ok(Some(path))
}

/// Returns whether a path holds no `.` and no `..`, and ends with a name.
pub(crate) fn is_plain(path: &Path) -> bool {
    path.components()
        .all(|component| !matches!(component, Component::ParentDir | Component::CurDir))
        && matches!(path.components().next_back(), Some(Component::Normal(_)))
}

/// The progress lines of a run: on stderr, and with `--log` also at the end of the log file.
///
/// The plain form starts each line on stderr with `update-ide:`. The styled form of the dialog writes it as a message
/// line of the `prompt` crate, with the symbol of its tone. The log always gets the plain form.
pub(crate) struct Progress {
    log: Option<Mutex<File>>,
    styled: bool,
}

impl Progress {
    pub(crate) fn open(log: Option<&Path>) -> Result<Self> {
        let Some(path) = log else {
            return Ok(Self { log: None, styled: false });
        };
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
        }
        let file = OpenOptions::new()
            .create(true)
            .append(true)
            .open(path)
            .with_context(|| format!("cannot open the log {}", path.display()))?;
        Ok(Self {
            log: Some(Mutex::new(file)),
            styled: false,
        })
    }

    /// The progress of the dialog in a terminal, in the styled form.
    pub(crate) const fn styled() -> Self {
        Self { log: None, styled: true }
    }

    /// A progress object that prints nothing to a file, for the tests.
    #[cfg(test)]
    pub(crate) const fn silent() -> Self {
        Self { log: None, styled: false }
    }

    /// A step, such as a build.
    pub(crate) fn line(&self, text: &str) {
        self.print(Tone::Info, text);
    }

    /// A result, such as the replaced home.
    pub(crate) fn done(&self, text: &str) {
        self.print(Tone::Success, text);
    }

    /// A fact that does not stop the run, such as an old home that stays.
    pub(crate) fn warn(&self, text: &str) {
        self.print(Tone::Warning, text);
    }

    fn print(&self, tone: Tone, text: &str) {
        self.write(&format!("update-ide: {text}\n"));
        if self.styled {
            prompt::message(tone, &capitalized(text));
            return;
        }
        eprintln!("update-ide: {text}");
    }

    /// Writes the error to the log only. The caller prints it on stderr.
    fn error(&self, error: &anyhow::Error) {
        self.write(&format!("ERROR: {error:#}\n"));
    }

    fn write(&self, text: &str) {
        if let Some(log) = &self.log
            && let Ok(mut file) = log.lock()
        {
            let _ = file.write_all(text.as_bytes());
        }
    }
}

/// The text with its first letter in upper case, for a line of the styled form.
fn capitalized(text: &str) -> String {
    let mut chars = text.chars();
    chars
        .next()
        .map_or_else(String::new, |first| first.to_uppercase().chain(chars).collect())
}

/// Runs the command.
pub(crate) fn update_ide(catalog: Option<&ProductCatalog>, command: &UpdateCommand) -> Result<()> {
    let progress = Progress::open(command.log().map(PathBuf::as_path))?;
    let result = match command {
        UpdateCommand::Install(options) => {
            let catalog = catalog.context("products catalog is required to install an IDE")?;
            Workspace::open().and_then(|workspace| install(&workspace, catalog, options, &progress))
        }
        UpdateCommand::ApplyStaged { home, .. } => staging_base(home).and_then(|base| stage::apply(&base, &progress)),
    };
    if let Err(error) = &result {
        progress.error(error);
    }
    result
}

/// Returns the staging base of a home: the `.app` on macOS, which holds `Contents`, and the home elsewhere.
pub(crate) fn staging_base(home: &Path) -> Result<PathBuf> {
    if !cfg!(target_os = "macos") {
        return Ok(home.to_path_buf());
    }
    match (home.file_name(), home.parent()) {
        (Some(name), Some(parent)) if name == "Contents" && parent.file_name().is_some() => Ok(parent.to_path_buf()),
        _ => bail!("the IDE home {} on macOS is the Contents directory of an app", home.display()),
    }
}

/// Refuses a directory that does not exist or where the updater cannot create a file.
pub(crate) fn check_writable(directory: &Path, home: &Path) -> Result<()> {
    if !directory.is_dir() {
        bail!(
            "the directory {} of the IDE home {} does not exist",
            directory.display(),
            home.display()
        );
    }
    let probe = directory.join(format!(".update-ide-probe-{}", std::process::id()));
    match OpenOptions::new().write(true).create_new(true).open(&probe) {
        Ok(file) => {
            drop(file);
            let _ = fs::remove_file(&probe);
            Ok(())
        }
        Err(error) => Err(error).with_context(|| {
            format!(
                "the updater replaces the IDE home {} in {}, and that directory is not writable",
                home.display(),
                directory.display()
            )
        }),
    }
}

/// Returns the rows of the selected plugin directories in index order, and the names that the index does not have in
/// argument order. `--all-plugins` selects every row.
pub(crate) fn select_plugins<'a>(rows: &'a [IndexRow], names: &[String], all: bool) -> (Vec<&'a IndexRow>, Vec<String>) {
    let selected = rows.iter().filter(|row| all || names.contains(&row.directory)).collect();
    let mut skipped: Vec<String> = Vec::new();
    for name in names {
        if !rows.iter().any(|row| row.directory == *name) && !skipped.contains(name) {
            skipped.push(name.clone());
        }
    }
    (selected, skipped)
}

/// The facts of `product-info.json` that the updater checks and reads.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ProductInfo {
    pub(crate) build_number: String,
    #[serde(default)]
    pub(crate) launch: Vec<LaunchEntry>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct LaunchEntry {
    /// The launcher of the entry, relative to the directory of `product-info.json`.
    pub(crate) launcher_path: Option<String>,
    pub(crate) vm_options_file_path: Option<String>,
    #[serde(default)]
    pub(crate) additional_jvm_arguments: Vec<String>,
    #[serde(default)]
    pub(crate) custom_commands: Vec<CustomCommand>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CustomCommand {
    #[serde(default)]
    pub(crate) additional_jvm_arguments: Vec<String>,
}

/// Refuses a build number without `.SNAPSHOT` and a dev marker in any `additionalJvmArguments`.
pub(crate) fn check_product_info(info: &ProductInfo) -> Result<()> {
    if !info.build_number.ends_with(".SNAPSHOT") {
        bail!(
            "the build number {} of product-info.json does not end with .SNAPSHOT",
            info.build_number
        );
    }
    let arguments = info.launch.iter().flat_map(|launch| {
        launch
            .additional_jvm_arguments
            .iter()
            .chain(launch.custom_commands.iter().flat_map(|command| &command.additional_jvm_arguments))
    });
    if arguments.into_iter().any(|argument| argument == DEV_MARKER) {
        bail!("product-info.json states the dev marker {DEV_MARKER}, and the packaging must not");
    }
    Ok(())
}

/// Returns the main vmoptions files of each launch entry, relative to the home, in slash form and without duplicates.
/// `product_info` is the path of `product-info.json` relative to the home, and each `vmOptionsFilePath` is relative to
/// its directory. The vmoptions file of a custom command, such as the frontend, is not a main file.
pub(crate) fn main_vm_options_files(info: &ProductInfo, product_info: &str) -> Result<Vec<String>> {
    let directory = product_info.rsplit_once('/').map_or("", |(directory, _)| directory);
    let mut files = Vec::new();
    for launch in &info.launch {
        let Some(path) = &launch.vm_options_file_path else { continue };
        let resolved = distpath::join(directory, path);
        if resolved == ".." || resolved.starts_with("../") || resolved.starts_with('/') {
            bail!("the vmOptionsFilePath {path} of product-info.json is not inside the home");
        }
        if !files.contains(&resolved) {
            files.push(resolved);
        }
    }
    if files.is_empty() {
        bail!("product-info.json names no vmOptionsFilePath");
    }
    Ok(files)
}

/// Returns the vmoptions text with the property that names the repository as its last line. A line of the property
/// that the text already has goes away. The text keeps its line separator.
pub(crate) fn with_repository_property(text: &str, uri: &str) -> String {
    let separator = if text.contains("\r\n") { "\r\n" } else { "\n" };
    let mut out = String::with_capacity(text.len() + uri.len() + REPOSITORY_PROPERTY.len() + 2);
    for line in text.lines().filter(|line| !line.starts_with(REPOSITORY_PROPERTY)) {
        out.push_str(line);
        out.push_str(separator);
    }
    out.push_str(REPOSITORY_PROPERTY);
    out.push_str(uri);
    out.push_str(separator);
    out
}

/// Returns the file URI of an absolute path, as Java `File.toURI().toURL()` writes it. Examples are `file:/Users/x` on
/// Unix, `file:/C:/x` on Windows and `file:////server/share/x` for a UNC path. [`uri_path`] encodes the path.
pub(crate) fn file_uri(path: &str, windows: bool) -> String {
    let mut slashed = if windows { path.replace('\\', "/") } else { path.to_owned() };
    if !slashed.starts_with('/') {
        slashed.insert(0, '/');
    }
    if slashed.starts_with("//") {
        slashed.insert_str(0, "//");
    }
    format!("file:{}", uri_path(&slashed))
}

/// The JSON answer of `--result`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct UpdateResult {
    pub(crate) version: u32,
    /// The command line of the apply step: the staged binary and its arguments.
    pub(crate) apply: Vec<String>,
    /// The absolute path of `plugins.xml`, or `None` without a repository.
    pub(crate) repository: Option<String>,
    pub(crate) skipped_plugins: Vec<String>,
    pub(crate) fingerprint: String,
}

/// Refuses a repository whose `plugins.xml` has a file URI with a comma. The IDE splits the property at each comma.
pub(crate) fn check_repository_uri(repository: &Path) -> Result<()> {
    let plugins_xml = repository.join(plugin_repository::PLUGINS_XML);
    if file_uri(&plugins_xml.display().to_string(), cfg!(windows)).contains(',') {
        bail!(
            "the IDE splits {REPOSITORY_PROPERTY} at each comma, and the repository path {} has one",
            plugins_xml.display()
        );
    }
    Ok(())
}

/// Returns the text of the result file: the JSON with a two-space indent and a line break at the end.
pub(crate) fn result_json(result: &UpdateResult) -> Result<Vec<u8>> {
    let mut json = serde_json::to_vec_pretty(result)?;
    json.push(b'\n');
    Ok(json)
}

/// Returns the command line of the apply step.
pub(crate) fn apply_command(binary: &Path, home: &Path, log: Option<&Path>) -> Vec<String> {
    let mut command = vec![
        binary.display().to_string(),
        "update-ide".to_owned(),
        "--apply-staged".to_owned(),
        format!("--home={}", home.display()),
    ];
    if let Some(log) = log {
        command.push(format!("--log={}", log.display()));
    }
    command
}

/// The home prefix of the export: `Contents` when the local launch holds `Contents/local-layout.json`, else empty.
fn export_home_prefix(metadata: &Path) -> Result<&'static str> {
    for prefix in ["Contents", ""] {
        if join_slash(metadata, prefix).join(LOCAL_LAYOUT_FILE).is_file() {
            return Ok(prefix);
        }
    }
    bail!("the local launch {} has no {LOCAL_LAYOUT_FILE}", metadata.display())
}

/// Returns the one output of a target whose path ends with `suffix`.
fn output_with_suffix(workspace: &Workspace, files: &[String], target: &str, suffix: &str) -> Result<PathBuf> {
    let found: Vec<&String> = files.iter().filter(|file| file.ends_with(suffix)).collect();
    let [file] = found[..] else {
        bail!(
            "{target} has {} outputs that end with {suffix}, not 1: {}",
            found.len(),
            files.join(", ")
        );
    };
    Ok(workspace.exec_path(file))
}

/// Runs the checks of a home that come before the first build, and returns its staging base. The flag form and the
/// dialog run them both.
pub(crate) fn check_home(home: &Path) -> Result<PathBuf> {
    let base = staging_base(home)?;
    let parent = base
        .parent()
        .with_context(|| format!("the IDE home {} has no parent directory", home.display()))?;
    check_writable(parent, home)?;
    stage::check_existing_home(&base)?;
    stage::check_orphan_old_home(&base)?;
    Ok(base)
}

/// The facts of `product-info.json` of an existing home that the dialog shows and that decide its product.
/// [`ProductInfo`] holds the facts that the updater checks in the export.
#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct HomeSummary {
    #[serde(default)]
    pub(crate) name: String,
    #[serde(default)]
    pub(crate) version: String,
    #[serde(default)]
    pub(crate) product_code: String,
    #[serde(default)]
    pub(crate) build_number: String,
}

/// Reads the summary of an existing IDE home, or `None` when the base has no readable `product-info.json`.
pub(crate) fn read_summary(base: &Path) -> Option<HomeSummary> {
    let file = join_slash(base, stage::PRODUCT_INFO_IN_BASE);
    serde_json::from_slice(&fs::read(file).ok()?).ok()
}

/// Returns the product to install into the home at `base`. An existing home decides it: a home of another IDE is refused,
/// and so is a home of another product when `requested` names one. An absent home, or one without a readable
/// `product-info.json`, takes `requested`, else the first product of `catalog`. [`check_home`] refuses a home without
/// that file.
pub(crate) fn resolve_product<'a>(catalog: &'a ProductCatalog, base: &Path, requested: Option<&str>) -> Result<&'a Product> {
    let requested = requested
        .map(|key| {
            catalog
                .by_key(key)
                .with_context(|| format!("--product={key} is not {}", catalog.keys_list()))
        })
        .transpose()?;
    let Some(found) = read_summary(base) else {
        return Ok(requested.unwrap_or_else(|| catalog.default_product()));
    };
    let name = if found.name.is_empty() {
        found.product_code.as_str()
    } else {
        found.name.as_str()
    };
    let Some(product) = catalog.of_code(&found.product_code) else {
        bail!(
            "{} holds {name} (product code {}), and update-ide installs only {}",
            base.display(),
            found.product_code,
            catalog.names_list()
        );
    };
    if let Some(requested) = requested
        && requested.key != product.key
    {
        bail!(
            "{} holds {}, not {}. Choose another home for {}",
            base.display(),
            product.name,
            requested.name,
            requested.name
        );
    }
    Ok(product)
}

/// A staged home at `<base>.update-ide-new`, which the apply step puts in place of the home.
#[derive(Debug)]
pub(crate) struct Staged {
    pub(crate) base: PathBuf,
    /// The absolute path of `plugins.xml`, or `None` without a repository.
    pub(crate) repository: Option<PathBuf>,
    pub(crate) skipped: Vec<String>,
    pub(crate) fingerprint: String,
    /// The new builds of the installed plugins, which the dialog puts in place after the apply step.
    pub(crate) plugins: Option<StagedPlugins>,
}

/// Installs the export: stages it, and then applies it, or with `--stage-only` writes the result file.
fn install(workspace: &Workspace, catalog: &ProductCatalog, options: &InstallOptions, progress: &Progress) -> Result<()> {
    let staged = stage_install(workspace, catalog, options, progress)?;
    match &options.result {
        Some(result_file) => {
            let binary = stage::copy_binary(&staged.base)?;
            let result = UpdateResult {
                version: RESULT_VERSION,
                apply: apply_command(&binary, &options.home, options.log.as_deref()),
                repository: staged.repository.as_ref().map(|path| path.display().to_string()),
                skipped_plugins: staged.skipped,
                fingerprint: staged.fingerprint,
            };
            fs::write(result_file, result_json(&result)?).with_context(|| format!("cannot write {}", result_file.display()))?;
            progress.line(&format!(
                "staged {}; the apply step is in {}",
                options.home.display(),
                result_file.display()
            ));
            Ok(())
        }
        None => stage::apply(&staged.base, progress),
    }
}

/// Checks the home, builds the export and the selected pools, writes the repository, and stages the home at
/// `<base>.update-ide-new`. On macOS, [`stage::sign`] signs the staged `.app` before its rename.
pub(crate) fn stage_install(
    workspace: &Workspace,
    catalog: &ProductCatalog,
    options: &InstallOptions,
    progress: &Progress,
) -> Result<Staged> {
    let base = check_home(&options.home)?;
    let product = resolve_product(catalog, &base, options.product.as_deref())?;
    let dist_target = product.dist_target.as_str();
    let launch_target = product.launch_target.as_str();
    let plugin_index_target = product.plugin_index_target.as_str();
    let repository_directory = options
        .repository
        .clone()
        .unwrap_or_else(|| join_slash(&workspace.root, &product.default_repository));
    // The plugins that the command names fail the update on a problem. The installed plugins only give a warning,
    // because the dialog selects them for every user by default.
    let named_plugins = !options.plugins.is_empty() || options.all_plugins;
    let env = if options.installed_plugins { Env::system() } else { None };
    if options.installed_plugins && env.is_none() {
        progress.warn("the home directory of the user is unknown, so the installed plugins stay as they are");
    }
    let previous = match &env {
        Some(env) if fs::symlink_metadata(&base).is_ok() => resolve_or_warn(&options.home, &options.home, env, progress),
        _ => None,
    };
    if let Some(previous) = &previous {
        user_plugins::restore_interrupted(&previous.plugins, progress);
    }
    if named_plugins {
        check_repository(&repository_directory, &base)?;
    }

    let mut rows: Vec<IndexRow> = Vec::new();
    let (mut selected, skipped) = if named_plugins || previous.is_some() {
        progress.line(&format!("building the plugin index of {}", product.name));
        let outputs = workspace.output_files(&[plugin_index_target], &[])?;
        let index = output_with_suffix(
            workspace,
            outputs.files(plugin_index_target, DEFAULT_OUTPUT_GROUP)?,
            plugin_index_target,
            ".tsv",
        )?;
        let text = fs::read_to_string(&index).with_context(|| format!("cannot read {}", index.display()))?;
        rows = read_plugin_index(&text).with_context(|| format!("cannot read the plugin index {}", index.display()))?;
        let mut names = options.plugins.clone();
        if let Some(previous) = &previous {
            let installed = installed_plugin_dirs(&previous.plugins, &rows);
            progress.line(&installed_line(&previous.plugins, &installed));
            names.extend(installed.into_iter().filter(|name| !options.plugins.contains(name)));
        }
        let (selected, skipped) = select_plugins(&rows, &names, options.all_plugins);
        (selected.into_iter().cloned().collect::<Vec<_>>(), skipped)
    } else {
        (Vec::new(), Vec::new())
    };
    for name in &skipped {
        progress.warn(&format!("skipped the plugin {name}: the plugin index has no such plugin directory"));
    }
    if !named_plugins
        && !selected.is_empty()
        && let Err(error) = check_repository(&repository_directory, &base)
    {
        progress.warn(&format!("the installed plugins stay as they are: {error:#}"));
        selected.clear();
    }

    let mut targets = vec![dist_target, launch_target];
    targets.extend(selected.iter().map(|row| row.label.as_str()));
    let groups: &[&str] = if selected.is_empty() {
        &[]
    } else {
        &[MANIFEST_GROUP, EXECUTABLES_GROUP, STAMPS_GROUP]
    };
    progress.line(&format!(
        "building the distribution of {} and {} plugin(s)",
        product.name,
        selected.len()
    ));
    let outputs = workspace.output_files(&targets, groups)?;
    let dist = output_with_suffix(workspace, outputs.files(dist_target, DEFAULT_OUTPUT_GROUP)?, dist_target, ".dist")?;
    let metadata = output_with_suffix(
        workspace,
        outputs.files(launch_target, DEFAULT_OUTPUT_GROUP)?,
        launch_target,
        ".metadata",
    )?;
    let prefix = export_home_prefix(&metadata)?;
    if cfg!(target_os = "macos") != (prefix == "Contents") {
        bail!(
            "the export {} has the home prefix {prefix:?}, which does not fit this OS",
            dist.display()
        );
    }
    let layout = read_layout(&join_slash(&metadata, prefix).join(LOCAL_LAYOUT_FILE))?;
    let export_home = home::export_home(&dist, prefix)?;

    let product_info_path = if prefix.is_empty() {
        "product-info.json"
    } else {
        "Resources/product-info.json"
    };
    let product_info_file = join_slash(&export_home, product_info_path);
    let info: ProductInfo =
        serde_json::from_slice(&fs::read(&product_info_file).with_context(|| format!("cannot read {}", product_info_file.display()))?)
            .with_context(|| format!("{} is not a product-info.json", product_info_file.display()))?;
    check_product_info(&info)?;
    let vm_options_files = if selected.is_empty() {
        Vec::new()
    } else {
        main_vm_options_files(&info, product_info_path)?
    };
    let plan: HomePlan = home::plan_home(&export_home, &layout, Metadata::Copy, ExportLinks::Written)?;
    let fingerprint_file = export_home.join(FINGERPRINT_FILE);
    let fingerprint = fs::read_to_string(&fingerprint_file)
        .with_context(|| format!("cannot read {}", fingerprint_file.display()))?
        .trim()
        .to_owned();

    let repository = if selected.is_empty() {
        None
    } else {
        let directory = repository_directory;
        let pools = selected
            .iter()
            .map(|row| {
                let manifest = output_with_suffix(workspace, outputs.files(&row.label, MANIFEST_GROUP)?, &row.label, MANIFEST_SUFFIX)?;
                let executables = output_with_suffix(
                    workspace,
                    outputs.files(&row.label, EXECUTABLES_GROUP)?,
                    &row.label,
                    EXECUTABLES_SUFFIX,
                )?;
                let stamps = output_with_suffix(workspace, outputs.files(&row.label, STAMPS_GROUP)?, &row.label, STAMPS_SUFFIX)?;
                Ok(PoolFiles {
                    module: row.module.clone(),
                    directory: row.directory.clone(),
                    manifest,
                    executables,
                    stamps,
                })
            })
            .collect::<Result<Vec<_>>>()?;
        progress.line(&format!("writing the plugin repository {}", directory.display()));
        let written = directory
            .parent()
            .map_or(Ok(()), |parent| {
                fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))
            })
            .and_then(|()| write_repository(&directory, &pools, &info.build_number));
        match written {
            Ok(plugins_xml) => Some(plugins_xml),
            Err(error) if !named_plugins => {
                progress.warn(&format!("the installed plugins stay as they are: {error:#}"));
                None
            }
            Err(error) => return Err(error),
        }
    };

    let target = match &env {
        Some(env) => resolve_or_warn(&export_home, &options.home, env, progress),
        None => None,
    };
    let plugins = match (&target, &repository) {
        (Some(target), Some(plugins_xml)) => {
            stage_installed_plugins(&base, previous.as_ref(), target, plugins_xml, &selected, &rows, progress)
        }
        _ => None,
    };

    stage::remove_staged_leftovers(&base)?;
    progress.line(&format!("staging {}", repository::suffixed(&base, stage::NEW_SUFFIX).display()));
    let staged = stage::copy_home(&export_home, &plan, &base, prefix)?;
    if let Some(plugins_xml) = &repository {
        let uri = file_uri(&plugins_xml.display().to_string(), cfg!(windows));
        let edited = vm_options_files.iter().try_for_each(|path| {
            let file = join_slash(&staged.home, path);
            let text = fs::read_to_string(&file).with_context(|| format!("cannot read {}", file.display()))?;
            fs::write(&file, with_repository_property(&text, &uri)).with_context(|| format!("cannot write {}", file.display()))
        });
        if let Err(error) = edited {
            let _ = fs::remove_dir_all(&staged.root);
            return Err(error);
        }
    }
    stage::sign(&staged, progress)?;
    stage::publish(&staged, &base)?;
    Ok(Staged {
        base,
        repository,
        skipped,
        fingerprint,
        plugins,
    })
}

/// Refuses a repository that the updater must not replace, one whose URI the IDE cannot read, and one inside the home.
fn check_repository(repository: &Path, base: &Path) -> Result<()> {
    check_old_repository(repository)?;
    check_repository_uri(repository)?;
    if repository.starts_with(base) {
        bail!(
            "the repository {} is inside the IDE home {}, and the apply step removes the old home",
            repository.display(),
            base.display()
        );
    }
    Ok(())
}

/// Resolves the directories of the IDE at `home` from the files in `files`. A failure is a progress line, and the
/// installed plugins then stay as they are.
fn resolve_or_warn(files: &Path, home: &Path, env: &Env, progress: &Progress) -> Option<IdePaths> {
    match ide_paths::resolve(files, home, env) {
        Ok(paths) => Some(paths),
        Err(error) => {
            progress.warn(&format!(
                "cannot find the plugins directory of {}, so the installed plugins stay as they are: {error:#}",
                home.display()
            ));
            None
        }
    }
}

/// The progress line of the installed plugins that the plugin index has.
fn installed_line(plugins_dir: &Path, installed: &[String]) -> String {
    if installed.is_empty() {
        format!("{} holds no plugin of the plugin index", plugins_dir.display())
    } else {
        format!(
            "{} holds {} plugin(s) of the plugin index: {}",
            plugins_dir.display(),
            installed.len(),
            installed.join(", ")
        )
    }
}

/// Stages the new builds of the installed plugins of the staged home beside its plugins directory. A failure is a
/// progress line, because the home can still be replaced.
fn stage_installed_plugins(
    base: &Path,
    previous: Option<&IdePaths>,
    target: &IdePaths,
    plugins_xml: &Path,
    selected: &[IndexRow],
    rows: &[IndexRow],
    progress: &Progress,
) -> Option<StagedPlugins> {
    let built: Vec<String> = selected.iter().map(|row| row.directory.clone()).collect();
    let (directories, not_built) = match choose_target(base, previous.map(|paths| paths.plugins.as_path()), target, &built, rows) {
        Target::Skip(reason) => {
            progress.warn(&format!("the installed plugins stay as they are: {reason}"));
            return None;
        }
        Target::Replace { directories, not_built } => (directories, not_built),
    };
    for directory in &not_built {
        progress.warn(&format!(
            "skipped the plugin {directory}: {} holds it, and this run did not build it",
            target.plugins.display()
        ));
    }
    if directories.is_empty() {
        return None;
    }
    let Some(repository_dir) = plugins_xml.parent() else {
        progress.warn(&format!(
            "{} has no parent directory, so the installed plugins stay as they are",
            plugins_xml.display()
        ));
        return None;
    };
    progress.line(&format!(
        "staging {} plugin(s) in {}",
        directories.len(),
        repository::suffixed(&target.plugins, stage::NEW_SUFFIX).display()
    ));
    if let Err(error) = user_plugins::stage_plugins(&target.plugins, repository_dir, &directories) {
        progress.warn(&format!("cannot stage the installed plugins, so they stay as they are: {error:#}"));
        return None;
    }
    Some(StagedPlugins {
        plugins_dir: target.plugins.clone(),
        startup_script_dir: target.startup_script(),
        directories,
    })
}

#[cfg(test)]
mod tests;
