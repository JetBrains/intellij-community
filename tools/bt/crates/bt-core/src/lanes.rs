//! The lane table of an area, and the bazel command line a run becomes.
//!
//! The lane table is data, in a JSON file an area names in `bt.json`, because it has readers outside Rust: a
//! product's own tests can compare it with the BUILD files. See [`Lanes`] for the shape.

use std::collections::{BTreeMap, BTreeSet};
use std::ffi::OsString;
use std::path::Path;

use refusal::Refusal;
use serde::{Deserialize, Deserializer};

use crate::areas::Areas;
use crate::class_time_budget::ClassTimeBudget;
use crate::exit::fail_infra;
use crate::runtime::{Platform, Runtime, repo_file};
use crate::selector::{Resolution, TargetClasses, canonical_label};

/// One lane table, a flat object. Only `lanes` is required:
///
/// - `lanes`: every lane in declared order, which is the order a caller sees in the "Known lanes" refusal. Each
///   is a [`LaneSpec`].
/// - `tags`: every Bazel tag a test target of the area may carry, each a [`TagSpec`]. It is the one description of
///   them. The area's own tests hold the BUILD files to it, and [`Lanes::parse`] refuses a table whose lanes and
///   tags disagree. The categories with an exclusion reason, in table order, are what a lane with all of them
///   excludes. A multi-target run that the caller spelled out excludes them except the `fast-lane` ones. The CI
///   exclusion of the area should be the `ci` ones, so it stays correct when a lane is added. Adding a
///   `dedicated-suite` category before its build configuration exists would leave the suite running nowhere.
/// - `integrationRoot`: the target pattern prefix of the integration tree. A multi-target run the caller spelled
///   out inside it is asking for exactly those tests, so [`wildcard_guards`] keeps their tags.
/// - `affected`: what `--affected` reads beside the Bazel graph, an [`AffectedInputs`].
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Lanes {
    #[serde(default)]
    integration_root: Option<String>,
    #[serde(default)]
    tags: Vec<TagSpec>,
    #[serde(default)]
    affected: AffectedInputs,
    lanes: Vec<LaneSpec>,
}

/// What a lane run with `--affected` reads beside the Bazel graph, see [`crate::affected_targets`].
#[derive(Debug, Default, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct AffectedInputs {
    /// The repo-relative directories and files that Bazel reads through a toolchain, which a `bazel query` graph does
    /// not show. A change at or under one of them selects every target of the lane.
    #[serde(default)]
    pub toolchain_paths: Vec<String>,
    /// Each test target that reads the checkout outside the sandbox and never caches, by its label, with the globs of
    /// the repo-relative paths that it reads. `*` matches inside one segment of a path, and `**` matches any number of
    /// segments. A changed path that a glob matches selects the target.
    #[serde(default)]
    pub checkout_readers: BTreeMap<String, Vec<String>>,
}

/// One lane: the targets it runs and the flags that are its definition.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct LaneSpec {
    pub name: String,
    /// One line for `bt --help`, which lists the lanes of every area.
    #[serde(default)]
    pub description: Option<String>,
    /// One target or pattern, or a list of them: `"target"` holds a string or an array.
    #[serde(rename = "target", deserialize_with = "one_or_many")]
    pub targets: Vec<String>,
    pub extra: Vec<String>,
    /// The class-time guard for a full, unfiltered run of this lane.
    #[serde(default)]
    pub class_time_budget: Option<ClassTimeBudget>,
    /// Whether the lane runs each target in one shard, whatever its `shard_count`: `"shards": 1` in the table. The
    /// table takes no other count, because the `shard_count` of the `BUILD.bazel` of a target gives its shards.
    ///
    /// A lane whose targets share one machine resource, such as one IDE, pins one shard explicitly: each shard is
    /// another test JVM, and a lock that serialises callers cannot see a shard split inside one invocation.
    #[serde(default, rename = "shards", deserialize_with = "one_shard")]
    pub unsharded: bool,
    /// The Bazel tag that marks this lane's one target, for an IDE-launching lane. The module holding a lane's
    /// test classes *is* the lane, so a lane tag plus `--test_tag_filters` is the whole mechanism, with no
    /// `JB_TEST_JUNIT5_FILTERS` anywhere.
    #[serde(default)]
    pub integration_tag: Option<String>,
}

