//! The plugin component spec (`_dev_plugin` in `dev_plugin.bzl`), and its files and classpath record.
//!
//! A copied file can be a tree: one directory artifact that the collector walks when it runs. Each directory of a tree
//! has the mode 0755.
//!
//! The spec can name `executables`: the `java.nio` globs, relative to the plugin directory, of the files that the
//! plugin ships with the executable bit. The collector marks each regular file that a pattern matches, whatever its
//! copy kind. A pattern that matches no regular file of the component fails the run.
//!
//! The spec can name `layout`: the layout file that the descriptor writer wrote for an `ij_plugin` target. A jar of
//! that spec can name its content `module` instead of its `destination`. The layout gives the destination, and a jar of
//! a module that the layout merges into the main jar is not placed. A copied file or tree can state its `mode`, 0644 or
//! 0755, which applies to each regular file.
//!
//! A jar of the spec can state its `members`, the modules and the libraries that it merges. Then the collector writes
//! the runtime layout part of the plugin, see [`PluginComponentSpec::runtime_layout_part`].
//!
//! A spec with a `layout` can name `refusedModules`: the content modules that the product mode refuses, as the bridge
//! of an `ij_plugin` target computes them. The descriptor and the jars are the same for every mode, so only the
//! collector reads the refusals. It does not place the jar of a refused `optional` or `on-demand` module, and the
//! runtime layout part leaves such a module out. A refused module that the main jar merges stays in the part, because
//! its bytes stay in the main jar, as the runtime module repository of the `dev_plugin` states it. A refused
//! `required` or `embedded` module stays, because the plugin cannot load without it. That is
//! `DeclaredContentModule.isOptional` of the generator. A spec without a layout lists only the placed jars, so it names
//! no refusal.

use std::collections::{BTreeMap, HashMap, HashSet};
use std::path::Path;

use anyhow::{Context, bail};
use filemeta::{Entry, EntryType};
use javaglob::JavaGlob;
use pluginlayout::{Layout, Placement};
use serde::{Deserialize, Serialize};

use crate::inventory::{Classpath, SourcedFile};

const SPEC_VERSION: i64 = 1;

/// The spec as the file states it.
#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct SpecFile {
    version: i64,
    plugin_directory: String,
    refused_modules: Option<Vec<String>>,
    descriptor: Option<String>,
    layout: Option<String>,
    jars: Option<Vec<PackedJarFile>>,
    files: Option<Vec<PackedFile>>,
    metadata_trees: Option<Vec<PackedMetadataTree>>,
    empty_dirs: Option<Vec<String>>,
    executables: Option<Vec<String>>,
}

/// One jar of a packed spec as the file states it: its `destination`, or the content `module` whose destination the
/// layout gives.
#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
struct PackedJarFile {
    destination: Option<String>,
    module: Option<String>,
    source: String,
    metadata: String,
    members: Option<Vec<Member>>,
}

/// One jar that a packed plugin places.
#[derive(Debug, Clone)]
pub(crate) struct PackedJar {
    pub(crate) destination: String,
    pub(crate) source: String,
    pub(crate) metadata: String,
    /// The members that the spec states, in merge order. Empty when the spec states none.
    pub(crate) members: Vec<Member>,
    /// The jar of a content module, which the layout places. The runtime layout part marks it reused.
    pub(crate) module_jar: bool,
}

/// One module or one library that a jar merges, in the form of a member of a runtime layout part.
#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize, Serialize)]
#[serde(default, rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Member {
    #[serde(skip_serializing_if = "String::is_empty")]
    pub(crate) module: String,
    /// The label of a library container.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub(crate) library: String,
    /// The files of the library in execution-root form.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(crate) jars: Vec<String>,
}

/// One pre-extracted directory tree with its `filemeta` inventory, such as a `content_module_jar` native tree or an
/// `archive-tree` output.
#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
pub(crate) struct PackedMetadataTree {
    pub(crate) destination: String,
    pub(crate) source: String,
    pub(crate) metadata: String,
    #[serde(default = "default_tree_root")]
    pub(crate) root: String,
    #[serde(default)]
    pub(crate) skip_if_empty: bool,
}

fn default_tree_root() -> String {
    "tree".to_owned()
}

