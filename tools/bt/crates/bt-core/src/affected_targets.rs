//! `--affected`: the targets of a lane that a change can break.
//!
//! The change is every path that differs from the merge base of `HEAD` and a base revision, `master` by default: the
//! commits after the merge base, the index, the work tree and each untracked file that git does not ignore. One
//! `bazel query` gives the test targets of the lane that depend on a changed file, with the reverse edges that name
//! the reason of each. The Bazel result cache works on top of the selection, so a selected target whose inputs did not
//! change comes back cached.
//!
//! A path joins the selection by the first of these rules that answers:
//!
//! 1. `bt.json`, the lane table of the area, a Bazel configuration file ([`is_bazel_configuration`]), and a path at
//!    or under `affected.toolchainPaths` of the lane table select the whole lane. The query graph does not show what
//!    they change: the flags, the external repositories, the macros of a `.bzl` file, a toolchain.
//! 2. A path under a directory that the `.bazelignore` of its repository names is a file that Bazel cannot read. Only a
//!    checkout reader can read it.
//! 3. A `BUILD.bazel` that came or went selects the whole lane, because files move between packages. A changed one
//!    gives the rules of its package.
//! 4. A path without a `BUILD.bazel` above it in its repository selects the whole lane.
//! 5. A deleted file gives the rules of its package, because a glob of one of them held it.
//! 6. Each other path is the source file label of its package. Bazel skips a file that no rule reads.
//!
//! A test target that reads the checkout outside the sandbox and never caches has inputs that the graph does not show.
//! `affected.checkoutReaders` of the lane table names the globs of its inputs, and a changed path that a glob matches
//! selects it. Such a target without a row is selected by every change, so a missing row costs time and never misses
//! a test.
//!
//! The selection keeps only what the lane runs: a test rule under a target pattern of the lane, without the tag
//! `manual`, and admitted by the `--test_tag_filters` of the lane.

use std::cell::RefCell;
use std::collections::{BTreeMap, BTreeSet, HashMap, VecDeque};
use std::ffi::OsString;
use std::path::Path;

use refusal::Refusal;
use serde::Deserialize;

use crate::areas::Area;
use crate::exit::{fail_infra, fail_usage};
use crate::lanes::{LaneSpec, bazel_command};
use crate::runtime::{Heartbeat, Runtime, SpawnResult, read_text_or_none, repo_file};

/// The revision whose merge base with `HEAD` is the base of a run without `--base`.
pub const DEFAULT_BASE: &str = "master";

/// The tags of a test target that runs outside the sandbox.
const UNSANDBOXED_TAGS: [&str; 2] = ["no-sandbox", "local"];

/// The tags of a test target that Bazel never takes from the cache.
const UNCACHED_TAGS: [&str; 2] = ["external", "no-cache"];

/// The file names of the Bazel configuration: the flags, the modules, the external repositories and the bazel wrapper.
/// A lock file and a manifest that a module extension reads are configuration too: they declare an external repository.
const BAZEL_CONFIGURATION_FILES: [&str; 17] = [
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
    "bazel.cmd",
    "Cargo.lock",
    "Cargo.toml",
    "bun.lock",
    "package.json",
    "pnpm-lock.yaml",
    "pnpm-workspace.yaml",
];

/// The file name of a package.
const BUILD_FILE: &str = "BUILD.bazel";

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

