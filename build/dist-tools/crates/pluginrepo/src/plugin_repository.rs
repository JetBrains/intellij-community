// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! A local plugin repository: one `<plugin directory>.zip` per context plugin pool, and `plugins.xml`. The updater writes
//! one for an IDE home. The installer build writes the zips and `plugins.xml` of its published plugins with the same
//! functions, see [`crate::published_plugins`].
//!
//! `plugins.xml` is a port of `PluginRepositoryXmlGenerator.kt` of the build scripts. It keeps these rules of the Kotlin
//! code:
//!
//! - the `size` attribute, which is the size of the zip;
//! - the category default `Misc`;
//! - the id fallback to the name;
//! - the natural sort by id within a category;
//! - the since and until fallback to the build number;
//! - the URI encoding of `download-url`;
//! - the refusal of a plugin without an id, a name or a vendor;
//! - the `<depends>` of each `<dependencies><plugin>` id, all on one line. A `<depends>` element of the descriptor gives
//!   none: the Kotlin code reads the children of the first `<depends>`, and it has none;
//! - the whitespace of each plugin record: the Kotlin template with its values, then `trimIndent`, see
//!   [`plugin_record`]. The description lines take part in the common indent, and a record ends without a newline.
//!
//! The port differs from the Kotlin code in these points:
//!
//! - It skips a `<dependencies><plugin>` without an `id`. The Kotlin code writes `null` for it.
//! - It trims the text of each element except the description, and it reads an empty text as absent.
//! - It escapes every value. The Kotlin code does not escape the category, the version, since, until and the depends.
//! - It writes no `<version>` for a plugin without a version, where the Kotlin code writes `null`.
//! - It keeps a no-break space as a character. The Kotlin code writes `&nbsp;`, which XML does not define.
//! - It encodes a character outside ASCII in `download-url` as UTF-8 octets. The Kotlin code keeps the character.
//! - It has no exception for a plugin without a name. The Kotlin code accepts one with an id that starts with
//!   `com.intellij.appcode.`, and the id `com.intellij.mobile.AppleGradlePluginGenerator`. No pool holds such a plugin.
//! - The natural sort and the order of the categories compare Unicode scalar values. Java compares UTF-16 units. They
//!   differ only for a character outside the Basic Multilingual Plane, and no plugin id or category has one.
//! - The main jar is the one jar directly in `lib/` that holds the descriptor. The updater refuses a pool with two such
//!   jars.

pub mod bundles;
pub mod native_overlay;

use std::cmp::Ordering;
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::{self, Read as _, Write as _};
use std::path::{Component, Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::descriptorxml::{self, Element};
use appinfo::plugin_stamps::{CompatibleBuildRange, VersionStamp};
use jarpack::{Jar, Writer};
use rayon::prelude::*;
use walkdir::WalkDir;
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use crate::join_slash;
use bundles::Bundle;

/// The file of the repository that the IDE reads.
pub const PLUGINS_XML: &str = "plugins.xml";
/// The descriptor of a plugin inside its main jar.
pub const PLUGIN_XML_ENTRY: &str = "META-INF/plugin.xml";
/// The category of a plugin that states none.
const DEFAULT_CATEGORY: &str = "Misc";

/// The suffix of the manifest of a pool, `<pool>.context-plugins.txt`.
pub const MANIFEST_SUFFIX: &str = ".context-plugins.txt";
/// The suffix of the executable list of a pool, `<pool>.context-plugin-executables.txt`.
pub const EXECUTABLES_SUFFIX: &str = ".context-plugin-executables.txt";
/// The suffix of the stamps file of a pool, `<pool>.context-plugin-stamps.txt`.
pub const STAMPS_SUFFIX: &str = ".context-plugin-stamps.txt";

/// One line of the plugin index: `<main module>\t<plugin directory>\t<pool label>`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IndexRow {
    pub module: String,
    pub directory: String,
    pub label: String,
}

pub fn read_plugin_index(text: &str) -> Result<Vec<IndexRow>> {
    text.lines()
        .enumerate()
        .filter(|(_, line)| !line.is_empty())
        .map(|(index, line)| {
            let fields: Vec<&str> = line.split('\t').collect();
            let [module, directory, label] = fields[..] else {
                bail!(
                    "line {} of the plugin index has {} fields, not 3: {line:?}",
                    index + 1,
                    fields.len()
                );
            };
            Ok(IndexRow {
                module: module.to_owned(),
                directory: directory.to_owned(),
                label: label.to_owned(),
            })
        })
        .collect()
}