/// One Bazel tag of the area's test targets, as the lane table describes it.
#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct TagSpec {
    pub name: String,
    pub axis: TagAxis,
    /// Why a broad run excludes the targets that carry the tag, or `None` when it runs them. A category only: the
    /// category of a lane tag carries the exclusion.
    #[serde(default)]
    pub excluded_from_broad_runs: Option<BroadRunExclusion>,
    /// The category that every target of a lane tag also carries. A lane tag only.
    #[serde(default)]
    pub category: Option<String>,
    /// One or two sentences for a reader of the table.
    pub description: String,
}

/// The two axes of the tags. A target carries exactly one category, and a lane tag when an IDE-launching lane owns it.
#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "kebab-case")]
pub enum TagAxis {
    /// What the target is, and whether a broad run excludes it.
    Category,
    /// Which IDE-launching lane the target is. The only thing a lane selects by.
    Lane,
}

/// Why a broad run excludes a category.
#[derive(Clone, Copy, Debug, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "kebab-case")]
pub enum BroadRunExclusion {
    /// The `testTagFilters` of the CI configurations name the tag. That configuration lives outside the repository,
    /// so a target of the category cannot run on a CI agent of the main configuration.
    Ci,
    /// A lane and a CI configuration of its own run the targets.
    DedicatedSuite,
    /// Only the lanes that name the tag exclude the targets, for their cost. A multi-target run that the caller spelled
    /// out and the CI configurations run them, so a directory selector still runs what the default loop leaves out.
    FastLane,
    /// The targets check the source files of their own package, and a change of another package seldom breaks them. A
    /// multi-target run that the caller spelled out leaves them out. `--affected` runs them for each package with a
    /// changed path. The lanes that do not exclude the tag and the CI configurations run all of them.
    OwnPackage,
}

/// The `shards` of a lane: only 1, which is an unsharded lane.
fn one_shard<'de, D: Deserializer<'de>>(deserializer: D) -> Result<bool, D::Error> {
    match u32::deserialize(deserializer)? {
        1 => Ok(true),
        shards => Err(serde::de::Error::custom(format!(
            "a lane names {shards} shards; a lane names only 1, and the shard_count of the BUILD.bazel of a target gives its shards"
        ))),
    }
}

/// A string or an array of strings, as a list.
fn one_or_many<'de, D: Deserializer<'de>>(deserializer: D) -> Result<Vec<String>, D::Error> {
    #[derive(Deserialize)]
    #[serde(untagged)]
    enum OneOrMany {
        One(String),
        Many(Vec<String>),
    }
    let targets = match OneOrMany::deserialize(deserializer)? {
        OneOrMany::One(target) => vec![target],
        OneOrMany::Many(targets) => targets,
    };
    if targets.is_empty() {
        return Err(serde::de::Error::custom("a lane names at least one target"));
    }
    Ok(targets)
}

impl Lanes {
    /// Parses a lane table, and answers why it is not one otherwise.
    pub fn parse(text: &str) -> Result<Self, String> {
        let lanes: Self = serde_json::from_str(text).map_err(|error| error.to_string())?;
        for lane in &lanes.lanes {
            if let Some(budget) = &lane.class_time_budget {
                budget.validate()?;
            }
        }
        lanes.check_tags()?;
        lanes.check_affected()?;
        Ok(lanes)
    }

