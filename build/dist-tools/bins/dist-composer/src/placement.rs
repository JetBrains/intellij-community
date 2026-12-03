//! The check of the home placement that the Starlark rules state at analysis.
//!
//! A launch target gets its home from the runfiles tree, and Bazel writes that tree only from paths that analysis
//! knows. So each component states its placement in Starlark too. The composer checks that the placement names every
//! entry of the component manifests and nothing else. A difference fails the build, not the launch.
//!
//! A component of an `ij_plugin` target knows the destination of a content module jar only when its collector runs.
//! So its placement names the source of such a jar in `sources`, and the component manifest gives the destination. The
//! generation writer of `dev-home` finds the source by its runfile. A runfiles tree cannot place such a file.

use std::collections::{BTreeMap, HashSet};

use anyhow::{Result, bail};
use component::manifest::{ComponentEntry, ComponentManifest};
use serde::Deserialize;

/// The most problems that one error lists. The error states the count of the others.
const LISTED_PROBLEMS: usize = 20;

/// The placement of a home, keyed by the destination in slash form.
#[derive(Debug, Clone, Default, PartialEq, Eq, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Placement {
    /// A file destination and the path of its source, as the component manifest states the source.
    pub(crate) files: BTreeMap<String, String>,
    /// A directory destination and the path of the directory artifact that the home links there. The artifact holds
    /// every entry below the destination at the same relative path. A tree asset of a plugin is one.
    pub(crate) trees: BTreeMap<String, String>,
    /// The file destinations that need the executable bit.
    pub(crate) executables: Vec<String>,
    /// The sources, as the component manifest states them, of the files whose destination only the manifest states.
    /// Such a file is not executable and has no exact mode. A source of no manifest file places nothing.
    #[serde(default)]
    pub(crate) sources: Vec<String>,
}

/// Checks that `placement` states every entry of `manifests` and nothing else.
///
/// An entry below a tree must have its source at the same relative path in the tree. Every other file must be a placed
/// file with the same source and the same executable flag, and without an exact mode. A link must be below a tree,
/// because a runfiles tree holds no declared link, or at a placed file: the link of an unpacked archive. A directory entry outside a tree must hold a placed file, because a
/// runfiles tree has no empty directory.
pub(crate) fn check_placement(manifests: &[&ComponentManifest], placement: &Placement) -> Result<()> {
    let executables: HashSet<&str> = placement.executables.iter().map(String::as_str).collect();
    let sources: HashSet<&str> = placement.sources.iter().map(String::as_str).collect();
    // The destinations of the files that a source places, for the check of the directories.
    let mut sourced_destinations: Vec<&str> = Vec::new();
    let mut problems = Vec::new();
    let mut placed_files = HashSet::new();
    let mut covered_roots = HashSet::new();
    let mut directories = Vec::new();
    for manifest in manifests {
        // The count of the files that each placed source gives to this component.
        let mut sourced_counts: BTreeMap<&str, usize> = BTreeMap::new();
        for entry in &manifest.entries {
            let path = entry.relative_path();
            if let Some((root, directory)) = covering_tree(placement, path) {
                covered_roots.insert(root);
                if let ComponentEntry::ComponentFile { source, .. } = entry {
                    let expected = format!("{directory}/{}", path.get(root.len() + 1..).unwrap_or_default());
                    if *source != expected {
                        problems.push(format!("'{path}' comes from {source}, and the tree at '{root}' holds {expected}"));
                    }
                }
                continue;
            }
            match entry {
                ComponentEntry::ComponentFile {
                    source, executable, mode, ..
                } if !placement.files.contains_key(path) && sources.contains(source.as_str()) => {
                    *sourced_counts.entry(source.as_str()).or_default() += 1;
                    sourced_destinations.push(path);
                    if *executable || mode.is_some() {
                        problems.push(format!("'{path}' comes from the placed source {source}, and it states a mode"));
                    }
                }
                ComponentEntry::ComponentFile {
                    source, executable, mode, ..
                } => {
                    match placement.files.get(path) {
                        None => problems.push(format!("'{path}' of the component '{}' is not placed", manifest.kind)),
                        Some(placed) if placed != source => {
                            problems.push(format!("'{path}' comes from {source}, and the placement states {placed}"));
                        }
                        Some(_) => {}
                    }
                    placed_files.insert(path);
                    if *executable != executables.contains(path) {
                        problems.push(format!(
                            "'{path}' is {}executable in the manifest and {}executable in the placement",
                            if *executable { "" } else { "not " },
                            if executables.contains(path) { "" } else { "not " }
                        ));
                    }
                    if let Some(mode) = mode {
                        problems.push(format!("'{path}' has the exact mode {mode:o}, which a runfiles home cannot give"));
                    }
                }
                ComponentEntry::Directory { .. } => directories.push(path),
                // A link of an unpacked archive: the placement names the file that the link resolves to, and the home
                // writes the link of the manifest.
                ComponentEntry::Symlink { .. } if placement.files.contains_key(path) => {
                    placed_files.insert(path);
                    if executables.contains(path) {
                        problems.push(format!("'{path}' is a link, and the placement marks it executable"));
                    }
                }
                ComponentEntry::Symlink { .. } => {
                    problems.push(format!("'{path}' is a link outside a placed directory and no placed file"));
                }
            }
        }
        for (source, count) in sourced_counts {
            if count > 1 {
                problems.push(format!(
                    "the component '{}' places {count} files from the placed source {source}",
                    manifest.kind
                ));
            }
        }
    }
    for path in placement.files.keys() {
        if !placed_files.contains(path.as_str()) {
            problems.push(format!("the placement states '{path}', which no component manifest names"));
        }
    }
    for root in placement.trees.keys() {
        if !covered_roots.contains(root.as_str()) {
            problems.push(format!(
                "the placement links '{root}', and no component manifest names an entry there"
            ));
        }
    }
    for path in &placement.executables {
        if !placement.files.contains_key(path) {
            problems.push(format!("the placement marks '{path}' executable, and it is no placed file"));
        }
    }
    for directory in directories {
        let prefix = format!("{directory}/");
        let holds = placement
            .files
            .keys()
            .chain(placement.trees.keys())
            .map(String::as_str)
            .chain(sourced_destinations.iter().copied())
            .any(|path| path.starts_with(&prefix));
        if !holds {
            problems.push(format!("'{directory}' is an empty directory, which a runfiles home cannot hold"));
        }
    }
    if problems.is_empty() {
        return Ok(());
    }
    let count = problems.len();
    problems.truncate(LISTED_PROBLEMS);
    let mut message = format!("The home placement differs from the component manifests in {count} entries:");
    for problem in &problems {
        message.push_str("\n  ");
        message.push_str(problem);
    }
    if count > LISTED_PROBLEMS {
        message.push_str(&format!("\n  and {} more", count - LISTED_PROBLEMS));
    }
    bail!(message)
}

/// The deepest tree that holds `path`, or `path` itself, with the path of its directory artifact.
fn covering_tree<'a>(placement: &'a Placement, path: &str) -> Option<(&'a str, &'a str)> {
    let mut current = path;
    loop {
        if let Some((root, directory)) = placement.trees.get_key_value(current) {
            return Some((root.as_str(), directory.as_str()));
        }
        current = current.rsplit_once('/')?.0;
    }
}

#[cfg(test)]
mod tests;
