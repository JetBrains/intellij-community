//! The layout assets: the trees and jar entries that a layout-assets operation of the plan file writes from its raw
//! inputs. The remainder lists a layout tree first, and then writes its files in place. It packs layout entries as jar
//! sources.

use std::collections::HashSet;
use std::collections::hash_map::Entry;
use std::fs;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, anyhow, bail};
use javaglob::JavaGlob;
use planfile::contract::{ArtifactKind, LayoutAsset, LayoutAssets, LayoutTransform, LayoutTransformKind, Reference};

use crate::execute::{Action, OverlayEntries, Resolved, Resolver, resolve_transport_file};
use crate::layout_archive::{EntryKind, LayoutArchive};
use crate::layout_writer::{Content, EntriesWriter, LayoutWriter, TreeFiles, TreeNode, TreeWriter};
use crate::paths;
use crate::plan::{compile_globs, compile_includes, includes_entry, mapping_pattern};

/// Reports whether a declared mode has an executable bit. The mode of an asset and the mode of an archive header are
/// declared. Mode zero has no executable bit.
const fn has_executable_bit(mode: u32) -> bool {
    mode & 0o111 != 0
}

/// Removes the leading components. A path with too few components is dropped.
fn strip_layout_path(name: &str, components: u32) -> Option<String> {
    let parts: Vec<&str> = name.split('/').collect();
    let components = components as usize;
    (components < parts.len()).then(|| parts[components..].join("/"))
}

/// One resolved layout input.
enum LayoutInput {
    /// A raw directory without a path.
    Directory(PathBuf),
    /// A regular file with its metadata.
    File { path: PathBuf, metadata: fs::Metadata },
    /// A relative link that is a raw directory member. The path serves only the error messages.
    Symlink { path: PathBuf, target: String },
}

impl LayoutInput {
    fn path(&self) -> &Path {
        match self {
            Self::Directory(path) | Self::File { path, .. } | Self::Symlink { path, .. } => path,
        }
    }
}

/// The entry kind of a file system or walk metadata value.
#[derive(Clone, Copy)]
enum EntryFileType {
    File,
    Symlink,
    Directory,
    Other,
}

impl EntryFileType {
    fn from_fs(file_type: fs::FileType) -> Self {
        if file_type.is_file() {
            Self::File
        } else if file_type.is_symlink() {
            Self::Symlink
        } else if file_type.is_dir() {
            Self::Directory
        } else {
            Self::Other
        }
    }

    fn from_walkdir(file_type: walkdir::FileType) -> Self {
        if file_type.is_file() {
            Self::File
        } else if file_type.is_symlink() {
            Self::Symlink
        } else if file_type.is_dir() {
            Self::Directory
        } else {
            Self::Other
        }
    }
}

/// One entry of a layout tree walk: the slash path below the walked root, the host path, and the `lstat` file type.
struct TreeEntry {
    relative: String,
    full: PathBuf,
    file_type: EntryFileType,
}

/// Lists a directory in pre-order and raw directory order, the order of Kotlin's `Files.walk`. It does not sort and
/// does not follow links.
fn walk_layout_tree(root: &Path) -> Result<Vec<TreeEntry>> {
    let mut entries = Vec::new();
    for item in walkdir::WalkDir::new(root).min_depth(1) {
        let item = item.map_err(|error| paths::walk_error(&error))?;
        let metadata = item.metadata().map_err(|error| paths::walk_error(&error))?;
        let relative = item.path().strip_prefix(root).expect("a walk entry is below the walked root");
        let Some(relative) = distpath::slash_path(relative) else {
            bail!("unsupported layout source name: {}", item.path().display());
        };
        entries.push(TreeEntry {
            relative,
            full: item.path().to_path_buf(),
            file_type: EntryFileType::from_walkdir(metadata.file_type()),
        });
    }
    Ok(entries)
}