    /// Refuses a checkout reader that is no label or names no glob, and a path or a glob that is not repo-relative.
    fn check_affected(&self) -> Result<(), String> {
        let relative = |path: &str| {
            !path.is_empty() && !path.starts_with('/') && !path.split('/').any(|segment| segment.is_empty() || segment == "..")
        };
        if let Some(path) = self.affected.toolchain_paths.iter().find(|path| !relative(path)) {
            return Err(format!("affected.toolchainPaths names `{path}`, which is no repo-relative path"));
        }
        for (label, globs) in &self.affected.checkout_readers {
            if !(label.starts_with("//") || label.starts_with('@')) || !label.contains(':') {
                return Err(format!(
                    "affected.checkoutReaders names `{label}`, which is no label of a test target"
                ));
            }
            if globs.is_empty() {
                return Err(format!("the checkout reader {label} names no glob of its inputs"));
            }
            if let Some(glob) = globs.iter().find(|glob| !relative(glob)) {
                return Err(format!(
                    "the checkout reader {label} names `{glob}`, which is no repo-relative glob"
                ));
            }
        }
        Ok(())
    }

    /// The tags and the lanes agree: each tag is described once, a lane tag names a described category and a lane
    /// that selects by it, and a lane selects by a described lane tag.
    fn check_tags(&self) -> Result<(), String> {
        let mut names = BTreeSet::new();
        for tag in &self.tags {
            if !names.insert(tag.name.as_str()) {
                return Err(format!("the tag {} is described twice", tag.name));
            }
            match tag.axis {
                TagAxis::Category => {
                    if tag.category.is_some() {
                        return Err(format!("the category {} names a category of its own", tag.name));
                    }
                }
                TagAxis::Lane => {
                    let category = tag
                        .category
                        .as_deref()
                        .ok_or_else(|| format!("the lane tag {} names no category", tag.name))?;
                    if !self.category_tags().any(|spec| spec.name == category) {
                        return Err(format!(
                            "the lane tag {} names the category {category}, which the table does not describe",
                            tag.name
                        ));
                    }
                    if tag.excluded_from_broad_runs.is_some() {
                        return Err(format!(
                            "the lane tag {} carries an exclusion; its category {category} carries it",
                            tag.name
                        ));
                    }
                    if !self.lanes.iter().any(|lane| lane.integration_tag.as_deref() == Some(&tag.name)) {
                        return Err(format!("the lane tag {} selects no lane", tag.name));
                    }
                }
            }
        }
        for lane in &self.lanes {
            if let Some(tag) = &lane.integration_tag
                && !self.lane_tags().any(|spec| &spec.name == tag)
            {
                return Err(format!(
                    "the lane {} selects by {tag}, which the table describes as no lane tag",
                    lane.name
                ));
            }
        }
        Ok(())
    }

    /// Reads the lane table at a repo-relative path.
    pub fn load(runtime: &dyn Runtime, path: &str) -> Result<Self, Refusal> {
        let text = runtime
            .read_text_file(&repo_file(runtime, path))
            .map_err(|error| fail_infra(format!("the lane table {path} is unreadable: {error}")))?;
        Self::parse(&text).map_err(|reason| fail_infra(format!("the lane table {path} is malformed: {reason}")))
    }

    pub fn get(&self, name: &str) -> Option<&LaneSpec> {
        self.lanes.iter().find(|lane| lane.name == name)
    }

    /// Every lane in declared order.
    pub fn iter(&self) -> impl Iterator<Item = &LaneSpec> {
        self.lanes.iter()
    }

    /// Every lane name in declared order.
    pub fn names(&self) -> impl Iterator<Item = &str> {
        self.lanes.iter().map(|lane| lane.name.as_str())
    }

    /// Every lane that launches an IDE, in declared order: the lanes with an integration tag.
    pub fn integration_lane_names(&self) -> Vec<&str> {
        self.lanes
            .iter()
            .filter(|lane| lane.integration_tag.is_some())
            .map(|lane| lane.name.as_str())
            .collect()
    }

