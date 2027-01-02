//! `--affected`: the test targets in a lane or target pattern set that a change can break.
//!
//! The change is every path that differs from the merge base of `HEAD` and a base revision, `master` by default: the
//! commits after the merge base, the index, the work tree and each untracked file that git does not ignore. One
//! `bazel query --output=label` gives the test targets that depend on a changed file, admitted by `--test_tag_filters`
//! and without `manual`. The Bazel result cache works on top of the selection, so a selected target whose inputs did
//! not change comes back cached.
//!
//! A path joins the selection by the first of these rules that answers:
//!
//! 1. `bt.json` and the lane table (for a lane run), a Bazel configuration file ([`is_bazel_configuration`]), and a
//!    path at or under `affected.toolchainPaths` of the lane table select the whole scope. The query graph does not
//!    show what they change: the flags, the external repositories, the macros of a `.bzl` file, a toolchain.
//! 2. A path under a directory that the `.bazelignore` of its repository names is a file that Bazel cannot read. Only a
//!    checkout reader can read it.
//! 3. A `BUILD.bazel` that came or went selects the whole scope, because files move between packages. A changed one
//!    gives the rules of its package.
//! 4. A path without a `BUILD.bazel` above it in its repository selects the whole scope.
//! 5. A deleted file gives the rules of its package, because a glob of one of them held it.
//! 6. Each other path is the source file label of its package. Bazel skips a file that no rule reads.
//!
//! A test target that reads the checkout outside the sandbox and never caches has inputs that the graph does not show.
//! `affected.checkoutReaders` of the lane table names the globs of its inputs, and a changed path that a glob matches
//! selects it. Such a target without a row is selected by every change, so a missing row costs time and never misses
//! a test.
//!
//! A target with a tag of [`TargetScope::own_package_tags`] joins only when a changed path is in its own package.

use std::collections::BTreeSet;
use std::ffi::OsString;

use refusal::Refusal;

use crate::areas::Area;
use crate::bazel_query::{Query, run_query};
use crate::exit::{fail_infra, fail_usage};
use crate::packages::{BUILD_FILE, Packages, Place, holds};
use crate::runtime::{Heartbeat, Runtime, repo_file};

/// The revision whose merge base with `HEAD` is the base of a run without `--base`.
pub const DEFAULT_BASE: &str = "master";

/// The tags of a test target that runs outside the sandbox.
const UNSANDBOXED_TAGS: [&str; 2] = ["no-sandbox", "local"];

/// The tags of a test target that Bazel never takes from the cache.
const UNCACHED_TAGS: [&str; 2] = ["external", "no-cache"];

/// The file names of the Bazel configuration: the flags, the modules and the external repositories. A lock file and a
/// manifest that a module extension reads are configuration too: they declare an external repository. The bazel wrapper
/// `bazel.cmd` is not configuration: it starts bazelisk, and `.bazelversion` names the Bazel version. A rule that reads
/// the wrapper selects its targets by the query graph.
const BAZEL_CONFIGURATION_FILES: [&str; 16] = [
    ".bazelignore",
    ".bazeliskrc",
    ".bazelrc",
    ".bazelversion",
    "MODULE.bazel",
    "MODULE.bazel.lock",
    "REPO.bazel",
    "WORKSPACE",
    "WORKSPACE.bazel",
    "WORKSPACE.bzlmod",
    "Cargo.lock",
    "Cargo.toml",
    "bun.lock",
    "package.json",
    "pnpm-lock.yaml",
    "pnpm-workspace.yaml",
];

/// Whether a repo-relative path is a file of the Bazel configuration, see [`BAZEL_CONFIGURATION_FILES`]. A `.bzl` file,
/// a `*.bazelrc` file and a `*.MODULE.bazel` file that `include` names are configuration too.
pub fn is_bazel_configuration(path: &str) -> bool {
    let name = path.rsplit('/').next().unwrap_or(path);
    BAZEL_CONFIGURATION_FILES.contains(&name) || name.ends_with(".bzl") || name.ends_with(".bazelrc") || name.ends_with(".MODULE.bazel")
}