/// Accepts a directory root and returns its physical path. A Bazel sandbox may mount an input directory as a link to
/// the real artifact, so the root may be a link. The resolved path must be a directory.
fn layout_directory(root: &str) -> Result<PathBuf> {
    let absolute = fscopy::absolute_path(Path::new(root))?;
    let not_directory = |detail: &str| anyhow!("layout source is not a directory: {}{detail}", absolute.display());
    let resolved = fscopy::real_path(&absolute).map_err(|error| not_directory(&format!(": {error}")))?;
    if !fs::symlink_metadata(&resolved).is_ok_and(|metadata| metadata.is_dir()) {
        return Err(not_directory(""));
    }
    Ok(resolved)
}

/// Writes one file, link, or directory. The declared mode of the asset gives the executable bit of a file. The mode of
/// the source on disk gives nothing, so mode zero writes a file that is not executable.
fn copy_layout_entry(source: &Path, file_type: EntryFileType, destination: &str, mode: u32, writer: &mut dyn LayoutWriter) -> Result<()> {
    match file_type {
        EntryFileType::File => {
            // The writer gets the file itself, so it can clone the file.
            writer.file(destination, Content::File(source.to_path_buf()), has_executable_bit(mode))
        }
        EntryFileType::Symlink => {
            let target = filemeta::read_link_target(source).with_context(|| source.display().to_string())?;
            writer.symlink(destination, &target)
        }
        EntryFileType::Directory => writer.directory(destination),
        EntryFileType::Other => bail!("unsupported layout source: {}", source.display()),
    }
}