/// Returns the files of the pool `label` of the plugin `directory`. `root` holds the packages of the main repository: the
/// directory `_main` of the runfiles under `bazel run`, or `bazel-bin`. The pool `//<package>:<name>` has its manifest
/// at `<root>/<package>/<name>.context-plugins.txt`, and its executable list and its stamps file beside it. The function
/// refuses a label of another form, and a pool without a manifest.
pub fn pool_files(label: &str, module: &str, directory: &str, root: &Path) -> Result<PoolFiles> {
    let Some((package, name)) = label
        .strip_prefix("//")
        .and_then(|label| label.split_once(':'))
        .filter(|(_, name)| !name.is_empty() && !name.contains('/'))
    else {
        bail!("the pool label {label} of the plugin index is not //<package>:<name>");
    };
    let package_directory = join_slash(root, package);
    let manifest = package_directory.join(format!("{name}{MANIFEST_SUFFIX}"));
    if !manifest.is_file() {
        bail!(
            "the pool {label} has no manifest {}. The root must hold the packages of the main repository",
            manifest.display()
        );
    }
    Ok(PoolFiles {
        module: module.to_owned(),
        directory: directory.to_owned(),
        manifest,
        executables: package_directory.join(format!("{name}{EXECUTABLES_SUFFIX}")),
        stamps: package_directory.join(format!("{name}{STAMPS_SUFFIX}")),
    })
}

/// Adds each file of the directory `addition` to the pool `entries` of the plugin `directory`, as the entry
/// `<directory>/<path>`. A file listed in `executables` gets the mode `0755`, and every other file gets `0644`,
/// regardless of host filesystem permissions. Each new parent directory gets an entry. A file that the pool places
/// already fails, so an addition never changes a file of the pool. Every entry in `executables` must name a file
/// present in `addition`.
pub fn add_sources(directory: &str, entries: &mut BTreeMap<String, ZipItem>, addition: &Path, executables: Option<&Path>) -> Result<()> {
    let executable_list: BTreeSet<String> = match executables {
        Some(path) => {
            let text = fs::read_to_string(path).with_context(|| format!("cannot read {}", path.display()))?;
            text.lines().filter(|line| !line.is_empty()).map(ToOwned::to_owned).collect()
        }
        None => BTreeSet::new(),
    };
    let mut placed = BTreeSet::new();
    for entry in WalkDir::new(addition).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", addition.display()))?;
        if entry.file_type().is_dir() {
            continue;
        }
        let relative = join_relative(entry.path().strip_prefix(addition).unwrap_or(entry.path()));
        let name = format!("{directory}/{relative}");
        if entries.contains_key(&name) {
            bail!(
                "the addition {} of {directory} holds {relative}, and the pool places that file already",
                addition.display()
            );
        }
        let mode = if executable_list.contains(&relative) { 0o755 } else { 0o644 };
        placed.insert(relative);
        let mut parent = name.as_str();
        while let Some((head, _)) = parent.rsplit_once('/') {
            entries.entry(format!("{head}/")).or_insert(ZipItem::Directory);
            parent = head;
        }
        entries.insert(
            name,
            ZipItem::File {
                source: entry.into_path(),
                mode,
            },
        );
    }
    if let Some(path) = executables {
        for name in &executable_list {
            if !placed.contains(name) {
                bail!(
                    "{} lists {name}, and the addition {} places no such file",
                    path.display(),
                    addition.display()
                );
            }
        }
    }
    Ok(())
}

/// The slash form of a relative path.
fn join_relative(path: &Path) -> String {
    path.components()
        .map(|part| part.as_os_str().to_string_lossy().into_owned())
        .collect::<Vec<_>>()
        .join("/")
}

/// The files of one context plugin pool that the repository reads.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PoolFiles {
    /// The main module of the plugin, which keys its line of the stamps file.
    pub module: String,
    /// The plugin directory, which is the name of the zip.
    pub directory: String,
    /// `<pool>.context-plugins.txt`.
    pub manifest: PathBuf,
    /// `<pool>.context-plugin-executables.txt`.
    pub executables: PathBuf,
    /// `<pool>.context-plugin-stamps.txt`, see [`read_plugin_stamps`].
    pub stamps: PathBuf,
}

/// One entry of a plugin zip: a directory, a file with its source and mode, or a file in memory with its mode, such as
/// the stamped main jar or a jar with signed entries, see [`native_overlay`].
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ZipItem {
    Directory,
    File {
        source: PathBuf,
        mode: u32,
    },
    Bytes {
        data: Vec<u8>,
        mode: u32,
    },
    /// A symbolic link with its relative target, as a framework of macOS has.
    Symlink {
        target: String,
    },
}

