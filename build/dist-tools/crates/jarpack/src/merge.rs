// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::borrow::Cow;
use std::cell::OnceCell;
use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::{self, Write};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};

use crate::nativelib::{self, extension};
use crate::natives::{NativeMerge, NativeSpec, file_name};
use crate::reader::Jar;
use crate::writer::Writer;
use crate::{EntryFilter, MANIFEST_ENTRY_NAME};

const ENTITIES_ENTRY_NAME: &str = "META-INF/listOfEntities.txt";

/// One input of a merge: a jar and the entries of it that belong in the result, or one file and its entry name.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Source {
    /// A jar. Its entry names come from the jar, and `filter` selects the entries that belong in the result.
    Jar {
        path: PathBuf,
        filter: EntryFilter,
        /// The manifest policy of a library source. `None` uses [`MergeSpec::keep_manifest`]. A module output keeps its
        /// manifest whatever the policy is. See [`MergeSpec::merge`].
        manifest: Option<ManifestMode>,
    },
    /// The bytes of one file as the entry `name`. A source of one entry has nothing to select, so it has no filter. The
    /// produced plugin descriptor of the distribution is this kind.
    File {
        name: String,
        path: PathBuf,
        /// A patch must come before every other source of its entry.
        patch: bool,
        /// The manifest policy of this source. `None` uses [`MergeSpec::keep_manifest`]. A file source is never a module
        /// manifest, so the two manifest refusals of [`MergeSpec::merge`] do not apply to it.
        manifest: Option<ManifestMode>,
    },
    /// The bytes of one file in memory as the entry `name`. It writes the same entry as a [`Source::File`] that holds
    /// these bytes. The remainder packer gives the entries of a layout archive this way.
    Bytes {
        name: String,
        data: Vec<u8>,
        /// The manifest policy of this source, as of a [`Source::File`].
        manifest: Option<ManifestMode>,
    },
}

impl Source {
    /// A `module=` source: a module output jar with [`EntryFilter::ModuleOutput`].
    pub fn module(path: impl Into<PathBuf>) -> Self {
        Self::Jar {
            path: path.into(),
            filter: EntryFilter::ModuleOutput,
            manifest: None,
        }
    }

    /// A `library=` source: a library jar with [`EntryFilter::Library`].
    pub fn library(path: impl Into<PathBuf>) -> Self {
        Self::Jar {
            path: path.into(),
            filter: EntryFilter::Library,
            manifest: None,
        }
    }

    /// A `file=` source: the bytes of one file as one entry.
    pub fn file(name: impl Into<String>, path: impl Into<PathBuf>) -> Self {
        Self::File {
            name: name.into(),
            path: path.into(),
            patch: false,
            manifest: None,
        }
    }

    /// A `patch=` source: a file source that must come before every other source of its entry.
    pub fn patch(name: impl Into<String>, path: impl Into<PathBuf>) -> Self {
        Self::File {
            name: name.into(),
            path: path.into(),
            patch: true,
            manifest: None,
        }
    }

    /// A source of the bytes `data` as one entry.
    pub fn bytes(name: impl Into<String>, data: Vec<u8>) -> Self {
        Self::Bytes {
            name: name.into(),
            data,
            manifest: None,
        }
    }

    /// Returns this source with the manifest policy `mode`.
    #[must_use]
    pub const fn with_manifest(mut self, mode: ManifestMode) -> Self {
        match &mut self {
            Self::Jar { manifest, .. } | Self::File { manifest, .. } | Self::Bytes { manifest, .. } => *manifest = Some(mode),
        }
        self
    }

    /// The jar or the file that this source reads. A source of bytes in memory reads no file, so it has `None`.
    pub fn path(&self) -> Option<&Path> {
        match self {
            Self::Jar { path, .. } | Self::File { path, .. } => Some(path),
            Self::Bytes { .. } => None,
        }
    }

    pub(crate) const fn manifest(&self) -> Option<ManifestMode> {
        match self {
            Self::Jar { manifest, .. } | Self::File { manifest, .. } | Self::Bytes { manifest, .. } => *manifest,
        }
    }