/// The changed paths of a run.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Change {
    /// The revision that the caller named, or [`DEFAULT_BASE`].
    pub base: String,
    /// The commit where `HEAD` meets the base.
    pub merge_base: String,
    /// Every changed path, repo-relative with `/`, sorted.
    pub paths: Vec<String>,
}

impl Change {
    /// The first 12 characters of the merge base, for a line of text.
    pub fn short_merge_base(&self) -> &str {
        self.merge_base.get(..12).unwrap_or(&self.merge_base)
    }
}

/// Reads the change against `base`, or against [`DEFAULT_BASE`], for the flag `flag`, which the refusals name.
///
/// A host slot of `brd-host` has another `master` than the client, so a run there without `base` is refused: the
/// `bt --host` client names the merge base of its own checkout.
pub fn read_change(runtime: &dyn Runtime, base: Option<&str>, flag: &str) -> Result<Change, Refusal> {
    let (base, merge_base) = read_merge_base(runtime, base, flag)?;
    let paths = runtime
        .changed_paths(&merge_base)
        .map_err(|error| fail_infra(format!("{flag} cannot list the paths changed since {merge_base}: {error}")))?;
    Ok(Change { base, merge_base, paths })
}

/// The base of a change, and the merge base of HEAD and it, with the refusals of [`read_change`].
pub(crate) fn read_merge_base(runtime: &dyn Runtime, base: Option<&str>, flag: &str) -> Result<(String, String), Refusal> {
    if base.is_none() && runtime.host_slot() {
        return Err(fail_usage(format!(
            "{flag} in a host slot of brd-host needs --base <rev>: the master of the slot is not the master of the client. \
             Run bt --host from the client, which names the base"
        )));
    }
    let base = base.unwrap_or(DEFAULT_BASE);
    let merge_base = runtime
        .merge_base(base)
        .map_err(|error| fail_usage(format!("{flag} finds no merge base of HEAD and {base}: {error}. Pass --base <rev>")))?;
    Ok((base.to_owned(), merge_base))
}

/// What `--affected` selects within: target patterns, the Bazel flags that carry `--test_tag_filters`, and the optional
/// area whose lane table names `toolchainPaths` and `checkoutReaders`.
#[derive(Debug)]
pub struct TargetScope<'a> {
    pub universe: &'a [String],
    pub flags: &'a [String],
    pub area: Option<&'a Area>,
    /// The tags of `BroadRunExclusion::OwnPackage`. `flags` admits them, and the query keeps such a target only when a
    /// changed path is in its package.
    pub own_package_tags: &'a [&'a str],
}

/// What the run covers.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Scope {
    /// Every target of the requested lane or patterns: the path and the reason of the first path of rule 1, 3 or 4, or
    /// of a query that reported an error of the graph.
    WholeScope { path: String, reason: String },
    /// The selected target labels, sorted and deduplicated. Empty when no test target reads a changed path.
    Targets(Vec<String>),
}

/// The selection of one `--affected` run.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Selection {
    pub change: Change,
    pub scope: Scope,
    /// The `bazel query` command, or `None` when the selection needed none.
    pub query: Option<Vec<OsString>>,
}

impl Selection {
    /// The labels of the selected targets, or `None` for the whole scope.
    pub const fn labels(&self) -> Option<&[String]> {
        match &self.scope {
            Scope::WholeScope { .. } => None,
            Scope::Targets(labels) => Some(labels.as_slice()),
        }
    }
}

/// How a changed path joins the query.
#[derive(Clone, Debug, PartialEq, Eq)]
enum PathClass {
    /// Rule 1, 3 or 4: every target of the scope.
    WholeScope(String),
    /// Rule 2: no file that Bazel reads.
    Ignored,
    /// Rules 3, 5 and 6: the labels of the query.
    Inputs(Vec<String>),
}