/// One file or one tree that a packed plugin copies. No packer writes metadata for it, so the inventory hashes the
/// source. [`FileMode`] and [`Executables`] of the spec give the executable bit.
#[derive(Debug, Clone, Deserialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct PackedFile {
    pub(crate) destination: String,
    pub(crate) source: String,
    #[serde(default)]
    pub(crate) tree: bool,
    /// The mode of the file, or of each regular file of the tree. `None` is 0644.
    pub(crate) mode: Option<FileMode>,
    /// Whether a copied `lib/<name>.jar` joins the plugin classpath record.
    #[serde(default, rename = "classPath")]
    pub(crate) class_path: bool,
}

/// The two modes of a copied file, as `non_classpath_data` of `ij_plugin_module` states them.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize)]
pub(crate) enum FileMode {
    #[serde(rename = "0644")]
    Regular,
    #[serde(rename = "0755")]
    Executable,
}

/// The `executables` of a spec: each pattern with its compiled glob, in the order of the spec.
#[derive(Debug, Default)]
pub(crate) struct Executables {
    patterns: Vec<(String, JavaGlob)>,
}

impl Executables {
    /// Compiles the patterns. An empty or repeated pattern is a defect of the rule that writes the spec.
    fn compile(patterns: Vec<String>) -> anyhow::Result<Self> {
        let mut compiled: Vec<(String, JavaGlob)> = Vec::with_capacity(patterns.len());
        for pattern in patterns {
            if pattern.trim().is_empty() {
                bail!("an executable pattern requires a value");
            }
            if compiled.iter().any(|(previous, _)| *previous == pattern) {
                bail!("the executable pattern {pattern:?} is stated twice");
            }
            let glob = JavaGlob::compile(&pattern).with_context(|| format!("invalid executable pattern {pattern:?}"))?;
            compiled.push((pattern, glob));
        }
        Ok(Self { patterns: compiled })
    }

    /// Marks each regular file below `plugin_directory` that a pattern matches as executable. The mode of a marked file
    /// is the conventional mode of an executable file. A directory and a link take no mode, so a pattern skips them.
    /// The function fails for the first pattern that matches no regular file.
    fn apply(&self, plugin_directory: &str, files: &mut [SourcedFile]) -> anyhow::Result<()> {
        if self.patterns.is_empty() {
            return Ok(());
        }
        let prefix = format!("{plugin_directory}/");
        let mut matched = vec![false; self.patterns.len()];
        for file in files.iter_mut() {
            let regular = file.metadata.as_ref().is_none_or(|entry| entry.entry_type == EntryType::File);
            let Some(relative) = file.relative_path.strip_prefix(&prefix).filter(|_| regular) else {
                continue;
            };
            let mut executable = false;
            for (index, (_, glob)) in self.patterns.iter().enumerate() {
                if glob.matches(relative) {
                    matched[index] = true;
                    executable = true;
                }
            }
            if executable {
                file.executable = true;
                file.mode = None;
            }
        }
        if let Some(index) = matched.iter().position(|matched| !matched) {
            bail!(
                "the executable pattern {:?} of {plugin_directory} matches no file of the component",
                self.patterns[index].0
            );
        }
        Ok(())
    }
}

#[derive(Debug)]
pub(crate) struct PluginComponentSpec {
    pub(crate) plugin_directory: String,
    pub(crate) descriptor: String,
    /// The layout file that gave the destination of a module jar, an input of the overlap checks.
    pub(crate) layout: Option<String>,
    pub(crate) jars: Vec<PackedJar>,
    pub(crate) files: Vec<PackedFile>,
    pub(crate) metadata_trees: Vec<PackedMetadataTree>,
    pub(crate) empty_dirs: Vec<String>,
    pub(crate) executables: Executables,
    /// The descriptor module of the layout and the content modules that the layout merges into its main jar.
    pub(crate) main_jar_merge: Option<(String, Vec<String>)>,
}

/// The runtime layout part of a packed plugin, the part format of `runtime-layout`.
#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct RuntimeLayoutPart<'a> {
    descriptor_module: &'a str,
    directory: &'a str,
    order: &'static str,
    descriptor: &'a str,
    jars: Vec<PartJar<'a>>,
}

#[derive(Debug, Serialize)]
struct PartJar<'a> {
    destination: &'a str,
    members: Vec<Member>,
    #[serde(skip_serializing_if = "std::ops::Not::not")]
    reused: bool,
}