    /// What `--affected` reads beside the Bazel graph.
    pub const fn affected(&self) -> &AffectedInputs {
        &self.affected
    }

    pub fn integration_root(&self) -> Option<&str> {
        self.integration_root.as_deref()
    }

    /// Every tag a test target of the area may carry, in table order.
    pub fn tags(&self) -> &[TagSpec] {
        &self.tags
    }

    /// The tag of this name, or `None` for one the table does not describe.
    pub fn tag(&self, name: &str) -> Option<&TagSpec> {
        self.tags.iter().find(|tag| tag.name == name)
    }

    /// The category axis, in table order.
    pub fn category_tags(&self) -> impl Iterator<Item = &TagSpec> {
        self.tags.iter().filter(|tag| tag.axis == TagAxis::Category)
    }

    /// The lane axis, in table order.
    pub fn lane_tags(&self) -> impl Iterator<Item = &TagSpec> {
        self.tags.iter().filter(|tag| tag.axis == TagAxis::Lane)
    }

    /// The tags a broad local run excludes: the categories with an exclusion reason, in table order.
    pub fn broad_run_excluded_tags(&self) -> impl Iterator<Item = &String> {
        self.category_tags()
            .filter(|tag| tag.excluded_from_broad_runs.is_some())
            .map(|tag| &tag.name)
    }

    /// The tags [`wildcard_guards`] excludes: the categories with an exclusion reason other than
    /// [`BroadRunExclusion::FastLane`], in table order.
    fn wildcard_excluded_tags(&self) -> impl Iterator<Item = &String> {
        self.category_tags()
            .filter(|tag| {
                tag.excluded_from_broad_runs
                    .is_some_and(|exclusion| exclusion != BroadRunExclusion::FastLane)
            })
            .map(|tag| &tag.name)
    }
}

/// The tags of `areas` with the exclusion [`BroadRunExclusion::OwnPackage`], in table order.
pub fn own_package_tags(areas: &Areas) -> Vec<&str> {
    areas
        .iter()
        .flat_map(|area| area.lanes().category_tags())
        .filter(|tag| tag.excluded_from_broad_runs == Some(BroadRunExclusion::OwnPackage))
        .map(|tag| tag.name.as_str())
        .collect()
}

/// The tag of Bazel that keeps a target out of every pattern.
const MANUAL_TAG: &str = "manual";

/// The tags of the targets that no broad local run takes: the ones that an area excludes from its fast lane, in table
/// order, and [`MANUAL_TAG`].
pub fn broad_run_excluded_tags(areas: &Areas) -> Vec<&str> {
    areas
        .iter()
        .flat_map(|area| area.lanes().broad_run_excluded_tags())
        .map(String::as_str)
        .chain(std::iter::once(MANUAL_TAG))
        .collect()
}

/// `flags` without the exclusion of `tags` in each `--test_tag_filters=`.
///
/// An `--affected` run names each target, and its query keeps a target of an own-package tag only for a changed
/// package. So the filter of the run must not drop the target again.
pub fn without_tag_exclusions(flags: &[String], tags: &[&str]) -> Vec<String> {
    flags
        .iter()
        .map(|flag| match flag.strip_prefix("--test_tag_filters=") {
            None => flag.clone(),
            Some(filters) => {
                let kept: Vec<&str> = filters
                    .split(',')
                    .filter(|filter| !filter.strip_prefix('-').is_some_and(|tag| tags.contains(&tag)))
                    .collect();
                format!("--test_tag_filters={}", kept.join(","))
            }
        })
        .collect()
}

fn tag_exclusions<'t>(tags: impl Iterator<Item = &'t String>) -> String {
    let negated: Vec<String> = tags.map(|tag| format!("-{tag}")).collect();
    format!("--test_tag_filters={}", negated.join(","))
}

