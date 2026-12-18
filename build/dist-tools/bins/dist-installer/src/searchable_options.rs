// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Injects searchable options into the jars of an IDE distribution, writing a replacement tree for `intellij_components_dist`.
//!
//! Matches `SearchableOptionsInjectorMain.kt` and `SearchableOptionsInjector.kt`: reads `content.json` from `--options`,
//! the runtime module repository layout from `--layout`, resolves jars from either `--home` (a composed export) or
//! `--home-spec` (a local launch's `local-layout.json` and runfile maps), copies any `--base` trees (such as ZKM
//! outputs) into `--out`, and rewrites each target jar in parallel with `jarpack::Writer` (generating a fresh `__index__`).

use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml;
use jarpack::{Jar, Writer};
use pluginrepo::plugin_repository::child_text;
use rayon::prelude::*;
use serde::{Deserialize, Serialize};
use walkdir::WalkDir;

const BUILT_IN_HELP_MODULE: &str = "intellij.platform.builtInHelp";
const PLUGIN_XML_ENTRY: &str = "META-INF/plugin.xml";

pub(crate) enum HomeInput {
    Directory(PathBuf),
    Spec(PathBuf),
}

pub(crate) struct Request {
    pub(crate) options: PathBuf,
    pub(crate) layout: PathBuf,
    pub(crate) application_info_module: String,
    pub(crate) home: HomeInput,
    pub(crate) bases: Vec<PathBuf>,
    pub(crate) out: PathBuf,
}

#[derive(Debug, Serialize)]
pub(crate) struct OutputReport {
    pub(crate) out: String,
    #[serde(rename = "injectedJars")]
    pub(crate) injected_jars: usize,
}