impl PluginComponentSpec {
    /// The runtime layout part: the jars in spec order, each with its members. The main jar takes the content modules
    /// that the layout merges into it, after its stated members. A jar of a content module is reused, because the
    /// run time places it by the `<content>` order. `descriptor_module` is the `--kind` of the component.
    pub(crate) fn runtime_layout_part(&self, descriptor_module: &str) -> anyhow::Result<Vec<u8>> {
        let mut jars = Vec::with_capacity(self.jars.len());
        let main_jar = self
            .main_jar_merge
            .as_ref()
            .map(|(module, merged)| (pluginlayout::main_jar_destination(module), merged));
        let mut merged_placed = false;
        for jar in &self.jars {
            if jar.members.is_empty() {
                bail!(
                    "the jar {} states no members, and the runtime layout part needs them",
                    jar.destination
                );
            }
            let mut members = jar.members.clone();
            if let Some((destination, merged)) = &main_jar
                && *destination == jar.destination
            {
                members.extend(merged.iter().map(|module| Member {
                    module: module.clone(),
                    ..Member::default()
                }));
                merged_placed = true;
            }
            jars.push(PartJar {
                destination: &jar.destination,
                members,
                reused: jar.module_jar,
            });
        }
        if let Some((destination, merged)) = &main_jar
            && !merged.is_empty()
            && !merged_placed
        {
            bail!("the layout merges content modules into {destination}, and the spec places no such jar");
        }
        let part = RuntimeLayoutPart {
            descriptor_module,
            directory: &self.plugin_directory,
            order: "plugin",
            descriptor: &self.descriptor,
            jars,
        };
        let mut text = serde_json::to_vec(&part)?;
        text.push(b'\n');
        Ok(text)
    }
    /// Reads the spec and checks every declared path against the other paths and the outputs.
    pub(crate) fn read(file: &str, outputs: &Outputs<'_>) -> anyhow::Result<Self> {
        let data = std::fs::read(file).with_context(|| format!("read {file}"))?;
        let spec: SpecFile = serde_json::from_slice(&data).with_context(|| format!("parse {file}"))?;
        if spec.version != SPEC_VERSION {
            bail!("unsupported packed plugin component version: {}", spec.version);
        }
        validate_plugin_directory(&spec.plugin_directory)?;
        let Some(jar_files) = spec.jars else {
            bail!("a packed plugin component requires jars");
        };
        let layout = match &spec.layout {
            Some(layout) => Some(Layout::read(Path::new(layout))?),
            None => None,
        };
        let refused = match (spec.refused_modules, &layout) {
            (None, _) => HashSet::new(),
            (Some(_), None) => bail!("a packed plugin component names refused modules only with a layout"),
            (Some(modules), Some(layout)) => dropped_modules(refused_modules(modules)?, layout)?,
        };
        let jars = packed_jars(jar_files, layout.as_ref(), &refused)?;
        let states_members = jars.iter().any(|jar| !jar.members.is_empty());
        if states_members != outputs.runtime_layout_part.is_some() {
            bail!("the jars of the spec state their members exactly when the run writes --runtime-layout-part");
        }
        let main_jar_merge = layout.as_ref().map(|layout| {
            (
                layout.descriptor_module.clone(),
                layout.main_jar_modules().map(str::to_owned).collect(),
            )
        });
        let spec = Self {
            plugin_directory: spec.plugin_directory,
            descriptor: spec.descriptor.unwrap_or_default(),
            layout: spec.layout,
            jars,
            files: spec.files.unwrap_or_default(),
            metadata_trees: spec.metadata_trees.unwrap_or_default(),
            empty_dirs: spec.empty_dirs.unwrap_or_default(),
            executables: Executables::compile(spec.executables.unwrap_or_default())?,
            main_jar_merge,
        };
        for copied in &spec.files {
            if copied.tree && copied.class_path {
                bail!("copied tree {} must not set classPath", copied.destination);
            }
        }
        if spec.jars.is_empty()
            && !spec
                .files
                .iter()
                .any(|copied| copied.class_path && is_plugin_lib_jar(&copied.destination))
        {
            bail!("a packed plugin component requires at least one jar");
        }
        let mut metadata = vec![file, spec.descriptor.as_str()];
        metadata.extend(spec.layout.as_deref());
        let mut payload = Vec::with_capacity(spec.jars.len() + spec.files.len() + spec.metadata_trees.len());
        let mut destinations = Vec::with_capacity(spec.jars.len() + spec.files.len() + spec.empty_dirs.len());
        for jar in &spec.jars {
            destinations.push(jar.destination.as_str());
            metadata.push(&jar.metadata);
            payload.push(jar.source.as_str());
        }
        for copied in &spec.files {
            destinations.push(copied.destination.as_str());
            payload.push(copied.source.as_str());
        }
        for empty_dir in &spec.empty_dirs {
            destinations.push(empty_dir.as_str());
        }
        for tree in &spec.metadata_trees {
            if !tree.destination.is_empty() {
                distpath::validate_path(&tree.destination)?;
            }
            metadata.push(&tree.metadata);
            payload.push(&tree.source);
        }
        validate_packed_destinations(&destinations)?;
        validate_artifact_paths(outputs, &metadata, &payload)?;
        Ok(spec)
    }