impl LaneSpec {
    /// Whether the run can hit more than one test target: the lane names several, or a wildcard pattern.
    pub fn is_multi_target(&self) -> bool {
        self.targets.len() > 1 || self.targets.iter().any(|target| target.ends_with("/..."))
    }
}

/// What `--lane fast` adds, for a multi-target run the caller spelled out themselves.
///
/// Without it a pattern over an area builds every non-test target in the subtree and then launches real IDEs
/// through IDE Starter, which also wants the network: one keystroke from the safe command.
///
/// Every area adds the tags its broad runs exclude, joined into one `--test_tag_filters`. A `fast-lane` category is not
/// one of them: a directory run is how a caller runs the targets that the fast lane leaves out. A pattern rooted inside
/// an area's integration tree is asking for exactly those tests, so that area keeps its tags. Either way
/// `-- --test_tag_filters=…` still wins, because passthrough args land last. An empty list is guarded, which is the
/// safe reading.
pub fn wildcard_guards(areas: &Areas, labels: &[String]) -> Vec<String> {
    let mut tags: Vec<&String> = Vec::new();
    for area in areas.iter() {
        let lanes = area.lanes();
        let in_integration = !labels.is_empty()
            && lanes
                .integration_root()
                .is_some_and(|root| labels.iter().all(|label| label.starts_with(root)));
        if in_integration {
            continue;
        }
        for tag in lanes.wildcard_excluded_tags() {
            if !tags.contains(&tag) {
                tags.push(tag);
            }
        }
    }
    if tags.is_empty() {
        return Vec::new();
    }
    vec!["--build_tests_only".to_owned(), tag_exclusions(tags.into_iter())]
}

/// The argv that runs the repository's bazel wrapper.
///
/// `bazel.cmd` is the repository's shell/batch hybrid: its first line is the `:<<"::CMDLITERAL"` heredoc trick, so
/// despite the executable bit it has no shebang and `posix_spawn` rejects it with ENOEXEC. A shell must interpret
/// it, which is exactly what happens when it is typed at a prompt.
///
/// On Windows `std::process::Command` quotes each argument with the MSVC rules and `cmd.exe /c` re-parses the
/// line, so an argument holding `&|^` or a quote could break. Today's arguments are flag-like; a lane that ever
/// passes such a value needs `CommandExt::raw_arg`.
pub fn bazel_command(repo_root: &Path, platform: Platform, args: &[String]) -> Vec<OsString> {
    let mut command = checkout_script_command(repo_root, platform, "bazel.cmd");
    command.extend(args.iter().map(OsString::from));
    command
}

/// The argv head that runs a `.cmd` script of the checkout, such as the bazel wrapper or the accio wrapper, through
/// the shell of the platform: `/bin/sh`, or `cmd.exe /c` with `\` in the path of the script on Windows. `script` is
/// relative to the checkout root, with `/` as its separator.
pub fn checkout_script_command(repo_root: &Path, platform: Platform, script: &str) -> Vec<OsString> {
    let (head, separator): (&[&str], char) = match platform {
        Platform::Windows => (&["cmd.exe", "/c"], '\\'),
        Platform::Darwin | Platform::Linux => (&["/bin/sh"], '/'),
    };
    let mut path = repo_root.as_os_str().to_owned();
    let root = repo_root.to_string_lossy();
    if !root.ends_with(['/', '\\']) {
        path.push(separator.to_string());
    }
    path.push(script.replace('/', &separator.to_string()));
    head.iter().map(OsString::from).chain(std::iter::once(path)).collect()
}

/// The `--test_output` mode forwarded to Bazel.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TestOutput {
    Summary,
    Errors,
    All,
    Streamed,
}

