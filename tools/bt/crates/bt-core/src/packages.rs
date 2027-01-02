//! The Bazel package of a path of the checkout.

use std::cell::RefCell;
use std::collections::HashMap;

use crate::runtime::{Runtime, read_text_or_none, repo_file};

/// The file name of a package.
pub const BUILD_FILE: &str = "BUILD.bazel";

/// Where Bazel finds a path.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Place {
    /// Under a directory of the `.bazelignore` of its repository, so Bazel cannot read it.
    Ignored,
    /// No directory from the path up to the root of its repository has a [`BUILD_FILE`].
    NoPackage,
    Package {
        /// The package, such as `@community//tools/bt`.
        label: String,
        /// The path relative to the package, which is the name of its source file label.
        name: String,
    },
}

/// One repository of the checkout: its directory, repo-relative, and its apparent name in a label.
#[derive(Clone, Debug, PartialEq, Eq)]
struct Repository {
    dir: String,
    /// `@name`, or empty for the main repository.
    label: String,
}

/// The repositories of the root `MODULE.bazel` and the packages found so far, so each directory is probed once.
pub struct Packages<'a> {
    runtime: &'a dyn Runtime,
    repositories: Vec<Repository>,
    ignored: RefCell<HashMap<String, Vec<String>>>,
    packages: RefCell<HashMap<String, Option<String>>>,
}

impl<'a> Packages<'a> {
    pub fn new(runtime: &'a dyn Runtime) -> Self {
        let text = read_text_or_none(runtime, "MODULE.bazel").unwrap_or_default();
        Self {
            runtime,
            repositories: local_repositories(&text),
            ignored: RefCell::default(),
            packages: RefCell::default(),
        }
    }

    /// The place of a repo-relative path. The path itself need not exist.
    pub fn place(&self, path: &str) -> Place {
        let repository = self
            .repositories
            .iter()
            .filter(|repository| holds(&repository.dir, path))
            .max_by_key(|repository| repository.dir.len());
        let (repository_dir, repository_label) =
            repository.map_or(("", ""), |repository| (repository.dir.as_str(), repository.label.as_str()));
        let relative = if repository_dir.is_empty() {
            path
        } else {
            &path[repository_dir.len() + 1..]
        };
        if self.ignored_dir(repository_dir, relative).is_some() {
            return Place::Ignored;
        }
        let dir = relative.rsplit_once('/').map_or("", |(dir, _)| dir);
        let Some(package) = self.package_of(repository_dir, dir) else {
            return Place::NoPackage;
        };
        let name = if package.is_empty() {
            relative
        } else {
            &relative[package.len() + 1..]
        };
        Place::Package {
            label: format!("{repository_label}//{package}"),
            name: name.to_owned(),
        }
    }

    /// The directory of the `.bazelignore` of a repository that holds a path relative to it, as the line names it.
    fn ignored_dir(&self, repository_dir: &str, relative: &str) -> Option<String> {
        let mut ignored = self.ignored.borrow_mut();
        let entries = ignored.entry(repository_dir.to_owned()).or_insert_with(|| {
            let file = if repository_dir.is_empty() {
                ".bazelignore".to_owned()
            } else {
                format!("{repository_dir}/.bazelignore")
            };
            read_text_or_none(self.runtime, &file)
                .unwrap_or_default()
                .lines()
                .map(str::trim)
                .filter(|line| !line.is_empty() && !line.starts_with('#'))
                .map(|line| line.trim_end_matches('/').to_owned())
                .collect()
        });
        entries.iter().find(|entry| holds(entry, relative)).cloned()
    }

    /// The package of a directory relative to a repository: the directory itself or the nearest one above it with a
    /// `BUILD.bazel`, relative to the repository. `None` when no directory up to the repository root has one.
    fn package_of(&self, repository_dir: &str, dir: &str) -> Option<String> {
        let key = format!("{repository_dir}\n{dir}");
        if let Some(known) = self.packages.borrow().get(&key) {
            return known.clone();
        }
        let in_repository = |dir: &str| match (repository_dir.is_empty(), dir.is_empty()) {
            (true, _) => dir.to_owned(),
            (false, true) => repository_dir.to_owned(),
            (false, false) => format!("{repository_dir}/{dir}"),
        };
        let build_file = |dir: &str| {
            let dir = in_repository(dir);
            if dir.is_empty() {
                BUILD_FILE.to_owned()
            } else {
                format!("{dir}/{BUILD_FILE}")
            }
        };
        let package = if self.runtime.exists(&repo_file(self.runtime, &build_file(dir))) {
            Some(dir.to_owned())
        } else if dir.is_empty() {
            None
        } else {
            self.package_of(repository_dir, dir.rsplit_once('/').map_or("", |(parent, _)| parent))
        };
        self.packages.borrow_mut().insert(key, package.clone());
        package
    }
}

/// Whether a repo-relative directory or file holds a path: the path itself, or a path under it.
pub(crate) fn holds(dir: &str, path: &str) -> bool {
    path.strip_prefix(dir).is_some_and(|rest| rest.is_empty() || rest.starts_with('/'))
}

/// The repositories of the `local_path_override` calls of a `MODULE.bazel`, each with the module name as its apparent
/// name, as a `bazel_dep` without `repo_name` gives it.
fn local_repositories(text: &str) -> Vec<Repository> {
    crate::regex!(r"local_path_override\(([^)]*)\)")
        .captures_iter(text)
        .filter_map(|call| {
            let arguments = call.get(1)?.as_str();
            let value = |name: &str| {
                arguments.split(',').find_map(|argument| {
                    let (key, value) = argument.split_once('=')?;
                    (key.trim() == name).then(|| value.trim().trim_matches('"').to_owned())
                })
            };
            let dir = value("path")?.trim_end_matches('/').to_owned();
            Some(Repository {
                label: format!("@{}", value("module_name")?),
                dir,
            })
        })
        .filter(|repository| !repository.dir.is_empty() && !repository.dir.starts_with('/') && !repository.dir.starts_with(".."))
        .collect()
}

#[cfg(test)]
mod tests;