/// The facts of one plugin: its line `<main module>\t<version suffix>\t<range>` of the stamps file of a pool or of a
/// distribution. The descriptor of the plugin states no version and no range, so a published zip and an installer get them
/// from these facts.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PluginStamps {
    /// What the version appends to the plugin build number, such as `-IJ` or `-linux-x86_64`. Empty for most plugins.
    pub version_suffix: String,
    /// The range that the plugin states, or `None` for the default range of the caller.
    pub range: Option<CompatibleBuildRange>,
}

impl PluginStamps {
    /// The stamp of the plugin in a build with `build_number`. A plugin that states no range gets `default_range`.
    pub fn stamp(&self, build_number: &str, default_range: CompatibleBuildRange) -> Result<VersionStamp> {
        VersionStamp::compute(build_number, &self.version_suffix, self.range.unwrap_or(default_range))
    }
}

/// Reads the facts of `module` from the stamps file `file`. A module without a line fails, so a pool without its facts
/// publishes no zip.
pub fn read_plugin_stamps(file: &Path, module: &str) -> Result<PluginStamps> {
    read_stamps_table(file)?
        .remove(module)
        .with_context(|| format!("the stamps file {} has no line of the plugin {module}", file.display()))
}

/// Reads the facts of every plugin of the stamps file `file`, by main module. A missing file, a malformed line and two
/// lines of one plugin fail.
pub fn read_stamps_table(file: &Path) -> Result<BTreeMap<String, PluginStamps>> {
    let text = fs::read_to_string(file).with_context(|| format!("cannot read the stamps file {}", file.display()))?;
    let mut table = BTreeMap::new();
    for (index, line) in text.lines().enumerate() {
        if line.is_empty() {
            continue;
        }
        let fields: Vec<&str> = line.split('\t').collect();
        let [module, version_suffix, range] = fields[..] else {
            bail!(
                "{} line {}: expected <main module>\\t<version suffix>\\t<range>, got {line:?}",
                file.display(),
                index + 1
            );
        };
        let range = if range.is_empty() {
            None
        } else {
            Some(CompatibleBuildRange::parse(range).with_context(|| format!("{} line {}", file.display(), index + 1))?)
        };
        let stamps = PluginStamps {
            version_suffix: version_suffix.to_owned(),
            range,
        };
        if table.insert(module.to_owned(), stamps).is_some() {
            bail!("{} line {}: a second line of the plugin {module}", file.display(), index + 1);
        }
    }
    Ok(table)
}

/// The plugin descriptor `text` with `stamp`, and its element tree. The descriptor writer wrote `text`, so its CDATA
/// sections stay and only the stamp changes bytes. A published zip and an installer stamp a main jar with this one
/// operation.
pub fn stamp_descriptor(text: &str, stamp: &VersionStamp) -> Result<(String, Element)> {
    let mut root = descriptorxml::read_written(text)?;
    stamp.write(&mut root);
    Ok((descriptorxml::write(&root), root))
}

