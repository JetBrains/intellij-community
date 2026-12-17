// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Runs Bazel from the measurement commands, and finds the checkout to run it against.
//!
//! `bazel.cmd` is a polyglot cmd and bash script with no shebang, so the tool cannot run it directly. Bazel prints
//! paths relative to the execution root. The repository builds with `--symlink_prefix=out/`, so `out/bazel-out` is a
//! link into the execution root. So a printed path means something only when the tool joins it onto the `out/` symlink
//! farm of the repository.

use std::collections::{BTreeMap, BTreeSet};
use std::ffi::OsString;
use std::fmt;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::{self, Command, ExitStatus, Stdio};

use anyhow::{Context, Result, anyhow, bail};
use serde::Deserialize;

/// The output group of the files that a target gives by default.
pub(crate) const DEFAULT_OUTPUT_GROUP: &str = "default";

/// Returns the directory that holds `MODULE.bazel`.
///
/// `bazel run` starts the process in its runfiles tree, where a walk up finds nothing. It exports the workspace that it
/// ran from, and that answer is also correct for a binary that runs from `bazel-bin`.
pub(crate) fn repository_root() -> Result<PathBuf> {
    if let Some(root) = std::env::var_os("BUILD_WORKSPACE_DIRECTORY").filter(|root| !root.is_empty()) {
        return Ok(PathBuf::from(root));
    }
    let mut directory = std::env::current_dir()?;
    for _ in 0..12 {
        if directory.join("MODULE.bazel").exists() {
            return Ok(directory);
        }
        if !directory.pop() {
            break;
        }
    }
    bail!("cannot find the repository root: no MODULE.bazel above the working directory")
}

/// A checkout to run Bazel against.
#[derive(Clone, Debug)]
pub(crate) struct Workspace {
    pub(crate) root: PathBuf,
}

impl Workspace {
    /// Finds the repository root and returns the workspace there.
    pub(crate) fn open() -> Result<Self> {
        Ok(Self { root: repository_root()? })
    }

    fn command(&self, args: &[&str]) -> Command {
        let script = self.root.join("bazel.cmd");
        let mut command = if cfg!(windows) {
            let shell = std::env::var_os("COMSPEC")
                .filter(|shell| !shell.is_empty())
                .unwrap_or_else(|| OsString::from("cmd.exe"));
            let mut command = Command::new(shell);
            command.arg("/c").arg(script);
            command
        } else {
            let mut command = Command::new("/bin/bash");
            command.arg(script);
            command
        };
        command.args(args).current_dir(&self.root).stdin(Stdio::null());
        command
    }

    /// Runs Bazel and returns its stdout. The progress of Bazel on stderr goes through.
    pub(crate) fn output(&self, args: &[&str]) -> Result<String> {
        let output = self
            .command(args)
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit())
            .output()
            .map_err(|error| anyhow!("bazel {}: {error}", args.join(" ")))?;
        check(args, output.status)?;
        Ok(String::from_utf8_lossy(&output.stdout).into_owned())
    }

    fn status(&self, args: &[&str]) -> Result<ExitStatus> {
        self.command(args)
            .status()
            .map_err(|error| anyhow!("bazel {}: {error}", args.join(" ")))
    }

    /// Builds the targets and returns the output files of each target, by output group.
    ///
    /// The build asks for the default outputs and for each group of `output_groups`. The answer comes from the build
    /// event file of the same build, so the call needs no second Bazel command. A `cquery` after the build would analyze
    /// the targets again. A failed build gives a [`BuildFailed`] with the error lines of the same file.
    pub(crate) fn output_files(&self, targets: &[&str], output_groups: &[&str]) -> Result<BuildOutputs> {
        let directory = self.root.join("out");
        fs::create_dir_all(&directory).with_context(|| format!("cannot create {}", directory.display()))?;
        let events = directory.join(format!("dist-build-events-{}.json", process::id()));
        let mut args = vec!["build".to_owned()];
        args.extend(targets.iter().map(|target| (*target).to_owned()));
        if !output_groups.is_empty() {
            let groups: Vec<String> = output_groups.iter().map(|group| format!("+{group}")).collect();
            args.push(format!("--output_groups={}", groups.join(",")));
        }
        args.push(format!("--build_event_json_file={}", events.display()));
        let args: Vec<&str> = args.iter().map(String::as_str).collect();
        let status = self.status(&args)?;
        if !status.success() {
            let errors = fs::read_to_string(&events).map_or_else(|_| Vec::new(), |text| build_errors(&text, &self.root));
            let _ = fs::remove_file(&events);
            return Err(BuildFailed {
                command: format!("bazel {}", args.join(" ")),
                exit_code: status.code().unwrap_or(-1),
                errors,
            }
            .into());
        }
        let result = fs::read_to_string(&events).with_context(|| format!("cannot read {}", events.display()));
        let _ = fs::remove_file(&events);
        let outputs = parse_build_events(&result?).with_context(|| format!("cannot read the build events of {}", targets.join(" ")))?;
        for target in targets {
            outputs.groups(target)?;
        }
        Ok(outputs)
    }

    /// Resolves one path that Bazel printed, relative to the execution root, through the `out/` symlink farm.
    ///
    /// It resolves a `bazel-out/...` path, which is what Bazel prints for a generated file. It does not resolve an
    /// `external/...` or a source path, because `out/` holds a link for the output tree only.
    pub(crate) fn exec_path(&self, exec_path: &str) -> PathBuf {
        join_slash(&self.root.join("out"), exec_path)
    }
}

