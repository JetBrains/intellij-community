// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The installed plugins of the user plugins directory of a home: the ones that the plugin index has, their new builds
//! staged beside the directory, and the replacement after the IDE quits.
//!
//! A plugin of the index never goes into the distribution, because there it becomes a bundled plugin. The dialog puts
//! its new build where the IDE installs a plugin. The selection matches the directory name, as the DevKit action does.
//! The replacement checks the plugin id, as `PluginInstaller.installAfterRestart` does.
//!
//! The new builds go to `<plugins>.update-ide-new/<plugin directory>`. The replacement renames the installed directory
//! to `<plugins>.update-ide-old/<plugin directory>` and the new build into its place. Both directories are siblings of
//! the plugins directory, so the IDE never loads a plugin from them, and each rename stays on one volume.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml;

use crate::update::ide_paths::IdePaths;
use crate::update::repository::{remove_leftovers, suffixed};
use crate::update::stage::{NEW_SUFFIX, OLD_SUFFIX, rename_with_retry};
use crate::update::{IndexRow, Progress};
use pluginrepo::plugin_repository::{PLUGIN_XML_ENTRY, child_text};

/// The startup script of the IDE, which it runs at its next start. `StartupActionScriptManager.ACTION_SCRIPT_FILE`.
const ACTION_SCRIPT_FILE: &str = "action.script";

/// Returns the names of the directories in `plugins_dir` that the plugin index has, in index order. An absent
/// directory has none. A link is no installed plugin, because the replacement would put a copy in its place.
pub(crate) fn installed_plugin_dirs(plugins_dir: &Path, rows: &[IndexRow]) -> Vec<String> {
    rows.iter()
        .filter(|row| fs::symlink_metadata(plugins_dir.join(&row.directory)).is_ok_and(|metadata| metadata.is_dir()))
        .map(|row| row.directory.clone())
        .collect()
}

/// The plugin directories to replace in the target plugins directory, or the reason to replace none.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum Target {
    Replace {
        /// The installed plugin directories with a new build, in index order.
        directories: Vec<String>,
        /// The installed plugin directories of the index without a new build. The build selected them in the plugins
        /// directory of the previous home, and the target is another directory.
        not_built: Vec<String>,
    },
    Skip(String),
}

/// Chooses the plugins to replace in the plugins directory of the staged home. `base` is the staging base of the home.
/// `previous` is the plugins directory of the existing home, or `None` for a new home. `built` holds the plugin directories of the new builds.
///
/// With another plugins directory, the IDE imports the configuration of the previous version only when the target config
/// directory does not exist. So the dialog replaces nothing then. Otherwise it replaces the installed plugins of the
/// target directory.
pub(crate) fn choose_target(base: &Path, previous: Option<&Path>, target: &IdePaths, built: &[String], rows: &[IndexRow]) -> Target {
    if target.plugins.starts_with(base) {
        return Target::Skip(format!(
            "the plugins directory {} is inside the IDE home, and the apply step removes the old home",
            target.plugins.display()
        ));
    }
    if let Some(previous) = previous
        && previous != target.plugins
        && !target.config.is_dir()
    {
        return Target::Skip(format!(
            "the new home reads the config directory {}, which does not exist yet. The IDE imports the previous \
             configuration and its plugins on its first start",
            target.config.display()
        ));
    }
    let (directories, not_built) = installed_plugin_dirs(&target.plugins, rows)
        .into_iter()
        .partition(|directory| built.contains(directory));
    Target::Replace { directories, not_built }
}

/// The staged new builds of the installed plugins.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct StagedPlugins {
    pub(crate) plugins_dir: PathBuf,
    /// The directory of `action.script`.
    pub(crate) startup_script_dir: PathBuf,
    /// The plugin directories in `<plugins>.update-ide-new`, in index order.
    pub(crate) directories: Vec<String>,
}