#[derive(Debug, Deserialize)]
struct ContentItem {
    file: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RuntimeLayout {
    plugins: Vec<RuntimePlugin>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RuntimePlugin {
    descriptor_module: String,
    #[serde(default)]
    additional_frontend_only_plugin: bool,
    entries: Vec<RuntimeEntry>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RuntimeEntry {
    kind: String,
    name: String,
    path: Option<String>,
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
    let index = read_searchable_option_index(&request.options)?;
    let home = HomeLookup::open(&request.home)?;
    let injections = compute_injections(&index, &request.layout, &request.application_info_module, &home)?;

    fs::create_dir_all(&request.out).with_context(|| format!("cannot create {}", request.out.display()))?;
    for base in &request.bases {
        copy_base_tree(base, &request.out)?;
    }

    let jobs: Vec<(String, PathBuf, PathBuf, Vec<String>)> = injections
        .into_iter()
        .map(|(jar_rel, entries)| {
            let target = join_slash(&request.out, &jar_rel);
            let source = if target.exists() { target.clone() } else { home.resolve(&jar_rel)? };
            Ok((jar_rel, source, target, entries))
        })
        .collect::<Result<_>>()?;

    let injected_jars = jobs.len();
    jobs.par_iter()
        .try_for_each(|(_, source, target, entries)| inject_into_jar(source, target, &request.options, entries))?;

    Ok(OutputReport {
        out: request.out.display().to_string(),
        injected_jars,
    })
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

fn compute_injections(
    index: &BTreeMap<String, Vec<String>>,
    layout_path: &Path,
    application_info_module: &str,
    home: &HomeLookup,
) -> Result<BTreeMap<String, Vec<String>>> {
    let text = fs::read_to_string(layout_path).with_context(|| format!("cannot read {}", layout_path.display()))?;
    let layout: RuntimeLayout =
        serde_json::from_str(&text).with_context(|| format!("{} is not a runtime module repository layout", layout_path.display()))?;
    let plugins: Vec<&RuntimePlugin> = layout
        .plugins
        .iter()
        .filter(|plugin| !plugin.additional_frontend_only_plugin)
        .collect();
    if plugins.is_empty() {
        bail!("The layout {} has no plugin", layout_path.display());
    }

    let mut result: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let mut inject = |jar: &str, key: &str| {
        let Some(files) = index.get(key) else {
            return;
        };
        let target = result.entry(jar.to_owned()).or_default();
        for file in files {
            if !target.contains(file) {
                target.push(file.clone());
            }
        }
    };

    for (position, plugin) in plugins.iter().enumerate() {
        let main_module = plugin.descriptor_module.as_str();
        let modules = plugin.entries.iter().filter(|entry| entry.kind == "module");
        if position == 0 {
            for entry in modules {
                if entry.name == application_info_module {
                    let Some(jar) = entry.path.as_deref() else {
                        bail!("An entry of the core plugin {main_module} of {} has no path", layout_path.display());
                    };
                    inject(jar, "com.intellij");
                }
            }
            continue;
        }
        if main_module == BUILT_IN_HELP_MODULE {
            continue;
        }
        for entry in modules {
            let Some(jar) = entry.path.as_deref() else {
                bail!("An entry of the plugin {main_module} of {} has no path", layout_path.display());
            };
            if entry.name == main_module {
                let jar_path = home.resolve(jar)?;
                let plugin_id = read_plugin_id(&jar_path)?;
                inject(jar, &plugin_id);
            } else {
                inject(jar, &entry.name);
            }
        }
    }

    Ok(result)
}

fn read_plugin_id(jar_path: &Path) -> Result<String> {
    let jar = Jar::open(jar_path).with_context(|| format!("cannot open {}", jar_path.display()))?;
    let Some(entry) = jar.entries().find(|entry| entry.name == PLUGIN_XML_ENTRY) else {
        bail!("The main module jar {} has no {PLUGIN_XML_ENTRY}", jar_path.display());
    };
    let bytes = jar
        .data(&entry)
        .with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} of {}", jar_path.display()))?;
    let text = std::str::from_utf8(&bytes).with_context(|| format!("{PLUGIN_XML_ENTRY} of {} is not UTF-8", jar_path.display()))?;
    let root = descriptorxml::read(text).with_context(|| format!("cannot parse {PLUGIN_XML_ENTRY} of {}", jar_path.display()))?;
    child_text(&root, "id")
        .or_else(|| child_text(&root, "name"))
        .map(|value| value.trim().to_owned())
        .filter(|value| !value.is_empty())
        .with_context(|| format!("{PLUGIN_XML_ENTRY} of {} has no id and no name", jar_path.display()))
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

fn inject_into_jar(source: &Path, target: &Path, options_dir: &Path, entries: &[String]) -> Result<()> {
    if entries.is_empty() {
        return Ok(());
    }
    if let Some(parent) = target.parent() {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let entry_names: HashSet<&str> = entries.iter().map(String::as_str).collect();
    let jar = Jar::open(source).with_context(|| format!("cannot open {}", source.display()))?;

    let temp_target = if source == target {
        let mut name = target
            .file_name()
            .map_or_else(std::ffi::OsString::new, std::ffi::OsStr::to_os_string);
        name.push(".tmp");
        Some(target.with_file_name(name))
    } else {
        None
    };
    let write_path = temp_target.as_deref().unwrap_or(target);

    let output = File::create(write_path).with_context(|| format!("cannot create {}", write_path.display()))?;
    let mut writer = Writer::new(output);
    for entry in jar.entries() {
        if entry_names.contains(entry.name) {
            bail!("'{}' is already present in '{}'", entry.name, target.display());
        }
        let data = jar
            .data(&entry)
            .with_context(|| format!("cannot read '{}' of {}", entry.name, source.display()))?;
        writer
            .add(entry.name, &data, entry.crc, true)
            .with_context(|| format!("cannot copy '{}' into {}", entry.name, target.display()))?;
    }
    for file_name in entries {
        let option_path = options_dir.join(file_name);
        let bytes = fs::read(&option_path).with_context(|| format!("cannot read {}", option_path.display()))?;
        writer
            .add(file_name, &bytes, crc32fast::hash(&bytes), true)
            .with_context(|| format!("cannot add '{file_name}' into {}", target.display()))?;
    }
    writer.close().with_context(|| format!("cannot finish {}", write_path.display()))?;
    drop(jar);

    if let Some(temp) = temp_target {
        fs::rename(&temp, target).with_context(|| format!("cannot replace {} with {}", target.display(), temp.display()))?;
    }
    Ok(())
}

#[cfg(test)]
mod tests;
