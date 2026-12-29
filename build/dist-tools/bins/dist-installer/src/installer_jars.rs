// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes the jars of an installer that differ from the jars of a run from the sources, as one replacement tree.
//!
//! The step owns the late content of the jars: the searchable options, and the version and the range of each bundled
//! plugin. The tree also holds every file of each base tree, such as the scrambled jars. A jar of a base tree gets its
//! late content there, so one tree replaces each destination once.

use std::collections::BTreeMap;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::plugin_stamps::{CompatibleBuildRange, VersionStamp};
use jarpack::Jar;
use pluginrepo::plugin_repository::{child_text, read_stamps_table, stamp_descriptor};
use rayon::prelude::*;
use serde::{Deserialize, Serialize};
use walkdir::WalkDir;

use crate::jar_rewrite::{self, JarChanges, PLUGIN_XML_ENTRY};
use crate::runtime_layout::RuntimeLayout;

/// The key of the options of the core plugin in the index of `traverseUI`.
const CORE_PLUGIN_ID: &str = "com.intellij";

pub(crate) enum HomeInput {
    Directory(PathBuf),
    Spec(PathBuf),
}

pub(crate) struct Request {
    /// The output directory of `traverseUI`, or `None` for an installer without searchable options.
    pub(crate) options: Option<PathBuf>,
    pub(crate) layout: PathBuf,
    pub(crate) application_info_module: String,
    pub(crate) home: HomeInput,
    pub(crate) bases: Vec<PathBuf>,
    /// The stamps table of the distribution, see [`read_stamps_table`].
    pub(crate) plugin_stamps: PathBuf,
    pub(crate) build_number: String,
    /// The range of a plugin that states none.
    pub(crate) compatible_build_range: CompatibleBuildRange,
    pub(crate) out: PathBuf,
}

#[derive(Debug, Serialize)]
pub(crate) struct OutputReport {
    pub(crate) out: String,
    #[serde(rename = "injectedJars")]
    pub(crate) injected_jars: usize,
    #[serde(rename = "stampedPlugins")]
    pub(crate) stamped_plugins: usize,
}