    /// Reports whether the manifest of this source can survive the merge. The manifest of a module output always
    /// survives. For a library and a file, the policy of the source decides, and [`MergeSpec::keep_manifest`] decides
    /// when the source has no policy.
    const fn keeps_manifest(&self, spec: &MergeSpec) -> bool {
        if self.is_module_output() {
            return true;
        }
        match self.manifest() {
            None => spec.keep_manifest,
            Some(ManifestMode::Drop) => false,
            Some(ManifestMode::Keep) => true,
        }
    }

    /// Reports whether this source is a module output jar.
    const fn is_module_output(&self) -> bool {
        matches!(
            self,
            Self::Jar {
                filter: EntryFilter::ModuleOutput,
                ..
            }
        )
    }
}

/// The manifest policy of a library source or a file source. A module output ignores it.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum ManifestMode {
    Drop,
    Keep,
}

/// One `output=` group of a flag file: a jar and the recipe it is built from.
#[derive(Clone, Debug, Default)]
#[expect(clippy::struct_excessive_bools, reason = "each field is one `yes` flag of the flag file")]
pub struct MergeSpec {
    pub output: PathBuf,
    pub sources: Vec<Source>,
    pub keep_manifest: bool,
    pub merge_entities: bool,
    pub reject_native_entries: bool,
    pub metadata_file: Option<PathBuf>,
    pub validate_entry_names: bool,
    /// The natives mode of the group, or `None`. See [`NativeSpec`].
    pub native: Option<NativeSpec>,
    /// The rules that rename or skip entries of the library sources, in recipe order. See [`EntryRule`].
    pub entry_rules: Vec<EntryRule>,
    /// The overlays of the library sources, at most one per source. See [`LibraryOverlay`].
    pub library_overlays: Vec<LibraryOverlay>,
}

/// The signed native entries of one library source: an archive whose entries replace the entries of the same name of
/// that library jar. The native files tool writes it in the action `SignNativeFiles`.
///
/// The overlay changes the bytes of an entry and nothing else. The entry keeps its name, its place and its rules of the
/// library source: a rule can rename or skip it, and an earlier source can win it. The merge refuses an overlay entry
/// that the library jar does not hold, so a stale overlay fails.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LibraryOverlay {
    /// The index of the library source in [`MergeSpec::sources`].
    pub source: usize,
    /// The archive of the signed entries.
    pub path: PathBuf,
}

/// One rule of `packed_deps_entry_renaming` of `ij_plugin_module` on one library source: it renames the entry `entry`
/// to `target`, or skips it when `target` is `None`.
///
/// An `entry` that ends with `/` is a directory rule. It skips each entry whose name starts with `entry`, and it has no
/// `target`.
///
/// The entry filter of the source judges the entry by its name in the source jar, and a rule renames only an entry
/// that the filter keeps. A rule resolves a collision between entries that ship. A legal notice that the library filter
/// drops, such as `META-INF/NOTICE`, ships under no name, as in the jar of the Kotlin packer. A rule of a group of jars
/// states one `id` on each jar of the group. The merge refuses an `id` whose entry is in none of its jars, as
/// `checkAllRulesApplied` does.
///
/// A group spans the jars of one recipe. Each `packed_deps` jar of a descriptor module is a jar of its own, so each one
/// is a recipe of its own, and a rule must find its entry in each such jar. That is stricter than `ij_plugin`, which
/// checks the group across every jar of the label.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EntryRule {
    /// The rule of the group. The recipe writer gives one `id` to the rule on every jar of its group.
    pub id: String,
    /// The index of the library source in [`MergeSpec::sources`].
    pub source: usize,
    /// The entry name in the source jar, or a directory name that ends with `/`.
    pub entry: String,
    /// The entry name in the output jar, or `None` to skip the entry.
    pub target: Option<String>,
}

impl EntryRule {
    /// Whether the rule skips each entry under the directory `entry`.
    pub fn is_directory(&self) -> bool {
        self.entry.ends_with('/')
    }
}