/// Returns the entries of the zip of one pool, by entry name. A directory entry name ends with `/`.
///
/// Each line of the manifest is `<destination>\t<path>` for a file, or `<destination>/\t<path>/` for a directory tree.
/// The path is relative to the directory of the manifest. Every destination must be below `<directory>/`. The walk
/// follows links, so the zip holds the bytes of each link target. A relative link to a path of the same tree stays a link,
/// because a copy of a macOS framework is large and breaks its signature. A file of the executable list gets the mode `0755`, and
/// every other file `0644`. A directory entry marks each directory, and [`write_zip`] writes none of them. The list must
/// name only files of the pool.
pub fn pool_entries(directory: &str, manifest: &Path, executables: &Path) -> Result<BTreeMap<String, ZipItem>> {
    let base = manifest.parent().unwrap_or_else(|| Path::new(""));
    let manifest_text = fs::read_to_string(manifest).with_context(|| format!("cannot read {}", manifest.display()))?;
    let executable_text = fs::read_to_string(executables).with_context(|| format!("cannot read {}", executables.display()))?;
    let executable: BTreeSet<&str> = executable_text.lines().filter(|line| !line.is_empty()).collect();
    let prefix = format!("{directory}/");
    let mut entries = BTreeMap::new();
    for (index, line) in manifest_text.lines().enumerate() {
        let Some((destination, path)) = line.split_once('\t') else {
            bail!(
                "{} line {}: expected <destination>\\t<path>, got {line:?}",
                manifest.display(),
                index + 1
            );
        };
        if !destination.starts_with(&prefix) || destination.split('/').any(|part| part == "." || part == "..") {
            bail!(
                "{} line {}: {destination} is not below the plugin directory {directory}",
                manifest.display(),
                index + 1
            );
        }
        if let Some(tree) = destination.strip_suffix('/') {
            let source = join_slash(base, path.trim_end_matches('/'));
            let mut walk = WalkDir::new(&source).follow_links(true).sort_by_file_name().into_iter();
            while let Some(entry) = walk.next() {
                let entry = entry.with_context(|| format!("cannot walk {}", source.display()))?;
                let relative = entry.path().strip_prefix(&source).unwrap_or(entry.path());
                let mut name = tree.to_owned();
                for part in relative.components() {
                    name.push('/');
                    name.push_str(&part.as_os_str().to_string_lossy());
                }
                if let Some(target) = link_inside_tree(&entry, relative)? {
                    if entry.file_type().is_dir() {
                        walk.skip_current_dir();
                    }
                    entries.insert(name, ZipItem::Symlink { target });
                } else if entry.file_type().is_dir() {
                    entries.insert(format!("{name}/"), ZipItem::Directory);
                } else {
                    let mode = if executable.contains(name.as_str()) { 0o755 } else { 0o644 };
                    entries.insert(
                        name,
                        ZipItem::File {
                            source: entry.into_path(),
                            mode,
                        },
                    );
                }
            }
        } else {
            let mode = if executable.contains(destination) { 0o755 } else { 0o644 };
            entries.insert(
                destination.to_owned(),
                ZipItem::File {
                    source: join_slash(base, path),
                    mode,
                },
            );
        }
    }
    for name in &executable {
        if !matches!(entries.get(*name), Some(ZipItem::File { .. })) {
            bail!("{} lists {name}, and the pool places no such file", executables.display());
        }
    }
    let parents: Vec<String> = entries
        .keys()
        .flat_map(|name| {
            let trimmed = name.trim_end_matches('/');
            trimmed
                .match_indices('/')
                .map(|(position, _)| format!("{}/", &trimmed[..position]))
                .collect::<Vec<_>>()
        })
        .collect();
    for parent in parents {
        entries.entry(parent).or_insert(ZipItem::Directory);
    }
    Ok(entries)
}

/// The target of `entry` when it is a relative link to a path of its own tree. `relative` is the path of the entry in the
/// tree. Bazel links a file of a sandbox by its absolute path, and such a link has no meaning in the zip.
fn link_inside_tree(entry: &walkdir::DirEntry, relative: &Path) -> Result<Option<String>> {
    if entry.depth() == 0 || !entry.path_is_symlink() {
        return Ok(None);
    }
    let target = fs::read_link(entry.path()).with_context(|| format!("cannot read link {}", entry.path().display()))?;
    let mut depth = relative.components().count() - 1;
    for part in target.components() {
        match part {
            Component::CurDir => {}
            Component::Normal(_) => depth += 1,
            Component::ParentDir if depth > 0 => depth -= 1,
            _ => return Ok(None),
        }
    }
    Ok(Some(target.to_string_lossy().replace('\\', "/")))
}

/// Writes the zip of the file entries in name order. Each entry is deflated and has its Unix mode and the zip epoch as its
/// time. So the same entries give the same bytes.
///
/// The zip has no directory entry, as the plugin archives of the build scripts: an unpacker makes the parent directories
/// of each file. A directory entry of `entries` only marks the tree.
pub fn write_zip(file: &Path, entries: &BTreeMap<String, ZipItem>) -> Result<()> {
    let output = File::create(file).with_context(|| format!("cannot create {}", file.display()))?;
    let mut writer = ZipWriter::new(io::BufWriter::new(output));
    let options = SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .last_modified_time(zip::DateTime::default());
    for (name, item) in entries {
        match item {
            ZipItem::Directory => {}
            ZipItem::File { source, mode } => {
                writer
                    .start_file(name.as_str(), options.unix_permissions(*mode))
                    .with_context(|| format!("cannot add {name} to {}", file.display()))?;
                let mut input = File::open(source).with_context(|| format!("cannot read {}", source.display()))?;
                io::copy(&mut input, &mut writer).with_context(|| format!("cannot copy {} into {}", source.display(), file.display()))?;
            }
            ZipItem::Bytes { data, mode } => {
                writer
                    .start_file(name.as_str(), options.unix_permissions(*mode))
                    .with_context(|| format!("cannot add {name} to {}", file.display()))?;
                writer
                    .write_all(data)
                    .with_context(|| format!("cannot write {name} into {}", file.display()))?;
            }
            ZipItem::Symlink { target } => {
                writer
                    .add_symlink(name.as_str(), target.as_str(), options)
                    .with_context(|| format!("cannot add the link {name} to {}", file.display()))?;
            }
        }
    }
    writer
        .finish()
        .and_then(|mut output| output.flush().map_err(Into::into))
        .with_context(|| format!("cannot write {}", file.display()))?;
    Ok(())
}