#[derive(Debug, Deserialize)]
struct ContentItem {
    file: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct HomeSpec {
    layout: PathBuf,
    #[serde(default)]
    runfiles: BTreeMap<String, PathBuf>,
    #[serde(default)]
    directory_runfiles: BTreeMap<String, PathBuf>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct LocalLayout {
    version: u32,
    files: Vec<LocalLayoutFile>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct LocalLayoutFile {
    path: String,
    runfile: Option<String>,
    symlink_target: Option<String>,
    #[serde(default)]
    kind: Option<String>,
}

enum HomeLookup {
    Directory(PathBuf),
    Files(BTreeMap<String, PathBuf>),
}

impl HomeLookup {
    fn open(input: &HomeInput) -> Result<Self> {
        match input {
            HomeInput::Directory(dir) => Ok(Self::Directory(dir.clone())),
            HomeInput::Spec(spec_file) => {
                let text = fs::read(spec_file).with_context(|| format!("cannot read {}", spec_file.display()))?;
                let spec: HomeSpec =
                    serde_json::from_slice(&text).with_context(|| format!("{} is not a home spec", spec_file.display()))?;
                let layout_text = fs::read_to_string(&spec.layout).with_context(|| format!("cannot read {}", spec.layout.display()))?;
                let layout: LocalLayout =
                    serde_json::from_str(&layout_text).with_context(|| format!("{} is not a local layout", spec.layout.display()))?;
                if layout.version != 1 {
                    bail!("{} has the version {}, not 1", spec.layout.display(), layout.version);
                }
                let mut files = BTreeMap::new();
                for file in layout.files {
                    if file.symlink_target.is_some() || file.kind.as_deref() == Some("directory") {
                        continue;
                    }
                    let Some(runfile) = file.runfile.as_deref() else {
                        continue;
                    };
                    let source = resolve_runfile(runfile, &spec)
                        .with_context(|| format!("{} names the runfile {runfile} of {}", spec.layout.display(), file.path))?;
                    files.insert(file.path, source);
                }
                Ok(Self::Files(files))
            }
        }
    }

    fn resolve(&self, relative: &str) -> Result<PathBuf> {
        match self {
            Self::Directory(dir) => Ok(join_slash(dir, relative)),
            Self::Files(files) => files
                .get(relative)
                .cloned()
                .with_context(|| format!("the home spec has no file at '{relative}'")),
        }
    }
}

fn resolve_runfile(runfile: &str, spec: &HomeSpec) -> Result<PathBuf> {
    if let Some(file) = spec.runfiles.get(runfile) {
        return Ok(file.clone());
    }
    let mut parent = runfile;
    while let Some((directory, _)) = parent.rsplit_once('/') {
        if let Some(path) = spec.directory_runfiles.get(directory) {
            return Ok(path.join(&runfile[directory.len() + 1..]));
        }
        parent = directory;
    }
    bail!("no declared file or directory gives it")
}

fn join_slash(base: &Path, relative: &str) -> PathBuf {
    let mut path = base.to_path_buf();
    for segment in relative.split('/').filter(|segment| !segment.is_empty()) {
        path.push(segment);
    }
    path
}

pub(crate) fn run(request: &Request) -> Result<OutputReport> {
    let layout = RuntimeLayout::read(&request.layout)?;
    let home = HomeLookup::open(&request.home)?;
    fs::create_dir_all(&request.out).with_context(|| format!("cannot create {}", request.out.display()))?;
    for base in &request.bases {
        copy_base_tree(base, &request.out)?;
    }
    // A jar of a base tree replaces the jar of the home.
    let source_of = |jar: &str| {
        let target = join_slash(&request.out, jar);
        if target.exists() { Ok(target) } else { home.resolve(jar) }
    };

    let changes = plan_changes(request, &layout, &source_of)?;
    let jobs: Vec<(PathBuf, PathBuf, JarChanges)> = changes
        .into_iter()
        .filter(|(_, changes)| !changes.is_empty())
        .map(|(jar, changes)| Ok((source_of(&jar)?, join_slash(&request.out, &jar), changes)))
        .collect::<Result<_>>()?;
    jobs.par_iter()
        .try_for_each(|(source, target, changes)| jar_rewrite::rewrite(source, target, changes))?;

    Ok(OutputReport {
        out: request.out.display().to_string(),
        injected_jars: jobs.iter().filter(|(_, _, changes)| !changes.additions.is_empty()).count(),
        stamped_plugins: jobs.iter().filter(|(_, _, changes)| changes.descriptor.is_some()).count(),
    })
}

/// The late content of each jar, by its path relative to the home. The rules of the options are the ones of `JarPackager`.
fn plan_changes(
    request: &Request,
    layout: &RuntimeLayout,
    source_of: &(impl Fn(&str) -> Result<PathBuf> + Sync),
) -> Result<BTreeMap<String, JarChanges>> {
    let options = match &request.options {
        Some(directory) => read_searchable_option_index(directory)?,
        None => BTreeMap::new(),
    };
    let stamps = read_stamps_table(&request.plugin_stamps)?;
    let plugins = layout.bundled_plugins()?;
    // The jars are large, so the descriptors are read in parallel.
    let descriptors: Vec<StampedDescriptor> = plugins
        .par_iter()
        .map(|plugin| {
            let Some(facts) = stamps.get(plugin.main_module) else {
                bail!(
                    "the stamps table {} has no line of the bundled plugin {}",
                    request.plugin_stamps.display(),
                    plugin.main_module
                );
            };
            let stamp = facts.stamp(&request.build_number, request.compatible_build_range)?;
            let jar = source_of(plugin.main_jar)?;
            stamped_descriptor(&jar, &stamp).with_context(|| format!("cannot stamp the plugin {}", plugin.main_module))
        })
        .collect::<Result<_>>()?;

    let mut result: BTreeMap<String, JarChanges> = BTreeMap::new();
    let mut inject = |jar: &str, key: &str| {
        let Some((files, directory)) = options.get(key).zip(request.options.as_deref()) else {
            return;
        };
        let additions = &mut result.entry(jar.to_owned()).or_default().additions;
        for file in files {
            if !additions.iter().any(|(name, _)| name == file) {
                additions.push((file.clone(), directory.join(file)));
            }
        }
    };
    for entry in layout.core_modules()? {
        if entry.module == request.application_info_module {
            inject(entry.jar, CORE_PLUGIN_ID);
        }
    }
    for (plugin, descriptor) in plugins.iter().zip(&descriptors) {
        inject(plugin.main_jar, &descriptor.plugin_id);
        for entry in &plugin.content_modules {
            inject(entry.jar, entry.module);
        }
    }
    for (plugin, descriptor) in plugins.iter().zip(descriptors) {
        let changes = result.entry(plugin.main_jar.to_owned()).or_default();
        if changes.descriptor.replace(descriptor.text).is_some() {
            bail!(
                "{} is the main jar of two plugins, and one is {}",
                plugin.main_jar,
                plugin.main_module
            );
        }
    }
    Ok(result)
}

struct StampedDescriptor {
    plugin_id: String,
    text: String,
}

/// The descriptor of the main jar `jar` with `stamp`, and the id of the plugin.
fn stamped_descriptor(jar: &Path, stamp: &VersionStamp) -> Result<StampedDescriptor> {
    let archive = Jar::open(jar).with_context(|| format!("cannot open {}", jar.display()))?;
    let Some(entry) = archive.entries().find(|entry| entry.name == PLUGIN_XML_ENTRY) else {
        bail!("The main module jar {} has no {PLUGIN_XML_ENTRY}", jar.display());
    };
    let at_entry = || format!("{PLUGIN_XML_ENTRY} of {}", jar.display());
    let bytes = archive.data(&entry).with_context(at_entry)?;
    let text = std::str::from_utf8(&bytes).with_context(at_entry)?;
    let (text, root) = stamp_descriptor(text, stamp).with_context(at_entry)?;
    let plugin_id = child_text(&root, "id")
        .or_else(|| child_text(&root, "name"))
        .with_context(|| format!("{} has no id and no name", at_entry()))?;
    Ok(StampedDescriptor { plugin_id, text })
}

fn read_searchable_option_index(options_dir: &Path) -> Result<BTreeMap<String, Vec<String>>> {
    let path = options_dir.join("content.json");
    let text = fs::read_to_string(&path).with_context(|| format!("cannot read {}", path.display()))?;
    let raw: BTreeMap<String, Vec<ContentItem>> =
        serde_json::from_str(&text).with_context(|| format!("{} is not a searchable options index", path.display()))?;
    Ok(raw
        .into_iter()
        .map(|(key, items)| (key, items.into_iter().map(|item| item.file).collect()))
        .collect())
}

fn copy_base_tree(base: &Path, out: &Path) -> Result<()> {
    for entry in WalkDir::new(base).min_depth(1).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", base.display()))?;
        if !entry.path().is_file() {
            continue;
        }
        let relative = entry
            .path()
            .strip_prefix(base)
            .with_context(|| format!("cannot relativize {}", entry.path().display()))?;
        let target = out.join(relative);
        if target.exists() {
            bail!("two base trees both provide {}", relative.display());
        }
        if let Some(parent) = target.parent() {
            fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
        }
        fs::copy(entry.path(), &target).with_context(|| format!("cannot copy {} to {}", entry.path().display(), target.display()))?;
    }
    Ok(())
}

#[cfg(test)]
pub(crate) mod tests;
