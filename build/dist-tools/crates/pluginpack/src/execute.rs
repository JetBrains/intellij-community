//! The write step: it resolves the operations, checks every name, and writes each output in place.

use std::collections::hash_map::Entry as MapEntry;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use distpath::path_identity;
use filemeta::{Entry, EntryType};
use jarpack::{ManifestMode, MergeSpec};
use planfile::contract::{ArtifactKind, Asset, AssetKind, Manifest, Operation, Producer, Reference, Source};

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
    /// The directory must be absent or a real directory, and the inventory must not exist. The write first removes
    /// each file and each link in the directory, and it keeps the directories. Each output gets its bytes in place, so
    /// the write creates no other file and renames nothing. The check of the names comes before the
    /// first write, and it compares the case identities of the names. A failed write can leave a partial output, and
    /// Bazel discards the outputs of a failed action.
    pub fn write(&self, output_directory: &Path, inventory_file: &Path) -> Result<()> {
        let (output, inventory, existing) = self.output_paths(output_directory, inventory_file)?;
        let mut resolver = Resolver::new(self);
        let mut operations = self.resolve_operations(&mut resolver, &output, &inventory)?;
        check_output_names(&existing, &operations)?;
        filemeta::create_dir_all_0755(&output)?;
        fscopy::set_mode(&output, filemeta::DIRECTORY_MODE)?;
        // The output exists now, so a case alias of the file system that puts the inventory into it shows.
        if overlapping_paths(&output, &inventory)? {
            bail!("inventory must be outside the payload directory");
        }
        reserve_directories(&output, &existing, &operations)?;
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
        filemeta::write(&inventory, &files)?;
        fscopy::set_mode(&inventory, 0o644)?;
        Ok(())
    }

    /// Resolves every operation and lists every entry. It refuses an output that overlaps a transport backing root of a
    /// tree, and it writes nothing.
    fn resolve_operations(&self, resolver: &mut Resolver<'_>, output: &Path, inventory: &Path) -> Result<Vec<Resolved>> {
        let mut operations = Vec::with_capacity(self.recipe.operations.len());
        for operation in &self.recipe.operations {
            match operation {
                Operation::CopyTree { destination, input } => {
                    let root = PathBuf::from(&self.artifacts[&input.artifact].root);
                    let (tree, backing_root) = resolve_directory_tree(destination, &root).with_context(|| destination.clone())?;
                    operations.extend(tree);
                    if let Some(backing_root) = backing_root {
                        for destination in [output, inventory] {
                            if overlapping_paths(destination, &backing_root)? {
                                bail!(
                                    "output overlaps the transport backing root {:?}",
                                    backing_root.display().to_string()
                                );
                            }
                        }
                    }
                }
                Operation::LayoutTree { destination, layout } => {
                    operations.extend(resolver.layout_tree(destination, layout).with_context(|| destination.clone())?);
                }
                Operation::Copy { destination, mode, input } => operations.push(Resolved {
                    destination: destination.clone(),
                    mode: *mode,
                    action: Action::Copy(resolver.resolve(input)?),
                }),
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
                            Source::Archive { input, filter, manifest } => spec.sources.push(jarpack::Source::Jar {
                                path: resolver.resolve(input)?,
                                filter: source_filter(*filter),
                                manifest: Some(manifest_mode(*manifest)),
                            }),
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

    /// Returns the physical output directory, the physical inventory file and the directories that Bazel created in
    /// the output directory.
    fn output_paths(&self, output_directory: &Path, inventory_file: &Path) -> Result<(PathBuf, PathBuf, Vec<String>)> {
        if output_directory.as_os_str().is_empty() || inventory_file.as_os_str().is_empty() {
            bail!("output directory and inventory file are required");
        }
        let existing = clear_stale_entries(output_directory)?;
        match fs::symlink_metadata(inventory_file) {
            Err(error) if error.kind() == io::ErrorKind::NotFound => {}
            _ => bail!("inventory must not exist: {}", inventory_file.display()),
        }
        let output = physical_path(output_directory)?;
        let inventory = physical_path(inventory_file)?;
        if overlapping_paths(&output, &inventory)? {
            bail!("inventory must be outside the payload directory");
        }
        for artifact in &self.inputs {
            let root = physical_path(Path::new(&artifact.root))?;
            for destination in [&output, &inventory] {
                if overlapping_paths(destination, &root)? {
                    bail!("output overlaps input {:?}", artifact.id);
                }
            }
        }
        Ok((output, inventory, existing))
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
}

impl<'a> Resolver<'a> {
    fn new(execution: &'a Execution) -> Self {
        Self {
            execution,
            cache: HashMap::new(),
            transport_roots: HashMap::new(),
            archives: HashMap::new(),
        }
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
fn check_output_names(existing: &[String], operations: &[Resolved]) -> Result<()> {
    let mut names = HashMap::new();
    for directory in existing {
        claim_name(&mut names, directory, true)?;
    }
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

/// Creates every directory of the operations below `root`, also a parent that no operation declares. A directory that
/// Bazel created stays. Each directory gets the mode 0755 under any umask.
fn reserve_directories(root: &Path, existing: &[String], operations: &[Resolved]) -> Result<()> {
    let existing: HashSet<&str> = existing.iter().map(String::as_str).collect();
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
            if !existing.contains(parent.as_str()) {
                paths::create_directory(&directory).with_context(|| format!("conflicting output directory {parent:?}"))?;
            }
            fscopy::set_mode(&directory, filemeta::DIRECTORY_MODE)?;
            directories.insert(parent.clone());
        }
    }
    Ok(())
}

/// Walks one raw directory in lexical order and turns every entry into a copy, directory, or symlink operation. An
/// absolute link is a Bazel transport file, which the operation copies from its backing root. It rejects aliased
/// entries, conflicting spellings, and unsafe links. The second result is the transport backing root.
///
/// The walk reads no mode. A directory gets [`filemeta::DIRECTORY_MODE`], and a file gets [`filemeta::file_mode`] of
/// `false`.
pub(crate) fn resolve_directory_tree(destination: &str, tree_root: &Path) -> Result<(Vec<Resolved>, Option<PathBuf>)> {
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
        let mut metadata = item.metadata().map_err(|error| paths::walk_error(&error))?;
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
        let file_type = metadata.file_type();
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
                metadata = file_metadata;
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
        if !matches!(action, Action::Symlink(_))
            && !identities.insert(paths::entry_id(&source, &metadata).with_context(|| source.display().to_string())?)
        {
            bail!("aliased tree entry: {}", source.display());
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
    Ok((operations, backing_root))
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

/// The absolute path of `file` with every link resolved. The path can have a tail that does not exist yet, and that
/// tail stays as it is.
fn physical_path(file: &Path) -> Result<PathBuf> {
    let absolute = fscopy::absolute_path(file)?;
    match fscopy::real_path(&absolute) {
        Ok(resolved) => Ok(resolved),
        Err(error) if error.kind() == io::ErrorKind::NotFound => match (absolute.parent(), absolute.file_name()) {
            (Some(parent), Some(name)) => Ok(physical_path(parent)?.join(name)),
            _ => Err(error.into()),
        },
        Err(error) => Err(error.into()),
    }
}

/// Reports whether one path is inside the other, also through a file system alias of an existing ancestor.
fn overlapping_paths(first: &Path, second: &Path) -> Result<bool> {
    if paths::within(first, second) || paths::within(second, first) {
        return Ok(true);
    }
    let (first_ancestor, first_suffix, first_id) = existing_path(first)?;
    let (second_ancestor, second_suffix, second_id) = existing_path(second)?;
    if first_id == second_id {
        return Ok(paths::within(&first_suffix, &second_suffix) || paths::within(&second_suffix, &first_suffix));
    }
    for (suffix, id, other) in [
        (&first_suffix, &first_id, &second_ancestor),
        (&second_suffix, &second_id, &first_ancestor),
    ] {
        if !suffix.as_os_str().is_empty() {
            continue;
        }
        let mut current = other.clone();
        loop {
            if paths::file_id(&current).with_context(|| current.display().to_string())? == *id {
                return Ok(true);
            }
            match current.parent() {
                Some(parent) => current = parent.to_path_buf(),
                None => break,
            }
        }
    }
    Ok(false)
}

/// Returns the nearest existing ancestor of `file`, the missing suffix below it (empty when `file` exists), and the
/// identity of the ancestor.
fn existing_path(file: &Path) -> Result<(PathBuf, PathBuf, FileId)> {
    let mut suffix = PathBuf::new();
    let mut current = file.to_path_buf();
    loop {
        match paths::file_id(&current) {
            Ok(id) => return Ok((current, suffix, id)),
            Err(error) if error.kind() == io::ErrorKind::NotFound => {
                let (Some(parent), Some(name)) = (current.parent(), current.file_name()) else {
                    return Err(error).with_context(|| current.display().to_string());
                };
                suffix = if suffix.as_os_str().is_empty() {
                    PathBuf::from(name)
                } else {
                    Path::new(name).join(&suffix)
                };
                current = parent.to_path_buf();
            }
            Err(error) => return Err(error).with_context(|| current.display().to_string()),
        }
    }
}

/// Accepts an absent path or a real directory, and removes each file and each link below the directory. It returns the
/// slash path of each directory below it, as the directory spells its entries.
///
/// Bazel creates the parent of each declared output and each declared tree before the action runs, and it deletes each
/// declared output. Without a sandbox, the files of a former declaration stay in the directory, so the function removes
/// them. It keeps every directory. A link to a directory is not a real directory, so the function removes the link and
/// not its target.
fn clear_stale_entries(directory: &Path) -> Result<Vec<String>> {
    let directory = paths::clean_host(directory);
    let metadata = match fs::symlink_metadata(&directory) {
        Ok(metadata) => metadata,
        Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(Vec::new()),
        Err(error) => return Err(error).with_context(|| directory.display().to_string()),
    };
    if !metadata.is_dir() {
        bail!("output is not a real directory: {}", directory.display());
    }
    let mut directories = Vec::new();
    clear_stale_files(&directory, "", &mut directories)?;
    Ok(directories)
}

fn clear_stale_files(directory: &Path, relative: &str, directories: &mut Vec<String>) -> Result<()> {
    for entry in fs::read_dir(directory).with_context(|| directory.display().to_string())? {
        let entry = entry.with_context(|| directory.display().to_string())?;
        let path = entry.path();
        let file_type = entry.file_type().with_context(|| path.display().to_string())?;
        if !file_type.is_dir() {
            remove_stale_entry(&path, file_type).with_context(|| format!("cannot remove a stale output: {}", path.display()))?;
            continue;
        }
        let Some(name) = entry.file_name().to_str().map(str::to_owned) else {
            bail!("unsupported output directory name: {}", path.display());
        };
        let name = distpath::join(relative, &name);
        clear_stale_files(&path, &name, directories)?;
        directories.push(name);
    }
    Ok(())
}

/// Removes a file or a link. Bazel sets the read-only attribute of an output on Windows, and a removal of such a file
/// fails there. So the function clears the attribute of a file first. A link to a directory is a directory entry on
/// Windows.
#[cfg(windows)]
fn remove_stale_entry(path: &Path, file_type: fs::FileType) -> io::Result<()> {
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
fn remove_stale_entry(path: &Path, _file_type: fs::FileType) -> io::Result<()> {
    fs::remove_file(path)
}

#[cfg(test)]
mod tests;