/// What a merge did.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct MergeReport {
    /// The entry names that more than one source gave, in merge order. A patch replaces the first later entry of its name,
    /// so that entry is no duplicate.
    pub duplicates: Vec<String>,
    /// The size of the written jar.
    pub bytes_written: u64,
    /// The [`xxh3::hash_file`] value of the written jar. The merge hashes each byte as it goes to the file, so a caller
    /// gets the hash without a read of the jar.
    pub content_hash: i64,
}

impl MergeSpec {
    /// The file name of [`MergeSpec::output`]. Every producer writes a jar under the name it has in the distribution, so
    /// this is that name. It is the `jar` tag of the `pack jar` span, the start of the duplicate line and the name that a
    /// `Boot-Class-Path` must state.
    pub fn jar_name(&self) -> String {
        file_name(&self.output)
    }

    /// Writes the jar this spec describes, and refuses a spec with no source.
    #[expect(
        clippy::unnecessary_debug_formatting,
        reason = "the Debug form quotes the path, and a refusal keeps its text"
    )]
    pub fn pack(&self) -> Result<MergeReport> {
        if self.sources.is_empty() {
            bail!("no inputs for {:?}", self.output);
        }
        self.merge()
    }

    /// Writes [`MergeSpec::output`] from the entries of the sources. It returns the names that more than one source
    /// gave, and the size and the content hash of the jar.
    ///
    /// **The first source wins**, so the source order is the precedence. To write what the in-process `JarPackager`
    /// writes, every library jar must come before every module output. Duplicates are expected, because two libraries
    /// can hold the same `META-INF/services` entry, so the merge reports a collision and does not fail. A patch is no
    /// collision: it replaces the first later entry of its name, and only a second later entry is a duplicate.
    ///
    /// **A jar keeps the manifest of its module.** The manifest of a module output survives the merge, whatever
    /// `keep_manifest` and the policy of the source say. The manifest of a library survives only by its policy or by
    /// `keep_manifest`. A producer sets `keep_manifest` when the library is the one meaningful source of the jar. The
    /// merge refuses two module manifests in one jar. It also refuses a module manifest whose `Boot-Class-Path` main
    /// attribute is not the name of the jar, [`MergeSpec::jar_name`]. The manifest that the build rules write into
    /// every module output, with the build-graph attributes and nothing beyond them, is no module manifest: the merge
    /// drops it, see [`is_rule_manifest`]. No entry changes its content in the merge.
    pub fn merge(&self) -> Result<MergeReport> {
        let output = &self.output;
        let jar_name = self.jar_name();
        self.validate_sources()?;

        // Every source jar stays open until the output is closed. The duplicate set, the natives state and the entity
        // list hold names and entries of all of them. A cell per source opens each jar when the merge gets to it. So
        // an error names the first source that fails in the source order.
        let jars: Vec<OnceCell<Jar>> = self.sources.iter().map(|_| OnceCell::new()).collect();
        let mut natives = match &self.native {
            Some(native) => Some(NativeMerge::new(self.native_source_index(native)?)),
            None => None,
        };
        let file = HashingWrite::new(File::create(output).with_context(|| output.display().to_string())?);

        let mut writer = Writer::new(file);
        let mut seen: HashSet<&str> = HashSet::new();
        // The patch names whose replaced entry is still to come.
        let mut patched: HashSet<&str> = HashSet::new();
        let mut duplicates: Vec<String> = Vec::new();
        let mut entities: Vec<String> = Vec::new();
        let mut module_manifest: Option<&Path> = None;
        // The rules of each library source by the entry they name, the directory rules of each library source, and the
        // groups that found their entry.
        let mut rules: HashMap<usize, HashMap<&str, &EntryRule>> = HashMap::new();
        let mut directory_rules: HashMap<usize, Vec<&EntryRule>> = HashMap::new();
        for rule in &self.entry_rules {
            if rule.is_directory() {
                directory_rules.entry(rule.source).or_default().push(rule);
            } else {
                rules.entry(rule.source).or_default().insert(rule.entry.as_str(), rule);
            }
        }
        let mut applied: HashSet<&str> = HashSet::new();
        let overlays = self.open_overlays()?;

        for (i, source) in self.sources.iter().enumerate() {
            let keep_manifest = source.keeps_manifest(self);
            let (path, filter) = match source {
                Source::File { name, path, patch, .. } => {
                    if let Some(native) = &self.native
                        && nativelib::is_native_entry(name)
                    {
                        bail!(
                            "{} contains native entry {name} outside the native library {}",
                            path.display(),
                            native.lib_name
                        );
                    }
                    if self.merge_entities && name == ENTITIES_ENTRY_NAME && !patch {
                        let data = fs::read(path).with_context(|| path.display().to_string())?;
                        entities.push(trim_entity_list(&data, path)?.to_string());
                        continue;
                    }
                    let read = || fs::read(path).map(Cow::Owned).with_context(|| path.display().to_string());
                    if add_single_entry(&mut writer, name, read, *patch, &mut seen, output, keep_manifest)? {
                        if !patched.remove(name.as_str()) {
                            duplicates.push(name.clone());
                        }
                    } else if *patch {
                        patched.insert(name);
                    }
                    continue;
                }
                Source::Bytes { name, data, .. } => {
                    if let Some(native) = &self.native
                        && nativelib::is_native_entry(name)
                    {
                        bail!(
                            "the bytes of {name} are a native entry outside the native library {}",
                            native.lib_name
                        );
                    }
                    if self.merge_entities && name == ENTITIES_ENTRY_NAME {
                        entities.push(trim_entity_list(data, Path::new(name))?.to_string());
                        continue;
                    }
                    let read = || Ok(Cow::Borrowed(data.as_slice()));
                    if add_single_entry(&mut writer, name, read, false, &mut seen, output, keep_manifest)? && !patched.remove(name.as_str())
                    {
                        duplicates.push(name.clone());
                    }
                    continue;
                }
                Source::Jar { path, filter, .. } => (path, *filter),
            };

            let opened = Jar::open(path)?;
            // The merge visits each source once, so the cell is empty here and takes the opened jar.
            let jar: &Jar = jars[i].get_or_init(move || opened);
            if let Some(natives) = natives.as_mut()
                && natives.index == i
            {
                natives.reserve(jar, path)?;
            }
            // The native source claims each of its native names and writes no bytes for them.
            let reserved = natives
                .as_ref()
                .filter(|natives| natives.index == i)
                .map(|natives| &natives.reserved);
            let source_rules = rules.get(&i);
            let source_directory_rules = directory_rules.get(&i);
            let overlay = overlays.get(&i);
            if let Some(overlay) = overlay {
                overlay.check_names(jar, path, output)?;
            }
            for entry in jar.entries() {
                // The filter judges the name in the source jar. A rule renames or skips the entry before every other
                // check, so each other check reads the new name.
                let rule = source_rules.and_then(|rules| rules.get(entry.name).copied()).or_else(|| {
                    source_directory_rules.and_then(|rules| rules.iter().find(|rule| entry.name.starts_with(rule.entry.as_str())).copied())
                });
                let name: &str = match rule {
                    None => entry.name,
                    Some(rule) => {
                        applied.insert(rule.id.as_str());
                        match &rule.target {
                            Some(target) => target,
                            None => continue,
                        }
                    }
                };
                if self.validate_entry_names {
                    distpath::validate_entry_name(name).with_context(|| path.display().to_string())?;
                }
                if self.reject_native_entries && is_residual_native_entry(name) {
                    bail!(
                        "{} contains native entry {name}; keep this jar with the Kotlin packer",
                        path.display()
                    );
                }
                if self.merge_entities && name == ENTITIES_ENTRY_NAME {
                    let data = jar.data(&entry)?;
                    entities.push(trim_entity_list(&data, path)?.to_string());
                    continue;
                }
                let is_manifest = name == MANIFEST_ENTRY_NAME;
                if (is_manifest && !keep_manifest) || !filter.accepts(entry.name) {
                    continue;
                }
                let is_module_manifest = is_manifest && filter == EntryFilter::ModuleOutput;
                // A module manifest is read before the duplicate check: its content decides whether it is one at
                // all, and the `Boot-Class-Path` check below reads it again. Every other entry is read after the check.
                let mut manifest = None;
                if is_module_manifest {
                    let data = jar.data(&entry)?;
                    if is_rule_manifest(&data) {
                        continue;
                    }
                    manifest = Some(data);
                    if let Some(first) = module_manifest {
                        bail!(
                            "{}: two module manifests, from {} and {}",
                            output.display(),
                            first.display(),
                            path.display()
                        );
                    }
                    module_manifest = Some(path);
                }
                // This check comes before the duplicate check. In natives mode a second copy of a native is an error,
                // not a collision. The tree is written from the native library alone.
                if let (Some(natives), Some(native)) = (&natives, &self.native)
                    && i != natives.index
                    && nativelib::is_native_entry(name)
                {
                    bail!(
                        "{} contains native entry {name} outside the native library {}",
                        path.display(),
                        native.lib_name
                    );
                }
                if !seen.insert(name) {
                    if !patched.remove(name) {
                        duplicates.push(name.to_string());
                    }
                    continue;
                }
                if reserved.is_some_and(|reserved| reserved.contains(name)) {
                    continue;
                }

                if let Some(overlay) = overlay
                    && let Some(replacement) = overlay.entry(entry.name)
                {
                    let data = overlay.jar.data(&replacement).with_context(|| overlay.path.display().to_string())?;
                    at_output(writer.add(name, &data, replacement.crc, true), output)?;
                    continue;
                }
                let data = match manifest {
                    Some(data) => data,
                    None => jar.data(&entry)?,
                };
                if is_module_manifest {
                    check_boot_class_path(&data, path, output, &jar_name)?;
                }
                at_output(writer.add(name, &data, entry.crc, true), output)?;
            }
        }
        if let Some(rule) = self.entry_rules.iter().find(|rule| !applied.contains(rule.id.as_str())) {
            bail!(
                "{}: the entry rule {} names '{}', and none of its jars has that entry",
                output.display(),
                rule.id,
                rule.entry
            );
        }

        if !entities.is_empty() {
            let data = entities.join("\n");
            at_output(
                writer.add(ENTITIES_ENTRY_NAME, data.as_bytes(), crc32fast::hash(data.as_bytes()), false),
                output,
            )?;
        }
        let (file, closed_size) = at_output(writer.close(), output)?;
        let (content_hash, bytes_written) = file.finish();
        debug_assert_eq!(bytes_written, closed_size, "the file got another byte count than the writer wrote");
        Ok(MergeReport {
            duplicates,
            bytes_written,
            content_hash,
        })
    }

    /// Checks what the type of [`Source`] cannot state: the entry names and the paths.
    #[expect(
        clippy::unnecessary_debug_formatting,
        reason = "the Debug form quotes the path, and a refusal keeps its text"
    )]
    fn validate_sources(&self) -> Result<()> {
        if let Some(native) = &self.native {
            native.validate(&self.output)?;
            if self.reject_native_entries {
                bail!(
                    "{}: a native reservation and rejected native entries cannot be combined",
                    self.output.display()
                );
            }
        }
        self.validate_entry_rules()?;
        for source in &self.sources {
            match source {
                Source::File { name, path, .. } => {
                    if self.validate_entry_names {
                        distpath::validate_entry_name(name)?;
                    }
                    if path.as_os_str().is_empty() {
                        bail!("invalid file source {name:?}");
                    }
                }
                Source::Bytes { name, .. } => {
                    if self.validate_entry_names {
                        distpath::validate_entry_name(name)?;
                    }
                }
                Source::Jar { path, .. } => {
                    if path.as_os_str().is_empty() {
                        bail!("invalid archive source {path:?}");
                    }
                }
            }
        }
        Ok(())
    }
}