impl TestOutput {
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Summary => "summary",
            Self::Errors => "errors",
            Self::All => "all",
            Self::Streamed => "streamed",
        }
    }

    pub fn parse(value: &str) -> Result<Self, String> {
        match value {
            "summary" => Ok(Self::Summary),
            "errors" => Ok(Self::Errors),
            "all" => Ok(Self::All),
            "streamed" => Ok(Self::Streamed),
            _ => Err(format!(
                "invalid --test_output mode: {value} (expected summary, errors, all, or streamed)"
            )),
        }
    }

    /// Whether this mode asks Bazel to emit test output that `bt` should stream live to stderr.
    pub const fn is_streaming(self) -> bool {
        matches!(self, Self::All | Self::Streamed)
    }
}

/// Everything the argv builder needs, decided before bazel is spawned.
#[derive(Clone, Debug, Default)]
pub struct RunPlan {
    pub resolution: Resolution,
    /// The lane's own flags, or [`wildcard_guards`] for a multi-target run spelled out by hand.
    pub extra: Vec<String>,
    /// Whether the run turns sharding off, so each target runs in one shard. A run with a filter turns it off anyway.
    pub unsharded: bool,
    pub bep_path: String,
    /// False when `bep_path` came from the caller's passthrough, and so is not ours to delete.
    pub owns_bep_file: bool,
    pub no_cache: bool,
    /// Explicit `--test_output` mode from bt's own flags, or `None` to use the default (`summary`) unless passthrough
    /// supplies one.
    pub test_output: Option<TestOutput>,
    pub test_env: Vec<String>,
    pub passthrough: Vec<String>,
    /// The file that names the labels of the run, one a line, as `--target_pattern_file`. The labels of the resolution
    /// then stay off the command line, which on Windows takes at most 8191 characters through `cmd.exe`.
    pub target_pattern_file: Option<String>,
    /// The local test job limit to pass to Bazel for a multi-target run, or `None` when the run leaves the limit to
    /// Bazel. Ignored when `extra` or `passthrough` already sets `--local_test_jobs` or `--config=ci`.
    pub local_test_jobs: Option<usize>,
    /// The runs of each test of `--runs N`, for a flaky test: `--runs_per_test=N` without the test cache. `None` and
    /// `Some(1)` run each test once.
    pub runs: Option<u32>,
}

pub const BEP_FLAG: &str = "--build_event_json_file";
pub const CONFIG_FLAG: &str = "--config";
pub const LOCAL_TEST_JOBS_FLAG: &str = "--local_test_jobs";
pub const TEST_FILTER_FLAG: &str = "--test_filter";
pub const TEST_OUTPUT_FLAG: &str = "--test_output";

/// The variable through which the JUnit runner takes several classes: `JB_TEST_FILTER`, a `;`-separated list of
/// `class` and `class:method`. `BazelTestRun.addSelectorsFromJbEnv` of `community/platform/testFramework/bootstrap`
/// reads it before `--test_filter`.
pub const CLASS_LIST_ENV: &str = "JB_TEST_FILTER";

/// The `--test_env` value of several classes: each `a.B#method` of bt becomes `a.B:method` of the runner.
pub fn class_list_env(classes: &[String]) -> String {
    let list: Vec<String> = classes.iter().map(|class| class_token(class)).collect();
    format!("{CLASS_LIST_ENV}={}", list.join(";"))
}

/// The variable through which each target of a run of several targets takes its own classes. One `--test_env` is global
/// to a bazel command, so the value names the target of each list: a token that starts with `//` or `@@` is the
/// `TEST_TARGET` of the class tokens after it. `BazelTestRun.testFilterOfTarget` reads it, and a target that the value
/// does not name fails there.
pub const TARGET_CLASS_LIST_ENV: &str = "JB_TEST_FILTER_BY_TARGET";

/// The `--test_env` value of the classes of several targets.
pub fn target_class_list_env(targets: &[TargetClasses]) -> String {
    let tokens: Vec<String> = targets
        .iter()
        .flat_map(|target| std::iter::once(canonical_label(&target.label)).chain(target.classes.iter().map(|class| class_token(class))))
        .collect();
    format!("{TARGET_CLASS_LIST_ENV}={}", tokens.join(";"))
}