    /// The files of the component and the classpath record of the plugin.
    pub(crate) fn collect(&self, parent: &trace::Span) -> anyhow::Result<(Vec<SourcedFile>, Vec<u8>)> {
        let files = in_span(&parent.child("collect packed plugin jars"), || {
            let mut files = collect_packed(self)?;
            self.executables.apply(&self.plugin_directory, &mut files)?;
            Ok(files)
        })?;
        let descriptor = std::fs::read(&self.descriptor).with_context(|| format!("read {}", self.descriptor))?;
        let classpath = crate::plugin_classpath::component_record(&self.plugin_directory, &descriptor, &files)?;
        Ok((files, classpath))
    }
}

/// The paths that the collector writes. No input may overlap one of them.
pub(crate) struct Outputs<'a> {
    pub(crate) manifest: &'a str,
    pub(crate) classpath: &'a str,
    pub(crate) trace_file: Option<&'a str>,
    pub(crate) runtime_layout_part: Option<&'a str>,
}

/// The refused modules that the component drops: the `optional` and `on-demand` content modules of the layout. Every
/// refused module must be a content module of the layout, so a stale refusal fails.
fn dropped_modules(refused: HashSet<String>, layout: &Layout) -> anyhow::Result<HashSet<String>> {
    let mut stale: Vec<&str> = refused
        .iter()
        .map(String::as_str)
        .filter(|module| layout.module(module).is_none())
        .collect();
    if !stale.is_empty() {
        stale.sort_unstable();
        bail!(
            "the spec refuses the modules [{}], and the layout has no such module",
            stale.join(", ")
        );
    }
    Ok(refused
        .into_iter()
        .filter(|module| layout.module(module).is_some_and(|module| module.loading.is_optional()))
        .collect())
}

/// The jars that a packed plugin places, in spec order. A jar of a content module takes its destination from the
/// layout, and a jar of a module that merges into the main jar or that the mode drops is not placed. Each jar states
/// its destination or its module, and a module jar needs a layout.
fn packed_jars(files: Vec<PackedJarFile>, layout: Option<&Layout>, dropped: &HashSet<String>) -> anyhow::Result<Vec<PackedJar>> {
    let mut jars = Vec::with_capacity(files.len());
    let mut module_jars = 0;
    for file in files {
        let members = file.members.unwrap_or_default();
        for member in &members {
            if member.module.is_empty() == member.library.is_empty() {
                bail!("a member of the jar {} must name one module or one library", file.source);
            }
            if !member.module.is_empty() && !member.jars.is_empty() {
                bail!("the module {} of the jar {} states library jars", member.module, file.source);
            }
        }
        let module_jar = file.module.is_some();
        let destination = match (file.destination, file.module) {
            (Some(destination), None) => destination,
            (None, Some(module)) => {
                module_jars += 1;
                let Some(layout) = layout else {
                    bail!("the jar {} names the module {module}, and the spec names no layout", file.source);
                };
                let Some(content_module) = layout.module(&module) else {
                    bail!(
                        "the jar {} names the module {module}, and the layout has no such content module",
                        file.source
                    );
                };
                if dropped.contains(&module) {
                    continue;
                }
                match &content_module.placement {
                    Placement::Jar(destination) => destination.clone(),
                    Placement::MainJar => continue,
                }
            }
            _ => bail!("the jar {} must state exactly one of destination and module", file.source),
        };
        jars.push(PackedJar {
            destination,
            source: file.source,
            metadata: file.metadata,
            members,
            module_jar,
        });
    }
    if layout.is_some() && module_jars == 0 {
        bail!("the spec names a layout, and no jar names a module");
    }
    Ok(jars)
}