impl MergeSpec {
    /// Opens the archive of each [`LibraryOverlay`], with its entries by name, by the index of its library source.
    fn open_overlays(&self) -> Result<HashMap<usize, OpenOverlay<'_>>> {
        let mut result = HashMap::new();
        for overlay in &self.library_overlays {
            let Some(Source::Jar {
                path: source,
                filter: EntryFilter::Library,
                ..
            }) = self.sources.get(overlay.source)
            else {
                bail!(
                    "{}: the overlay {} names no library source",
                    self.output.display(),
                    overlay.path.display()
                );
            };
            if let Some(native) = &self.native
                && self.native_source_index(native)? == overlay.source
            {
                bail!(
                    "{}: the native library {} takes no overlay; its native tree holds the signed files",
                    self.output.display(),
                    source.display()
                );
            }
            let jar = Jar::open(&overlay.path)?;
            let names: HashMap<String, usize> = jar
                .entries()
                .enumerate()
                .map(|(index, entry)| (entry.name.to_owned(), index))
                .collect();
            let opened = OpenOverlay {
                path: &overlay.path,
                jar,
                names,
            };
            if result.insert(overlay.source, opened).is_some() {
                bail!(
                    "{}: two overlays for the library source {}",
                    self.output.display(),
                    source.display()
                );
            }
        }
        Ok(result)
    }

    /// Refuses an entry rule that names no library source, renames an entry to its own name, renames a directory, or
    /// names an entry that another rule of the source names. A directory rule names each entry under its directory.
    /// A natives jar takes no rule, because its native names are reserved by name.
    fn validate_entry_rules(&self) -> Result<()> {
        if self.entry_rules.is_empty() {
            return Ok(());
        }
        if self.native.is_some() {
            bail!("{}: an entry rule cannot be combined with the natives mode", self.output.display());
        }
        let mut named: HashSet<(usize, &str)> = HashSet::new();
        for rule in &self.entry_rules {
            if rule.id.is_empty() || rule.entry.is_empty() || rule.target.as_ref().is_some_and(String::is_empty) {
                bail!("{}: an entry rule states an empty id or entry name", self.output.display());
            }
            let Some(Source::Jar {
                path: source,
                filter: EntryFilter::Library,
                ..
            }) = self.sources.get(rule.source)
            else {
                bail!("{}: the entry rule {} names no library source", self.output.display(), rule.id);
            };
            if rule.is_directory() && rule.target.is_some() {
                bail!(
                    "{}: the entry rule {} renames the directory '{}'; a directory rule can only skip",
                    self.output.display(),
                    rule.id,
                    rule.entry
                );
            }
            if rule.target.as_deref() == Some(rule.entry.as_str()) {
                bail!(
                    "{}: the entry rule {} renames '{}' to the same name",
                    self.output.display(),
                    rule.id,
                    rule.entry
                );
            }
            if !named.insert((rule.source, rule.entry.as_str())) {
                bail!(
                    "{}: two entry rules name '{}' of {}",
                    self.output.display(),
                    rule.entry,
                    source.display()
                );
            }
            if rule.is_directory()
                && let Some(other) = self
                    .entry_rules
                    .iter()
                    .find(|other| other.source == rule.source && other.entry != rule.entry && other.entry.starts_with(rule.entry.as_str()))
            {
                bail!(
                    "{}: the entry rules name '{}' and '{}' under it of {}",
                    self.output.display(),
                    rule.entry,
                    other.entry,
                    source.display()
                );
            }
            if self.validate_entry_names
                && let Some(target) = &rule.target
            {
                distpath::validate_entry_name(target)?;
            }
        }
        Ok(())
    }
}