/// Unpacks `<repository>/<plugin directory>.zip` of each directory into `<plugins>.update-ide-new`. The files go into
/// `<plugins>.update-ide-new.tmp-<pid>` first, and a rename publishes them. A staging of an earlier run goes first.
pub(crate) fn stage_plugins(plugins_dir: &Path, repository: &Path, directories: &[String]) -> Result<()> {
    remove_staged_plugins(plugins_dir)?;
    let new = suffixed(plugins_dir, NEW_SUFFIX);
    let temporary = suffixed(plugins_dir, &format!("{NEW_SUFFIX}.tmp-{}", std::process::id()));
    fs::create_dir_all(&temporary).with_context(|| format!("cannot create {}", temporary.display()))?;
    let filled = directories
        .iter()
        .try_for_each(|directory| unpack(&repository.join(format!("{directory}.zip")), directory, &temporary));
    let published = filled
        .and_then(|()| fs::rename(&temporary, &new).with_context(|| format!("cannot rename {} to {}", temporary.display(), new.display())));
    if published.is_err() {
        let _ = fs::remove_dir_all(&temporary);
    }
    published
}

/// Removes a staging of an earlier run: `<plugins>.update-ide-new` and each `<plugins>.update-ide-new.tmp-*`.
pub(crate) fn remove_staged_plugins(plugins_dir: &Path) -> Result<()> {
    let new = suffixed(plugins_dir, NEW_SUFFIX);
    if fs::symlink_metadata(&new).is_ok() {
        fs::remove_dir_all(&new).with_context(|| format!("cannot remove {}, a leftover of an earlier run", new.display()))?;
    }
    remove_leftovers(plugins_dir, &format!("{NEW_SUFFIX}.tmp-"))
}

/// Unpacks the zip of one pool into `destination`. Each entry must be below `<directory>/`. A file gets the Unix mode
/// of its entry.
fn unpack(zip_file: &Path, directory: &str, destination: &Path) -> Result<()> {
    let file = File::open(zip_file).with_context(|| format!("cannot read {}", zip_file.display()))?;
    let mut archive = zip::ZipArchive::new(io::BufReader::new(file)).with_context(|| format!("{} is not a zip", zip_file.display()))?;
    for index in 0..archive.len() {
        let mut entry = archive
            .by_index(index)
            .with_context(|| format!("cannot read entry {index} of {}", zip_file.display()))?;
        let name = entry
            .name()
            .with_context(|| format!("cannot read entry {index} name of {}", zip_file.display()))?
            .into_owned();
        let Some(relative) = entry.enclosed_name() else {
            bail!("{} has the entry {name}, which leaves the zip", zip_file.display());
        };
        if !relative.starts_with(directory) {
            bail!("{} has the entry {name}, which is not below {directory}/", zip_file.display());
        }
        let path = destination.join(&relative);
        if entry.is_dir() {
            fs::create_dir_all(&path).with_context(|| format!("cannot create {}", path.display()))?;
            continue;
        }
        if let Some(parent) = path.parent() {
            fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
        }
        let mut output = File::create(&path).with_context(|| format!("cannot create {}", path.display()))?;
        io::copy(&mut entry, &mut output).with_context(|| format!("cannot unpack {name} of {}", zip_file.display()))?;
        #[cfg(unix)]
        if let Some(mode) = entry.unix_mode() {
            use std::os::unix::fs::PermissionsExt as _;
            fs::set_permissions(&path, fs::Permissions::from_mode(mode & 0o7777))
                .with_context(|| format!("cannot set the mode of {}", path.display()))?;
        }
    }
    Ok(())
}

/// Returns the id of the plugin in `directory`: the `<id>` of `META-INF/plugin.xml` in the one jar directly in `lib/`
/// that holds it, else its `<name>`.
pub(crate) fn plugin_id(directory: &Path) -> Result<String> {
    let lib = directory.join("lib");
    let mut jars: Vec<PathBuf> = fs::read_dir(&lib)
        .with_context(|| format!("cannot list {}", lib.display()))?
        .filter_map(|entry| entry.ok().map(|entry| entry.path()))
        .filter(|path| path.extension().is_some_and(|extension| extension == "jar") && path.is_file())
        .collect();
    jars.sort();
    let mut found: Vec<(PathBuf, String)> = Vec::new();
    for jar in jars {
        let file = File::open(&jar).with_context(|| format!("cannot read {}", jar.display()))?;
        let mut archive = zip::ZipArchive::new(io::BufReader::new(file)).with_context(|| format!("{} is not a jar", jar.display()))?;
        if let Ok(mut entry) = archive.by_name(PLUGIN_XML_ENTRY) {
            let mut text = String::new();
            io::Read::read_to_string(&mut entry, &mut text)
                .with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} of {}", jar.display()))?;
            found.push((jar, text));
        }
    }
    let (jar, text) = match found.len() {
        1 => found.remove(0),
        0 => bail!("no jar in {} holds {PLUGIN_XML_ENTRY}", lib.display()),
        _ => {
            let names: Vec<String> = found.iter().map(|(jar, _)| jar.display().to_string()).collect();
            bail!("more than one jar holds {PLUGIN_XML_ENTRY}: {}", names.join(", "))
        }
    };
    let root = descriptorxml::read(&text).with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} of {}", jar.display()))?;
    child_text(&root, "id")
        .or_else(|| child_text(&root, "name"))
        .with_context(|| format!("{PLUGIN_XML_ENTRY} of {} states no id and no name", jar.display()))
}