/// Returns the text of `META-INF/plugin.xml` of the main jar of a pool. The main jar is the one jar directly in
/// `<directory>/lib/` that holds the descriptor.
#[cfg(test)]
pub fn plugin_xml(directory: &str, entries: &BTreeMap<String, ZipItem>) -> Result<String> {
    Ok(main_jar(directory, entries)?.1)
}

/// The entry name of the main jar of a pool and the text of its descriptor.
fn main_jar(directory: &str, entries: &BTreeMap<String, ZipItem>) -> Result<(String, String)> {
    let lib = format!("{directory}/lib/");
    let mut found: Vec<(&str, String)> = Vec::new();
    for (name, item) in entries {
        let ZipItem::File { source, .. } = item else { continue };
        let Some(jar) = name.strip_prefix(&lib) else { continue };
        if jar.contains('/') || !jar.ends_with(".jar") {
            continue;
        }
        let archive = File::open(source).with_context(|| format!("cannot read {}", source.display()))?;
        let mut archive = zip::ZipArchive::new(archive).with_context(|| format!("{} is not a jar", source.display()))?;
        if let Ok(mut entry) = archive.by_name(PLUGIN_XML_ENTRY) {
            let mut text = String::new();
            entry
                .read_to_string(&mut text)
                .with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} of {}", source.display()))?;
            found.push((name, text));
        }
    }
    match found.len() {
        1 => {
            let (name, text) = found.remove(0);
            Ok((name.to_owned(), text))
        }
        0 => bail!("no jar in {lib} of the pool holds {PLUGIN_XML_ENTRY}"),
        _ => {
            let names: Vec<&str> = found.iter().map(|(name, _)| *name).collect();
            bail!("more than one jar of the pool holds {PLUGIN_XML_ENTRY}: {}", names.join(", "))
        }
    }
}

/// Stamps the version and the since and until range into the descriptor of the main jar of a pool, and returns the
/// stamped descriptor. The main jar of `entries` becomes a jar in memory with the stamped descriptor in place of the old
/// one. Every other entry keeps its name, its order and its bytes, and the jar gets a new `__index__`.
///
/// The version is the plugin build number of `build_number` with the suffix of `stamps`. The range is the range of
/// `stamps`, else `default_range`.
pub fn stamp_main_jar(
    directory: &str,
    entries: &mut BTreeMap<String, ZipItem>,
    build_number: &str,
    stamps: &PluginStamps,
    default_range: CompatibleBuildRange,
) -> Result<String> {
    let (name, descriptor) = main_jar(directory, entries)?;
    let (stamped, _) = stamps
        .stamp(build_number, default_range)
        .and_then(|stamp| stamp_descriptor(&descriptor, &stamp))
        .with_context(|| format!("cannot stamp {PLUGIN_XML_ENTRY} of {name}"))?;
    let Some(ZipItem::File { source, mode }) = entries.get(&name) else {
        unreachable!("the main jar is a file entry");
    };
    let data = rewrite_descriptor(source, stamped.as_bytes()).with_context(|| format!("cannot stamp {}", source.display()))?;
    let mode = *mode;
    entries.insert(name, ZipItem::Bytes { data, mode });
    Ok(stamped)
}

/// The bytes of the distribution jar `jar` with `descriptor` as its `META-INF/plugin.xml`.
///
/// Each entry goes into the package index, as in the packer. The packer leaves only a changed manifest and the merged
/// entity list out of the package sets. Both are in `META-INF/`, and the descriptor puts that directory into the sets
/// anyway, so the index is the one of the packer.
fn rewrite_descriptor(jar: &Path, descriptor: &[u8]) -> Result<Vec<u8>> {
    let source = Jar::open(jar)?;
    let mut writer = Writer::new(Vec::new());
    for entry in source.entries() {
        if entry.name == PLUGIN_XML_ENTRY {
            writer.add(entry.name, descriptor, crc32(descriptor), true)?;
        } else {
            writer.add(entry.name, &source.data(&entry)?, entry.crc, true)?;
        }
    }
    Ok(writer.close()?.0)
}

/// The CRC-32 of a zip entry.
fn crc32(data: &[u8]) -> u32 {
    let mut crc = flate2::Crc::new();
    crc.update(data);
    crc.sum()
}

