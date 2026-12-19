// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The published plugins of an installer build, in the layout of the plugin artifacts that `buildNonBundledPlugins` of
//! the build scripts writes:
//!
//! - `<plugin directory>-<version>.zip` of each line of the installer plugin index. The main jar of the zip states the
//!   version and the since and until range, see [`stamp_main_jar`]. A bundled descriptor states neither;
//! - the zip in `auto-uploading/` for a plugin that the auto-upload list publishes, else at the root;
//! - `<zip>.blockmap.zip` and `<zip>.hash.json` beside each such zip, see [`crate::blockmap`];
//! - the keymap plugins in `auto-uploading/`, see [`keymaps`];
//! - `plugins.xml` of all plugins at the root, and `plugins.xml` of the plugins of `auto-uploading/` in it;
//! - the bundle records in the main `plugins.xml` and their descriptors in `bundles/`;
//! - each extra plugin zip that the build wrote itself, such as the built-in help plugin, see [`PublishedPlugins::extras`].
//!
//! The manifest names the zip of each line of the index, so the build that signs a zip finds it.

mod autoupload;
pub mod keymaps;

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::fs;
use std::io::{Cursor, Read as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::plugin_stamps::CompatibleBuildRange;
use rayon::prelude::*;

use crate::blockmap::write_block_map;
use crate::plugin_repository::bundles::Bundle;
use crate::plugin_repository::native_overlay::{self, NativeOverlay};
use crate::plugin_repository::{
    PLUGIN_XML_ENTRY, PLUGINS_XML, RepositoryPlugin, ZipItem, add_sources, child_text, plugins_xml, pool_entries, pool_files, read_plugin,
    read_plugin_stamps, stamp_main_jar, write_zip,
};
use autoupload::AutoUploadList;
use keymaps::write_keymap_plugins;

/// The directory of the plugins that the auto-upload list publishes, `nonBundledPluginsToBePublished` of the build.
pub const AUTO_UPLOADING: &str = "auto-uploading";

/// One line of the installer plugin index: `<main module>\t<plugin directory>\t<pool label>\t<platform>`. The platform
/// is empty for a pool of every platform.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InstallerRow {
    pub module: String,
    pub directory: String,
    pub label: String,
    pub platform: String,
}

pub fn read_installer_index(text: &str) -> Result<Vec<InstallerRow>> {
    text.lines()
        .enumerate()
        .filter(|(_, line)| !line.is_empty())
        .map(|(index, line)| {
            let fields: Vec<&str> = line.split('\t').collect();
            let [module, directory, label, platform] = fields[..] else {
                bail!(
                    "line {} of the installer plugin index has {} fields, not 4: {line:?}",
                    index + 1,
                    fields.len()
                );
            };
            Ok(InstallerRow {
                module: module.to_owned(),
                directory: directory.to_owned(),
                label: label.to_owned(),
                platform: platform.to_owned(),
            })
        })
        .collect()
}

/// Which platform rows of a plugin module an `--add` option targets.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AdditionPlatform {
    /// Only the neutral row (empty `platform`).
    Neutral,
    /// Only the row with this exact `platform`, such as `linux_x64`.
    Exact(String),
    /// Every row of the module, neutral or per-platform (`@*`).
    All,
}

/// One `--add=<module>[@<platform>][:<subdir>]=<dir>` option of `dist plugin-repository`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PluginAddition {
    pub module: String,
    pub platform: AdditionPlatform,
    pub subdir: String,
    pub source: PathBuf,
    pub executables: Option<PathBuf>,
}

impl PluginAddition {
    /// Parses `<module>[@<platform>][:<subdir>]=<dir>`.
    pub fn parse(value: &str) -> Result<Self> {
        let Some((selector, source)) = value
            .split_once('=')
            .filter(|(selector, source)| !selector.is_empty() && !source.is_empty())
        else {
            bail!("--add={value} is not <module>[@<platform>][:<subdir>]=<dir>");
        };
        let (target, subdir) = if let Some((target, subdir)) = selector.split_once(':') {
            if subdir.is_empty() {
                bail!("--add={value} has an empty subdirectory after ':'");
            }
            distpath::validate_path(subdir).with_context(|| format!("--add={value} has an invalid subdirectory '{subdir}'"))?;
            (target, subdir.to_owned())
        } else {
            (selector, String::new())
        };
        let (module, platform) = if let Some((module, platform)) = target.split_once('@') {
            if module.is_empty() || platform.is_empty() || platform.contains('@') {
                bail!("--add={value} has an invalid selector '{target}'");
            }
            let platform = if platform == "*" {
                AdditionPlatform::All
            } else {
                AdditionPlatform::Exact(platform.to_owned())
            };
            (module.to_owned(), platform)
        } else {
            if target.is_empty() {
                bail!("--add={value} has an empty module name");
            }
            (target.to_owned(), AdditionPlatform::Neutral)
        };
        Ok(Self {
            module,
            platform,
            subdir,
            source: PathBuf::from(source),
            executables: None,
        })
    }