/// Runs `collect` in `span`, records the byte count 0 and the file count, and marks the span as failed on an error.
fn in_span(span: &trace::Span, collect: impl FnOnce() -> anyhow::Result<Vec<SourcedFile>>) -> anyhow::Result<Vec<SourcedFile>> {
    span.tag("byteCount", 0i64);
    let result = collect();
    match &result {
        Ok(files) => span.tag("fileCount", files.len()),
        Err(error) => span.fail(&format_args!("{error:#}")),
    }
    result
}

/// The refused modules of a prepared spec as a set. The rule writes the list of the descriptor leaf, so a repeated or
/// an empty name is a defect of the producer.
fn refused_modules(modules: Vec<String>) -> anyhow::Result<HashSet<String>> {
    let mut refused = HashSet::with_capacity(modules.len());
    for module in modules {
        if module.trim().is_empty() {
            bail!("a refused module requires a name");
        }
        if !refused.insert(module.clone()) {
            bail!("refused module {module:?} is named twice");
        }
    }
    Ok(refused)
}

fn validate_plugin_directory(plugin_directory: &str) -> anyhow::Result<()> {
    let valid = distpath::validate_path(plugin_directory).is_ok()
        && plugin_directory.starts_with("plugins/")
        && plugin_directory.matches('/').count() == 1;
    if !valid {
        bail!("pluginDirectory must name plugins/<directory>: {plugin_directory:?}");
    }
    Ok(())
}

/// Checks that every declared path is safe, and that no metadata input, payload artifact or output overlaps another.
///
/// Two paths overlap when one is the other or holds it. A path is absolute in the check when any declared path is
/// absolute, as in [`overlap`]. Each error names the first overlapping path in declaration order.
fn validate_artifact_paths(outputs: &Outputs<'_>, metadata: &[&str], payload: &[&str]) -> anyhow::Result<()> {
    let mut output_paths = vec![outputs.manifest, outputs.classpath];
    output_paths.extend(outputs.trace_file);
    output_paths.extend(outputs.runtime_layout_part);
    for path in metadata.iter().chain(payload).chain(&output_paths) {
        validate_declared_artifact_path(path)?;
    }
    let absolute = metadata
        .iter()
        .chain(payload)
        .chain(&output_paths)
        .any(|path| path.starts_with('/'));
    let identity = |path: &str| distpath::path_identity(&source_identity_path(path, if absolute { "/" } else { "" })?);
    let payload_index = PathIndex::new(payload, &identity)?;
    for source in metadata {
        if let Some(index) = payload_index.first_overlap(&identity(source)?) {
            bail!("metadata input {source} overlaps payload artifact {}", payload[index]);
        }
    }
    let metadata_index = PathIndex::new(metadata, &identity)?;
    let output_index = PathIndex::new(&output_paths, &identity)?;
    for (index, destination) in output_paths.iter().enumerate() {
        let destination_identity = identity(destination)?;
        let source = metadata_index
            .first_overlap(&destination_identity)
            .map(|source| metadata[source])
            .or_else(|| {
                output_index
                    .first_overlap(&destination_identity)
                    .filter(|&output| output < index)
                    .map(|output| output_paths[output])
            });
        if let Some(source) = source {
            bail!("output {destination} conflicts with metadata path {source}");
        }
        if let Some(artifact) = payload_index.first_overlap(&destination_identity) {
            bail!("output {destination} overlaps payload artifact {}", payload[artifact]);
        }
    }
    Ok(())
}

/// The declared paths of one kind by [`distpath::path_identity`], for the overlap checks of
/// [`validate_artifact_paths`] without a loop over each pair. A value is the index of the first path in declaration
/// order.
struct PathIndex {
    /// The identity of each path.
    paths: HashMap<String, usize>,
    /// The identity of each directory that holds a path.
    holders: HashMap<String, usize>,
}

impl PathIndex {
    fn new(paths: &[&str], identity: &dyn Fn(&str) -> anyhow::Result<String>) -> anyhow::Result<Self> {
        let mut index = Self {
            paths: HashMap::with_capacity(paths.len()),
            holders: HashMap::new(),
        };
        for (position, path) in paths.iter().enumerate() {
            let path = identity(path)?;
            let mut current = path.as_str();
            while let Some((parent, _)) = current.rsplit_once('/') {
                index.holders.entry(parent.to_owned()).or_insert(position);
                current = parent;
            }
            index.paths.entry(path).or_insert(position);
        }
        Ok(index)
    }

