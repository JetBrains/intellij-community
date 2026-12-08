//! The writers of a layout payload: the list of one tree, the files of a listed tree, and the entries of one jar.

use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::Write as _;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};

use crate::paths;

/// The bytes of one layout file: an archive entry that the writer reads on request, or a regular file on disk, which
/// the tree writer clones.
pub(crate) enum Content<'a> {
    Read(&'a mut dyn FnMut() -> Result<Vec<u8>>),
    File(PathBuf),
}

/// Receives the entries of one layout payload in write order. A directory has the mode [`filemeta::DIRECTORY_MODE`],
/// and a file has [`filemeta::file_mode`] of its declared executable flag.
pub(crate) trait LayoutWriter {
    fn directory(&mut self, name: &str) -> Result<()>;
    fn file(&mut self, name: &str, content: Content<'_>, executable: bool) -> Result<()>;
    fn symlink(&mut self, name: &str, target: &str) -> Result<()>;
}

/// One entry of a listed tree.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) enum TreeNode {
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

/// Lists one tree in memory and writes nothing. The first claim of a path wins, and a claim of another kind fails. Each
/// parent of an entry is a directory of the tree.
#[derive(Default)]
pub(crate) struct TreeWriter {
    claimed: HashMap<String, TreeNode>,
}

impl TreeWriter {
    /// The entries in the order of a walk that sorts the names of each directory.
    pub(crate) fn into_entries(self) -> Vec<(String, TreeNode)> {
        let mut entries: Vec<(String, TreeNode)> = self.claimed.into_iter().collect();
        entries.sort_by(|(first, _), (second, _)| first.split('/').cmp(second.split('/')));
        entries
    }

    /// Records a path. It reports whether this is the first claim.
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

    /// Claims each parent of `name` as a directory. A parent that is a file or a link fails.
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
}

impl LayoutWriter for TreeWriter {
    fn directory(&mut self, name: &str) -> Result<()> {
        if !name.is_empty() {
            self.claim(name, TreeNode::Directory)?;
        }
        Ok(())
    }

    fn file(&mut self, name: &str, _content: Content<'_>, executable: bool) -> Result<()> {
        self.claim(name, TreeNode::File { executable })?;
        Ok(())
    }

    fn symlink(&mut self, name: &str, target: &str) -> Result<()> {
        let target = normalize_layout_link_target(target);
        validate_layout_link(name, &target)?;
        self.claim(name, TreeNode::Symlink(target))?;
        Ok(())
    }
}

/// Writes the files of a tree that a [`TreeWriter`] listed from the same calls, below `root`. The directories exist
/// already, and the caller creates the links after every file. The first file of a path wins.
pub(crate) struct TreeFiles {
    root: PathBuf,
    written: HashSet<String>,
}

impl TreeFiles {
    pub(crate) fn new(root: &Path) -> Self {
        Self {
            root: root.to_path_buf(),
            written: HashSet::new(),
        }
    }
}

impl LayoutWriter for TreeFiles {
    fn directory(&mut self, _name: &str) -> Result<()> {
        Ok(())
    }

    fn file(&mut self, name: &str, content: Content<'_>, executable: bool) -> Result<()> {
        if !self.written.insert(name.to_owned()) {
            return Ok(());
        }
        let target = paths::host(&self.root, name);
        match content {
            Content::Read(read) => {
                let bytes = read()?;
                let mut output = fs::File::create_new(&target).with_context(|| target.display().to_string())?;
                output.write_all(&bytes).with_context(|| target.display().to_string())?;
            }
            Content::File(source) => fscopy::clone_or_copy(&source, &target)?,
        }
        Ok(fscopy::set_mode(&target, filemeta::file_mode(executable))?)
    }

    fn symlink(&mut self, _name: &str, _target: &str) -> Result<()> {
        Ok(())
    }
}

/// Spells a link target the way `java.nio.file.Path.of` does, because the Kotlin writer created every link through it.
/// Repeated slashes collapse into one, and a trailing slash is removed. The components `.` and `..` stay as they are. A
/// target of slashes only becomes `/`.
pub(crate) fn normalize_layout_link_target(target: &str) -> String {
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

/// Accepts a relative link whose resolved target stays inside the tree.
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

/// Collects the file entries of one jar source in memory. The first destination wins, a directory is a no-op, and a
/// link fails. A regular file on disk is its own source.
#[derive(Default)]
pub(crate) struct EntriesWriter {
    names: HashSet<String>,
    entries: Vec<jarpack::Source>,
}

impl EntriesWriter {
    /// The jar sources of the entries, in write order.
    pub(crate) fn into_sources(self) -> Vec<jarpack::Source> {
        self.entries
    }
}

impl LayoutWriter for EntriesWriter {
    fn directory(&mut self, _name: &str) -> Result<()> {
        Ok(())
    }

    fn file(&mut self, name: &str, content: Content<'_>, _executable: bool) -> Result<()> {
        distpath::validate_relative_path(name)?;
        if !self.names.insert(name.to_owned()) {
            return Ok(());
        }
        let source = match content {
            Content::Read(read) => jarpack::Source::bytes(name, read()?),
            Content::File(file) => jarpack::Source::file(name, file),
        };
        self.entries.push(source.with_manifest(jarpack::ManifestMode::Keep));
        Ok(())
    }

    fn symlink(&mut self, name: &str, _target: &str) -> Result<()> {
        bail!("a jar layout asset cannot contain the symbolic link {name:?}")
    }
}
