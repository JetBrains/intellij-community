//! The write step: it resolves the operations, checks every name, and writes each output in place.

use std::collections::hash_map::Entry as MapEntry;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::rc::Rc;

use anyhow::{Context as _, Result, bail};
use distpath::path_identity;
use filemeta::{Entry, EntryType};
use jarpack::{LibraryOverlay, ManifestMode, MergeSpec};
use planfile::contract::{ArtifactKind, Asset, AssetKind, Filter, Manifest, Operation, Producer, Reference, Source};

use crate::layout_archive::LayoutArchive;
use crate::paths::{self, FileId};
use crate::plan::{Execution, source_filter, validate_plugin_links};

/// What one resolved operation writes at its destination.
pub(crate) enum Action {
    Jar(Box<MergeSpec>),
    Copy(PathBuf),
    /// A file of a layout tree. [`Resolver::write_layout_tree`] writes it.
    LayoutFile,
    Directory,
    Symlink(String),
}

/// One operation with its inputs resolved. A tree operation resolves into one operation per tree entry.
pub(crate) struct Resolved {
    pub(crate) destination: String,
    /// The mode to set: the declared mode of a jar or a copy, and the mode that the tree resolution gives a tree entry.
    pub(crate) mode: u32,
    pub(crate) action: Action,
}

impl Resolved {
    const fn is_directory(&self) -> bool {
        matches!(self.action, Action::Directory)
    }
}

impl Execution {
    /// Creates one plugin directory and a separate inventory. It reads no independent asset.
    ///
    /// The directory must be absent or a real directory. The write owns it: it empties the directory first, and then
    /// writes each output in place. So the write creates no other file and renames nothing. The check of the names
    /// comes before the first write, and it compares the case identities of the names. A failed write can leave a
    /// partial output, and Bazel discards the outputs of a failed action.
    pub fn write(&self, output_directory: &Path, inventory: &Path) -> Result<()> {
        if output_directory.as_os_str().is_empty() || inventory.as_os_str().is_empty() {
            bail!("output directory and inventory file are required");
        }
        let output = fscopy::absolute_path(output_directory)?;
        let mut resolver = Resolver::new(self);
        let mut operations = self.resolve_operations(&mut resolver)?;
        check_output_names(&operations)?;
        empty_output_directory(&output)?;
        filemeta::create_dir_all_0755(&output)?;
        fscopy::set_mode(&output, filemeta::DIRECTORY_MODE)?;
        reserve_directories(&output, &operations)?;
        let mut files = Vec::with_capacity(operations.len());
        let mut links = Vec::new();
        for resolved in &mut operations {
            let destination = paths::host(&output, &resolved.destination);
            let mut file = match &mut resolved.action {
                Action::Directory | Action::LayoutFile => continue,
                Action::Symlink(target) => {
                    links.push((resolved.destination.clone(), target.clone()));
                    continue;
                }
                Action::Jar(spec) => {
                    spec.output.clone_from(&destination);
                    let merged = spec.merge().with_context(|| resolved.destination.clone())?;
                    // The merge hashes the jar as it writes it, so the jar is not read again.
                    Entry {
                        relative_path: resolved.destination.clone(),
                        entry_type: EntryType::File,
                        hash: merged.content_hash,
                        size: merged.bytes_written,
                        ..Entry::default()
                    }
                }
                Action::Copy(input) => {
                    fscopy::clone_or_copy(input, &destination)?;
                    // The inspection runs before the chmod, because a declared mode can deny the read.
                    filemeta::inspect(&destination, &resolved.destination)?
                }
            };
            fscopy::set_mode(&destination, resolved.mode)?;
            // The inventory records the mode the packer set. POSIX reads the same bits back, and NTFS stores none.
            file.mode = resolved.mode;
            file.executable = resolved.mode & 0o111 != 0;
            files.push(file);
        }
        for operation in &self.recipe.operations {
            if let Operation::LayoutTree { destination, layout } = operation {
                resolver
                    .write_layout_tree(&paths::host(&output, destination), layout)
                    .with_context(|| destination.clone())?;
            }
        }
        for resolved in operations.iter().filter(|resolved| matches!(resolved.action, Action::LayoutFile)) {
            let destination = paths::host(&output, &resolved.destination);
            let mut file = filemeta::inspect(&destination, &resolved.destination)?;
            file.mode = resolved.mode;
            file.executable = resolved.mode & 0o111 != 0;
            files.push(file);
        }
        // The links come after every file. No link resolves through another link, so each link finds the kind of its
        // target.
        for (name, target) in links {
            let destination = paths::host(&output, &name);
            paths::create_symlink(&target, &destination).with_context(|| destination.display().to_string())?;
            files.push(filemeta::inspect(&destination, &name)?);
        }
        let mut directories: Vec<&Resolved> = operations.iter().filter(|resolved| resolved.is_directory()).collect();
        directories.sort_by(|first, second| second.destination.cmp(&first.destination));
        for resolved in directories {
            let destination = paths::host(&output, &resolved.destination);
            fscopy::set_mode(&destination, resolved.mode)?;
            let mut entry = filemeta::inspect(&destination, &resolved.destination)?;
            entry.mode = resolved.mode;
            files.push(entry);
        }
        filemeta::write(inventory, &files)?;
        fscopy::set_mode(inventory, 0o644)?;
        Ok(())
    }