    /// The first path that is the path of `identity`, holds it, or lies below it.
    fn first_overlap(&self, identity: &str) -> Option<usize> {
        let mut first = [self.paths.get(identity), self.holders.get(identity)]
            .into_iter()
            .flatten()
            .min()
            .copied();
        let mut current = identity;
        while let Some((parent, _)) = current.rsplit_once('/') {
            if let Some(&position) = self.paths.get(parent) {
                first = Some(first.map_or(position, |first| first.min(position)));
            }
            current = parent;
        }
        first
    }
}

/// Accepts a path in slash form, relative or absolute, with no empty, `.` or `..` name. Bazel declares every path in
/// slash form, so a backslash is a defect.
fn validate_declared_artifact_path(path: &str) -> anyhow::Result<()> {
    let names = path.strip_prefix('/').unwrap_or(path);
    let invalid = path.trim().is_empty()
        || path.contains(['\\', '\0', '\r', '\n'])
        || names.split('/').any(|name| name.is_empty() || name == "." || name == "..");
    if invalid {
        bail!("invalid declared artifact path: {path:?}");
    }
    Ok(())
}

fn source_identity_path(path: &str, other: &str) -> anyhow::Result<String> {
    if !path.starts_with('/') && !other.starts_with('/') {
        return Ok(path.to_owned());
    }
    let absolute = std::path::absolute(component::paths::from_slash(path).as_ref()).with_context(|| format!("make {path} absolute"))?;
    Ok(component::paths::to_slash(&absolute.to_string_lossy()).into_owned())
}

/// Refuses two destinations with one identity, two spellings of one directory, and a destination below another.
/// Every destination of a packed plugin names a file, so a destination that holds another is always a conflict.
fn validate_packed_destinations(destinations: &[&str]) -> anyhow::Result<()> {
    let mut owned = HashSet::with_capacity(destinations.len());
    let mut spellings: HashMap<String, &str> = HashMap::with_capacity(destinations.len());
    for destination in destinations {
        distpath::validate_path(destination)?;
        let identity = distpath::path_identity(destination)?;
        if !owned.insert(identity.clone()) {
            bail!("conflicting plugin destinations: {} and {destination}", spellings[&identity]);
        }
        let mut prefix = *destination;
        loop {
            let identity = distpath::path_identity(prefix)?;
            if let Some(previous) = spellings.insert(identity, prefix)
                && previous != prefix
            {
                bail!("conflicting plugin destinations: {previous} and {prefix}");
            }
            match prefix.rsplit_once('/') {
                Some((parent, _)) => prefix = parent,
                None => break,
            }
        }
    }
    for destination in destinations {
        let mut current = *destination;
        while let Some((parent, _)) = current.rsplit_once('/') {
            if owned.contains(&distpath::path_identity(parent)?) {
                bail!("conflicting plugin destinations: {parent} contains {destination}");
            }
            current = parent;
        }
    }
    Ok(())
}

/// The destination in the distribution. Every asset is below the plugin directory, also the native tree of a reused
/// jar.
fn component_destination(plugin_directory: &str, destination: &str) -> String {
    format!("{plugin_directory}/{destination}")
}

/// Tells if a plugin-relative destination is `lib/<name>.jar`, the shape that the plugin classpath lists.
fn is_plugin_lib_jar(destination: &str) -> bool {
    destination.starts_with("lib/") && destination.matches('/').count() == 1 && destination.ends_with(".jar")
}

/// The entries of `inventory` at and below `root`, an empty root for the plugin root. The collector checks the link
/// graph of the packer a second time, because it does not trust the producer.
fn tree_inventory(root: &str, inventory: &[Entry]) -> anyhow::Result<Vec<Entry>> {
    let mut owned = Vec::new();
    let mut directories: BTreeMap<String, bool> = BTreeMap::new();
    let mut links: BTreeMap<String, String> = BTreeMap::new();
    if root.is_empty() {
        directories.insert(".".to_owned(), true);
    }
    let prefix = format!("{root}/");
    for entry in inventory {
        let name = if root.is_empty() {
            entry.relative_path.clone()
        } else if entry.relative_path == root {
            ".".to_owned()
        } else if let Some(name) = entry.relative_path.strip_prefix(&prefix) {
            name.to_owned()
        } else {
            continue;
        };
        owned.push(entry.clone());
        directories.insert(name.clone(), entry.entry_type == EntryType::Directory);
        if entry.entry_type == EntryType::Symlink {
            links.insert(name, entry.symlink_target.clone());
        }
    }
    if !root.is_empty() && directories.get(".") != Some(&true) {
        if owned.is_empty() {
            return Ok(owned);
        }
        bail!("tree {root} requires root directory metadata");
    }
    distpath::validate_links(&links)?;
    distpath::validate_link_graph(&directories, &links)?;
    Ok(owned)
}