/// The output files of the targets of one build, as execution paths, by target and output group.
///
/// A directory output, such as the tree of a distribution, is one path. The build events list each file inside it, and
/// [`parse_build_events`] folds them into the directory.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct BuildOutputs {
    targets: BTreeMap<String, BTreeMap<String, Vec<String>>>,
}

impl BuildOutputs {
    fn groups(&self, target: &str) -> Result<&BTreeMap<String, Vec<String>>> {
        self.targets.get(canonical_label(target)).with_context(|| {
            let labels: Vec<&str> = self.targets.keys().map(String::as_str).collect();
            format!(
                "the build events name no completed target {target}. Name a full label of the main repository; the events name {}",
                labels.join(", ")
            )
        })
    }

    /// Returns the execution paths of one output group of a target, sorted. A group that the target does not have is
    /// empty.
    pub(crate) fn files(&self, target: &str, group: &str) -> Result<&[String]> {
        Ok(self.groups(target)?.get(group).map_or(&[], Vec::as_slice))
    }
}

/// Returns a label of the main repository without the `@@` or `@` that a build event can write before `//`.
fn canonical_label(label: &str) -> &str {
    let unprefixed = label.trim_start_matches('@');
    if unprefixed.starts_with("//") { unprefixed } else { label }
}

/// One line of a build event file. Only the two event kinds that name output files matter.
#[derive(Deserialize)]
struct BuildEvent {
    id: EventId,
    #[serde(rename = "namedSetOfFiles")]
    named_set: Option<NamedSet>,
    completed: Option<TargetCompleted>,
}

#[derive(Deserialize)]
struct EventId {
    #[serde(rename = "namedSet")]
    named_set: Option<NamedSetId>,
    #[serde(rename = "targetCompleted")]
    target_completed: Option<TargetId>,
}

#[derive(Deserialize)]
struct NamedSetId {
    id: String,
}

#[derive(Deserialize)]
struct TargetId {
    label: String,
    /// The aspect of an aspect event. Its outputs are not the outputs of the target.
    aspect: Option<String>,
}

#[derive(Default, Deserialize)]
struct NamedSet {
    #[serde(default)]
    files: Vec<OutputFile>,
    #[serde(default, rename = "fileSets")]
    file_sets: Vec<NamedSetId>,
}

#[derive(Deserialize)]
struct OutputFile {
    name: String,
    #[serde(default, rename = "pathPrefix")]
    path_prefix: Vec<String>,
}

impl OutputFile {
    fn exec_path(&self) -> String {
        let mut parts = self.path_prefix.clone();
        parts.push(self.name.clone());
        parts.join("/")
    }
}

#[derive(Deserialize)]
struct TargetCompleted {
    #[serde(default)]
    success: bool,
    #[serde(default, rename = "outputGroup")]
    output_groups: Vec<OutputGroup>,
    #[serde(default, rename = "directoryOutput")]
    directory_outputs: Vec<OutputFile>,
}

#[derive(Deserialize)]
struct OutputGroup {
    name: String,
    #[serde(default, rename = "fileSets")]
    file_sets: Vec<NamedSetId>,
}

/// Reads a build event file, `--build_event_json_file`, into the output files of each completed target.
///
/// A file below a directory output of its target becomes the directory. A target that did not complete with success
/// fails, because its files are not there.
pub(crate) fn parse_build_events(text: &str) -> Result<BuildOutputs> {
    let mut sets: BTreeMap<String, NamedSet> = BTreeMap::new();
    let mut completed = Vec::new();
    for (index, line) in text.lines().enumerate() {
        if line.trim().is_empty() {
            continue;
        }
        let event: BuildEvent = serde_json::from_str(line).with_context(|| format!("line {} is not a build event", index + 1))?;
        if let Some(id) = event.id.named_set {
            sets.insert(id.id, event.named_set.unwrap_or_default());
        } else if let (Some(id), Some(target)) = (event.id.target_completed, event.completed)
            && id.aspect.is_none()
        {
            completed.push((id.label, target));
        }
    }
    let mut outputs = BuildOutputs::default();
    for (label, target) in completed {
        if !target.success {
            bail!("{label} did not build");
        }
        let directories: Vec<String> = target.directory_outputs.iter().map(OutputFile::exec_path).collect();
        let groups = outputs.targets.entry(canonical_label(&label).to_owned()).or_default();
        for group in target.output_groups {
            let mut files = BTreeSet::new();
            let mut pending: Vec<String> = group.file_sets.into_iter().map(|set| set.id).collect();
            let mut seen = BTreeSet::new();
            while let Some(id) = pending.pop() {
                if !seen.insert(id.clone()) {
                    continue;
                }
                let Some(set) = sets.get(&id) else {
                    bail!(
                        "the output group {} of {label} names the file set {id}, which no event defines",
                        group.name
                    );
                };
                for file in &set.files {
                    let path = file.exec_path();
                    let folded = directories
                        .iter()
                        .find(|directory| path.strip_prefix(directory.as_str()).is_some_and(|rest| rest.starts_with('/')));
                    files.insert(folded.cloned().unwrap_or(path));
                }
                pending.extend(set.file_sets.iter().map(|child| child.id.clone()));
            }
            groups.entry(group.name).or_default().extend(files);
        }
        for files in groups.values_mut() {
            files.sort();
            files.dedup();
        }
    }
    Ok(outputs)
}