    /// Resolves every operation and lists every entry. It writes nothing.
    fn resolve_operations(&self, resolver: &mut Resolver<'_>) -> Result<Vec<Resolved>> {
        let mut operations = Vec::with_capacity(self.recipe.operations.len());
        for operation in &self.recipe.operations {
            match operation {
                Operation::CopyTree { destination, input } => {
                    let root = PathBuf::from(&self.artifacts[&input.artifact].root);
                    operations.extend(resolve_directory_tree(destination, &root).with_context(|| destination.clone())?);
                }
                Operation::LayoutTree { destination, layout } => {
                    operations.extend(resolver.layout_tree(destination, layout).with_context(|| destination.clone())?);
                }
                Operation::Copy { destination, mode, input } => {
                    resolver.refuse_signed_copy(&input.artifact).with_context(|| destination.clone())?;
                    operations.push(Resolved {
                        destination: destination.clone(),
                        mode: *mode,
                        action: Action::Copy(resolver.resolve(input)?),
                    });
                }
                Operation::Jar {
                    destination,
                    mode,
                    sources,
                    merge_entities,
                } => {
                    let mut spec = MergeSpec {
                        merge_entities: *merge_entities,
                        validate_entry_names: true,
                        ..MergeSpec::default()
                    };
                    for source in sources {
                        match source {
                            Source::Layout(layout) => {
                                let entries = resolver.layout_entries(layout).with_context(|| destination.clone())?;
                                spec.sources.extend(entries);
                            }
                            Source::Patch { entry, input, manifest } => {
                                let patch = jarpack::Source::patch(entry.clone(), resolver.resolve(input)?);
                                spec.sources.push(patch.with_manifest(manifest_mode(*manifest)));
                            }
                            Source::Archive { input, filter, manifest } => {
                                spec.sources.push(jarpack::Source::Jar {
                                    path: resolver.resolve(input)?,
                                    filter: source_filter(*filter),
                                    manifest: Some(manifest_mode(*manifest)),
                                });
                                let overlay = &self.artifacts[&input.artifact].overlay;
                                if !overlay.is_empty() && *filter == Filter::Library {
                                    spec.library_overlays.push(LibraryOverlay {
                                        source: spec.sources.len() - 1,
                                        path: PathBuf::from(overlay),
                                    });
                                }
                            }
                        }
                    }
                    operations.push(Resolved {
                        destination: destination.clone(),
                        mode: *mode,
                        action: Action::Jar(Box::new(spec)),
                    });
                }
            }
        }
        let independent: Vec<&Asset> = (self.recipe.assets.iter())
            .filter(|asset| asset.producer == Producer::Independent)
            .collect();
        let destinations: Vec<&str> = independent.iter().map(|asset| asset.destination.as_str()).collect();
        check_independent_namespace(&destinations, &operations)?;
        let mut nodes: Vec<(String, bool)> = operations
            .iter()
            .map(|resolved| (resolved.destination.clone(), resolved.is_directory()))
            .collect();
        // An independent jar is a file node. The native tree of a reused natives jar is a directory node.
        nodes.extend((independent.iter()).map(|asset| (asset.destination.clone(), asset.kind == AssetKind::Tree)));
        validate_plugin_links(&nodes, &links_of(&operations))?;
        Ok(operations)
    }
}