/// A file of a tree. A link keeps no mode, so the inventory records its target only.
fn tree_file(source: String, relative_path: String, entry: &Entry) -> SourcedFile {
    SourcedFile {
        source: source.into(),
        mode: (entry.entry_type != EntryType::Symlink).then_some(entry.mode),
        metadata: Some(entry.clone()),
        ..SourcedFile::new("", relative_path)
    }
}

/// The files of a packed plugin: its jars in declared order, then its copied files, empty dirs and metadata trees.
fn collect_packed(spec: &PluginComponentSpec) -> anyhow::Result<Vec<SourcedFile>> {
    let mut files = Vec::with_capacity(spec.jars.len() + spec.files.len());
    for jar in &spec.jars {
        let entry = read_packed_jar_metadata(jar)?;
        files.push(SourcedFile {
            mode: Some(entry.mode),
            metadata: Some(entry),
            classpath: if is_plugin_lib_jar(&jar.destination) {
                Classpath::Plugin
            } else {
                Classpath::None
            },
            ..SourcedFile::new(&jar.source, format!("{}/{}", spec.plugin_directory, jar.destination))
        });
    }
    collect_copied_files(&spec.plugin_directory, &spec.files, &mut files)?;
    for empty_dir in &spec.empty_dirs {
        let destination = component_destination(&spec.plugin_directory, empty_dir);
        files.push(CopiedTree::directory("", &destination));
    }
    for tree in &spec.metadata_trees {
        if tree.source.rsplit('/').next() != Some(tree.root.as_str()) {
            bail!("metadata tree {} is not named {}", tree.source, tree.root);
        }
        let inventory = filemeta::read(Path::new(&tree.metadata))?;
        let mut entries = tree_inventory(&tree.root, &inventory)?;
        if tree.skip_if_empty && entries.len() == 1 {
            entries.clear();
        }
        let prefix = format!("{}/", tree.root);
        for entry in &entries {
            let (source, destination) = if let Some(relative) = entry.relative_path.strip_prefix(&prefix) {
                let dest_rel = if tree.destination.is_empty() {
                    relative.to_owned()
                } else {
                    format!("{}/{relative}", tree.destination)
                };
                (
                    format!("{}/{relative}", tree.source),
                    component_destination(&spec.plugin_directory, &dest_rel),
                )
            } else {
                if tree.destination.is_empty() {
                    continue;
                }
                (
                    tree.source.clone(),
                    component_destination(&spec.plugin_directory, &tree.destination),
                )
            };
            files.push(tree_file(source, destination, entry));
        }
    }
    if !spec.metadata_trees.is_empty() {
        let mut destinations: HashMap<String, &str> = HashMap::with_capacity(files.len());
        for file in &files {
            if let Some(previous) = destinations.insert(distpath::path_identity(&file.relative_path)?, &file.relative_path) {
                bail!("conflicting plugin destinations: {previous} and {}", file.relative_path);
            }
        }
    }
    Ok(files)
}

/// Appends the copied files and trees of a plugin component. Each file takes its mode from `copied.mode` (default 0644)
/// and from `executables` later; the collector reads no mode from the disk.
fn collect_copied_files(plugin_directory: &str, copied_files: &[PackedFile], files: &mut Vec<SourcedFile>) -> anyhow::Result<()> {
    for copied in copied_files {
        let destination = format!("{plugin_directory}/{}", copied.destination);
        let executable = copied.mode == Some(FileMode::Executable);
        if copied.tree {
            let tree = CopiedTree {
                source: &copied.source,
                destination: &destination,
                name: copied.source.rsplit('/').next().unwrap_or_default(),
                executable,
            };
            // A Bazel sandbox can stage the root as a link to the directory, so the check follows a link.
            let root = Path::new(&copied.source);
            if !std::fs::metadata(root).is_ok_and(|metadata| metadata.is_dir()) {
                bail!("copied tree {} is not a directory: {}", copied.destination, copied.source);
            }
            files.push(CopiedTree::directory(&copied.source, &destination));
            tree.walk(root, "", files)?;
            continue;
        }
        files.push(SourcedFile {
            executable,
            classpath: if copied.class_path && is_plugin_lib_jar(&copied.destination) {
                Classpath::Plugin
            } else {
                Classpath::None
            },
            ..SourcedFile::new(&copied.source, destination)
        });
    }
    Ok(())
}