    /// Formats the selector part (`<module>[@<platform>][:<subdir>]`) for error messages.
    pub fn selector(&self) -> String {
        let mut out = self.module.clone();
        match &self.platform {
            AdditionPlatform::Neutral => {}
            AdditionPlatform::Exact(platform) => {
                out.push('@');
                out.push_str(platform);
            }
            AdditionPlatform::All => out.push_str("@*"),
        }
        if !self.subdir.is_empty() {
            out.push(':');
            out.push_str(&self.subdir);
        }
        out
    }

    /// Whether this addition applies to `row`.
    pub fn matches(&self, row: &InstallerRow) -> bool {
        if row.module != self.module {
            return false;
        }
        match &self.platform {
            AdditionPlatform::Neutral => row.platform.is_empty(),
            AdditionPlatform::Exact(platform) => row.platform == *platform,
            AdditionPlatform::All => true,
        }
    }
}

/// The inputs of [`write_published_plugins`].
pub struct PublishedPlugins<'a> {
    /// The installer plugin index, `<name>_installer_plugin_index.tsv`.
    pub index: &'a Path,
    /// The directory that holds the packages of the main repository, see [`pool_files`].
    pub root: &'a Path,
    /// The build number: the version of a keymap plugin, the base of the version of each zip, and the since and until
    /// build of a plugin that states none.
    pub build_number: &'a str,
    /// The range of a plugin whose stamps file states none: `EXACT` for an installer build, else
    /// `NEWER_WITH_SAME_BASELINE`.
    pub compatible_build_range: CompatibleBuildRange,
    /// The product code of the rules of the auto-upload list, such as `JB`.
    pub product_code: &'a str,
    /// The text of `build/plugins-autoupload.txt`.
    pub autoupload: &'a str,
    /// The directory of the keymap files, `platform/platform-resources/src/keymaps` of the community repository.
    pub keymaps: &'a Path,
    /// The bundles of the main repository.
    pub bundles: &'a [Bundle],
    /// The new directory of the layout, absent or empty.
    pub out: &'a Path,
    /// The manifest: `<main module>\t<plugin directory>\t<platform>\t<zip>` for each line of the index, in index order.
    /// The zip is relative to `out` in slash form.
    pub manifest: &'a Path,
    /// The signed native files of each pool label, see [`native_overlay`]. A label must be a pool of the index.
    pub native_overlays: &'a BTreeMap<String, NativeOverlay>,
    /// Additional directories placed into matching plugin zips, see [`PluginAddition`] and [`add_sources`].
    pub additions: &'a [PluginAddition],
    /// The plugin zips that the build wrote itself, by their slash path in the layout, such as
    /// `auto-uploading/PyCharmHelp.zip` of `buildHelpPlugin`. Each is copied as it is, without a block map or a hash, as
    /// the build scripts publish it, and both `plugins.xml` files list it as they list a zip of the index. The manifest
    /// does not name it.
    pub extras: &'a BTreeMap<String, PathBuf>,
}

/// One zip of the index before it is written.
struct PlannedZip<'a> {
    row: &'a InstallerRow,
    entries: BTreeMap<String, ZipItem>,
    descriptor: String,
    /// The zip relative to the layout, in slash form.
    path: String,
}