/// Selects the test targets of `target_scope` that `change` can break.
///
/// `heartbeat` gets the elapsed time of the `bazel query` every 30 s. A query that fails is a refusal with exit 6. A
/// query that reports an error of the graph, such as a `BUILD.bazel` that does not load, selects the whole scope, and
/// the reason names the error: the test run then shows it as a build failure.
pub fn select(
    runtime: &dyn Runtime,
    target_scope: &TargetScope<'_>,
    change: Change,
    heartbeat: Option<Heartbeat<'_>>,
) -> Result<Selection, Refusal> {
    let classifier = Classifier::new(runtime, target_scope.area);
    let classes: Vec<(String, PathClass)> = change
        .paths
        .iter()
        .map(|path| (path.clone(), classifier.classify(path, &change.merge_base)))
        .collect();
    if let Some((path, PathClass::WholeScope(reason))) = classes.iter().find(|(_, class)| matches!(class, PathClass::WholeScope(_))) {
        return Ok(Selection {
            change,
            scope: Scope::WholeScope {
                path: path.clone(),
                reason: reason.clone(),
            },
            query: None,
        });
    }
    if classes.is_empty() {
        return Ok(Selection {
            change,
            scope: Scope::Targets(Vec::new()),
            query: None,
        });
    }
    let mut all_readers: BTreeSet<&str> = BTreeSet::new();
    let mut matched_readers: BTreeSet<&str> = BTreeSet::new();
    if let Some(area) = target_scope.area {
        for (label, globs) in &area.lanes().affected().checkout_readers {
            all_readers.insert(label.as_str());
            if change.paths.iter().any(|path| globs.iter().any(|glob| glob_matches(glob, path))) {
                matched_readers.insert(label.as_str());
            }
        }
    }
    let inputs: BTreeSet<&str> = classes
        .iter()
        .filter_map(|(_, class)| match class {
            PathClass::Inputs(labels) => Some(labels.iter().map(String::as_str)),
            _ => None,
        })
        .flatten()
        .collect();
    let expression = own_package_expression(
        &query_expression(target_scope.universe, target_scope.flags, &inputs, &matched_readers, &all_readers),
        target_scope.universe,
        target_scope.own_package_tags,
        &inputs,
    );
    let query = run_query(
        runtime,
        &Query {
            flag: "--affected",
            expression: &expression,
            options: &["--keep_going", "--output=label"],
        },
        heartbeat,
    )?;
    let known: BTreeSet<&str> = inputs.iter().copied().chain(all_readers.iter().copied()).collect();
    if let Some(error) = query.errors.iter().find(|error| !skips_a_known_label(error, &known)) {
        return Ok(Selection {
            change,
            scope: Scope::WholeScope {
                path: String::new(),
                reason: format!("bazel query reported an error of the graph: {error}"),
            },
            query: Some(query.command),
        });
    }
    Ok(Selection {
        change,
        scope: Scope::Targets(query.lines),
        query: Some(query.command),
    })
}

/// Whether an `ERROR:` line of a `--keep_going` query only skips a label of the query: a file that no rule reads, or a
/// reader that the graph does not hold.
fn skips_a_known_label(error: &str, known: &BTreeSet<&str>) -> bool {
    error
        .strip_prefix("ERROR: Skipping '")
        .and_then(|rest| rest.split_once("': "))
        .is_some_and(|(label, _)| known.contains(label))
}

/// Positive and excluded tags from the last `--test_tag_filters` flag, which Bazel takes.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct TagFilters<'a> {
    required: Vec<&'a str>,
    excluded: Vec<&'a str>,
}

impl<'a> TagFilters<'a> {
    pub(crate) fn from_flags(flags: &'a [String]) -> Self {
        let mut last: Option<&'a str> = None;
        let mut index = 0;
        while index < flags.len() {
            let flag = flags[index].as_str();
            if let Some(value) = flag.strip_prefix("--test_tag_filters=") {
                last = Some(value);
            } else if flag == "--test_tag_filters"
                && let Some(value) = flags.get(index + 1)
            {
                last = Some(value.as_str());
                index += 1;
            }
            index += 1;
        }
        let mut required = Vec::new();
        let mut excluded = Vec::new();
        for raw in last.unwrap_or_default().split(',') {
            if let Some(tag) = raw.strip_prefix('-') {
                if !tag.is_empty() {
                    excluded.push(tag);
                }
            } else {
                let tag = raw.strip_prefix('+').unwrap_or(raw);
                if !tag.is_empty() {
                    required.push(tag);
                }
            }
        }
        Self { required, excluded }
    }

    /// Whether Bazel runs a target with `tags`: it has one of the required tags, if any, and no excluded tag.
    pub(crate) fn admits(&self, tags: &[String]) -> bool {
        let names = |filters: &[&str]| tags.iter().any(|tag| filters.contains(&tag.as_str()));
        (self.required.is_empty() || names(&self.required)) && !names(&self.excluded)
    }
}