/// A class of bt as the runner reads it: `a.B#method` becomes `a.B:method`.
fn class_token(class: &str) -> String {
    class.replacen('#', ":", 1)
}

/// Whether the labels and the class lists of one run of several targets fit the command line of the platform. `cmd.exe`
/// takes 8191 characters, and Linux takes 128 KiB for one argument. The rest of each limit is for the flags of the
/// run.
pub fn fits_one_command(platform: Platform, resolution: &Resolution) -> bool {
    let limit = match platform {
        Platform::Windows => 7000,
        Platform::Darwin | Platform::Linux => 120_000,
    };
    let labels: usize = resolution.labels.iter().map(|label| label.len() + 1).sum();
    target_class_list_env(&resolution.classes_by_target).len() + labels <= limit
}

/// The default `--local_test_jobs` limit for a multi-target run on a host with `host_cpus` logical CPUs.
///
/// Bazel defaults to `HOST_CPUS*2`, which launches twice as many concurrent test JVMs as the host has cores and
/// stalls every shard on GC and scheduler contention. Keeping the cap at 80% of the host's cores leaves headroom for
/// Bazel itself and for each JVM's background threads.
pub const fn default_local_test_jobs(host_cpus: usize) -> usize {
    let jobs = host_cpus.saturating_mul(4) / 5;
    if jobs == 0 { 1 } else { jobs }
}

/// Whether `args` activates Bazel's `ci` config (`--config=ci` or `--config ci`), which sets its own
/// `--local_test_jobs` policy in `common.bazelrc`.
fn has_ci_config(args: &[String]) -> bool {
    for (index, argument) in args.iter().enumerate() {
        if argument == "--config=ci" {
            return true;
        }
        if argument == CONFIG_FLAG && args.get(index + 1).is_some_and(|value| value == "ci") {
            return true;
        }
    }
    false
}

/// The last non-empty value of `flag` in `passthrough`, matching both `--flag=value` and `--flag value`.
fn passthrough_flag_value<'a>(passthrough: &'a [String], flag: &str) -> Option<&'a str> {
    let mut found = None;
    for (index, argument) in passthrough.iter().enumerate() {
        if let Some(value) = argument.strip_prefix(flag).and_then(|rest| rest.strip_prefix('=')) {
            found = Some(value);
        } else if argument == flag
            && let Some(value) = passthrough.get(index + 1)
        {
            found = Some(value.as_str());
        }
    }
    found.filter(|value| !value.is_empty())
}

/// The BEP path the caller asked bazel for, or `None`.
///
/// The wrapper reads its results out of the BEP file it asks bazel for, but passthrough args land last and win, so
/// a caller-supplied `--build_event_json_file` used to redirect the events away and leave us parsing an empty file,
/// reported as INFRA on a run that had succeeded. Adopt their path instead: bazel writes one file, both read it.
pub fn bep_override(passthrough: &[String]) -> Option<String> {
    // `--build_event_json_file=` with no path is bazel's own "disable" spelling, and adopting "" would make us read
    // the working directory as a file.
    passthrough_flag_value(passthrough, BEP_FLAG).map(str::to_owned)
}

/// The `--test_filter` value in `passthrough`, or `None`.
pub fn test_filter_override(passthrough: &[String]) -> Option<&str> {
    passthrough_flag_value(passthrough, TEST_FILTER_FLAG)
}

/// The `--test_output` value in `passthrough`, or `None`.
pub fn test_output_override(passthrough: &[String]) -> Option<&str> {
    passthrough_flag_value(passthrough, TEST_OUTPUT_FLAG)
}

