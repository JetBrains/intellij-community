// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The class file check of a distribution, the command `dist-installer check-class-files`.
//!
//! A Bazel validation action runs it on a Bazel distribution, and `checkClassFiles` of the build scripts runs it on a JPS
//! distribution. The tests run the cases of `community/build/class-file-rules/testdata/cases.json`.

#[cfg(test)]
mod tests;

use std::collections::BTreeMap;
use std::fmt;
use std::fs::File;
use std::io::{BufReader, Cursor, Read, Seek};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use rayon::prelude::*;
use serde::Deserialize;
use walkdir::WalkDir;
use zip::ZipArchive;

use crate::resolved_layout::{self, ResolvedLayoutEntry};

/// The form of one rule file. Each key is optional, and another key is an error. `API.md` of this tool documents the
/// keys.
#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct RuleFile {
    #[serde(default)]
    versions: BTreeMap<String, String>,
    #[serde(default)]
    forbidden_sub_paths: Vec<String>,
    #[serde(default)]
    forbidden_sub_path_exceptions: Vec<String>,
}

/// The rules of the rule files of one distribution, read in order.
#[derive(Debug, Default)]
pub(crate) struct Rules {
    /// A path prefix relative to the check root, and the highest Java version of a class below it. The empty prefix is
    /// the default rule. An empty version ignores the classes below the prefix.
    versions: BTreeMap<String, String>,
    /// The texts that the path of a class file must not contain. In a jar, the check reads the entry name.
    forbidden_sub_paths: Vec<String>,
    /// The full class paths and the path prefixes that the forbidden sub-paths do not cover.
    forbidden_sub_path_exceptions: Vec<String>,
}

/// Reads the rule files `files` in order. The version rules of all files make one map, and a prefix in two files is an
/// error. The lists of all files are joined.
pub(crate) fn read_rules(files: &[PathBuf]) -> Result<Rules> {
    let mut rules = Rules::default();
    let mut version_files: BTreeMap<String, &Path> = BTreeMap::new();
    for file in files {
        let text = std::fs::read_to_string(file).with_context(|| format!("cannot read {}", file.display()))?;
        let rule_file: RuleFile = serde_json::from_str(&text).with_context(|| format!("{} is not a rule file", file.display()))?;
        for (prefix, version) in rule_file.versions {
            if let Some(other) = version_files.insert(prefix.clone(), file) {
                bail!(
                    "the version rule \"{prefix}\" is in two rule files: {}, {}",
                    other.display(),
                    file.display()
                );
            }
            rules.versions.insert(prefix, version);
        }
        rules.forbidden_sub_paths.extend(rule_file.forbidden_sub_paths);
        rules.forbidden_sub_path_exceptions.extend(rule_file.forbidden_sub_path_exceptions);
    }
    Ok(rules)
}

/// The problems of the class files of a check, in path order. The error of [`check`] is this type when the check found a
/// problem.
#[derive(Debug)]
pub(crate) struct Problems {
    root: PathBuf,
    lines: Vec<String>,
}

impl Problems {
    pub(crate) fn lines(&self) -> &[String] {
        &self.lines
    }
}

impl fmt::Display for Problems {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(
            formatter,
            "{} problems in the class files under {}:",
            self.lines.len(),
            self.root.display()
        )?;
        for line in &self.lines {
            write!(formatter, "\n{line}")?;
        }
        Ok(())
    }
}

impl std::error::Error for Problems {}

/// One version rule: a path prefix and the highest class file major version below it, or `None` for an ignored prefix.
struct VersionRule {
    prefix: String,
    major: Option<u8>,
}

/// Checks the `.class` files below the directory `root`, also in each `.jar` and `.zip` file and in a jar inside a jar,
/// against `rules`. The walk follows links.
///
/// The version check skips `module-info.class` and the classes below `META-INF/versions/`. With version rules, the check
/// fails when it finds no class, when a class breaks a rule, and when a version rule matches no class, in this order. The
/// error for a class that breaks a rule or has a forbidden sub-path is [`Problems`].
pub(crate) fn check(rules: &Rules, root: &Path) -> Result<()> {
    if !root.is_dir() {
        bail!("{} is not a directory", root.display());
    }
    let mut files = Vec::new();
    for entry in WalkDir::new(root).follow_links(true).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", root.display()))?;
        if !entry.file_type().is_dir() {
            let path = entry.into_path();
            let relative = path
                .strip_prefix(root)
                .expect("the walk stays below the root")
                .to_string_lossy()
                .replace('\\', "/");
            files.push((relative, path));
        }
    }
    check_files(rules, root, &files)
}