const fn manifest_mode(manifest: Manifest) -> ManifestMode {
    match manifest {
        Manifest::Keep => ManifestMode::Keep,
        Manifest::Drop => ManifestMode::Drop,
    }
}

/// Refuses a remainder entry that collides with an independent file or native tree. A tree operation writes entries
/// that the asset table does not name, so the plan cannot make this check.
///
/// The composer writes each independent file beside the remainder. The check compares the case identities of the names,
/// so the result does not depend on the file system of the build.
fn check_independent_namespace(independent: &[&str], operations: &[Resolved]) -> Result<()> {
    if independent.is_empty() {
        return Ok(());
    }
    // Each remainder name and each parent of one, mapped to the remainder entry.
    let mut names: HashMap<String, &str> = HashMap::new();
    // Each remainder name that is not a directory.
    let mut files: HashMap<String, &str> = HashMap::new();
    for resolved in operations.iter().filter(|resolved| !resolved.destination.is_empty()) {
        let entry = resolved.destination.as_str();
        let key = path_identity(entry)?;
        if !resolved.is_directory() {
            files.insert(key.clone(), entry);
        }
        names.insert(key, entry);
        let mut parent = distpath::dir(entry);
        while parent != "." {
            names.entry(path_identity(&parent)?).or_insert(entry);
            parent = distpath::dir(&parent);
        }
    }
    for destination in independent {
        if let Some(entry) = names.get(&path_identity(destination)?) {
            bail!("conflicting output destination {destination:?}: the remainder writes {entry:?}");
        }
        let mut parent = distpath::dir(destination);
        while parent != "." {
            if let Some(file) = files.get(&path_identity(&parent)?) {
                bail!("conflicting output directory {parent:?} of {destination:?}: the remainder writes the file {file:?}");
            }
            parent = distpath::dir(&parent);
        }
    }
    Ok(())
}

fn links_of(operations: &[Resolved]) -> BTreeMap<String, String> {
    operations
        .iter()
        .filter_map(|resolved| match &resolved.action {
            Action::Symlink(target) => Some((resolved.destination.clone(), target.clone())),
            _ => None,
        })
        .collect()
}

fn parent_of(path: &Path) -> &Path {
    path.parent().unwrap_or(path)
}

/// Resolves the inputs of the operations. It caches each resolved reference and each opened layout archive.
pub(crate) struct Resolver<'a> {
    pub(crate) execution: &'a Execution,
    cache: HashMap<Reference, PathBuf>,
    /// The transport backing root of each raw directory whose members are absolute Bazel links.
    pub(crate) transport_roots: HashMap<String, PathBuf>,
    /// The opened layout archives by their physical path.
    pub(crate) archives: HashMap<PathBuf, LayoutArchive>,
    /// The entries of each read overlay by their name, by the artifact ID.
    overlays: HashMap<String, Rc<OverlayEntries>>,
}

/// The file entries of an overlay by their name.
pub(crate) type OverlayEntries = HashMap<String, Vec<u8>>;

impl<'a> Resolver<'a> {
    fn new(execution: &'a Execution) -> Self {
        Self {
            execution,
            cache: HashMap::new(),
            transport_roots: HashMap::new(),
            archives: HashMap::new(),
            overlays: HashMap::new(),
        }
    }

    /// The file entries of the overlay of the artifact `id` by their name, or `None` for an artifact without an overlay.
    pub(crate) fn overlay(&mut self, id: &str) -> Result<Option<Rc<OverlayEntries>>> {
        let artifact = &self.execution.artifacts[id];
        if artifact.overlay.is_empty() {
            return Ok(None);
        }
        if let Some(entries) = self.overlays.get(id) {
            return Ok(Some(Rc::clone(entries)));
        }
        // The native files tool writes the overlay with the jar writer, so the jar reader reads it, as the merge does.
        let path = PathBuf::from(&artifact.overlay);
        let jar = jarpack::Jar::open(&path).with_context(|| format!("the overlay of {id}"))?;
        let mut entries = HashMap::new();
        for entry in jar.entries() {
            let data = jar.data(&entry).with_context(|| format!("the overlay of {id}"))?;
            entries.insert(entry.name.to_owned(), data.into_owned());
        }
        let entries = Rc::new(entries);
        self.overlays.insert(id.to_owned(), Rc::clone(&entries));
        Ok(Some(entries))
    }