/// One copied tree of a packed plugin. `name` is the last name of the source, which a staging link repeats.
/// `executable` is the mode 0755 of each regular file.
struct CopiedTree<'a> {
    source: &'a str,
    destination: &'a str,
    name: &'a str,
    executable: bool,
}

impl CopiedTree<'_> {
    /// Adds one entry per directory and per regular file below `directory`, in byte order of the names. Each file has
    /// the mode of the tree, 0644 or 0755, and each directory 0755. The walk reads no mode from the disk. The inventory
    /// hashes each file.
    fn walk(&self, directory: &Path, relative: &str, files: &mut Vec<SourcedFile>) -> anyhow::Result<()> {
        let mut entries = std::fs::read_dir(directory)
            .and_then(Iterator::collect::<std::io::Result<Vec<_>>>)
            .with_context(|| format!("read tree directory {}", directory.display()))?;
        entries.sort_by_key(std::fs::DirEntry::file_name);
        for entry in entries {
            let name = entry.file_name();
            let Some(name) = name.to_str() else {
                bail!(
                    "copied tree {} holds a name that is not UTF-8: {}",
                    self.destination,
                    entry.path().display()
                );
            };
            let relative = if relative.is_empty() {
                name.to_owned()
            } else {
                format!("{relative}/{name}")
            };
            let path = entry.path();
            let file_type = entry.file_type().with_context(|| path.display().to_string())?;
            if file_type.is_dir() {
                files.push(Self::directory(
                    &format!("{}/{relative}", self.source),
                    &format!("{}/{relative}", self.destination),
                ));
                self.walk(&path, &relative, files)?;
                continue;
            }
            let metadata = if file_type.is_symlink() {
                self.staged_file(&path, &relative)?
            } else {
                entry.metadata().with_context(|| path.display().to_string())?
            };
            if !metadata.is_file() {
                bail!(
                    "copied tree {} holds an entry that is not a regular file: {relative}",
                    self.destination
                );
            }
            files.push(SourcedFile {
                executable: self.executable,
                ..SourcedFile::new(format!("{}/{relative}", self.source), format!("{}/{relative}", self.destination))
            });
        }
        Ok(())
    }

    /// The entry of one directory of the tree, with the mode [`filemeta::DIRECTORY_MODE`].
    fn directory(source: &str, destination: &str) -> SourcedFile {
        let entry = Entry {
            relative_path: destination.to_owned(),
            entry_type: EntryType::Directory,
            mode: filemeta::DIRECTORY_MODE,
            ..Entry::default()
        };
        SourcedFile {
            metadata: Some(entry),
            ..SourcedFile::new(source, destination)
        }
    }

    /// The metadata of the file that a staging link names. A Bazel sandbox stages each file of an input tree as an
    /// absolute link to the same path in the output tree. Every other link belongs to the tree, and a copy refuses it.
    fn staged_file(&self, path: &Path, relative: &str) -> anyhow::Result<std::fs::Metadata> {
        let target = filemeta::read_link_target(path).with_context(|| path.display().to_string())?;
        let staged = Path::new(&target).is_absolute()
            && Path::new(&target).ends_with(Path::new(self.name).join(component::paths::from_slash(relative).as_ref()));
        let metadata = staged.then(|| std::fs::symlink_metadata(&target).ok()).flatten();
        match metadata {
            Some(metadata) if metadata.is_file() => Ok(metadata),
            _ => bail!(
                "copied tree {} holds the link {relative} to {target}, and a copied tree takes regular files only",
                self.destination
            ),
        }
    }
}

/// Reads the one-file inventory that the packer wrote beside the jar. The packer names the entry after the jar file,
/// so the collector refuses a metadata file of another jar.
fn read_packed_jar_metadata(jar: &PackedJar) -> anyhow::Result<Entry> {
    let entries = filemeta::read(Path::new(&jar.metadata))?;
    match entries.as_slice() {
        [entry] if entry.entry_type == EntryType::File && Some(entry.relative_path.as_str()) == jar.source.rsplit('/').next() => {
            Ok(entry.clone())
        }
        _ => bail!("packed jar {} requires metadata for exactly one regular file", jar.source),
    }
}

#[cfg(test)]
mod tests;