/// Writes the zip of each pool and `plugins.xml` into `directory`, which exists. The zips and `plugins.xml` hold no path
/// of the host and no time, so the same pools and build number give the same bytes.
///
/// Each main jar gets the version and the range of its plugin, see [`stamp_main_jar`]. A plugin that states no range gets
/// `NEWER_WITH_SAME_BASELINE`, the range of a build without an installer stamp.
pub fn fill_repository(directory: &Path, pools: &[PoolFiles], build_number: &str) -> Result<()> {
    let plugins: Vec<RepositoryPlugin> = pools
        .par_iter()
        .map(|pool| {
            let mut entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables)?;
            let stamps = read_plugin_stamps(&pool.stamps, &pool.module)?;
            let descriptor = stamp_main_jar(
                &pool.directory,
                &mut entries,
                build_number,
                &stamps,
                CompatibleBuildRange::NewerWithSameBaseline,
            )?;
            let name = format!("{}.zip", pool.directory);
            let zip = directory.join(&name);
            write_zip(&zip, &entries)?;
            let size = fs::metadata(&zip).with_context(|| format!("cannot read {}", zip.display()))?.len();
            read_plugin(&descriptor, &name, size, build_number)
        })
        .collect::<Result<_>>()?;
    let file = directory.join(PLUGINS_XML);
    fs::write(&file, plugins_xml(plugins, &[], build_number)).with_context(|| format!("cannot write {}", file.display()))
}

/// One plugin of `plugins.xml`.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RepositoryPlugin {
    pub id: String,
    pub name: String,
    pub vendor: String,
    pub version: Option<String>,
    pub since_build: String,
    pub until_build: String,
    pub category: String,
    pub description: Option<String>,
    pub size: u64,
    /// The path of the zip relative to the repository, in slash form.
    pub relative_path: String,
    pub depends: Vec<String>,
}

/// Reads the values of one plugin from its descriptor. `build_number` is the since and until build of a plugin that
/// states none.
pub fn read_plugin(descriptor: &str, relative_path: &str, size: u64, build_number: &str) -> Result<RepositoryPlugin> {
    let root = descriptorxml::read(descriptor).with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} of {relative_path}"))?;
    let version_node = root.child("idea-version");
    let build = |attribute: &str| {
        version_node
            .and_then(|node| node.attribute(attribute))
            .map_or_else(|| build_number.to_owned(), str::to_owned)
    };
    let depends = root.child("dependencies").map_or_else(Vec::new, |dependencies| {
        dependencies
            .children
            .iter()
            .filter_map(|node| node.as_element())
            .filter(|element| element.name == "plugin" && element.has_no_namespace())
            .filter_map(|element| element.attribute("id").and_then(non_empty))
            .collect()
    });
    let name = child_text(&root, "name");
    let id = child_text(&root, "id").or_else(|| name.clone());
    let vendor = child_text(&root, "vendor");
    let refusal = |field: &str| format!("cannot write the plugin repository: {PLUGIN_XML_ENTRY} of {relative_path} states no {field}");
    let Some(id) = id else { bail!(refusal("id")) };
    let Some(name) = name else { bail!(refusal("name")) };
    let Some(vendor) = vendor else { bail!(refusal("vendor")) };
    Ok(RepositoryPlugin {
        id,
        name,
        vendor,
        version: child_text(&root, "version"),
        since_build: build("since-build"),
        until_build: build("until-build"),
        category: child_text(&root, "category").unwrap_or_else(|| DEFAULT_CATEGORY.to_owned()),
        description: root.child("description").map(Element::text).filter(|text| !text.is_empty()),
        size,
        relative_path: relative_path.to_owned(),
        depends,
    })
}

pub fn child_text(root: &Element, name: &str) -> Option<String> {
    root.child(name).and_then(|element| non_empty(element.text().trim()))
}

fn non_empty(text: &str) -> Option<String> {
    (!text.is_empty()).then(|| text.to_owned())
}

/// Returns the text of `plugins.xml`: the categories in name order, and the plugins of a category in the natural order
/// of their ids, followed by the bundle records.
pub fn plugins_xml(plugins: Vec<RepositoryPlugin>, bundles: &[Bundle], build_number: &str) -> String {
    let mut categories: BTreeMap<String, Vec<RepositoryPlugin>> = BTreeMap::new();
    for plugin in plugins {
        categories.entry(plugin.category.clone()).or_default().push(plugin);
    }
    let mut out = String::from("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<plugin-repository>\n");
    for (category, mut plugins) in categories {
        plugins.sort_by(|first, second| natural_compare(&first.id, &second.id));
        let _ = writeln!(out, "  <category name=\"{}\">", escape(&category));
        for plugin in plugins {
            out.push_str(&plugin_record(&plugin));
        }
        out.push_str("  </category>\n");
    }
    for bundle in bundles {
        bundle.write_record(&mut out, build_number);
    }
    out.push_str("</plugin-repository>\n");
    out
}