/// Reads the change against `base`, or against [`DEFAULT_BASE`]. `local` holds the paths with local changes when the
/// caller read them already, as the tree of the check record does.
///
/// A host slot of `brd-host` has another `master` than the client, so a run there without `base` is refused: the
/// `bt --host` client names the merge base of its own checkout.
pub fn read_change(runtime: &dyn Runtime, base: Option<&str>, local: Option<&[String]>) -> Result<Change, Refusal> {
    if base.is_none() && runtime.host_slot() {
        return Err(fail_usage(
            "--affected in a host slot of brd-host needs --base <rev>: the master of the slot is not the master of the client. \
             Run bt --host from the client, which names the base",
        ));
    }
    let base = base.unwrap_or(DEFAULT_BASE);
    let merge_base = runtime.merge_base(base).map_err(|error| {
        fail_usage(format!(
            "--affected finds no merge base of HEAD and {base}: {error}. Pass --base <rev>"
        ))
    })?;
    let paths = runtime
        .changed_paths(&merge_base, local)
        .map_err(|error| fail_infra(format!("--affected cannot list the paths changed since {merge_base}: {error}")))?;
    Ok(Change {
        base: base.to_owned(),
        merge_base,
        paths,
    })
}

/// What a changed path selects.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Reach {
    /// Every target of the lane, for the reason.
    WholeLane(String),
    /// This many targets of the selection.
    Targets(usize),
    /// No target of the lane, for the reason.
    Nothing(String),
}

/// One changed path and what it selects.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PathReach {
    pub path: String,
    pub reach: Reach,
}

/// One selected test target, with the reasons that select it, each a changed path or the read of one.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SelectedTarget {
    pub label: String,
    pub reasons: Vec<String>,
}

/// What the run covers.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Scope {
    /// Every target of the lane: the path and the reason of the first path of rule 1, 3 or 4, or of a query that
    /// reported an error of the graph.
    WholeLane { path: String, reason: String },
    /// The selected targets, sorted by label. Empty when no target of the lane reads a changed path.
    Targets {
        targets: Vec<SelectedTarget>,
        /// Every rule label of the query result: the selection and the rules between it and the changed files.
        reached: BTreeSet<String>,
    },
}

/// The selection of one lane run.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Selection {
    pub change: Change,
    /// Each changed path in order, with what it selects.
    pub paths: Vec<PathReach>,
    pub scope: Scope,
    /// The `bazel query` command, or `None` when the selection needed none.
    pub query: Option<Vec<OsString>>,
}

impl Selection {
    /// The labels of the selected targets, or `None` for the whole lane.
    pub fn labels(&self) -> Option<Vec<String>> {
        match &self.scope {
            Scope::WholeLane { .. } => None,
            Scope::Targets { targets, .. } => Some(targets.iter().map(|target| target.label.clone()).collect()),
        }
    }

    /// The labels of `build_only` that the change reaches, or all of them for the whole lane.
    pub fn reached_build_only(&self, build_only: Vec<String>) -> Vec<String> {
        match &self.scope {
            Scope::WholeLane { .. } => build_only,
            Scope::Targets { reached, .. } => build_only.into_iter().filter(|label| reached.contains(label)).collect(),
        }
    }
}

/// How a changed path joins the query.
#[derive(Clone, Debug, PartialEq, Eq)]
enum PathClass {
    /// Rule 1, 3 or 4: every target of the lane.
    WholeLane(String),
    /// Rule 2: no file that Bazel reads.
    Unread(String),
    /// Rules 3, 5 and 6: the labels of the query.
    Inputs(Vec<String>),
}