    /// Refuses a plain copy of the artifact `id` when its overlay holds an entry. The copy would ship the jar with the
    /// unsigned native entries, so the plan must merge or extract the jar instead.
    pub(crate) fn refuse_signed_copy(&mut self, id: &str) -> Result<()> {
        if let Some(entries) = self.overlay(id)?
            && !entries.is_empty()
        {
            let mut names: Vec<&str> = entries.keys().map(String::as_str).collect();
            names.sort_unstable();
            bail!(
                "the input {id} is copied as it is, but it has signed native entries: {}",
                names.join(", ")
            );
        }
        Ok(())
    }

    /// Returns the physical path of the regular file that the reference names.
    pub(crate) fn resolve(&mut self, reference: &Reference) -> Result<PathBuf> {
        if let Some(file) = self.cache.get(reference) {
            return Ok(file.clone());
        }
        let artifact = &self.execution.artifacts[&reference.artifact];
        let root = fscopy::real_path(Path::new(&artifact.root))?;
        let mut file = root.clone();
        if artifact.kind == ArtifactKind::Directory {
            if !fs::metadata(&root).is_ok_and(|metadata| metadata.is_dir()) {
                bail!("input {} is not a directory", artifact.id);
            }
            file = fscopy::real_path(&paths::host(&root, &reference.path))
                .with_context(|| format!("input {}/{}", artifact.id, reference.path))?;
            if !paths::within(&root, &file) {
                bail!("input {}/{} escapes its declared directory", artifact.id, reference.path);
            }
        }
        if !fs::metadata(&file).is_ok_and(|metadata| metadata.is_file()) {
            bail!("input {}/{} is not a regular file", artifact.id, reference.path);
        }
        self.cache.insert(reference.clone(), file.clone());
        Ok(file)
    }
}

/// Checks the names of all entries before the first write: the directories that Bazel created, each entry of the
/// operations and each parent of an entry. One name has one spelling, a file has no other entry of its name, and a
/// directory can repeat. The check compares the case identities of the names, so the result does not depend on the file
/// system of the build.
fn check_output_names(operations: &[Resolved]) -> Result<()> {
    let mut names = HashMap::new();
    for resolved in operations.iter().filter(|resolved| !resolved.destination.is_empty()) {
        let mut parent = distpath::dir(&resolved.destination);
        // The parents of a known directory are known too.
        while parent != "." && claim_name(&mut names, &parent, true)? {
            parent = distpath::dir(&parent);
        }
        claim_name(&mut names, &resolved.destination, resolved.is_directory())?;
    }
    Ok(())
}

/// Records the spelling of a name and whether it is a directory, by its case identity. It reports whether the name is
/// new.
fn claim_name(names: &mut HashMap<String, (String, bool)>, name: &str, directory: bool) -> Result<bool> {
    match names.entry(path_identity(name)?) {
        MapEntry::Vacant(slot) => {
            slot.insert((name.to_owned(), directory));
            Ok(true)
        }
        MapEntry::Occupied(slot) => {
            let (previous, previous_directory) = slot.get();
            if previous != name {
                bail!("conflicting output destinations {previous:?} and {name:?}");
            }
            if !(directory && *previous_directory) {
                bail!("conflicting output destination {name:?}");
            }
            Ok(false)
        }
    }
}

/// Creates every directory of the operations below the empty `root`, also a parent that no operation declares. Each
/// directory gets the mode 0755 under any umask.
fn reserve_directories(root: &Path, operations: &[Resolved]) -> Result<()> {
    let mut directories: HashSet<String> = HashSet::from([".".to_owned()]);
    for resolved in operations {
        let parent_path = if resolved.is_directory() {
            resolved.destination.clone()
        } else {
            distpath::dir(&resolved.destination)
        };
        let mut parent = ".".to_owned();
        for component in parent_path.split('/') {
            parent = distpath::join(&parent, component);
            if directories.contains(&parent) {
                continue;
            }
            let directory = paths::host(root, &parent);
            paths::create_directory(&directory).with_context(|| format!("conflicting output directory {parent:?}"))?;
            fscopy::set_mode(&directory, filemeta::DIRECTORY_MODE)?;
            directories.insert(parent.clone());
        }
    }
    Ok(())
}