/// Returns the record of one plugin as `writePluginsXml` of the build scripts writes it: its template with the values,
/// then `trimIndent`. A line of the description counts for the common indent, so the indent of the record depends on
/// the description. The description line and the depends line stay, blank, when the plugin has none. The record ends
/// without a newline, so the next record or `</category>` follows on the same line. A plugin without a version gets no
/// version line, where the template writes `null`.
fn plugin_record(plugin: &RepositoryPlugin) -> String {
    let mut template = String::new();
    let _ = write!(template, "\n          <idea-plugin size=\"{}\">\n", plugin.size);
    let _ = writeln!(template, "            <name>{}</name>", escape(&plugin.name));
    let _ = writeln!(template, "            <id>{}</id>", escape(&plugin.id));
    if let Some(version) = &plugin.version {
        let _ = writeln!(template, "            <version>{}</version>", escape(version));
    }
    let _ = writeln!(
        template,
        "            <idea-version since-build=\"{}\" until-build=\"{}\"/>",
        escape(&plugin.since_build),
        escape(&plugin.until_build)
    );
    let _ = writeln!(template, "            <vendor>{}</vendor>", escape(&plugin.vendor));
    let _ = writeln!(
        template,
        "            <download-url>{}</download-url>",
        escape(&uri_path(&plugin.relative_path))
    );
    template.push_str("            ");
    if let Some(description) = &plugin.description {
        let _ = write!(template, "<description>{}</description>", cdata(description));
    }
    template.push_str("\n            ");
    for depends in &plugin.depends {
        let _ = write!(template, "<depends>{}</depends>", escape(depends));
    }
    template.push_str("\n          </idea-plugin>\n        ");
    trim_indent(&template)
}

/// Returns the text as Kotlin's `String.trimIndent` does: the lines without their common indent, joined by `\n`. The
/// common indent is the least indent of a line that is not blank. A blank first or last line goes, and a blank line
/// shorter than the indent becomes empty. The lines split at `\r\n`, `\n` and `\r`.
fn trim_indent(text: &str) -> String {
    let lines = kotlin_lines(text);
    let indent = lines
        .iter()
        .filter(|line| !is_blank(line))
        .map(|line| line.chars().take_while(|&char| is_kotlin_whitespace(char)).count())
        .min()
        .unwrap_or(0);
    let last = lines.len() - 1;
    let mut out = String::with_capacity(text.len());
    let mut first = true;
    for (index, line) in lines.iter().enumerate() {
        if (index == 0 || index == last) && is_blank(line) {
            continue;
        }
        if !first {
            out.push('\n');
        }
        first = false;
        out.extend(line.chars().skip(indent));
    }
    out
}

/// The lines of the text as Kotlin's `String.lines` gives them: split at `\r\n`, `\n` and `\r`, with an empty last line
/// after a final line break.
fn kotlin_lines(text: &str) -> Vec<&str> {
    let mut lines = Vec::new();
    let mut rest = text;
    while let Some(position) = rest.find(['\r', '\n']) {
        lines.push(&rest[..position]);
        let skip = if rest[position..].starts_with("\r\n") { 2 } else { 1 };
        rest = &rest[position + skip..];
    }
    lines.push(rest);
    lines
}

fn is_blank(line: &str) -> bool {
    line.chars().all(is_kotlin_whitespace)
}

/// Kotlin's `Char.isWhitespace` on the JVM: `Character.isWhitespace` or `Character.isSpaceChar`. It differs from the
/// Unicode `White_Space` of Rust in the separators U+001C to U+001F, which it adds, and in U+0085, which it leaves out.
const fn is_kotlin_whitespace(char: char) -> bool {
    matches!(char, '\u{1c}'..='\u{1f}') || (char.is_whitespace() && char != '\u{85}')
}

/// Escapes `&`, `<`, `>` and `"`, as `XmlStringUtil.escapeString` does.
pub fn escape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for char in text.chars() {
        match char {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            _ => out.push(char),
        }
    }
    out
}

/// Wraps the text in CDATA sections, as `XmlStringUtil.wrapInCDATA` does. A `]]>` in the text splits the section after
/// its first `]`.
pub fn cdata(text: &str) -> String {
    let mut out = String::new();
    let mut rest = text;
    while !rest.is_empty() {
        let end = rest.find("]]>").map_or(rest.len(), |position| position + 1);
        out.push_str("<![CDATA[");
        out.push_str(&rest[..end]);
        out.push_str("]]>");
        rest = &rest[end..];
    }
    out
}