/// The whole bazel command line.
///
/// `--test_output` is overridden to `summary` by default because the repository default is `streamed`
/// (community/common.bazelrc), which silently disables local sharding; `summary` is chosen over `errors` because
/// failures are read from test.xml, so streaming whole logs into our pipe would only cost memory. When the caller
/// passes `--test_output` directly or in passthrough, bt respects that mode instead. The UI flags exist purely to
/// keep bazel's progress chatter out of an agent's context.
///
/// A run without a filter passes no `--test_sharding_strategy`, so Bazel takes `explicit`: each target runs in the
/// shards of its `shard_count`, and a target without it runs in one shard. A filter (including a passthrough
/// `--test_filter`) and an unsharded run pass `disabled`, which runs each target in one shard whatever its
/// `shard_count`.
pub fn build_bazel_args(plan: &RunPlan) -> Vec<String> {
    let resolution = &plan.resolution;
    let mut args: Vec<String> = vec!["test".to_owned()];
    if let Some(output) = plan.test_output {
        args.push(format!("{TEST_OUTPUT_FLAG}={}", output.as_str()));
    } else if test_output_override(&plan.passthrough).is_none() {
        args.push(format!("{TEST_OUTPUT_FLAG}=summary"));
    }
    args.extend(
        [
            "--test_summary=terse",
            "--noshow_progress",
            "--curses=no",
            "--color=no",
            "--show_result=0",
        ]
        .map(str::to_owned),
    );
    args.push(format!("{BEP_FLAG}={}", plan.bep_path));

    // A filter pins one class or one method, and the runner never splits a class across JVMs. `disabled` runs it in one
    // JVM, also for a target that declares its own `shard_count`.
    if resolution.filter.is_some()
        || !resolution.classes.is_empty()
        || !resolution.classes_by_target.is_empty()
        || plan.unsharded
        || test_filter_override(&plan.passthrough).is_some()
    {
        args.push("--test_sharding_strategy=disabled".to_owned());
    }
    // A package goes through `--test_filter` too, and it keeps the shards of the target. The runner applies the value
    // on top of the `JB_TEST_JUNIT5_FILTERS` of a target, and the `env` of a target wins over a `--test_env`.
    if let Some(filter) = resolution.filter.as_ref().or(resolution.include_package.as_ref()) {
        args.push(format!("--test_filter={filter}"));
    }
    // A repeated run reads no cached result: a cached shard holds one run, and it would hide the flake.
    if plan.no_cache || plan.runs.is_some_and(|runs| runs > 1) {
        args.push("--cache_test_results=no".to_owned());
    }
    if let Some(runs) = plan.runs.filter(|runs| *runs > 1) {
        args.push(format!("--runs_per_test={runs}"));
    }
    // One failing target must not hide the rest when the run covers many.
    if resolution.multi_target {
        args.push("-k".to_owned());
        if let Some(jobs) = plan.local_test_jobs
            && passthrough_flag_value(&plan.extra, LOCAL_TEST_JOBS_FLAG).is_none()
            && passthrough_flag_value(&plan.passthrough, LOCAL_TEST_JOBS_FLAG).is_none()
            && !has_ci_config(&plan.extra)
            && !has_ci_config(&plan.passthrough)
        {
            args.push(format!("{LOCAL_TEST_JOBS_FLAG}={jobs}"));
        }
    }
    args.extend(plan.extra.iter().cloned());
    // Several classes of one target run in one JVM through the list variable of the runner, which it reads before
    // `--test_filter`.
    if !resolution.classes.is_empty() {
        args.push(format!("--test_env={}", class_list_env(&resolution.classes)));
    }
    if !resolution.classes_by_target.is_empty() {
        args.push(format!("--test_env={}", target_class_list_env(&resolution.classes_by_target)));
    }
    args.extend(plan.test_env.iter().map(|name| format!("--test_env={name}")));
    match &plan.target_pattern_file {
        Some(file) => args.push(format!("--target_pattern_file={file}")),
        None => args.extend(resolution.labels.iter().cloned()),
    }
    // Caller args land last so they win over anything above.
    args.extend(plan.passthrough.iter().cloned());
    args
}

#[cfg(test)]
mod tests;