/// Walks one raw directory in lexical order and turns every entry into a copy, directory, or symlink operation. An
/// absolute link is a Bazel transport file, which the operation copies from its backing root. It rejects aliased
/// entries, conflicting spellings, and unsafe links.
///
/// The walk reads no mode. A directory gets [`filemeta::DIRECTORY_MODE`], and a file gets [`filemeta::file_mode`] of
/// `false`.
pub(crate) fn resolve_directory_tree(destination: &str, tree_root: &Path) -> Result<Vec<Resolved>> {
    if !fs::symlink_metadata(tree_root).is_ok_and(|metadata| metadata.is_dir()) {
        bail!("tree root is not a directory: {}", tree_root.display());
    }
    let root = fscopy::real_path(tree_root)?;
    let mut operations = Vec::new();
    let mut nodes = Vec::new();
    let mut links = BTreeMap::new();
    let mut spellings: HashMap<String, String> = HashMap::new();
    let mut identities: HashSet<FileId> = HashSet::new();
    let mut backing_root: Option<PathBuf> = None;
    for item in walkdir::WalkDir::new(&root).sort_by_file_name() {
        let item = item.map_err(|error| paths::walk_error(&error))?;
        let mut source = item.path().to_path_buf();
        let walk_metadata = item.metadata().map_err(|error| paths::walk_error(&error))?;
        let mut transport_metadata = None;
        let relative = source.strip_prefix(&root).expect("a walk entry is below the walked root");
        let name = match distpath::slash_path(relative) {
            Some(name) if name.is_empty() => ".".to_owned(),
            Some(name) => {
                distpath::validate_relative_path(&name)?;
                name
            }
            None => bail!("unsupported tree entry name: {}", source.display()),
        };
        let action;
        let file_type = walk_metadata.file_type();
        if file_type.is_dir() {
            action = Action::Directory;
        } else if file_type.is_file() {
            action = Action::Copy(source.clone());
        } else if file_type.is_symlink() {
            let target = filemeta::read_link_target(&source).with_context(|| source.display().to_string())?;
            if paths::is_absolute_target(&target) {
                let (file, file_metadata, root) = resolve_transport_file(&target, &name, backing_root.as_deref())?;
                backing_root = Some(root);
                source = file;
                transport_metadata = Some(file_metadata);
                action = Action::Copy(source.clone());
            } else {
                if target.contains(['\r', '\n']) {
                    bail!("unsafe tree link: {}", source.display());
                }
                links.insert(name.clone(), target.clone());
                action = Action::Symlink(target);
            }
        } else {
            bail!("unsupported tree entry: {}", source.display());
        }
        if !matches!(action, Action::Symlink(_)) {
            let id = match &transport_metadata {
                Some(metadata) => paths::entry_id(&source, metadata),
                None => paths::walk_entry_id(&source, &walk_metadata),
            }
            .with_context(|| source.display().to_string())?;
            if !identities.insert(id) {
                bail!("aliased tree entry: {}", source.display());
            }
        }
        let mut prefix = name.clone();
        while prefix != "." {
            let identity = path_identity(&prefix)?;
            if let Some(previous) = spellings.get(&identity)
                && *previous != prefix
            {
                bail!("conflicting tree entries {previous:?} and {prefix:?}");
            }
            let parent = distpath::dir(&prefix);
            spellings.insert(identity, prefix);
            prefix = parent;
        }
        if name != "." {
            nodes.push((name.clone(), matches!(action, Action::Directory)));
        }
        if name == "." && destination.is_empty() {
            continue;
        }
        let mode = match action {
            Action::Symlink(_) => 0,
            Action::Directory => filemeta::DIRECTORY_MODE,
            _ => filemeta::file_mode(false),
        };
        operations.push(Resolved {
            destination: distpath::join(destination, &name),
            mode,
            action,
        });
    }
    validate_plugin_links(&nodes, &links)?;
    Ok(operations)
}

/// Finds the backing root of an absolute Bazel transport link: the target without the components of the relative
/// path of the link. The target must end with that relative path.
fn resolve_transport_entry(target: &str, relative_path: &str, previous_root: Option<&Path>) -> Result<(PathBuf, fs::Metadata, PathBuf)> {
    let mut root = fscopy::absolute_path(Path::new(target)).with_context(|| target.to_owned())?;
    for part in relative_path.split('/').rev() {
        if root.file_name().and_then(|name| name.to_str()) != Some(part) {
            bail!("transport link path conflicts with tree entry {relative_path:?}");
        }
        root = root.parent().map(Path::to_path_buf).unwrap_or(root);
    }
    resolve_transport_root_entry(&root, relative_path, previous_root)
}