/// A Bazel build that failed, with the error lines that Bazel wrote.
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct BuildFailed {
    pub(crate) command: String,
    pub(crate) exit_code: i32,
    /// The `ERROR:` lines without the prefix, with paths relative to the repository root, in their order and without
    /// duplicates.
    pub(crate) errors: Vec<String>,
}

impl fmt::Display for BuildFailed {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(formatter, "{} failed with exit code {}", self.command, self.exit_code)?;
        for error in &self.errors {
            write!(formatter, "\n  {error}")?;
        }
        Ok(())
    }
}

impl std::error::Error for BuildFailed {}

/// The closing line of every failed build, which names no cause.
const BUILD_DID_NOT_COMPLETE: &str = "Build did NOT complete successfully";

/// Returns the error lines of a build event file of a failed build.
///
/// The lines come from the `ERROR:` lines of the stderr chunks of the progress events. The chunks are joined before the
/// split, because a line can cross two events. Without such lines, the descriptions of the aborted events and the
/// failure message of the finished event are the answer. A line that is not JSON is skipped, because Bazel can stop in
/// the middle of a line. The repository root becomes a relative path.
pub(crate) fn build_errors(text: &str, root: &Path) -> Vec<String> {
    let mut stderr = String::new();
    let mut fallback = Vec::new();
    for line in text.lines() {
        let Ok(event) = serde_json::from_str::<serde_json::Value>(line) else {
            continue;
        };
        if let Some(chunk) = event.pointer("/progress/stderr").and_then(serde_json::Value::as_str) {
            stderr.push_str(chunk);
        }
        for pointer in ["/aborted/description", "/finished/failureDetail/message"] {
            if let Some(message) = event.pointer(pointer).and_then(serde_json::Value::as_str) {
                fallback.push(message.to_owned());
            }
        }
    }
    let prefix = format!("{}/", root.display());
    let mut errors: Vec<String> = Vec::new();
    for line in without_escapes(&stderr).split(['\n', '\r']) {
        if let Some(error) = line.trim_start().strip_prefix("ERROR: ") {
            add_error(&mut errors, &prefix, error);
        }
    }
    if errors.is_empty() {
        for message in &fallback {
            add_error(&mut errors, &prefix, message);
        }
    }
    errors
}

/// Adds an error line with the repository root removed, unless it is empty, the closing line or a duplicate.
fn add_error(errors: &mut Vec<String>, root_prefix: &str, line: &str) {
    let line = line.replace(root_prefix, "");
    let line = line.trim();
    if !line.is_empty() && line != BUILD_DID_NOT_COMPLETE && !errors.iter().any(|known| known == line) {
        errors.push(line.to_owned());
    }
}

/// Removes the escape sequences of a terminal: `ESC [`, the parameters and the final byte, and `ESC` with one byte.
fn without_escapes(text: &str) -> String {
    let mut result = String::with_capacity(text.len());
    let mut chars = text.chars();
    while let Some(char) = chars.next() {
        if char != '\u{1b}' {
            result.push(char);
            continue;
        }
        if chars.next() == Some('[') {
            for next in chars.by_ref() {
                if ('\u{40}'..='\u{7e}').contains(&next) {
                    break;
                }
            }
        }
    }
    result
}

fn check(args: &[&str], status: ExitStatus) -> Result<()> {
    if status.success() {
        return Ok(());
    }
    bail!("bazel {} failed with exit code {}", args.join(" "), status.code().unwrap_or(-1))
}

/// Joins a path with `/` separators onto a directory, one element at a time, so the result has native separators.
pub(crate) fn join_slash(base: &Path, relative: &str) -> PathBuf {
    let mut path = base.to_path_buf();
    path.extend(relative.split('/').filter(|element| !element.is_empty()));
    path
}

#[cfg(test)]
mod tests;