/// Writes the layout of the published plugins of `request`. The files hold no path of the host and no time, so the
/// same inputs give the same bytes.
pub fn write_published_plugins(request: &PublishedPlugins<'_>) -> Result<()> {
    let index = request.index;
    let text = fs::read_to_string(index).with_context(|| format!("cannot read the plugin index {}", index.display()))?;
    let rows = read_installer_index(&text).with_context(|| format!("cannot read the plugin index {}", index.display()))?;
    let list = AutoUploadList::parse(request.autoupload);
    if let Some(label) = request
        .native_overlays
        .keys()
        .find(|label| !rows.iter().any(|row| &row.label == *label))
    {
        bail!(
            "--native-overlays names the pool {label}, and no line of the plugin index {} names it",
            index.display()
        );
    }
    let planned = rows
        .par_iter()
        .map(|row| plan_zip(row, request, &list).with_context(|| format!("cannot write the zip of {}", row.label)))
        .collect::<Result<Vec<_>>>()?;
    let paths = check_paths(&planned)?;
    for addition in request.additions {
        if !planned.iter().any(|zip| addition.matches(zip.row)) {
            if matches!(addition.platform, AdditionPlatform::Neutral) && planned.iter().any(|zip| zip.row.module == addition.module) {
                bail!(
                    "--add names {}, and the plugin index {} has only platform rows for {}; name @<platform> or @*",
                    addition.selector(),
                    index.display(),
                    addition.module
                );
            }
            bail!(
                "--add names {}, and no line of the plugin index {} matches it",
                addition.selector(),
                index.display()
            );
        }
    }
    let mut manifest = String::new();
    for zip in &planned {
        let row = zip.row;
        let _ = writeln!(manifest, "{}\t{}\t{}\t{}", row.module, row.directory, row.platform, zip.path);
    }

    let auto_uploading = request.out.join(AUTO_UPLOADING);
    fs::create_dir_all(&auto_uploading).with_context(|| format!("cannot create {}", auto_uploading.display()))?;
    let mut plugins = planned
        .into_par_iter()
        .map(|zip| write_planned_zip(zip, request))
        .collect::<Result<Vec<_>>>()?;
    for keymap in write_keymap_plugins(request.keymaps, request.build_number, &auto_uploading)? {
        let path = format!("{AUTO_UPLOADING}/{}", keymap.file_name);
        let size = file_size(&request.out.join(&path))?;
        plugins.push(read_plugin(&keymap.descriptor, &path, size, request.build_number)?);
    }
    for (path, zip) in request.extras {
        plugins.push(copy_extra_plugin(path, zip, &paths, request).with_context(|| format!("cannot publish the extra plugin {path}"))?);
    }

    // The order of a plugin among those of the same id is the order of the zips, as in the build scripts.
    plugins.sort_by(|first, second| first.relative_path.cmp(&second.relative_path));
    let prefix = format!("{AUTO_UPLOADING}/");
    let uploaded: Vec<RepositoryPlugin> = plugins
        .iter()
        .filter_map(|plugin| {
            let relative_path = plugin.relative_path.strip_prefix(&prefix)?;
            Some(RepositoryPlugin {
                relative_path: relative_path.to_owned(),
                ..plugin.clone()
            })
        })
        .collect();
    for bundle in request.bundles {
        bundle.write_descriptor(request.out, request.build_number)?;
    }
    write_text(&auto_uploading.join(PLUGINS_XML), &plugins_xml(uploaded, &[], request.build_number))?;
    write_text(
        &request.out.join(PLUGINS_XML),
        &plugins_xml(plugins, request.bundles, request.build_number),
    )?;
    write_text(request.manifest, &manifest)
}

/// Copies the extra plugin zip `zip` to `path` of the layout and returns its entry of `plugins.xml`. The descriptor is
/// `META-INF/plugin.xml` of the one jar in `<plugin directory>/lib/` of the zip that holds it. A path of a zip of the
/// index or of a keymap plugin fails.
fn copy_extra_plugin(path: &str, zip: &Path, index_paths: &BTreeSet<String>, request: &PublishedPlugins<'_>) -> Result<RepositoryPlugin> {
    distpath::validate_path(path)?;
    if !path.ends_with(".zip") {
        bail!("an extra plugin path must name a .zip file");
    }
    let target = request.out.join(path);
    if index_paths.contains(path) || target.exists() {
        bail!("a zip of the plugin index or a keymap plugin is at {path} already");
    }
    let descriptor = zip_plugin_descriptor(zip)?;
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    fs::copy(zip, &target).with_context(|| format!("cannot copy {} to {}", zip.display(), target.display()))?;
    read_plugin(&descriptor, path, file_size(&target)?, request.build_number)
}