/// What happened to one staged plugin.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) enum Outcome {
    Replaced,
    Skipped(String),
    Failed(String),
}

/// Replaces each installed plugin of `staged` with its new build, and reports each one. A pending `action.script`
/// stops the replacement, because the IDE runs it at its next start and it can change the same directories. Then the
/// staging stays, and the next run removes it.
pub(crate) fn replace_plugins(staged: &StagedPlugins, progress: &Progress) -> Vec<(String, Outcome)> {
    replace_plugins_with(staged, progress, &mut rename_with_retry)
}

/// [`replace_plugins`] with the rename as a parameter, so a test can fail one rename.
pub(crate) fn replace_plugins_with(
    staged: &StagedPlugins,
    progress: &Progress,
    rename: &mut dyn FnMut(&Path, &Path) -> io::Result<()>,
) -> Vec<(String, Outcome)> {
    let script = staged.startup_script_dir.join(ACTION_SCRIPT_FILE);
    if script.exists() {
        progress.warn(&format!(
            "the IDE has pending plugin actions in {}, so no plugin is replaced. Start the IDE once, quit it, and run \
             update-ide again",
            script.display()
        ));
        return Vec::new();
    }
    let plugins_dir = &staged.plugins_dir;
    let new_root = suffixed(plugins_dir, NEW_SUFFIX);
    let old_root = suffixed(plugins_dir, OLD_SUFFIX);
    if !restore_interrupted_with(plugins_dir, progress, rename) {
        progress.warn("no plugin is replaced, because a previous build of a plugin is not back in place");
        return Vec::new();
    }
    let ids = installed_ids(plugins_dir);
    let mut outcomes = Vec::new();
    for directory in &staged.directories {
        let outcome = replace_one(plugins_dir, &new_root, &old_root, directory, &ids, progress, rename);
        match &outcome {
            Outcome::Replaced => progress.done(&format!("replaced the plugin {}", plugins_dir.join(directory).display())),
            Outcome::Skipped(reason) => progress.warn(&format!("skipped the plugin {directory}: {reason}")),
            Outcome::Failed(reason) => progress.warn(&format!("failed to replace the plugin {directory}: {reason}")),
        }
        outcomes.push((directory.clone(), outcome));
    }
    remove_old_root(plugins_dir, &old_root, progress);
    if fs::symlink_metadata(&new_root).is_ok()
        && let Err(error) = fs::remove_dir_all(&new_root)
    {
        progress.warn(&format!("cannot remove {}: {error}", new_root.display()));
    }
    outcomes
}

/// Puts back each previous build of `<plugins>.update-ide-old` whose name the plugins directory does not have, and then
/// removes that directory. An interrupted replacement leaves such a build, and it is then the only copy of that plugin.
/// Returns `false` when a previous build stays in `<plugins>.update-ide-old`.
pub(crate) fn restore_interrupted(plugins_dir: &Path, progress: &Progress) -> bool {
    restore_interrupted_with(plugins_dir, progress, &mut rename_with_retry)
}

fn restore_interrupted_with(plugins_dir: &Path, progress: &Progress, rename: &mut dyn FnMut(&Path, &Path) -> io::Result<()>) -> bool {
    let old_root = suffixed(plugins_dir, OLD_SUFFIX);
    let Ok(entries) = fs::read_dir(&old_root) else { return true };
    for entry in entries.filter_map(std::result::Result::ok) {
        let installed = plugins_dir.join(entry.file_name());
        if fs::symlink_metadata(&installed).is_ok() {
            continue;
        }
        match rename(&entry.path(), &installed) {
            Ok(()) => progress.warn(&format!(
                "restored {} from {}, a leftover of an interrupted run",
                installed.display(),
                old_root.display()
            )),
            Err(error) => progress.warn(&format!(
                "cannot restore {} to {}: {error}",
                entry.path().display(),
                installed.display()
            )),
        }
    }
    remove_old_root(plugins_dir, &old_root, progress)
}