/// An opened [`LibraryOverlay`]: its archive and the index of each entry by its name.
struct OpenOverlay<'a> {
    path: &'a Path,
    jar: Jar,
    names: HashMap<String, usize>,
}

impl OpenOverlay<'_> {
    /// Refuses an overlay entry that the library jar `jar` at `path` does not hold, so a stale overlay fails.
    fn check_names(&self, jar: &Jar, path: &Path, output: &Path) -> Result<()> {
        let names: HashSet<&str> = jar.entries().map(|entry| entry.name).collect();
        if let Some(first) = self.names.keys().filter(|name| !names.contains(name.as_str())).min() {
            bail!(
                "{}: the overlay {} holds {first}, and the library jar {} has no entry of that name",
                output.display(),
                self.path.display(),
                path.display()
            );
        }
        Ok(())
    }

    /// The overlay entry `name`, or `None`.
    fn entry(&self, name: &str) -> Option<crate::reader::Entry<'_>> {
        let index = *self.names.get(name)?;
        self.jar.entries().nth(index)
    }
}

/// Names the jar in an I/O failure of the writer. A [`Writer`] does not know the path of its output. A refusal of the
/// writer names its entry or its limit already and stays as it is.
fn at_output<T>(result: Result<T>, output: &Path) -> Result<T> {
    result.map_err(|error| {
        if error.is::<io::Error>() {
            error.context(output.display().to_string())
        } else {
            error
        }
    })
}