/// `META-INF/plugin.xml` of the one jar in `<plugin directory>/lib/` of the plugin zip `zip` that holds it.
fn zip_plugin_descriptor(zip: &Path) -> Result<String> {
    let file = fs::File::open(zip).with_context(|| format!("cannot open {}", zip.display()))?;
    let mut archive = zip::ZipArchive::new(file).with_context(|| format!("{} is not a zip", zip.display()))?;
    let mut jars: Vec<String> = Vec::new();
    for name in archive.file_names() {
        let name = name.with_context(|| format!("cannot read an entry name of {}", zip.display()))?;
        let parts: Vec<&str> = name.split('/').collect();
        if parts.len() == 3 && parts[1] == "lib" && parts[2].ends_with(".jar") {
            jars.push(name.into_owned());
        }
    }
    jars.sort();
    let mut found = Vec::new();
    for name in jars {
        let mut bytes = Vec::new();
        archive
            .by_name(&name)?
            .read_to_end(&mut bytes)
            .with_context(|| format!("cannot read {name} of {}", zip.display()))?;
        let mut jar = zip::ZipArchive::new(Cursor::new(bytes)).with_context(|| format!("{name} of {} is not a jar", zip.display()))?;
        if let Ok(mut entry) = jar.by_name(PLUGIN_XML_ENTRY) {
            let mut text = String::new();
            entry
                .read_to_string(&mut text)
                .with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} of {name} of {}", zip.display()))?;
            found.push((name, text));
        }
    }
    match found.len() {
        1 => Ok(found.remove(0).1),
        0 => bail!("no jar in <plugin directory>/lib/ of {} holds {PLUGIN_XML_ENTRY}", zip.display()),
        _ => bail!(
            "more than one jar of {} holds {PLUGIN_XML_ENTRY}: {}",
            zip.display(),
            found.iter().map(|(name, _)| name.as_str()).collect::<Vec<_>>().join(", ")
        ),
    }
}

/// The entries, the descriptor and the zip path of `row`.
fn plan_zip<'a>(row: &'a InstallerRow, request: &PublishedPlugins<'_>, list: &AutoUploadList) -> Result<PlannedZip<'a>> {
    let pool = pool_files(&row.label, &row.module, &row.directory, request.root)?;
    let mut entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables)?;
    let stamps = read_plugin_stamps(&pool.stamps, &pool.module)?;
    let descriptor = stamp_main_jar(
        &pool.directory,
        &mut entries,
        request.build_number,
        &stamps,
        request.compatible_build_range,
    )?;
    if let Some(overlay) = request.native_overlays.get(&row.label) {
        native_overlay::apply(&mut entries, overlay)?;
    }
    let root = appinfo::descriptorxml::read(&descriptor).with_context(|| format!("cannot read the descriptor of {}", row.label))?;
    let Some(version) = child_text(&root, "version") else {
        bail!("the plugin {} of {} states no version", row.module, row.label);
    };
    let name = format!("{}-{version}.zip", row.directory);
    let path = if list.publishes(request.product_code, &row.module)? {
        format!("{AUTO_UPLOADING}/{name}")
    } else {
        name
    };
    Ok(PlannedZip {
        row,
        entries,
        descriptor,
        path,
    })
}

/// The zip paths of `planned`. Two lines that write the same zip fail.
fn check_paths(planned: &[PlannedZip<'_>]) -> Result<BTreeSet<String>> {
    let mut paths = BTreeSet::new();
    for zip in planned {
        if !paths.insert(zip.path.clone()) {
            bail!(
                "two lines of the plugin index write {}; the second one is {} of the platform '{}'",
                zip.path,
                zip.row.module,
                zip.row.platform
            );
        }
    }
    Ok(paths)
}

/// Writes the zip of `zip` with its block map and hash, and returns its entry of `plugins.xml`.
fn write_planned_zip(mut zip: PlannedZip<'_>, request: &PublishedPlugins<'_>) -> Result<RepositoryPlugin> {
    let directory = &zip.row.directory;
    for addition in request.additions.iter().filter(|addition| addition.matches(zip.row)) {
        let target = if addition.subdir.is_empty() {
            directory.clone()
        } else {
            format!("{directory}/{}", addition.subdir)
        };
        add_sources(&target, &mut zip.entries, &addition.source, addition.executables.as_deref())?;
    }
    let file = request.out.join(&zip.path);
    write_zip(&file, &zip.entries)?;
    write_block_map(&file)?;
    read_plugin(&zip.descriptor, &zip.path, file_size(&file)?, request.build_number)
}

fn file_size(file: &Path) -> Result<u64> {
    Ok(fs::metadata(file).with_context(|| format!("cannot read {}", file.display()))?.len())
}

fn write_text(file: &Path, text: &str) -> Result<()> {
    fs::write(file, text).with_context(|| format!("cannot write {}", file.display()))
}