/// Checks the `.class` files named in `layout_file`, including in `.jar` and `.zip` files and nested jars, against `rules`.
pub(crate) fn check_layout(rules: &Rules, layout_file: &Path) -> Result<()> {
    let layout = resolved_layout::read(layout_file)?;
    let files: Vec<(String, PathBuf)> = layout
        .entries
        .into_iter()
        .filter_map(|entry| match entry {
            ResolvedLayoutEntry::File {
                path,
                source,
                metadata: false,
            } => Some((path, source)),
            _ => None,
        })
        .collect();
    check_files(rules, layout_file, &files)
}

fn check_files(rules: &Rules, root: &Path, files: &[(String, PathBuf)]) -> Result<()> {
    let version_rules = version_rules(&rules.versions)?;
    let checker = Checker {
        rules,
        version_rules: &version_rules,
    };
    let visits = files
        .par_iter()
        .map(|(relative, file)| {
            let mut visit = Visit::new(version_rules.len());
            checker.visit_file(file, relative, &mut visit)?;
            Ok(visit)
        })
        .collect::<Result<Vec<_>>>()?;
    let mut total = Visit::new(version_rules.len());
    for visit in visits {
        total.classes += visit.classes;
        total.problems.extend(visit.problems);
        for (used, visit_used) in total.used.iter_mut().zip(visit.used) {
            *used |= visit_used;
        }
    }

    if !version_rules.is_empty() && total.classes == 0 {
        bail!("no class file under {}", root.display());
    }
    if !total.problems.is_empty() {
        total.problems.sort();
        return Err(Problems {
            root: root.to_path_buf(),
            lines: total.problems,
        }
        .into());
    }
    let mut unused: Vec<&str> = version_rules
        .iter()
        .zip(&total.used)
        .filter(|(_, used)| !**used)
        .map(|(rule, _)| rule.prefix.as_str())
        .collect();
    if !unused.is_empty() {
        unused.sort_unstable();
        let unused: Vec<String> = unused.iter().map(|prefix| format!("\"{prefix}\"")).collect();
        bail!("the version rules match no class file: {}", unused.join(", "));
    }
    Ok(())
}

/// The version rules, the longest prefix first, after the checks of the rule set. The default rule is the last one.
fn version_rules(versions: &BTreeMap<String, String>) -> Result<Vec<VersionRule>> {
    if versions.is_empty() {
        return Ok(Vec::new());
    }
    let Some(default_version) = versions.get("") else {
        bail!("the version rules have no default rule \"\"");
    };
    let mut rules = Vec::with_capacity(versions.len());
    for (prefix, version) in versions {
        rules.push(VersionRule {
            prefix: prefix.clone(),
            major: class_version(prefix, version)?,
        });
    }
    let default_major = class_version("", default_version)?;
    let redundant: Vec<String> = rules
        .iter()
        .filter(|rule| !rule.prefix.is_empty() && rule.major == default_major)
        .map(|rule| format!("\"{}\"", rule.prefix))
        .collect();
    if !redundant.is_empty() {
        bail!("the version rules repeat the default version: {}", redundant.join(", "));
    }
    rules.sort_by_key(|rule| std::cmp::Reverse(rule.prefix.len()));
    Ok(rules)
}

/// The highest class file major version of the Java version `version` of the rule `prefix`, or `None` for an empty
/// version. The version is `1.<n>` or `<n>`, and Java 1.1 is 45.
fn class_version(prefix: &str, version: &str) -> Result<Option<u8>> {
    if version.is_empty() {
        return Ok(None);
    }
    let feature = version.strip_prefix("1.").unwrap_or(version);
    match feature.parse::<u8>() {
        Ok(feature) if feature > 0 && feature <= 55 => Ok(Some(feature + 44)),
        _ => bail!("the version rule \"{prefix}\" has the invalid Java version \"{version}\""),
    }
}

/// What the check of one file found.
struct Visit {
    classes: usize,
    problems: Vec<String>,
    used: Vec<bool>,
}

impl Visit {
    fn new(rule_count: usize) -> Self {
        Self {
            classes: 0,
            problems: Vec::new(),
            used: vec![false; rule_count],
        }
    }
}

struct Checker<'a> {
    rules: &'a Rules,
    version_rules: &'a [VersionRule],
}

