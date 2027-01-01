// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Extracts one or more archives into a directory tree and writes its `filemeta` inventory.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io::{BufReader, Read as _, Write as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, anyhow, bail};
use javaglob::JavaGlob;
use serde::Deserialize;
use zip::ZipArchive;

use crate::archive::{EntryKind, LayoutArchive};
use crate::deps_json::{self, DepsJson};

#[derive(Debug, Default, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct Spec {
    pub(crate) items: Vec<ArchiveItem>,
    /// The files that no archive gives.
    #[serde(default)]
    pub(crate) files: Vec<ExtraFile>,
    #[serde(default)]
    pub(crate) deps_json: Option<DepsJson>,
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct ExtraFile {
    pub(crate) source: String,
    pub(crate) destination: String,
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct ArchiveItem {
    pub(crate) archive: String,
    #[serde(default)]
    pub(crate) destination: String,
    #[serde(default)]
    pub(crate) mode: u32,
    #[serde(default)]
    pub(crate) strip_components: u32,
    #[serde(default)]
    pub(crate) includes: Vec<String>,
    #[serde(default)]
    pub(crate) executables: Vec<String>,
    #[serde(default)]
    pub(crate) mappings: Vec<Mapping>,
    #[serde(default)]
    pub(crate) overlay: Option<String>,
    /// Points each link of the archive to the place that its target resolves to, when the target goes through another link.
    /// A component refuses such a link, and the frameworks of macOS have them.
    #[serde(default)]
    pub(crate) shorten_links: bool,
    /// Replaces each link of the archive by a copy of its target. An installer of Windows holds no links.
    #[serde(default)]
    pub(crate) copy_links: bool,
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct Mapping {
    #[serde(default)]
    pub(crate) pattern: String,
    #[serde(default)]
    pub(crate) strip_components: u32,
    #[serde(default)]
    pub(crate) destination: String,
}

#[derive(Clone, Debug, PartialEq, Eq)]
enum TreeNode {
    Directory,
    File { executable: bool },
    Symlink(String),
}

impl TreeNode {
    const fn kind(&self) -> &'static str {
        match self {
            Self::Directory => "directory",
            Self::File { .. } => "file",
            Self::Symlink(_) => "symlink",
        }
    }
}

struct IncludeRule {
    matcher: JavaGlob,
    exclude: bool,
}

const fn has_executable_bit(mode: u32) -> bool {
    mode & 0o111 != 0
}

fn strip_layout_path(name: &str, components: u32) -> Option<String> {
    let parts: Vec<&str> = name.split('/').collect();
    let components = components as usize;
    (components < parts.len()).then(|| parts[components..].join("/"))
}

fn mapping_pattern(mapping: &Mapping) -> &str {
    if mapping.pattern.is_empty() { "**" } else { &mapping.pattern }
}

fn compile_includes(patterns: &[String]) -> Result<Vec<IncludeRule>> {
    let mut rules = Vec::with_capacity(patterns.len());
    for pattern in patterns {
        let glob = pattern.strip_prefix('!');
        let exclude = glob.is_some();
        let glob = glob.unwrap_or(pattern);
        if glob.is_empty() {
            bail!("invalid include: empty pattern {pattern:?}");
        }
        let matcher = JavaGlob::compile(glob).context("invalid include")?;
        rules.push(IncludeRule { matcher, exclude });
    }
    Ok(rules)
}

fn includes_entry(rules: &[IncludeRule], name: &str) -> bool {
    let mut included = rules.iter().all(|rule| rule.exclude);
    for rule in rules {
        if rule.matcher.matches(name) {
            included = !rule.exclude;
        }
    }
    included
}

fn compile_globs(patterns: &[String], context: &str) -> Result<Vec<JavaGlob>> {
    patterns
        .iter()
        .map(|pattern| JavaGlob::compile(pattern).with_context(|| context.to_owned()))
        .collect()
}

fn normalize_layout_link_target(target: &str) -> String {
    if !target.contains("//") && !target.ends_with('/') {
        return target.to_owned();
    }
    let trimmed = target.trim_end_matches('/');
    if trimmed.is_empty() {
        return "/".to_owned();
    }
    let mut normalized = String::with_capacity(trimmed.len());
    let mut previous = '\0';
    for character in trimmed.chars() {
        if character == '/' && previous == '/' {
            continue;
        }
        normalized.push(character);
        previous = character;
    }
    normalized
}

fn validate_layout_link(name: &str, target: &str) -> Result<()> {
    if target.is_empty() || target.starts_with('/') || target.contains(['\\', ':', '\0', '\r', '\n']) {
        bail!("layout asset link {name:?} escapes its tree: {target}");
    }
    let resolved = distpath::join(&distpath::dir(name), target);
    if resolved == ".." || resolved.starts_with("../") {
        bail!("layout asset link {name:?} escapes its tree: {target}");
    }
    Ok(())
}

/// The target of the link `name` without another link of `links` on its way.
fn shorten_link(name: &str, target: &str, links: &HashMap<String, String>) -> Result<String> {
    const MAX_LINKS: usize = 40;

    let mut resolved: Vec<String> = segments(&distpath::dir(name));
    let mut pending: Vec<String> = segments(target);
    pending.reverse();
    let mut followed = 0;
    while let Some(part) = pending.pop() {
        if part == ".." {
            if resolved.pop().is_none() {
                bail!("layout asset link {name:?} escapes its tree: {target}");
            }
            continue;
        }
        resolved.push(part);
        if let Some(next) = links.get(&resolved.join("/")) {
            followed += 1;
            if followed > MAX_LINKS {
                bail!("layout asset link {name:?} is in a cycle: {target}");
            }
            resolved.pop();
            pending.extend(segments(next).into_iter().rev());
        }
    }
    if followed == 0 {
        return Ok(target.to_owned());
    }
    let base = segments(&distpath::dir(name));
    let common = base.iter().zip(&resolved).take_while(|(first, second)| first == second).count();
    let mut parts = vec!["..".to_owned(); base.len() - common];
    parts.extend_from_slice(&resolved[common..]);
    Ok(if parts.is_empty() { ".".to_owned() } else { parts.join("/") })
}

fn segments(path: &str) -> Vec<String> {
    path.split('/')
        .filter(|part| !part.is_empty() && *part != ".")
        .map(str::to_owned)
        .collect()
}

fn host_path(root: &Path, relative: &str) -> PathBuf {
    let mut path = root.to_path_buf();
    for part in relative.split('/').filter(|part| !part.is_empty() && *part != ".") {
        path.push(part);
    }
    path
}

fn create_symlink(target: &str, link: &Path) -> std::io::Result<()> {
    let target_is_directory =
        cfg!(windows) && fs::metadata(link.parent().unwrap_or(Path::new(".")).join(target)).is_ok_and(|metadata| metadata.is_dir());
    fscopy::symlink(Path::new(target), link, target_is_directory)
}

fn read_overlay(path: &Path) -> Result<HashMap<String, Vec<u8>>> {
    let input = fs::File::open(path).with_context(|| path.display().to_string())?;
    let mut archive = ZipArchive::new(BufReader::new(input)).map_err(|error| anyhow!("{}: {error}", path.display()))?;
    let mut entries = HashMap::with_capacity(archive.len());
    for index in 0..archive.len() {
        let mut entry = archive.by_index(index).map_err(|error| anyhow!("{}: {error}", path.display()))?;
        if entry.is_dir() {
            continue;
        }
        let name = entry.name().map_err(|error| anyhow!("{}: {error}", path.display()))?.into_owned();
        let mut data = Vec::with_capacity(usize::try_from(entry.size()).unwrap_or(0));
        entry
            .read_to_end(&mut data)
            .with_context(|| format!("{}: {name}", path.display()))?;
        entries.insert(name, data);
    }
    Ok(entries)
}

#[derive(Default)]
struct TreePlanner {
    claimed: HashMap<String, TreeNode>,
}

impl TreePlanner {
    fn claim(&mut self, name: &str, node: TreeNode) -> Result<bool> {
        distpath::validate_relative_path(name)?;
        match self.claimed.get(name) {
            None => {
                self.claim_parents(name)?;
                self.claimed.insert(name.to_owned(), node);
                Ok(true)
            }
            Some(previous) if std::mem::discriminant(previous) != std::mem::discriminant(&node) => {
                bail!("layout asset {name:?} conflicts with a {}", previous.kind())
            }
            Some(_) => Ok(false),
        }
    }

    fn claim_parents(&mut self, name: &str) -> Result<()> {
        let mut parent = distpath::dir(name);
        while parent != "." {
            match self.claimed.get(&parent) {
                Some(TreeNode::Directory) => break,
                Some(_) => bail!("layout asset parent {parent:?} is not a directory"),
                None => {
                    let next = distpath::dir(&parent);
                    self.claimed.insert(parent, TreeNode::Directory);
                    parent = next;
                }
            }
        }
        Ok(())
    }

    /// Shortens the links of `names`, see [`ArchiveItem::shorten_links`].
    fn shorten_links(&mut self, names: &[String]) -> Result<()> {
        let links: HashMap<String, String> = self
            .claimed
            .iter()
            .filter_map(|(name, node)| match node {
                TreeNode::Symlink(target) => Some((name.clone(), target.clone())),
                _ => None,
            })
            .collect();
        for name in names {
            if let Some(target) = links.get(name) {
                let short = shorten_link(name, target, &links)?;
                self.claimed.insert(name.clone(), TreeNode::Symlink(short));
            }
        }
        Ok(())
    }

    /// Replaces the links of `names` by their targets, see [`ArchiveItem::copy_links`]. Returns the source and the destination of
    /// each file to copy.
    fn copy_links(&mut self, names: &[String]) -> Result<Vec<(String, String)>> {
        let planned: BTreeMap<String, TreeNode> = self.claimed.iter().map(|(name, node)| (name.clone(), node.clone())).collect();
        let mut copies = Vec::new();
        for name in names {
            if let Some(TreeNode::Symlink(_)) = planned.get(name) {
                self.claimed.remove(name);
                self.copy_node(&planned, name, name, &mut copies)?;
            }
        }
        Ok(copies)
    }

    fn copy_node(
        &mut self,
        planned: &BTreeMap<String, TreeNode>,
        source: &str,
        destination: &str,
        copies: &mut Vec<(String, String)>,
    ) -> Result<()> {
        match planned.get(source) {
            None => bail!("the target {source:?} of the layout asset link {destination:?} is not in its archives"),
            Some(TreeNode::Symlink(target)) => {
                let target = distpath::join(&distpath::dir(source), target);
                if target == "." || format!("{destination}/").starts_with(&format!("{target}/")) {
                    bail!("the target {target:?} of the layout asset link {destination:?} holds the link");
                }
                self.copy_node(planned, &target, destination, copies)
            }
            Some(TreeNode::File { executable }) => {
                self.claimed
                    .insert(destination.to_owned(), TreeNode::File { executable: *executable });
                copies.push((source.to_owned(), destination.to_owned()));
                Ok(())
            }
            Some(TreeNode::Directory) => {
                self.claimed.insert(destination.to_owned(), TreeNode::Directory);
                let prefix = format!("{source}/");
                for name in planned.keys() {
                    if let Some(child) = name.strip_prefix(&prefix)
                        && !child.contains('/')
                    {
                        self.copy_node(planned, name, &format!("{destination}/{child}"), copies)?;
                    }
                }
                Ok(())
            }
        }
    }

    fn into_entries(self) -> Vec<(String, TreeNode)> {
        let mut entries: Vec<(String, TreeNode)> = self.claimed.into_iter().collect();
        entries.sort_by(|(first, _), (second, _)| first.split('/').cmp(second.split('/')));
        entries
    }
}

pub(crate) fn run(spec: &Spec, output_dir: &Path, metadata_file: &Path) -> Result<()> {
    let root_name = output_dir
        .file_name()
        .and_then(|name| name.to_str())
        .filter(|name| !name.is_empty())
        .ok_or_else(|| anyhow!("output directory requires a UTF-8 directory name: {}", output_dir.display()))?;

    let mut archives: HashMap<PathBuf, LayoutArchive> = HashMap::new();
    let mut overlays: HashMap<PathBuf, HashMap<String, Vec<u8>>> = HashMap::new();

    // Pass 1: plan all entries and validate link graph before writing.
    let mut planner = TreePlanner::default();
    let mut long_links: Vec<String> = Vec::new();
    let mut copied_links: Vec<String> = Vec::new();
    let mut selected_mappings: Vec<Option<(usize, JavaGlob)>> = Vec::with_capacity(spec.items.len());
    let mut compiled_includes: Vec<Vec<IncludeRule>> = Vec::with_capacity(spec.items.len());
    let mut compiled_executables: Vec<Vec<JavaGlob>> = Vec::with_capacity(spec.items.len());

    for item in &spec.items {
        if item.mode > 0o777 {
            bail!("invalid mode {:o}", item.mode);
        }
        if !item.destination.is_empty() {
            distpath::validate_relative_path(&item.destination)?;
        }
        let includes = compile_includes(&item.includes)?;
        let executables = compile_globs(&item.executables, "invalid executable pattern")?;
        for mapping in &item.mappings {
            if !mapping.destination.is_empty() {
                distpath::validate_relative_path(&mapping.destination)?;
            }
            JavaGlob::compile(mapping_pattern(mapping)).context("invalid mapping pattern")?;
        }
        let file = PathBuf::from(&item.archive);
        let archive = match archives.entry(file.clone()) {
            std::collections::hash_map::Entry::Occupied(entry) => entry.into_mut(),
            std::collections::hash_map::Entry::Vacant(entry) => entry.insert(LayoutArchive::open(&file)?),
        };
        let mut selected = None;
        if !item.mappings.is_empty() {
            let mut names = Vec::new();
            archive.visit(&mut |entry| {
                if let Some(stripped) = strip_layout_path(&entry.name, item.strip_components)
                    && includes_entry(&includes, &stripped)
                {
                    names.push(stripped);
                }
                Ok(())
            })?;
            for (index, mapping) in item.mappings.iter().enumerate() {
                let candidate = JavaGlob::compile(mapping_pattern(mapping))?;
                if names.iter().any(|name| candidate.matches(name)) {
                    selected = Some((index, candidate));
                    break;
                }
            }
        }
        let rejects_duplicates = archive.rejects_duplicates();
        let mut seen = HashSet::new();
        archive.visit(&mut |entry| {
            let Some(stripped) = strip_layout_path(&entry.name, item.strip_components) else {
                return Ok(());
            };
            if !includes_entry(&includes, &stripped) {
                return Ok(());
            }
            let mapped = if item.mappings.is_empty() {
                stripped.clone()
            } else {
                let Some((index, matcher)) = &selected else {
                    return Ok(());
                };
                if !matcher.matches(&stripped) {
                    return Ok(());
                }
                let mapping = &item.mappings[*index];
                let Some(remainder) = strip_layout_path(&stripped, mapping.strip_components) else {
                    return Ok(());
                };
                distpath::join(&mapping.destination, &remainder)
            };
            let target = distpath::join(&item.destination, &mapped);
            if rejects_duplicates && !seen.insert(target.clone()) {
                bail!("duplicate archive destination {target:?} in {}", file.display());
            }
            let mode = if item.mode == 0 { entry.mode } else { item.mode };
            match entry.kind {
                EntryKind::Directory => {
                    if !target.is_empty() {
                        planner.claim(&target, TreeNode::Directory)?;
                    }
                }
                EntryKind::File => {
                    let executable = has_executable_bit(mode) || executables.iter().any(|matcher| matcher.matches(&stripped));
                    planner.claim(&target, TreeNode::File { executable })?;
                }
                EntryKind::Symlink => {
                    let link_target = normalize_layout_link_target(&entry.target);
                    validate_layout_link(&target, &link_target)?;
                    if planner.claim(&target, TreeNode::Symlink(link_target))? {
                        // Without the short links, a copy cannot find a target that goes through another link.
                        if item.shorten_links || item.copy_links {
                            long_links.push(target.clone());
                        }
                        if item.copy_links {
                            copied_links.push(target);
                        }
                    }
                }
            }
            Ok(())
        })?;
        selected_mappings.push(selected);
        compiled_includes.push(includes);
        compiled_executables.push(executables);
    }

    for file in &spec.files {
        if !planner.claim(&file.destination, TreeNode::File { executable: false })? {
            bail!("an archive also gives {:?}", file.destination);
        }
    }

    planner.shorten_links(&long_links)?;
    let copies = planner.copy_links(&copied_links)?;
    let entries = planner.into_entries();
    let mut directories_map: BTreeMap<String, bool> = BTreeMap::from([(".".to_owned(), true)]);
    let mut links_map: BTreeMap<String, String> = BTreeMap::new();
    for (name, node) in &entries {
        directories_map.insert(name.clone(), matches!(node, TreeNode::Directory));
        if let TreeNode::Symlink(target) = node {
            links_map.insert(name.clone(), target.clone());
        }
    }
    distpath::validate_links(&links_map)?;
    distpath::validate_link_graph(&directories_map, &links_map)?;

    // Pass 2: create directories, write files, create symlinks, write inventory.
    fs::create_dir_all(output_dir).with_context(|| output_dir.display().to_string())?;
    for (name, node) in &entries {
        if matches!(node, TreeNode::Directory) {
            let dir_path = host_path(output_dir, name);
            fs::create_dir_all(&dir_path).with_context(|| dir_path.display().to_string())?;
        }
    }

    let mut written_files: HashSet<String> = HashSet::new();
    for (item_index, item) in spec.items.iter().enumerate() {
        let file = PathBuf::from(&item.archive);
        let overlay = match &item.overlay {
            Some(path) => {
                let overlay_path = PathBuf::from(path);
                let data = match overlays.entry(overlay_path.clone()) {
                    std::collections::hash_map::Entry::Occupied(entry) => entry.into_mut(),
                    std::collections::hash_map::Entry::Vacant(entry) => entry.insert(read_overlay(&overlay_path)?),
                };
                Some(&*data)
            }
            None => None,
        };
        let archive = archives.get_mut(&file).expect("archive opened in pass 1");
        let includes = &compiled_includes[item_index];
        let executables = &compiled_executables[item_index];
        let selected = &selected_mappings[item_index];
        archive.visit(&mut |entry| {
            if entry.kind != EntryKind::File {
                return Ok(());
            }
            let Some(stripped) = strip_layout_path(&entry.name, item.strip_components) else {
                return Ok(());
            };
            if !includes_entry(includes, &stripped) {
                return Ok(());
            }
            let mapped = if item.mappings.is_empty() {
                stripped.clone()
            } else {
                let Some((index, matcher)) = selected else {
                    return Ok(());
                };
                if !matcher.matches(&stripped) {
                    return Ok(());
                }
                let mapping = &item.mappings[*index];
                let Some(remainder) = strip_layout_path(&stripped, mapping.strip_components) else {
                    return Ok(());
                };
                distpath::join(&mapping.destination, &remainder)
            };
            let target = distpath::join(&item.destination, &mapped);
            if !written_files.insert(target.clone()) {
                return Ok(());
            }
            let mode = if item.mode == 0 { entry.mode } else { item.mode };
            let executable = has_executable_bit(mode) || executables.iter().any(|matcher| matcher.matches(&stripped));
            let destination = host_path(output_dir, &target);
            let bytes = match overlay.and_then(|map| map.get(&entry.name)) {
                Some(signed) => signed.as_slice().to_vec(),
                None => entry.content().with_context(|| format!("{}: {}", file.display(), entry.name))?,
            };
            let mut out = fs::File::create_new(&destination).with_context(|| destination.display().to_string())?;
            out.write_all(&bytes).with_context(|| destination.display().to_string())?;
            fscopy::set_mode(&destination, filemeta::file_mode(executable))?;
            Ok(())
        })?;
    }

    for (source, destination) in &copies {
        let destination = host_path(output_dir, destination);
        fs::copy(host_path(output_dir, source), &destination).with_context(|| destination.display().to_string())?;
    }

    for file in &spec.files {
        let destination = host_path(output_dir, &file.destination);
        fs::copy(&file.source, &destination).with_context(|| file.source.clone())?;
        fscopy::set_mode(&destination, filemeta::file_mode(false))?;
    }
    if let Some(deps_json) = &spec.deps_json {
        deps_json::patch(deps_json, output_dir)?;
    }

    let mut inventory = Vec::with_capacity(entries.len() + 1);
    let mut root_entry = filemeta::inspect(output_dir, root_name)?;
    root_entry.mode = filemeta::DIRECTORY_MODE;
    inventory.push(root_entry);

    for (name, node) in &entries {
        let relative = format!("{root_name}/{name}");
        let destination = host_path(output_dir, name);
        match node {
            TreeNode::Directory => {
                fscopy::set_mode(&destination, filemeta::DIRECTORY_MODE)?;
                let mut entry = filemeta::inspect(&destination, &relative)?;
                entry.mode = filemeta::DIRECTORY_MODE;
                inventory.push(entry);
            }
            TreeNode::File { executable } => {
                let mut entry = filemeta::inspect(&destination, &relative)?;
                entry.mode = filemeta::file_mode(*executable);
                entry.executable = *executable;
                inventory.push(entry);
            }
            TreeNode::Symlink(target) => {
                create_symlink(target, &destination).with_context(|| destination.display().to_string())?;
                inventory.push(filemeta::inspect(&destination, &relative)?);
            }
        }
    }

    filemeta::write(metadata_file, &inventory)?;
    fscopy::set_mode(metadata_file, 0o644)?;
    Ok(())
}