/// Selects the targets of `lane` that the change can break.
///
/// `heartbeat` gets the elapsed time of the `bazel query` every 30 s. A query that fails is a refusal with exit 6. A
/// query that reports an error of the graph, such as a `BUILD.bazel` that does not load, selects the whole lane, and
/// the reason names the error: the test run then shows it as a build failure.
pub fn select(
    runtime: &dyn Runtime,
    area: &Area,
    lane: &LaneSpec,
    change: Change,
    heartbeat: Option<Heartbeat<'_>>,
) -> Result<Selection, Refusal> {
    let classifier = Classifier::new(runtime, area);
    let classes: Vec<(String, PathClass)> = change
        .paths
        .iter()
        .map(|path| (path.clone(), classifier.classify(path, &change.merge_base)))
        .collect();
    if let Some((path, PathClass::WholeLane(reason))) = classes.iter().find(|(_, class)| matches!(class, PathClass::WholeLane(_))) {
        let scope = Scope::WholeLane {
            path: path.clone(),
            reason: reason.clone(),
        };
        let paths = whole_lane_reaches(&classes, None);
        return Ok(Selection {
            change,
            paths,
            scope,
            query: None,
        });
    }
    if classes.is_empty() {
        return Ok(Selection {
            change,
            paths: Vec::new(),
            scope: Scope::Targets {
                targets: Vec::new(),
                reached: BTreeSet::new(),
            },
            query: None,
        });
    }
    let readers = &area.lanes().affected().checkout_readers;
    let mut reader_paths: BTreeMap<&str, Vec<&str>> = BTreeMap::new();
    for (path, _) in &classes {
        for (label, globs) in readers {
            if globs.iter().any(|glob| glob_matches(glob, path)) {
                reader_paths.entry(label.as_str()).or_default().push(path.as_str());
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
    let expression = query_expression(&lane.targets, &inputs, &reader_paths.keys().copied().collect::<Vec<_>>());
    let query = run_query(runtime, &expression, heartbeat)?;
    let known: BTreeSet<&str> = inputs.iter().copied().chain(reader_paths.keys().copied()).collect();
    if let Some(error) = query.errors.iter().find(|error| !skips_a_known_label(error, &known)) {
        let scope = Scope::WholeLane {
            path: String::new(),
            reason: format!("bazel query reported an error of the graph: {error}"),
        };
        let paths = whole_lane_reaches(&classes, Some("the query of the graph failed"));
        return Ok(Selection {
            change,
            paths,
            scope,
            query: Some(query.command),
        });
    }
    let filter = LaneFilter::new(lane);
    let graph = &query.graph;
    let mut reasons: BTreeMap<String, Vec<String>> = BTreeMap::new();
    let mut paths = Vec::with_capacity(classes.len());
    for (path, class) in &classes {
        let mut reached: BTreeSet<&str> = match class {
            PathClass::Inputs(labels) => graph
                .tests_reached(labels)
                .into_iter()
                .filter(|label| filter.admits(graph, label))
                .collect(),
            _ => BTreeSet::new(),
        };
        for (reader, read) in &reader_paths {
            if read.contains(&path.as_str()) && filter.admits(graph, reader) {
                reached.insert(reader);
            }
        }
        for label in &reached {
            let reason = if reader_paths.get(label).is_some_and(|read| read.contains(&path.as_str())) {
                format!("reads {path} from the checkout")
            } else {
                path.clone()
            };
            reasons.entry((*label).to_owned()).or_default().push(reason);
        }
        let reach = match (class, reached.len()) {
            (_, count) if count > 0 => Reach::Targets(count),
            (PathClass::Unread(reason), _) => Reach::Nothing(reason.clone()),
            (PathClass::Inputs(labels), _) if labels.iter().any(|label| graph.nodes.contains_key(label)) => {
                Reach::Nothing("no test target of the lane depends on it".to_owned())
            }
            _ => Reach::Nothing("no Bazel target reads it".to_owned()),
        };
        paths.push(PathReach { path: path.clone(), reach });
    }
    // A reader without a row reads what no table names, so each change selects it.
    for label in graph.unsandboxed_uncached_tests() {
        if !readers.contains_key(label) && filter.admits(graph, label) {
            reasons.entry(label.to_owned()).or_default().push(format!(
                "reads the checkout outside the sandbox, and affected.checkoutReaders of {} names no inputs of it",
                area.lanes_file()
            ));
        }
    }
    let targets = reasons
        .into_iter()
        .map(|(label, reasons)| SelectedTarget { label, reasons })
        .collect();
    let reached = graph.rules().map(str::to_owned).collect();
    Ok(Selection {
        change,
        paths,
        scope: Scope::Targets { targets, reached },
        query: Some(query.command),
    })
}

/// What each path selects when the whole lane runs: the trigger for a path of rule 1, 3 or 4, else `reason` or the
/// class of the path.
fn whole_lane_reaches(classes: &[(String, PathClass)], reason: Option<&str>) -> Vec<PathReach> {
    classes
        .iter()
        .map(|(path, class)| PathReach {
            path: path.clone(),
            reach: match (class, reason) {
                (PathClass::WholeLane(why), _) => Reach::WholeLane(why.clone()),
                (_, Some(why)) => Reach::WholeLane(why.to_owned()),
                (PathClass::Unread(why), None) => Reach::Nothing(why.clone()),
                (PathClass::Inputs(_), None) => Reach::WholeLane("another path selects the whole lane".to_owned()),
            },
        })
        .collect()
}

/// Whether an `ERROR:` line of a `--keep_going` query only skips a label of the query: a file that no rule reads, or a
/// reader that the graph does not hold.
fn skips_a_known_label(error: &str, known: &BTreeSet<&str>) -> bool {
    error
        .strip_prefix("ERROR: Skipping '")
        .and_then(|rest| rest.split_once("': "))
        .is_some_and(|(label, _)| known.contains(label))
}

/// The query of the selection: the reverse dependencies of the inputs in the lane, the readers that a changed path
/// matches, and every test target of the lane that may run outside the sandbox.
fn query_expression(universe: &[String], inputs: &BTreeSet<&str>, readers: &[&str]) -> String {
    let mut universe_text = String::new();
    for (index, pattern) in universe.iter().enumerate() {
        match (index, pattern.strip_prefix('-')) {
            (0, _) => universe_text.push_str(pattern),
            (_, Some(excluded)) => {
                universe_text.push_str(" - ");
                universe_text.push_str(excluded);
            }
            (_, None) => {
                universe_text.push_str(" + ");
                universe_text.push_str(pattern);
            }
        }
    }
    let mut terms = Vec::new();
    if !inputs.is_empty() {
        let set: Vec<&str> = inputs.iter().copied().collect();
        terms.push(format!("rdeps({universe_text}, set({}))", set.join(" ")));
    }
    if !readers.is_empty() {
        terms.push(format!("set({})", readers.join(" ")));
    }
    terms.push(format!(
        "attr(tags, '{}', kind('.*_test', {universe_text}))",
        UNSANDBOXED_TAGS.join("|")
    ));
    terms.join(" + ")
}

/// The answer of one `bazel query`.
struct QueryAnswer {
    command: Vec<OsString>,
    graph: Graph,
    /// The `ERROR:` lines of a `--keep_going` query that answered in part.
    errors: Vec<String>,
}

/// The exit code of a `--keep_going` query that answered in part.
const QUERY_PARTIAL: i32 = 3;

/// Runs the query through the files of `--query_file` and `--output_file`, so neither a long expression nor the answer
/// passes the command line or the captured output.
fn run_query(runtime: &dyn Runtime, expression: &str, heartbeat: Option<Heartbeat<'_>>) -> Result<QueryAnswer, Refusal> {
    let expression_file = runtime.temp_file("bt-affected-expression");
    let output_file = runtime.temp_file("bt-affected-query");
    let answer = (|| {
        runtime.write_text_file(&expression_file, expression).map_err(|error| {
            fail_infra(format!(
                "cannot write the query of --affected to {}: {error}",
                expression_file.display()
            ))
        })?;
        let args = query_args(&expression_file, &output_file);
        let command = bazel_command(runtime.repo_root(), runtime.platform(), &args);
        runtime.write_error(&format!("> bazel {}", args.join(" ")));
        let SpawnResult { exit_code, output } = runtime.spawn(&command, heartbeat);
        if exit_code != 0 && exit_code != QUERY_PARTIAL {
            return Err(fail_infra(format!(
                "the bazel query of --affected exited with {exit_code}:\n{}",
                last_lines(&output, QUERY_TAIL_LINES)
            )));
        }
        let errors: Vec<String> = output
            .lines()
            .filter(|line| line.starts_with("ERROR: "))
            .map(str::to_owned)
            .collect();
        let graph = Graph::parse(runtime.read_lines(&output_file))?;
        Ok(QueryAnswer { command, graph, errors })
    })();
    // The files are ours, whatever the answer.
    let _ = runtime.remove(&expression_file);
    let _ = runtime.remove(&output_file);
    answer
}

/// How many lines of the output of a failed query a refusal shows.
const QUERY_TAIL_LINES: usize = 20;

/// The last `count` lines of a text.
fn last_lines(text: &str, count: usize) -> String {
    let lines: Vec<&str> = text.lines().collect();
    lines[lines.len().saturating_sub(count)..].join("\n")
}

/// The arguments of the query: the result as one JSON object per target, with the tags and the inputs of each rule.
fn query_args(expression_file: &Path, output_file: &Path) -> Vec<String> {
    [
        "query",
        "--keep_going",
        "--noshow_progress",
        "--curses=no",
        "--color=no",
        "--output=streamed_jsonproto",
        "--proto:output_rule_attrs=tags",
        "--noproto:locations",
        "--noproto:default_values",
        "--noproto:include_synthetic_attribute_hash",
    ]
    .into_iter()
    .map(str::to_owned)
    .chain([
        format!("--output_file={}", output_file.display()),
        format!("--query_file={}", expression_file.display()),
    ])
    .collect()
}

/// One line of `--output=streamed_jsonproto`.
#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct QueryTarget {
    #[serde(default)]
    rule: Option<QueryRule>,
    #[serde(default)]
    source_file: Option<QueryFile>,
    #[serde(default)]
    generated_file: Option<QueryGeneratedFile>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct QueryRule {
    name: String,
    rule_class: String,
    #[serde(default)]
    attribute: Vec<QueryAttribute>,
    #[serde(default)]
    rule_input: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct QueryAttribute {
    name: String,
    #[serde(default)]
    string_list_value: Vec<String>,
}

#[derive(Deserialize)]
struct QueryFile {
    name: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct QueryGeneratedFile {
    name: String,
    generating_rule: String,
}

/// One target of the query result.
#[derive(Debug, Default)]
struct Node {
    /// The rule class, or `None` for a file.
    rule_class: Option<String>,
    tags: Vec<String>,
}

/// The query result: its targets, and for each target the targets of the result that read it.
#[derive(Debug, Default)]
struct Graph {
    nodes: HashMap<String, Node>,
    readers: HashMap<String, Vec<String>>,
}

impl Graph {
    fn parse(lines: impl Iterator<Item = String>) -> Result<Self, Refusal> {
        let mut graph = Self::default();
        for line in lines.filter(|line| !line.trim().is_empty()) {
            let target: QueryTarget = serde_json::from_str(&line)
                .map_err(|error| fail_infra(format!("the bazel query of --affected wrote a line that is no target: {error}")))?;
            if let Some(rule) = target.rule {
                for input in rule.rule_input {
                    graph.readers.entry(input).or_default().push(rule.name.clone());
                }
                let tags = rule
                    .attribute
                    .into_iter()
                    .find(|attribute| attribute.name == "tags")
                    .map_or_else(Vec::new, |attribute| attribute.string_list_value);
                graph.nodes.insert(
                    rule.name,
                    Node {
                        rule_class: Some(rule.rule_class),
                        tags,
                    },
                );
            } else if let Some(file) = target.generated_file {
                graph.readers.entry(file.generating_rule).or_default().push(file.name.clone());
                graph.nodes.insert(file.name, Node::default());
            } else if let Some(file) = target.source_file {
                graph.nodes.insert(file.name, Node::default());
            }
        }
        Ok(graph)
    }

    fn is_test(&self, label: &str) -> bool {
        self.nodes
            .get(label)
            .and_then(|node| node.rule_class.as_deref())
            .is_some_and(|class| class.ends_with("_test"))
    }

    /// Every rule label of the result.
    fn rules(&self) -> impl Iterator<Item = &str> {
        self.nodes
            .iter()
            .filter(|(_, node)| node.rule_class.is_some())
            .map(|(label, _)| label.as_str())
    }

    /// The test rules that depend on one of `inputs`: a target, or `<package>:all` for every rule of a package.
    fn tests_reached(&self, inputs: &[String]) -> BTreeSet<&str> {
        let mut queue: VecDeque<&str> = VecDeque::new();
        for input in inputs {
            if let Some(package) = input.strip_suffix(":all") {
                let prefix = format!("{package}:");
                queue.extend(
                    self.rules()
                        .filter(|label| label.strip_prefix(&prefix).is_some_and(|name| !name.contains(':'))),
                );
            } else if let Some((label, _)) = self.nodes.get_key_value(input.as_str()) {
                queue.push_back(label);
            }
        }
        let mut seen: BTreeSet<&str> = queue.iter().copied().collect();
        let mut tests = BTreeSet::new();
        while let Some(label) = queue.pop_front() {
            if self.is_test(label) {
                tests.insert(label);
            }
            for reader in self.readers.get(label).into_iter().flatten() {
                if let Some((reader, _)) = self.nodes.get_key_value(reader.as_str())
                    && seen.insert(reader)
                {
                    queue.push_back(reader);
                }
            }
        }
        tests
    }

    /// The test rules of the result that run outside the sandbox and never cache.
    fn unsandboxed_uncached_tests(&self) -> impl Iterator<Item = &str> {
        self.nodes
            .iter()
            .filter(|(label, node)| {
                self.is_test(label)
                    && node.tags.iter().any(|tag| UNSANDBOXED_TAGS.contains(&tag.as_str()))
                    && node.tags.iter().any(|tag| UNCACHED_TAGS.contains(&tag.as_str()))
            })
            .map(|(label, _)| label.as_str())
    }
}

/// What the lane runs of the test targets of the graph.
struct LaneFilter<'a> {
    patterns: &'a [String],
    required: Vec<&'a str>,
    excluded: Vec<&'a str>,
}

impl<'a> LaneFilter<'a> {
    /// The target patterns of the lane, and its last `--test_tag_filters`, which Bazel takes.
    fn new(lane: &'a LaneSpec) -> Self {
        let filters = lane
            .extra
            .iter()
            .rev()
            .find_map(|flag| flag.strip_prefix("--test_tag_filters="))
            .unwrap_or_default();
        let (excluded, required): (Vec<&str>, Vec<&str>) = filters
            .split(',')
            .filter(|tag| !tag.is_empty())
            .partition(|tag| tag.starts_with('-'));
        Self {
            patterns: &lane.targets,
            required,
            excluded: excluded.iter().map(|tag| &tag[1..]).collect(),
        }
    }

    /// Whether the lane runs the test `label`: a test rule under a pattern of the lane, without `manual`, with no
    /// excluded tag, and with a required tag when the filter names one.
    fn admits(&self, graph: &Graph, label: &str) -> bool {
        let Some(node) = graph.nodes.get(label) else {
            return false;
        };
        let tagged = |tag: &str| node.tags.iter().any(|held| held == tag);
        graph.is_test(label)
            && !tagged("manual")
            && !self.excluded.iter().any(|tag| tagged(tag))
            && (self.required.is_empty() || self.required.iter().any(|tag| tagged(tag)))
            && self.under_patterns(label)
    }

    /// Whether the patterns of the lane hold `label`. A pattern with a leading `-` takes its targets out.
    fn under_patterns(&self, label: &str) -> bool {
        let mut held = false;
        for pattern in self.patterns {
            match pattern.strip_prefix('-') {
                Some(excluded) if pattern_holds(excluded, label) => held = false,
                None if pattern_holds(pattern, label) => held = true,
                _ => {}
            }
        }
        held
    }
}

/// Whether a target pattern holds a label: `//pkg/...` every package under `pkg`, `//pkg:all`, `//pkg:*` and
/// `//pkg:all-targets` every target of `pkg`, and a label itself.
fn pattern_holds(pattern: &str, label: &str) -> bool {
    let Some((label_package, _)) = label.split_once(':') else {
        return false;
    };
    if let Some(root) = pattern.strip_suffix("/...") {
        return label_package == root || label_package.strip_prefix(root).is_some_and(|rest| rest.starts_with('/'));
    }
    if let Some((package, name)) = pattern.split_once(':')
        && matches!(name, "all" | "*" | "all-targets")
    {
        return label_package == package;
    }
    pattern == label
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

/// One repository of the checkout: its directory, repo-relative, and its apparent name in a label.
#[derive(Clone, Debug, PartialEq, Eq)]
struct Repository {
    dir: String,
    /// `@name`, or empty for the main repository.
    label: String,
}

/// The rules of [`select`] for one path, with the repositories of the root `MODULE.bazel` and the packages that it
/// found, so each directory is probed once.
struct Classifier<'a> {
    runtime: &'a dyn Runtime,
    area: &'a Area,
    repositories: Vec<Repository>,
    ignored: RefCell<HashMap<String, Vec<String>>>,
    packages: RefCell<HashMap<String, Option<String>>>,
}

impl<'a> Classifier<'a> {
    fn new(runtime: &'a dyn Runtime, area: &'a Area) -> Self {
        let text = read_text_or_none(runtime, "MODULE.bazel").unwrap_or_default();
        Self {
            runtime,
            area,
            repositories: local_repositories(&text),
            ignored: RefCell::default(),
            packages: RefCell::default(),
        }
    }

    fn classify(&self, path: &str, merge_base: &str) -> PathClass {
        if path == crate::areas::AREAS_FILE || path == self.area.lanes_file() {
            return PathClass::WholeLane(format!("{path} defines the lanes"));
        }
        if is_bazel_configuration(path) {
            return PathClass::WholeLane(format!("{path} is a file of the Bazel configuration"));
        }
        let lanes_file = self.area.lanes_file();
        if let Some(toolchain) = self
            .area
            .lanes()
            .affected()
            .toolchain_paths
            .iter()
            .find(|toolchain| holds(toolchain, path))
        {
            return PathClass::WholeLane(format!("affected.toolchainPaths of {lanes_file} names {toolchain}"));
        }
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
        if let Some(ignored) = self.ignored_dir(repository_dir, relative) {
            return PathClass::Unread(format!("Bazel ignores {ignored}"));
        }
        let (dir, name) = relative.rsplit_once('/').unwrap_or(("", relative));
        let exists = self.runtime.exists(&repo_file(self.runtime, path));
        if name == BUILD_FILE {
            let existed = self.runtime.revision_text(merge_base, path).ok().flatten().is_some();
            if !exists || !existed {
                return PathClass::WholeLane(format!("{path} adds or removes a package, so files move between packages"));
            }
            let package = format!("{repository_label}//{dir}");
            return PathClass::Inputs(vec![format!("{package}:all"), format!("{package}:{BUILD_FILE}")]);
        }
        let Some(package) = self.package_of(repository_dir, dir) else {
            return PathClass::WholeLane(format!("{path} is in no package: no {BUILD_FILE} is above it"));
        };
        let package_label = format!("{repository_label}//{package}");
        if !exists {
            return PathClass::Inputs(vec![format!("{package_label}:all")]);
        }
        let name = if package.is_empty() {
            relative
        } else {
            &relative[package.len() + 1..]
        };
        PathClass::Inputs(vec![format!("{package_label}:{name}")])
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
fn holds(dir: &str, path: &str) -> bool {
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