impl Resolver<'_> {
    /// Lists the entries of a layout-tree operation and writes nothing. The root of a destination that is not empty is
    /// an entry too. A directory gets [`filemeta::DIRECTORY_MODE`], and a file gets [`filemeta::file_mode`] of its
    /// declared executable flag.
    pub(crate) fn layout_tree(&mut self, destination: &str, layout: &LayoutAssets) -> Result<Vec<Resolved>> {
        let mut writer = TreeWriter::default();
        self.execute_layout(layout, &mut writer)?;
        let mut operations = Vec::new();
        if !destination.is_empty() {
            operations.push(Resolved {
                destination: destination.to_owned(),
                mode: filemeta::DIRECTORY_MODE,
                action: Action::Directory,
            });
        }
        for (name, node) in writer.into_entries() {
            let (mode, action) = match node {
                TreeNode::Directory => (filemeta::DIRECTORY_MODE, Action::Directory),
                TreeNode::File { executable } => (filemeta::file_mode(executable), Action::LayoutFile),
                TreeNode::Symlink(target) => (0, Action::Symlink(target)),
            };
            operations.push(Resolved {
                destination: distpath::join(destination, &name),
                mode,
                action,
            });
        }
        Ok(operations)
    }

    /// Writes the files of a layout-tree operation below `root`, as [`Resolver::layout_tree`] listed them. The
    /// directories must exist, and the caller creates the links.
    pub(crate) fn write_layout_tree(&mut self, root: &Path, layout: &LayoutAssets) -> Result<()> {
        self.execute_layout(layout, &mut TreeFiles::new(root))
    }

    /// Reads the file entries of a layout source and returns one single-entry jar source per entry.
    pub(crate) fn layout_entries(&mut self, layout: &LayoutAssets) -> Result<Vec<jarpack::Source>> {
        let mut writer = EntriesWriter::default();
        self.execute_layout(layout, &mut writer)?;
        Ok(writer.into_sources())
    }

    fn execute_layout(&mut self, layout: &LayoutAssets, writer: &mut dyn LayoutWriter) -> Result<()> {
        for asset in &layout.assets {
            let mut inputs = Vec::with_capacity(asset.sources.len());
            for index in &asset.sources {
                inputs.push(self.layout_input(&layout.inputs[*index])?);
            }
            let artifact = &layout.inputs[asset.sources[0]].artifact;
            let result = match &asset.transform {
                None => self
                    .refuse_signed_copy(artifact)
                    .and_then(|()| Self::copy_asset(&inputs[0], asset, writer)),
                Some(transform) => match transform.kind {
                    LayoutTransformKind::ArchiveTree => match self.overlay(artifact) {
                        Ok(overlay) => self.extract_archive(&inputs[0], overlay.as_deref(), asset, transform, writer),
                        Err(error) => Err(error),
                    },
                },
            };
            result.with_context(|| format!("layout asset {:?}", asset.destination))?;
        }
        Ok(())
    }

    /// Resolves one layout input. A raw directory without a path is a directory. Every other input is a file, or a
    /// relative link when a raw directory member is one.
    fn layout_input(&mut self, reference: &Reference) -> Result<LayoutInput> {
        let artifact = &self.execution.artifacts[&reference.artifact];
        if artifact.kind == ArtifactKind::Directory {
            let root = layout_directory(&artifact.root).with_context(|| format!("input {}", artifact.id))?;
            if reference.path.is_empty() {
                return Ok(LayoutInput::Directory(root));
            }
            if let Some(input) = self.directory_member(&artifact.id, &root, &reference.path)? {
                return Ok(input);
            }
        }
        let path = self.resolve(reference)?;
        let metadata = fs::metadata(&path).with_context(|| path.display().to_string())?;
        Ok(LayoutInput::File { path, metadata })
    }

    /// Resolves a linked member of a raw directory. An absolute link is a Bazel transport file. A relative link stays a
    /// link. Any other member goes through the ordinary file resolution.
    fn directory_member(&mut self, id: &str, root: &Path, path: &str) -> Result<Option<LayoutInput>> {
        let member = paths::host(root, path);
        let Ok(metadata) = fs::symlink_metadata(&member) else {
            return Ok(None);
        };
        if !metadata.file_type().is_symlink() {
            return Ok(None);
        }
        let target = filemeta::read_link_target(&member).with_context(|| member.display().to_string())?;
        if !paths::is_absolute_target(&target) {
            return Ok(Some(LayoutInput::Symlink { path: member, target }));
        }
        let (source, source_metadata, transport_root) =
            resolve_transport_file(&target, path, self.transport_roots.get(id).map(PathBuf::as_path))
                .with_context(|| format!("input {id}/{path}"))?;
        self.transport_roots.insert(id.to_owned(), transport_root);
        Ok(Some(LayoutInput::File {
            path: source,
            metadata: source_metadata,
        }))
    }

    /// Writes a plain copy. A directory is copied with every descendant in byte-sorted path order. The declared mode sets
    /// the regular files of a directory copy, and its directories get 0755.
    fn copy_asset(input: &LayoutInput, asset: &LayoutAsset, writer: &mut dyn LayoutWriter) -> Result<()> {
        let root = match input {
            LayoutInput::Symlink { target, .. } => return writer.symlink(&asset.destination, target),
            LayoutInput::File { path, metadata } => {
                return copy_layout_entry(
                    path,
                    EntryFileType::from_fs(metadata.file_type()),
                    &asset.destination,
                    asset.mode,
                    writer,
                );
            }
            LayoutInput::Directory(root) => root,
        };
        writer.directory(&asset.destination)?;
        let mut entries = walk_layout_tree(root)?;
        entries.sort_by(|first, second| first.relative.cmp(&second.relative));
        let mut transport_root = None;
        for entry in &entries {
            let (source, file_type) = transport_entry(entry, &mut transport_root)?;
            let destination = distpath::join(&asset.destination, &entry.relative);
            copy_layout_entry(&source, file_type, &destination, asset.mode, writer)?;
        }
        Ok(())
    }

    /// Writes the entries of one archive. One mapping serves the whole archive: the first mapping in declaration order
    /// that matches any stripped entry name. With mappings, an entry that no mapping matches is dropped. The include
    /// rules drop an entry before the mapping is selected, so a dropped entry selects no mapping. Only the selection
    /// needs a first visit of the archive, so a transform without mappings visits the archive once.
    ///
    /// An entry of `overlay` replaces the content of the archive entry of the same name, before any strip or mapping. It
    /// changes nothing else: the entry keeps its place, its mode and its selection.
    fn extract_archive(
        &mut self,
        input: &LayoutInput,
        overlay: Option<&OverlayEntries>,
        asset: &LayoutAsset,
        transform: &LayoutTransform,
        writer: &mut dyn LayoutWriter,
    ) -> Result<()> {
        let LayoutInput::File { path: file, .. } = input else {
            bail!("archive-tree requires an archive file: {}", input.path().display());
        };
        let includes = compile_includes(&transform.includes)?;
        let executables = compile_globs(&transform.executables, "invalid executable pattern")?;
        // A layout tree visits each archive twice: once to list the entries, and once to write the files.
        let archive = match self.archives.entry(file.clone()) {
            Entry::Occupied(entry) => entry.into_mut(),
            Entry::Vacant(entry) => entry.insert(LayoutArchive::open(file)?),
        };
        let strip = transform.strip_components;
        let mut selected = None;
        if !transform.mappings.is_empty() {
            let mut names = Vec::new();
            archive.visit(&mut |entry| {
                if let Some(stripped) = strip_layout_path(&entry.name, strip)
                    && includes_entry(&includes, &stripped)
                {
                    names.push(stripped);
                }
                Ok(())
            })?;
            for (index, mapping) in transform.mappings.iter().enumerate() {
                let candidate = JavaGlob::compile(mapping_pattern(mapping))?;
                if names.iter().any(|name| candidate.matches(name)) {
                    selected = Some((index, candidate));
                    break;
                }
            }
        }
        let rejects_duplicates = archive.rejects_duplicates();
        let mut written = HashSet::new();
        archive.visit(&mut |entry| {
            let Some(stripped) = strip_layout_path(&entry.name, strip) else {
                return Ok(());
            };
            if !includes_entry(&includes, &stripped) {
                return Ok(());
            }
            let mapped = if transform.mappings.is_empty() {
                stripped.clone()
            } else {
                let Some((index, matcher)) = &selected else {
                    return Ok(());
                };
                if !matcher.matches(&stripped) {
                    return Ok(());
                }
                let mapping = &transform.mappings[*index];
                let Some(remainder) = strip_layout_path(&stripped, mapping.strip_components) else {
                    return Ok(());
                };
                distpath::join(&mapping.destination, &remainder)
            };
            let target = distpath::join(&asset.destination, &mapped);
            if rejects_duplicates && !written.insert(target.clone()) {
                bail!("duplicate archive destination {target:?} in {}", file.display());
            }
            // A declared asset mode replaces the mode of the archive header.
            let mode = if asset.mode == 0 { entry.mode } else { asset.mode };
            match entry.kind {
                EntryKind::Directory => writer.directory(&target),
                EntryKind::File => {
                    let executable = has_executable_bit(mode) || executables.iter().any(|matcher| matcher.matches(&stripped));
                    if let Some(signed) = overlay.and_then(|overlay| overlay.get(&entry.name)) {
                        let mut read = || Ok(signed.clone());
                        return writer.file(&target, Content::Read(&mut read), executable);
                    }
                    let mut read = || entry.content().with_context(|| format!("{}: {}", file.display(), entry.name));
                    writer.file(&target, Content::Read(&mut read), executable)
                }
                EntryKind::Symlink => writer.symlink(&target, &entry.target),
            }
        })
    }
}

/// Replaces an absolute link by the Bazel transport file it names. Every other entry is returned as it is.
fn transport_entry(entry: &TreeEntry, transport_root: &mut Option<PathBuf>) -> Result<(PathBuf, EntryFileType)> {
    if !matches!(entry.file_type, EntryFileType::Symlink) {
        return Ok((entry.full.clone(), entry.file_type));
    }
    let target = filemeta::read_link_target(&entry.full).with_context(|| entry.full.display().to_string())?;
    if !paths::is_absolute_target(&target) {
        return Ok((entry.full.clone(), entry.file_type));
    }
    let (source, metadata, root) = resolve_transport_file(&target, &entry.relative, transport_root.as_deref())?;
    *transport_root = Some(root);
    Ok((source, EntryFileType::from_fs(metadata.file_type())))
}

#[cfg(test)]
mod tests;