impl Checker<'_> {
    fn visit_file(&self, file: &Path, relative: &str, visit: &mut Visit) -> Result<()> {
        if is_archive(relative) {
            let reader = BufReader::new(File::open(file).with_context(|| format!("cannot open {}", file.display()))?);
            let mut archive = ZipArchive::new(reader).with_context(|| format!("cannot read {}", file.display()))?;
            return self.visit_archive(&mut archive, relative, visit);
        }
        if relative.ends_with(".class") {
            self.check_forbidden(relative, relative, visit);
            if self.checks_version(relative) {
                let header = read_header(File::open(file).with_context(|| format!("cannot open {}", file.display()))?)
                    .with_context(|| format!("cannot read {}", file.display()))?;
                self.check_version(relative, &header, visit);
            }
        }
        Ok(())
    }

    fn visit_archive<R: Read + Seek>(&self, archive: &mut ZipArchive<R>, archive_path: &str, visit: &mut Visit) -> Result<()> {
        for index in 0..archive.len() {
            let mut entry = archive
                .by_index(index)
                .with_context(|| format!("cannot read the entry {index} of {archive_path}"))?;
            if entry.is_dir() {
                continue;
            }
            let name = entry
                .name()
                .with_context(|| format!("cannot read the entry {index} name of {archive_path}"))?
                .into_owned();
            let path = format!("{archive_path}!/{name}");
            if is_archive(&name) {
                let mut bytes = Vec::with_capacity(usize::try_from(entry.size()).unwrap_or(0));
                entry.read_to_end(&mut bytes).with_context(|| format!("cannot read {path}"))?;
                drop(entry);
                let mut nested = ZipArchive::new(Cursor::new(bytes)).with_context(|| format!("cannot read {path}"))?;
                self.visit_archive(&mut nested, &path, visit)?;
            } else if name.ends_with(".class") {
                self.check_forbidden(&path, &name, visit);
                if self.checks_version(&name) {
                    let header = read_header(&mut entry).with_context(|| format!("cannot read {path}"))?;
                    self.check_version(&path, &header, visit);
                }
            }
        }
        Ok(())
    }

    /// Whether the version check reads the class file `path`.
    fn checks_version(&self, path: &str) -> bool {
        !self.version_rules.is_empty() && !path.ends_with("module-info.class") && !is_multi_release(path)
    }

    /// Adds a problem for each forbidden sub-path of `class_path`, unless an exception covers `path` or `class_path`.
    /// `path` is the reported path, and `class_path` is the entry name in a jar.
    fn check_forbidden(&self, path: &str, class_path: &str, visit: &mut Visit) {
        let exceptions = &self.rules.forbidden_sub_path_exceptions;
        if exceptions
            .iter()
            .any(|exception| path.starts_with(exception.as_str()) || class_path.starts_with(exception.as_str()))
        {
            return;
        }
        for forbidden in &self.rules.forbidden_sub_paths {
            if class_path.contains(forbidden.as_str()) {
                visit
                    .problems
                    .push(format!("{path}: .class file has a forbidden sub-path: {forbidden}"));
            }
        }
    }

    fn check_version(&self, path: &str, header: &[u8], visit: &mut Visit) {
        visit.classes += 1;
        if header.len() != 8 || header[..4] != [0xCA, 0xFE, 0xBA, 0xBE] {
            visit.problems.push(format!("{path}: invalid .class file header"));
            return;
        }
        let major = header[7];
        if !(44..100).contains(&major) {
            visit.problems.push(format!("{path}: suspicious .class file version: {major}"));
            return;
        }
        let index = self
            .version_rules
            .iter()
            .position(|rule| path.starts_with(rule.prefix.as_str()))
            .expect("the default rule matches every path");
        visit.used[index] = true;
        if let Some(expected) = self.version_rules[index].major
            && major > expected
        {
            visit
                .problems
                .push(format!("{path}: .class file version {major} exceeds expected {expected}"));
        }
    }
}

fn is_archive(path: &str) -> bool {
    path.ends_with(".jar") || path.ends_with(".zip")
}

fn is_multi_release(path: &str) -> bool {
    path.starts_with("META-INF/versions/") || path.contains("/META-INF/versions/")
}

/// The first 8 bytes of a class file, or fewer for a shorter file: the magic number, the minor and the major version.
fn read_header(reader: impl Read) -> std::io::Result<Vec<u8>> {
    let mut header = Vec::with_capacity(8);
    reader.take(8).read_to_end(&mut header)?;
    Ok(header)
}