fn resolve_transport_root_entry(
    root: &Path,
    relative_path: &str,
    previous_root: Option<&Path>,
) -> Result<(PathBuf, fs::Metadata, PathBuf)> {
    if !fs::symlink_metadata(root).is_ok_and(|metadata| metadata.is_dir()) {
        bail!("transport backing root is not a real directory: {}", root.display());
    }
    let root = fscopy::real_path(root)?;
    if let Some(previous) = previous_root
        && paths::file_id(previous).with_context(|| previous.display().to_string())?
            != paths::file_id(&root).with_context(|| root.display().to_string())?
    {
        bail!("tree files have conflicting transport roots");
    }
    let source = paths::host(&root, relative_path);
    let mut parent = parent_of(&source).to_path_buf();
    while paths::within(&root, &parent) {
        if !fs::symlink_metadata(&parent).is_ok_and(|metadata| metadata.is_dir()) {
            bail!("transport member parent is not a real directory: {}", parent.display());
        }
        if parent == root {
            break;
        }
        parent = parent_of(&parent).to_path_buf();
    }
    let metadata = fs::symlink_metadata(&source).with_context(|| format!("cannot inspect transport member {}", source.display()))?;
    Ok((source, metadata, root))
}

/// Resolves an absolute Bazel transport link to its backing file, which must be a regular file.
pub(crate) fn resolve_transport_file(
    target: &str,
    relative_path: &str,
    previous_root: Option<&Path>,
) -> Result<(PathBuf, fs::Metadata, PathBuf)> {
    let (source, metadata, root) = resolve_transport_entry(target, relative_path, previous_root)?;
    if !metadata.is_file() {
        bail!("transport member is not a regular file: {}", source.display());
    }
    Ok((source, metadata, root))
}

/// Empties the output directory before the write. An absent directory stays absent, and a link at the path fails.
///
/// Bazel deletes each declared output before the action runs. Without a sandbox, the files and the directories of a
/// former declaration stay, and the outputs of this action do not reuse them. The function removes a link below the
/// directory and does not follow it. Bazel can make a directory read-only, so the function makes it writable first.
fn empty_output_directory(directory: &Path) -> Result<()> {
    // A trailing separator makes the metadata follow a link at the path.
    let directory = paths::clean_host(directory);
    match fs::symlink_metadata(&directory) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| directory.display().to_string()),
        Ok(metadata) if !metadata.is_dir() => bail!("output is not a real directory: {}", directory.display()),
        Ok(_) => remove_children(&directory),
    }
}

fn remove_children(directory: &Path) -> Result<()> {
    fscopy::set_mode(directory, filemeta::DIRECTORY_MODE)?;
    for entry in fs::read_dir(directory).with_context(|| directory.display().to_string())? {
        let entry = entry.with_context(|| directory.display().to_string())?;
        let path = entry.path();
        let file_type = entry.file_type().with_context(|| path.display().to_string())?;
        if file_type.is_dir() {
            remove_children(&path)?;
            fs::remove_dir(&path)
        } else {
            remove_entry(&path, file_type)
        }
        .with_context(|| format!("cannot remove a stale output: {}", path.display()))?;
    }
    Ok(())
}

/// Removes a file or a link. Bazel sets the read-only attribute of an output on Windows, and a removal of such a file
/// fails there. So the function clears the attribute of a file first. A link to a directory is a directory entry on
/// Windows.
#[cfg(windows)]
fn remove_entry(path: &Path, file_type: fs::FileType) -> io::Result<()> {
    use std::os::windows::fs::FileTypeExt as _;

    if file_type.is_symlink_dir() {
        return fs::remove_dir(path);
    }
    if !file_type.is_symlink() {
        fscopy::set_mode(path, fscopy::conventional_mode(false))?;
    }
    fs::remove_file(path)
}

/// Removes a file or a link. The removal needs no write permission of the file itself.
#[cfg(not(windows))]
fn remove_entry(path: &Path, _file_type: fs::FileType) -> io::Result<()> {
    fs::remove_file(path)
}

#[cfg(test)]
mod tests;