/// Returns the path as the path of a URI, as `java.net.URI` writes it: each ASCII character that a path cannot hold, and
/// `%`, becomes `%XX`. A character outside ASCII becomes its UTF-8 octets, as `URI.toASCIIString` writes them.
pub fn uri_path(path: &str) -> String {
    let mut out = String::with_capacity(path.len());
    for byte in path.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.!~*'();:@&=+$,/".contains(&byte) {
            out.push(char::from(byte));
        } else {
            let _ = write!(out, "%{byte:02X}");
        }
    }
    out
}

/// Compares two strings as `NaturalComparator.INSTANCE` does. A run of digits compares by its number. The first pass
/// ignores the case, and a tie compares with the case.
pub fn natural_compare(first: &str, second: &str) -> Ordering {
    let first: Vec<char> = first.chars().collect();
    let second: Vec<char> = second.chars().collect();
    natural(&first, &second, true).cmp(&0)
}

fn natural(s1: &[char], s2: &[char], ignore_case: bool) -> i64 {
    let (length1, length2) = (s1.len(), s2.len());
    let (mut i, mut j) = (0, 0);
    while i < length1 && j < length2 {
        let (ch1, ch2) = (s1[i], s2[j]);
        if (ch1.is_ascii_digit() || ch1 == ' ') && (ch2.is_ascii_digit() || ch2 == ' ') {
            let start1 = skip_char(s1, skip_char(s1, i, ' '), '0');
            let start2 = skip_char(s2, skip_char(s2, j, ' '), '0');
            let end1 = skip_digits(s1, start1);
            let end2 = skip_digits(s2, start2);
            // A number with more digits is greater.
            let length_difference = signed(end1 - start1) - signed(end2 - start2);
            if length_difference != 0 {
                return length_difference;
            }
            let number_difference = compare_range(s1, s2, start1, start2, end1);
            if number_difference != 0 {
                return number_difference;
            }
            // The same number: the longer run of leading spaces and zeros is greater, then their characters decide.
            let full_length_difference = signed(end1 - i) - signed(end2 - j);
            if full_length_difference != 0 {
                return full_length_difference;
            }
            let leading_difference = compare_range(s1, s2, i, j, start1);
            if leading_difference != 0 {
                return leading_difference;
            }
            i = end1 - 1;
            j = end2 - 1;
        } else {
            let difference = compare_chars(ch1, ch2, ignore_case);
            if difference != 0 {
                return difference;
            }
        }
        i += 1;
        j += 1;
    }
    if i < length1 {
        return 1;
    }
    if j < length2 {
        return -1;
    }
    if length1 != length2 {
        return signed(length1) - signed(length2);
    }
    if ignore_case { natural(s1, s2, false) } else { 0 }
}

fn signed(value: usize) -> i64 {
    i64::try_from(value).unwrap_or(i64::MAX)
}

fn compare_range(s1: &[char], s2: &[char], offset1: usize, offset2: usize, end1: usize) -> i64 {
    for (i, j) in (offset1..end1).zip(offset2..) {
        let difference = i64::from(u32::from(s1[i])) - i64::from(u32::from(s2[j]));
        if difference != 0 {
            return difference;
        }
    }
    0
}

fn compare_chars(ch1: char, ch2: char, ignore_case: bool) -> i64 {
    // The transitivity rule of the Java code: a space is greater than a character between ' ' and '0', such as '#'.
    if ch1 == ' ' && ch2 > ' ' && ch2 < '0' {
        return 1;
    }
    if ch2 == ' ' && ch1 > ' ' && ch1 < '0' {
        return -1;
    }
    let code = |char: char| i64::from(u32::from(char));
    let difference = code(ch1) - code(ch2);
    if difference == 0 || !ignore_case {
        return difference;
    }
    let (upper1, upper2) = (to_upper(ch1), to_upper(ch2));
    let difference = code(upper1) - code(upper2);
    if difference == 0 {
        return 0;
    }
    code(to_lower(upper1)) - code(to_lower(upper2))
}

/// The upper case of one character, or the character when its upper case is more than one character.
fn to_upper(char: char) -> char {
    let mut upper = char.to_uppercase();
    match (upper.next(), upper.next()) {
        (Some(single), None) => single,
        _ => char,
    }
}

fn to_lower(char: char) -> char {
    let mut lower = char.to_lowercase();
    match (lower.next(), lower.next()) {
        (Some(single), None) => single,
        _ => char,
    }
}

const fn skip_digits(s: &[char], mut start: usize) -> usize {
    while start < s.len() && s[start].is_ascii_digit() {
        start += 1;
    }
    start
}

const fn skip_char(s: &[char], mut start: usize, char: char) -> usize {
    while start < s.len() && s[start] == char {
        start += 1;
    }
    start
}

#[cfg(test)]
mod tests;