/// Writes a single-entry source as one entry, and reports whether an earlier source already took the name. `read` gives
/// the bytes of the entry, and the function calls it only to write the entry.
///
/// A file source reads the whole file and does not map it. A single-file source is one small entry, so a map saves
/// nothing.
///
/// The manifest rules of the merge apply unchanged, so a file source cannot add a manifest that `keep_manifest` drops.
/// No source states a CRC for a file, so its CRC is always calculated, and no CRC check applies.
fn add_single_entry<'a, 'd>(
    writer: &mut Writer<impl Write>,
    name: &'a str,
    read: impl FnOnce() -> Result<Cow<'d, [u8]>>,
    patch: bool,
    seen: &mut HashSet<&'a str>,
    output: &Path,
    keep_manifest: bool,
) -> Result<bool> {
    if !patch && name == MANIFEST_ENTRY_NAME && !keep_manifest {
        return Ok(false);
    }
    if !seen.insert(name) {
        if patch {
            bail!("{}: patch {name} must precede every source of that entry", output.display());
        }
        return Ok(true);
    }

    let data = read()?;
    at_output(writer.add(name, &data, crc32fast::hash(&data), true), output)?;
    Ok(false)
}

/// The output of a merge: it passes each write on to the file, and hashes and counts the bytes that the file takes.
///
/// It sits between the write buffer of the [`Writer`] and the file, so it gets the buffer in chunks of up to 1 MiB, and
/// a larger entry in one chunk. [`xxh3::Hasher`] frames the stream in blocks of 256 KiB whatever the chunks are.
struct HashingWrite<W> {
    inner: W,
    hasher: xxh3::Hasher,
    bytes: u64,
}