/// Removes `<plugins>.update-ide-old` unless it holds a previous build whose name the plugins directory does not have.
/// Such a build is the only copy of its plugin, so the directory stays and a progress line names it. Returns `false`
/// when the directory stays.
fn remove_old_root(plugins_dir: &Path, old_root: &Path, progress: &Progress) -> bool {
    let Ok(entries) = fs::read_dir(old_root) else { return true };
    let orphans: Vec<String> = entries
        .filter_map(std::result::Result::ok)
        .map(|entry| entry.file_name())
        .filter(|name| fs::symlink_metadata(plugins_dir.join(name)).is_err())
        .map(|name| name.to_string_lossy().into_owned())
        .collect();
    if !orphans.is_empty() {
        progress.warn(&format!(
            "{} keeps the only copy of the plugin(s) {}. Move them back into {} by hand",
            old_root.display(),
            orphans.join(", "),
            plugins_dir.display()
        ));
        return false;
    }
    if let Err(error) = fs::remove_dir_all(old_root) {
        progress.warn(&format!("cannot remove {}: {error}", old_root.display()));
    }
    true
}

/// The plugin directories of `plugins_dir` by plugin id. A directory without a readable id is left out.
fn installed_ids(plugins_dir: &Path) -> BTreeMap<String, Vec<String>> {
    let mut ids: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let Ok(entries) = fs::read_dir(plugins_dir) else {
        return ids;
    };
    let mut names: Vec<String> = entries
        .filter_map(std::result::Result::ok)
        .filter(|entry| entry.path().is_dir())
        .map(|entry| entry.file_name().to_string_lossy().into_owned())
        .collect();
    names.sort();
    for name in names {
        if let Ok(id) = plugin_id(&plugins_dir.join(&name)) {
            ids.entry(id).or_default().push(name);
        }
    }
    ids
}

fn replace_one(
    plugins_dir: &Path,
    new_root: &Path,
    old_root: &Path,
    directory: &str,
    ids: &BTreeMap<String, Vec<String>>,
    progress: &Progress,
    rename: &mut dyn FnMut(&Path, &Path) -> io::Result<()>,
) -> Outcome {
    let installed = plugins_dir.join(directory);
    let new = new_root.join(directory);
    if !installed.is_dir() {
        return Outcome::Skipped(format!("{} is not installed any more", installed.display()));
    }
    let installed_id = match plugin_id(&installed) {
        Ok(id) => id,
        Err(error) => return Outcome::Skipped(format!("cannot read the installed plugin: {error:#}")),
    };
    let new_id = match plugin_id(&new) {
        Ok(id) => id,
        Err(error) => return Outcome::Skipped(format!("cannot read the new build: {error:#}")),
    };
    if installed_id != new_id {
        return Outcome::Skipped(format!(
            "the installed plugin has the id {installed_id}, and the new build has the id {new_id}"
        ));
    }
    if let Some(others) = ids.get(&installed_id) {
        for other in others.iter().filter(|other| *other != directory) {
            progress.warn(&format!(
                "{} also holds the plugin {installed_id}. The dialog does not change it",
                plugins_dir.join(other).display()
            ));
        }
    }
    if let Err(error) = fs::create_dir_all(old_root) {
        return Outcome::Failed(format!("cannot create {}: {error}", old_root.display()));
    }
    let old = old_root.join(directory);
    if let Err(error) = rename(&installed, &old) {
        return Outcome::Failed(format!("cannot rename {} to {}: {error}", installed.display(), old.display()));
    }
    if let Err(error) = rename(&new, &installed) {
        return match rename(&old, &installed) {
            Ok(()) => Outcome::Failed(format!(
                "cannot rename {} to {}: {error}. The installed plugin is back in place",
                new.display(),
                installed.display()
            )),
            Err(restore) => Outcome::Failed(format!(
                "cannot rename {} to {}: {error}, and cannot rename {} back: {restore}",
                new.display(),
                installed.display(),
                old.display()
            )),
        };
    }
    Outcome::Replaced
}

#[cfg(test)]
mod tests;