/// Formats `universe` patterns as one Bazel query set expression.
fn universe_expression(universe: &[String]) -> String {
    let mut text = String::new();
    for (index, pattern) in universe.iter().enumerate() {
        match (index, pattern.strip_prefix('-')) {
            (0, _) => text.push_str(pattern),
            (_, Some(excluded)) => {
                text.push_str(" - ");
                text.push_str(excluded);
            }
            (_, None) => {
                text.push_str(" + ");
                text.push_str(pattern);
            }
        }
    }
    if universe.len() > 1 { format!("({text})") } else { text }
}

/// Escapes regex metacharacters in a tag name for Bazel's `attr(tags, ...)` Java regex.
fn escape_tag_regex(tag: &str) -> String {
    let mut escaped = String::with_capacity(tag.len());
    for ch in tag.chars() {
        if matches!(
            ch,
            '\\' | '.' | '+' | '*' | '?' | '^' | '$' | '(' | ')' | '[' | ']' | '{' | '}' | '|'
        ) {
            escaped.push('\\');
        }
        escaped.push(ch);
    }
    escaped
}

/// Regex matching any exact tag element in Bazel's `[tag1, tag2]` stringification of `tags`.
///
/// Using list delimiters instead of `\b` avoids false prefix matches on hyphenated tags such as `air-integration`
/// matching `air-integration-ui`.
fn tag_regex(tags: &[&str]) -> String {
    let alternatives: Vec<String> = tags.iter().map(|tag| escape_tag_regex(tag)).collect();
    format!(r"(\[|, )({})(, |\])", alternatives.join("|"))
}

/// The test rules of `universe` admitted by `filters` and without `manual`.
fn base_tests_expression(universe: &str, filters: &TagFilters<'_>) -> String {
    let all_tests = format!("kind(\".*_test\", {universe})");
    let positive = if filters.required.is_empty() {
        all_tests
    } else {
        format!("attr(tags, \"{}\", {all_tests})", tag_regex(&filters.required))
    };
    let mut excluded = Vec::with_capacity(filters.excluded.len() + 1);
    excluded.push("manual");
    excluded.extend(filters.excluded.iter().copied());
    format!("({positive} except attr(tags, \"{}\", {universe}))", tag_regex(&excluded))
}

/// The native `bazel query --output=label` expression: the admitted test targets of `universe` intersected with the
/// union of reverse dependencies of `inputs`, matched `checkoutReaders`, and unmapped unsandboxed/uncached tests.
///
/// `rdeps` walks from the admitted tests and not from `universe`. Bazel loads each package that the walk reaches, and it
/// downloads the external repository of that package. A target that the run leaves out, such as a UI test over a whole
/// distribution, must not cost a download.
fn query_expression(
    universe: &[String],
    flags: &[String],
    inputs: &BTreeSet<&str>,
    matched_readers: &BTreeSet<&str>,
    all_readers: &BTreeSet<&str>,
) -> String {
    let universe_text = universe_expression(universe);
    let filters = TagFilters::from_flags(flags);
    let base_tests = base_tests_expression(&universe_text, &filters);

    let mut candidates = Vec::new();
    if !inputs.is_empty() {
        let set: Vec<&str> = inputs.iter().copied().collect();
        candidates.push(format!("rdeps({base_tests}, set({}))", set.join(" ")));
    }
    if !matched_readers.is_empty() {
        let set: Vec<&str> = matched_readers.iter().copied().collect();
        candidates.push(format!("set({})", set.join(" ")));
    }
    let unsandboxed = format!(
        "attr(tags, \"{}\", attr(tags, \"{}\", kind(\".*_test\", {universe_text})))",
        tag_regex(&UNSANDBOXED_TAGS),
        tag_regex(&UNCACHED_TAGS),
    );
    if all_readers.is_empty() {
        candidates.push(unsandboxed);
    } else {
        let set: Vec<&str> = all_readers.iter().copied().collect();
        candidates.push(format!("({unsandboxed} except set({}))", set.join(" ")));
    }

    format!("{base_tests} intersect ({})", candidates.join(" + "))
}