impl<W: Write> HashingWrite<W> {
    const fn new(inner: W) -> Self {
        Self {
            inner,
            hasher: xxh3::Hasher::new(),
            bytes: 0,
        }
    }

    /// Returns the content hash and the byte count of what the file took, and closes the file.
    fn finish(self) -> (i64, u64) {
        (self.hasher.finish(), self.bytes)
    }
}

impl<W: Write> Write for HashingWrite<W> {
    fn write(&mut self, data: &[u8]) -> io::Result<usize> {
        let count = self.inner.write(data)?;
        self.hasher.update(&data[..count]);
        self.bytes += count as u64;
        Ok(count)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.inner.flush()
    }
}

/// The native entries that `reject-native-entries` refuses. The set has no `.tbd`, unlike
/// [`nativelib::is_native_entry`].
fn is_residual_native_entry(name: &str) -> bool {
    matches!(extension(name), ".so" | ".dylib" | ".jnilib" | ".dll" | ".exe")
        || name.ends_with("pty4j-unix-spawn-helper")
        || name.ends_with("icudtl.dat")
}

/// Trims the characters that the Kotlin `String.trim()` removes: the Unicode white space without U+0085, and U+001C to
/// U+001F. The list holds class names, so the merge refuses a list that is not UTF-8.
pub(crate) fn trim_entity_list<'a>(data: &'a [u8], source: &Path) -> Result<&'a str> {
    let Ok(text) = std::str::from_utf8(data) else {
        bail!("{}: {ENTITIES_ENTRY_NAME} is not valid UTF-8", source.display());
    };
    Ok(text.trim_matches(|value: char| value != '\u{85}' && (value.is_whitespace() || ('\u{1c}'..='\u{1f}').contains(&value))))
}

/// The main attribute of a Java agent manifest that names the jar to add to the boot class path.
const BOOT_CLASS_PATH: &str = "Boot-Class-Path";

/// The main attributes of the manifest that the build rules write into every module output. The rules_kotlin backend
/// assembles a module output with singlejar, which writes `Manifest-Version` and `Created-By` as the JAR specification
/// states, and the two build-graph attributes `Target-Label` and `Injecting-Rule-Kind`.
const RULE_MANIFEST_ATTRIBUTES: [&str; 4] = ["Manifest-Version", "Created-By", "Target-Label", "Injecting-Rule-Kind"];

/// The main attributes that only the build rules write. A module that states its own manifest never has them.
const BUILD_GRAPH_ATTRIBUTES: [&str; 2] = ["Target-Label", "Injecting-Rule-Kind"];

/// Reports whether a module manifest is the one that the build rules write for every module output: it has a
/// build-graph attribute and no main attribute beyond [`RULE_MANIFEST_ATTRIBUTES`]. Such a manifest states nothing
/// about the module, so it is no module manifest. A module that states its own manifest adds attributes beyond the
/// four, and that manifest is a module manifest. A manifest that is not UTF-8 is a module manifest, and
/// [`check_boot_class_path`] refuses it.
pub(crate) fn is_rule_manifest(data: &[u8]) -> bool {
    let Ok(text) = std::str::from_utf8(data) else {
        return false;
    };
    let names = main_attribute_names(text);
    let known = |name: &str, table: &[&str]| table.iter().any(|known| name.eq_ignore_ascii_case(known));
    names.iter().any(|name| known(name, &BUILD_GRAPH_ATTRIBUTES)) && names.iter().all(|name| known(name, &RULE_MANIFEST_ATTRIBUTES))
}

/// Refuses a module manifest whose `Boot-Class-Path` main attribute is not `jar_name`, the file name of the jar at
/// `output`. A Java agent names its own jar in this attribute, so the attribute must name the jar that the merge
/// writes. A manifest without the attribute passes.
pub(crate) fn check_boot_class_path(data: &[u8], source: &Path, output: &Path, jar_name: &str) -> Result<()> {
    let Ok(text) = std::str::from_utf8(data) else {
        bail!(
            "{}: the module manifest of {} is not valid UTF-8",
            output.display(),
            source.display()
        );
    };
    for value in main_attribute_values(text, BOOT_CLASS_PATH) {
        if value != jar_name {
            bail!(
                "{}: the module manifest of {} has `{BOOT_CLASS_PATH}: {value}`, but the jar is {jar_name}",
                output.display(),
                source.display()
            );
        }
    }
    Ok(())
}

/// Returns the logical lines of the main section of a manifest, in manifest order. The main section ends at the first
/// empty line. A line that starts with a space continues the line before it.
fn main_section_lines(text: &str) -> Vec<String> {
    let mut lines: Vec<String> = Vec::new();
    for line in text.split('\n') {
        let line = line.strip_suffix('\r').unwrap_or(line);
        if line.is_empty() {
            break;
        }
        match (line.strip_prefix(' '), lines.last_mut()) {
            (Some(continuation), Some(last)) => last.push_str(continuation),
            _ => lines.push(line.to_string()),
        }
    }
    lines
}

/// Returns the name of each main attribute of a manifest, in manifest order. A line without a `:` is no attribute.
fn main_attribute_names(text: &str) -> Vec<String> {
    main_section_lines(text)
        .iter()
        .filter_map(|line| line.split_once(':').map(|(key, _)| key.to_string()))
        .collect()
}

/// Returns each value of the main attribute `name` of a manifest, in manifest order. The attribute name matches without
/// regard to ASCII case, as the JAR specification states.
pub(crate) fn main_attribute_values(text: &str, name: &str) -> Vec<String> {
    main_section_lines(text)
        .iter()
        .filter_map(|line| {
            let (key, value) = line.split_once(':')?;
            key.eq_ignore_ascii_case(name).then_some(value)
        })
        .map(|value| value.strip_prefix(' ').unwrap_or(value).to_string())
        .collect()
}

#[cfg(test)]
mod tests;