/// `expression` without the targets of `own_package_tags` whose package holds none of `inputs`.
fn own_package_expression(expression: &str, universe: &[String], own_package_tags: &[&str], inputs: &BTreeSet<&str>) -> String {
    if own_package_tags.is_empty() {
        return expression.to_owned();
    }
    let packages: BTreeSet<&str> = inputs
        .iter()
        .filter_map(|label| label.rsplit_once(':').map(|(package, _)| package))
        .collect();
    let changed: Vec<String> = packages.iter().map(|package| format!("{package}:all")).collect();
    format!(
        "({expression}) except (attr(tags, \"{}\", {}) except set({}))",
        tag_regex(own_package_tags),
        universe_expression(universe),
        changed.join(" ")
    )
}

/// Whether a glob matches a repo-relative path: `**` matches any number of segments, `*` any characters inside one
/// segment, and each other character itself.
pub fn glob_matches(glob: &str, path: &str) -> bool {
    let glob: Vec<&str> = glob.split('/').collect();
    let path: Vec<&str> = path.split('/').collect();
    segments_match(&glob, &path)
}

fn segments_match(glob: &[&str], path: &[&str]) -> bool {
    match glob.split_first() {
        None => path.is_empty(),
        Some((&"**", rest)) => (0..=path.len()).any(|skip| segments_match(rest, &path[skip..])),
        Some((first, rest)) => path
            .split_first()
            .is_some_and(|(segment, path_rest)| segment_matches(first.as_bytes(), segment.as_bytes()) && segments_match(rest, path_rest)),
    }
}

fn segment_matches(glob: &[u8], segment: &[u8]) -> bool {
    match glob.split_first() {
        None => segment.is_empty(),
        Some((b'*', rest)) => (0..=segment.len()).any(|skip| segment_matches(rest, &segment[skip..])),
        Some((first, rest)) => segment
            .split_first()
            .is_some_and(|(byte, segment_rest)| byte == first && segment_matches(rest, segment_rest)),
    }
}

/// The rules of [`select`] for one path.
struct Classifier<'a> {
    runtime: &'a dyn Runtime,
    area: Option<&'a Area>,
    packages: Packages<'a>,
}

impl<'a> Classifier<'a> {
    fn new(runtime: &'a dyn Runtime, area: Option<&'a Area>) -> Self {
        Self {
            runtime,
            area,
            packages: Packages::new(runtime),
        }
    }

    fn classify(&self, path: &str, merge_base: &str) -> PathClass {
        if let Some(area) = self.area
            && (path == crate::areas::AREAS_FILE || path == area.lanes_file())
        {
            return PathClass::WholeScope(format!("{path} defines the lanes"));
        }
        if is_bazel_configuration(path) {
            return PathClass::WholeScope(format!("{path} is a file of the Bazel configuration"));
        }
        if let Some(area) = self.area {
            let lanes_file = area.lanes_file();
            if let Some(toolchain) = area
                .lanes()
                .affected()
                .toolchain_paths
                .iter()
                .find(|toolchain| holds(toolchain, path))
            {
                return PathClass::WholeScope(format!("affected.toolchainPaths of {lanes_file} names {toolchain}"));
            }
        }
        let place = self.packages.place(path);
        if place == Place::Ignored {
            return PathClass::Ignored;
        }
        let exists = self.runtime.exists(&repo_file(self.runtime, path));
        let is_build_file = path.rsplit('/').next() == Some(BUILD_FILE);
        if is_build_file {
            let existed = self.runtime.revision_text(merge_base, path).ok().flatten().is_some();
            if !exists || !existed {
                return PathClass::WholeScope(format!("{path} adds or removes a package, so files move between packages"));
            }
        }
        let Place::Package { label, name } = place else {
            return PathClass::WholeScope(format!("{path} is in no package: no {BUILD_FILE} is above it"));
        };
        let whole_package = format!("{label}:all");
        PathClass::Inputs(match (is_build_file, exists) {
            (true, _) => vec![whole_package, format!("{label}:{BUILD_FILE}")],
            (false, false) => vec![whole_package],
            (false, true) => vec![format!("{label}:{name}")],
        })
    }
}

#[cfg(test)]
mod tests;
