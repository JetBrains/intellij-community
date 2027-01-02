//! One invocation end to end: resolve, spawn bazel, read the BEP and test.xml, answer the digest and the payload.

use std::ffi::OsString;
use std::path::{Path, PathBuf};

use bt_core::areas::{Area, Areas};
use bt_core::{Refusal, ResolutionInputs, exit, fail_usage};
use serde::{Deserialize, Serialize};

use crate::build::execute_build;
use crate::ci_plan::execute_ci_plan;
use crate::digest::{
    DEFAULT_MAX_FRAMES, DIGEST_MAX_BYTES, DIGEST_MAX_LINES, RenderOptions, RunTime, bound_digest, failure_detail, failure_message,
    failure_type, format_duration, render_digest, rerun_filter, tail_lines, trim_frames,
};
use crate::options::{Args, Invocation, lanes_text, parse_args};
use crate::remote::brd_host::BrdHost;
use crate::remote::{Host, HostLink, run_on_host};
use crate::shards::execute_shards;
use bt_core::affected_targets::{DEFAULT_BASE, Scope, Selection, TargetScope, read_change, select};
use bt_core::bep::{BepSummary, parse_bep};
use bt_core::changed_tests::{self, ChangedTests, RefusedClass, SkippedTarget, changed_tests};
use bt_core::evidence::{keep_bazel_output, keep_digest, keep_failed_evidence};
use bt_core::lanes::{
    BEP_FLAG, LaneSpec, RunPlan, TestOutput, bazel_command, bep_override, build_bazel_args, default_local_test_jobs, fits_one_command,
    own_package_tags, test_filter_override, test_output_override, wildcard_guards, without_tag_exclusions,
};
use bt_core::modules::{bt_wrapper, resolve_module};
use bt_core::os_runtime::command_line;
use bt_core::result::{Failure, FlakyRun, RunResult, RunStatus, ShardTimeout, TargetResult, collect_results, fold_runs};
use bt_core::runtime::{Platform, Runtime, SpawnResult, repo_file};
use bt_core::selector::{
    Resolution, Selector, SelectorKind, apparent_label, as_filter_or_package, canonical_filter, filter_class, no_tests_hint,
    resolve_selector,
};
use bt_core::shard_advice::{ShardAdvice, shard_advice};

/// The labels of the last `--affected` run, or of a run whose labels do not fit the command line, one a line, relative to
/// the checkout root. The test command reads them through `--target_pattern_file`.
const AFFECTED_TARGETS_FILE: &str = "out/bt/affected-targets.txt";

/// The flag of a run whose labels bt selects. Such a label can be incompatible with the host, such as a clippy test of a
/// community crate from the ultimate root. A pattern skips it, and a named label fails without the flag.
const SKIP_INCOMPATIBLE_TARGETS: &str = "--skip_incompatible_explicit_targets";

/// How many changed paths the text of an `--affected` run names one by one.
const AFFECTED_PATH_LINES: usize = 40;

/// What one invocation answers.
///
/// `text` and `json` are both filled for a `--json` run, and the caller writes the payload to stdout and the digest
/// to stderr. That split is the contract: a caller reading stdout gets exactly one JSON object whether or not the
/// run failed, and never has to know whether a digest was printed.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct Outcome {
    pub(crate) exit_code: u8,
    pub(crate) text: String,
    /// `None` unless `--json` was passed, because "no payload was asked for" and "an empty payload" are different
    /// answers and only the first may leave stdout untouched.
    pub(crate) json: Option<JsonPayload>,
}

/// One failure in the published payload.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct JsonFailure {
    /// The label of the target that ran the case, as the BEP and `targets` name it.
    pub(crate) label: String,
    pub(crate) class_name: String,
    pub(crate) name: String,
    #[serde(rename = "type", default, skip_serializing_if = "Option::is_none")]
    pub(crate) failure_type: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) message: Option<String>,
    /// Always present, empty when the failure carried no stack: a caller iterating it must not have to distinguish
    /// absent from empty.
    pub(crate) frames: Vec<String>,
    pub(crate) frames_omitted: usize,
}

/// The `--json` object, and the STABLE half of this tool's contract. The text digest may be reformatted freely;
/// this may not. Field order here is the key order on the wire, and every list is `[]` rather than absent.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct JsonPayload {
    pub(crate) status: RunStatus,
    pub(crate) exit_code: u8,
    pub(crate) duration_ms: u64,
    /// The per-target breakdown is in `targets`; these two are the run-level counters worth trending.
    pub(crate) cached_targets: usize,
    pub(crate) ran_targets: usize,
    pub(crate) targets: Vec<TargetResult>,
    pub(crate) failures: Vec<JsonFailure>,
    pub(crate) flaky: Vec<FlakyRun>,
    /// The shards that Bazel stopped at their timeout. Their interrupted tests are not in `failures`.
    #[serde(default)]
    pub(crate) shard_timeouts: Vec<ShardTimeout>,
    /// The build errors of the run, or the reason of an infrastructure outcome without a result. A build error is a
    /// compile error, or the description of a loading or analysis failure in the BEP.
    #[serde(default)]
    pub(crate) errors: Vec<String>,
    /// Full-lane classes over their configured time budget and outside its baseline.
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub(crate) class_time_budget_violations: Vec<String>,
    /// The test targets whose class times of the run want more shards than the run gave them, see
    /// [`bt_core::shard_advice`]. A run with a test filter or with one shard for each target gives none.
    #[serde(default)]
    pub(crate) shard_advice: Vec<ShardAdvice>,
    pub(crate) degraded: bool,
    /// The selection of an `--affected` run. Absent for every other run.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) affected: Option<AffectedPayload>,
    /// The selection of a `--changed` run. Absent for every other run.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) changed: Option<ChangedPayload>,
}

/// The selection of a `--changed` run in the `--json` payload.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ChangedPayload {
    /// The revision that the run compared with: `--base`, or `master`.
    pub(crate) base: String,
    pub(crate) merge_base: String,
    /// The snapshot of the last green run, when the run takes only what changed since. `changedPaths` then counts from it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub(crate) green: Option<String>,
    pub(crate) changed_paths: usize,
    /// The FQN of each test class that the run takes.
    pub(crate) classes: Vec<String>,
    /// The label of each Rust test target that the run takes.
    #[serde(default)]
    pub(crate) targets: Vec<String>,
    /// The targets that the run leaves out, because they are slow or manual.
    #[serde(default)]
    pub(crate) skipped: Vec<SkippedTarget>,
    /// The classes that bt cannot run, each with the reason.
    #[serde(default)]
    pub(crate) refused: Vec<RefusedClass>,
    /// Why the list of accio is not complete, when it is not.
    pub(crate) partial: Option<String>,
}

impl ChangedPayload {
    fn of(changed: &ChangedTests) -> Self {
        Self {
            base: changed.change.base.clone(),
            merge_base: changed.change.merge_base.clone(),
            green: changed.green.clone(),
            changed_paths: changed.change.paths.len(),
            classes: changed.classes.clone(),
            targets: changed.targets.clone(),
            skipped: changed.skipped.clone(),
            refused: changed.refused.clone(),
            partial: changed.partial.clone(),
        }
    }
}

/// The selection of an `--affected` run in the `--json` payload.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct AffectedPayload {
    /// The revision that the run compared with: `--base`, or `master`.
    pub(crate) base: String,
    pub(crate) merge_base: String,
    pub(crate) changed_paths: usize,
    /// Why the whole lane ran, or `None` for a selection.
    pub(crate) whole_lane: Option<String>,
    /// The selected labels. Empty for the whole lane.
    pub(crate) selected: Vec<String>,
}

impl AffectedPayload {
    fn of(selection: &Selection) -> Self {
        Self {
            base: selection.change.base.clone(),
            merge_base: selection.change.merge_base.clone(),
            changed_paths: selection.change.paths.len(),
            whole_lane: match &selection.scope {
                Scope::WholeScope { reason, .. } => Some(reason.clone()),
                Scope::Targets(_) => None,
            },
            selected: selection.labels().map_or_default(<[String]>::to_vec),
        }
    }
}

/// The published payload of a run.
pub(crate) fn to_json(result: &RunResult) -> JsonPayload {
    let cached = result.targets.iter().filter(|target| target.cached).count();
    JsonPayload {
        status: result.status,
        exit_code: result.exit_code,
        duration_ms: result.duration_ms,
        cached_targets: cached,
        ran_targets: result.targets.len() - cached,
        targets: result.targets.clone(),
        failures: result
            .failures
            .iter()
            .map(|Failure { label, case }| {
                let stack = trim_frames(failure_detail(case), DEFAULT_MAX_FRAMES);
                JsonFailure {
                    label: label.clone(),
                    class_name: case.class_name.clone(),
                    name: case.name.clone(),
                    failure_type: failure_type(case).map(str::to_owned),
                    message: failure_message(case).map(str::to_owned),
                    frames: stack.frames,
                    frames_omitted: stack.omitted,
                }
            })
            .collect(),
        flaky: result.flaky.clone(),
        shard_timeouts: result.timeouts.clone(),
        errors: result.build_errors.clone(),
        class_time_budget_violations: Vec::new(),
        shard_advice: Vec::new(),
        degraded: result.degraded,
        affected: None,
        changed: None,
    }
}

/// The `--json` payload of a run that ended before a result, such as after a second Ctrl+C: an infrastructure outcome
/// that says nothing about the tests, with the reason in `errors`. A caller that reads stdout still gets one payload.
pub(crate) fn infra_payload(message: &str) -> JsonPayload {
    JsonPayload {
        status: RunStatus::Infra,
        exit_code: exit::INFRA,
        duration_ms: 0,
        cached_targets: 0,
        ran_targets: 0,
        targets: Vec::new(),
        failures: Vec::new(),
        flaky: Vec::new(),
        shard_timeouts: Vec::new(),
        errors: vec![message.to_owned()],
        class_time_budget_violations: Vec::new(),
        shard_advice: Vec::new(),
        degraded: false,
        affected: None,
        changed: None,
    }
}

/// How much of bazel's captured output bt shows when it reads no structural result: an INFRA outcome, and a BUILD FAILED
/// run without a build error. Enough to carry a stack trace or a startup refusal, and
/// far short of the progress log the digest exists to suppress.
pub(crate) const DIGEST_TAIL_LINES: usize = 40;

/// Runs one command line (without the program name) end to end.
///
/// It never exits the process and never writes stdout itself: the digest and the payload come back for the caller
/// to write, which is what lets the whole suite, a full run included, be exercised in process.
///
/// The areas are read first, because the help lists their lanes. A `bt.json` that is there and broken is refused
/// before anything else, since every answer below would depend on it.
pub(crate) fn execute<I, T>(argv: I, runtime: &dyn Runtime) -> Result<Outcome, Refusal>
where
    I: IntoIterator<Item = T>,
    T: Into<OsString> + Clone,
{
    execute_with(argv, runtime, &BrdHost::new(runtime))
}

/// [`execute`] with the link to the agent of a `--host` machine, which the tests script.
pub(crate) fn execute_with<I, T>(argv: I, runtime: &dyn Runtime, link: &dyn HostLink) -> Result<Outcome, Refusal>
where
    I: IntoIterator<Item = T>,
    T: Into<OsString> + Clone,
{
    let argv: Vec<OsString> = argv.into_iter().map(Into::into).collect();
    let areas = Areas::load(runtime)?;
    match parse_args(argv.iter().cloned(), &areas)? {
        Invocation::Help { text, exit } => Ok(Outcome {
            exit_code: exit,
            text,
            json: None,
        }),
        Invocation::Build(args) => match &args.shared.host {
            Some(alias) => {
                let host = Host { alias };
                run_on_host(&host, args.shared.json, &argv, runtime, link)
            }
            None => execute_build(&args, runtime),
        },
        Invocation::Shards(args) => execute_shards(&args, runtime, &areas),
        Invocation::Lanes => Ok(Outcome {
            exit_code: exit::GREEN,
            text: lanes_text(&areas).trim_end().to_owned(),
            json: None,
        }),
        Invocation::CiPlan(args) => execute_ci_plan(&args, runtime),
        Invocation::Run(args) => match &args.shared.host {
            Some(alias) => {
                let host = Host { alias };
                if args.selectors.is_empty() && args.module.is_none() && args.lane.is_none() && !args.changed {
                    return Err(fail_usage("Pass a selector, --module or --lane; see --help"));
                }
                let argv = with_affected_base(&args, argv, runtime)?;
                run_on_host(&host, args.shared.json, &argv, runtime, link)
            }
            None => execute_args(&args, runtime, &areas),
        },
    }
}

/// The command line of an `--affected` or a `--changed` run for a host, with `--base <merge base>` of this checkout in
/// place of the `--base` of the caller. A revision such as `master` or `HEAD` names another commit in a host slot, while the merge
/// base is an ancestor of HEAD, so the host has it. The flag goes before `--`, whose arguments are bazel's.
fn with_affected_base(args: &Args, argv: Vec<OsString>, runtime: &dyn Runtime) -> Result<Vec<OsString>, Refusal> {
    let flag = match (args.affected, args.changed) {
        (true, _) => "--affected",
        (false, true) => changed_tests::FLAG,
        (false, false) => return Ok(argv),
    };
    let base = args.base.as_deref().unwrap_or(DEFAULT_BASE);
    let merge_base = runtime
        .merge_base(base)
        .map_err(|error| fail_usage(format!("{flag} finds no merge base of HEAD and {base}: {error}. Pass --base <rev>")))?;
    let at = argv.iter().position(|arg| arg == "--").unwrap_or(argv.len());
    let mut forwarded = Vec::with_capacity(argv.len() + 2);
    let mut flags = argv[..at].iter();
    while let Some(arg) = flags.next() {
        if arg == "--base" {
            flags.next();
        } else if !arg.to_string_lossy().starts_with("--base=") {
            forwarded.push(arg.clone());
        }
    }
    forwarded.extend([OsString::from("--base"), OsString::from(merge_base)]);
    forwarded.extend(argv[at..].iter().cloned());
    Ok(forwarded)
}

/// Runs one parsed invocation.
pub(crate) fn execute_args(args: &Args, runtime: &dyn Runtime, areas: &Areas) -> Result<Outcome, Refusal> {
    if args.base.is_some() && !args.affected && !args.changed {
        return Err(fail_usage("--base needs --affected or --changed"));
    }
    let inputs = ResolutionInputs::new(runtime, areas);
    // The labels and the classes of `--changed` are the selectors of the run, as `bt <label> <fqn>...` would take them.
    let changed = args
        .changed
        .then(|| changed_tests(runtime, args.base.as_deref(), &inputs))
        .transpose()?;
    if let Some(changed) = &changed
        && changed.is_empty()
    {
        return Ok(nothing_changed(args, changed));
    }
    let selectors: Vec<Selector> = match (&args.module, &changed) {
        (Some(module), _) => vec![Selector::new(SelectorKind::Module, module)],
        (None, Some(changed)) => {
            let labels = changed.targets.iter().map(|label| Selector::new(SelectorKind::Label, label));
            let classes = changed.classes.iter().map(|fqn| Selector::new(SelectorKind::Fqn, fqn));
            labels.chain(classes).collect()
        }
        (None, None) => args.selectors.iter().map(|raw| Selector::classify(raw)).collect::<Result<_, _>>()?,
    };
    let lane_name = args.lane.as_deref();
    match (selectors.is_empty(), lane_name) {
        (false, Some(_)) => return Err(fail_usage("A selector and --lane are mutually exclusive")),
        (true, None) => return Err(fail_usage("Pass a selector, --module or --lane; see --help")),
        _ => {}
    }
    if args.affected {
        if test_filter_override(&args.passthrough).is_some() {
            return Err(fail_usage("--affected cannot be combined with --test_filter"));
        }
        let class_names: Vec<&str> = selectors
            .iter()
            .filter(|selector| matches!(selector.kind, SelectorKind::SimpleName | SelectorKind::Fqn))
            .map(|selector| selector.name.as_str())
            .collect();
        if !class_names.is_empty() {
            return Err(fail_usage(format!(
                "--affected accepts --lane, labels, target patterns or directories, not class selector(s): {}",
                class_names.join(", ")
            )));
        }
    }
    let named_lane = match lane_name {
        Some(name) => Some(
            areas
                .lane(name)?
                .ok_or_else(|| fail_usage(format!("Unknown lane: {name}. Known lanes: {}", areas.lane_names().join(", "))))?,
        ),
        None => None,
    };
    // The runner reads the value at the start of the test JVM, after the build. So bt reads its form first.
    let filter_form = args.filter.as_deref().map(|raw| canonical_filter(raw, &inputs)).transpose()?;
    let explicit_filter = filter_form.as_ref().map(|form| form.value.as_str());

    let mut lane: Option<(&Area, &LaneSpec)> = None;
    let mut extra: Vec<String> = Vec::new();
    // The class runs after the first bazel run, see [`class_runs`]. The digest is one for all of them.
    let mut further_runs: Vec<Resolution> = Vec::new();
    let mut resolution = match selectors.as_slice() {
        [] => {
            // Checked above: a run without a selector names a lane an area declares.
            let Some((area, spec)) = named_lane else {
                return Err(fail_usage("Pass a selector or --lane; see --help"));
            };
            lane = Some((area, spec));
            // A lane's flags are its definition, including `all`, which deliberately adds none.
            extra = spec.extra.clone();
            let multi_target = spec.is_multi_target();
            if explicit_filter.is_some() && multi_target {
                return Err(fail_usage(format!(
                    "--filter cannot be combined with the wildcard pattern of lane {}",
                    spec.name
                )));
            }
            let (filter, include_package) = as_filter_or_package(explicit_filter);
            Resolution {
                labels: spec.targets.clone(),
                filter,
                include_package,
                multi_target,
                ..Resolution::default()
            }
        }
        [selector] => {
            if explicit_filter.is_some() && !matches!(selector.kind, SelectorKind::Label | SelectorKind::Module) {
                return Err(fail_usage(
                    "--filter is only valid with an explicit label (//pkg:target or @repo//pkg:target) or --module; a name selector already implies a filter",
                ));
            }
            let mut resolution = if selector.kind == SelectorKind::Module {
                // The class of the filter can pick another target of the module: one that includes a tag of the class.
                resolve_module(runtime, &inputs, &selector.name, explicit_filter.and_then(filter_class))?
            } else {
                resolve_selector(runtime, selector, &inputs)?
            };
            if explicit_filter.is_some() {
                if resolution.multi_target {
                    return Err(fail_usage("--filter cannot be combined with a wildcard target pattern"));
                }
                // Only the field the value can be expressed in is replaced; the other keeps whatever resolution
                // put there.
                match as_filter_or_package(explicit_filter) {
                    (Some(filter), _) => resolution.filter = Some(filter),
                    (None, Some(package)) => resolution.include_package = Some(package),
                    (None, None) => {}
                }
            }
            if resolution.multi_target {
                extra = wildcard_guards(areas, &resolution.labels);
            }
            resolution
        }
        many => {
            if explicit_filter.is_some() || test_filter_override(&args.passthrough).is_some() {
                return Err(fail_usage("--filter (or --test_filter) cannot be combined with multiple selectors"));
            }
            let class_names: Vec<&str> = many
                .iter()
                .filter(|selector| is_class_selector(selector))
                .map(|selector| selector.name.as_str())
                .collect();
            inputs.prefetch_symbols(&class_names);
            let mut labels = Vec::new();
            let mut has_wildcard = false;
            // The classes by the target that runs them, in the order of the selectors.
            let mut class_groups: Vec<(String, Vec<Resolution>)> = Vec::new();
            for selector in many {
                let resolved = resolve_selector(runtime, selector, &inputs)?;
                if is_class_selector(selector) {
                    let label = resolved.labels.first().cloned().unwrap_or_default();
                    match class_groups.iter_mut().find(|(known, _)| *known == label) {
                        Some((_, group)) => group.push(resolved),
                        None => class_groups.push((label, vec![resolved])),
                    }
                    continue;
                }
                has_wildcard |= matches!(selector.kind, SelectorKind::Pattern | SelectorKind::Dir);
                for label in resolved.labels {
                    if !labels.contains(&label) {
                        labels.push(label);
                    }
                }
            }
            let targets = class_groups
                .into_iter()
                .map(|(_, group)| Resolution::classes_of_one_target(group))
                .collect();
            let mut groups = class_runs(targets, runtime.platform()).into_iter();
            if labels.is_empty() {
                let first = groups
                    .next()
                    .ok_or_else(|| fail_usage("Pass a selector, --module or --lane; see --help"))?;
                further_runs.extend(groups);
                first
            } else {
                if has_wildcard {
                    extra = wildcard_guards(areas, &labels);
                }
                further_runs.extend(groups);
                Resolution {
                    labels,
                    multi_target: true,
                    ..Resolution::default()
                }
            }
        }
    };
    resolution.notes.extend(filter_form.as_ref().and_then(|form| form.note.clone()));
    if let Some(changed) = &changed {
        resolution.notes.push(changed.summary());
        resolution.notes.extend(changed.notes());
        if !changed.targets.is_empty() {
            extra.push(SKIP_INCOMPATIBLE_TARGETS.to_owned());
        }
    }

    let affected = if args.affected {
        let change = read_change(runtime, args.base.as_deref(), "--affected")?;
        let heartbeat = |elapsed: u64| {
            runtime.write_error(&format!(
                "  … the query of --affected still runs, {} elapsed",
                format_duration(elapsed)
            ));
        };
        let own_package_tags = own_package_tags(areas);
        let admitted = without_tag_exclusions(&extra, &own_package_tags);
        let query_flags: Vec<String> = admitted.iter().chain(args.passthrough.iter()).cloned().collect();
        let target_scope = TargetScope {
            universe: &resolution.labels,
            flags: &query_flags,
            area: lane.map(|(area, _)| area),
            own_package_tags: &own_package_tags,
        };
        let selection = select(runtime, &target_scope, change, runtime.heartbeats().then_some(&heartbeat))?;
        if let Some(labels) = selection.labels() {
            resolution.labels = labels.to_vec();
            extra = admitted;
            extra.push(SKIP_INCOMPATIBLE_TARGETS.to_owned());
        }
        Some(selection)
    } else {
        None
    };

    let overridden_bep = bep_override(&args.passthrough);
    let lane_spec = lane.map(|(_, spec)| spec);
    let unsharded = args.unsharded || args.shards.is_some() || lane_spec.is_some_and(|spec| spec.unsharded);
    let effective_output = effective_test_output(args.test_output, &args.passthrough);
    let stream_output = args.shared.verbose || effective_output.is_some_and(TestOutput::is_streaming);
    // A repeated run times each class N times, so no time of it compares with a budget or a shard count.
    let repeated = args.runs.is_some_and(|runs| runs > 1);
    let class_time_budget_config = if resolution.multi_target && !repeated {
        lane_spec.and_then(|spec| spec.class_time_budget.as_ref())
    } else {
        None
    };
    let owns_bep_file = overridden_bep.is_none();
    let bep_path = overridden_bep.unwrap_or_else(|| runtime.temp_file("bt-test-bep").to_string_lossy().into_owned());
    // The file is ours from the moment it is named, because the OS runtime creates it to reserve the name: it goes
    // away on every way out, a dry run and a panic included. A leaked BEP file is tens of MB for a lane run.
    let _bep_file = owns_bep_file.then(|| TempFile {
        runtime,
        path: PathBuf::from(&bep_path),
    });
    let method_filtered = resolution.filter.as_deref().is_some_and(|filter| filter.contains('#'))
        || resolution
            .classes
            .iter()
            .chain(resolution.classes_by_target.iter().flat_map(|target| &target.classes))
            .any(|class| class.contains('#'));
    let no_tests_hint = no_tests_hint(explicit_filter);
    let selects_targets = affected
        .as_ref()
        .and_then(Selection::labels)
        .is_some_and(|labels| !labels.is_empty());
    let target_pattern_file = (selects_targets || !fits_one_command(runtime.platform(), &resolution))
        .then(|| repo_file(runtime, AFFECTED_TARGETS_FILE).to_string_lossy().into_owned());
    let local_test_jobs = if runtime.is_ci() {
        None
    } else {
        runtime.host_cpus().map(default_local_test_jobs)
    };
    let plan = RunPlan {
        resolution,
        extra,
        unsharded,
        bep_path,
        owns_bep_file,
        no_cache: args.no_cache,
        test_output: args.test_output,
        test_env: args.test_env.clone(),
        passthrough: args.passthrough.clone(),
        target_pattern_file,
        local_test_jobs,
        runs: args.runs,
    };
    let all_classes = runs_all_classes(&plan);
    let class_time_budget = class_time_budget_config.filter(|_| all_classes);
    let bazel_args = build_bazel_args(&plan);
    let command = bazel_command(runtime.repo_root(), runtime.platform(), &bazel_args);
    if let Some(file) = &plan.target_pattern_file {
        let mut text = plan.resolution.labels.join("\n");
        text.push('\n');
        runtime
            .write_text_file(Path::new(file), &text)
            .map_err(|error| bt_core::fail_infra(format!("cannot write the labels of the run to {file}: {error}")))?;
    }

    // The plan of one further class run: the flags of the run, no guards of a pattern, one shard for each target.
    let class_run_plan = |resolution: Resolution, bep_path: String| RunPlan {
        resolution,
        extra: Vec::new(),
        unsharded: true,
        bep_path,
        owns_bep_file: true,
        no_cache: args.no_cache,
        test_output: args.test_output,
        test_env: args.test_env.clone(),
        passthrough: args.passthrough.clone(),
        target_pattern_file: None,
        local_test_jobs,
        runs: args.runs,
    };

    let is_lane = lane.is_some();
    if args.shared.dry_run {
        let mut text = affected
            .as_ref()
            .map_or_else(String::new, |selection| affected_text(selection, is_lane));
        let nothing = affected.as_ref().and_then(Selection::labels).is_some_and(<[String]>::is_empty);
        if !nothing {
            text.push_str(&dry_run_text(&plan.resolution, &command));
        }
        for resolution in further_runs {
            let plan = class_run_plan(resolution, plan.bep_path.clone());
            let command = bazel_command(runtime.repo_root(), runtime.platform(), &build_bazel_args(&plan));
            text.push('\n');
            text.push_str(&dry_run_text(&plan.resolution, &command));
        }
        return Ok(Outcome {
            exit_code: exit::GREEN,
            text: text.trim_end().to_owned(),
            json: None,
        });
    }

    for note in plan
        .resolution
        .notes
        .iter()
        .chain(further_runs.iter().flat_map(|run| run.notes.iter()))
    {
        runtime.write_error(&format!("note: {note}"));
    }
    if let Some(selection) = &affected {
        runtime.write_error(&format!("note: {}", affected_summary(selection, is_lane)));
        if selection.labels().is_some_and(<[String]>::is_empty) {
            return Ok(nothing_affected(args, selection, is_lane));
        }
    }

    let class_time_budget_baseline = class_time_budget.map(|budget| budget.load_baseline(runtime)).transpose()?;

    let BazelRun { spawned, bep, result } = run_bazel(runtime, &command, &bazel_args, &plan.bep_path, stream_output);

    // Before anything else reads the run: the next run of a failed target overwrites its logs.
    let mut kept_run = keep_failed_evidence(runtime, &bep);

    // Only the times of this run count. A failed or a cached target has no timing.
    let class_time_budget_violations: Vec<String> =
        if let (Some(budget), Some(baseline)) = (class_time_budget, class_time_budget_baseline.as_ref()) {
            budget
                .violations(&result.timings, baseline)
                .iter()
                .map(bt_core::class_time_budget::ClassTimeBudgetViolation::summary)
                .collect()
        } else {
            Vec::new()
        };
    // The advice is for the maintainer of a lane, who asks for it or reads it in CI. An agent in its edit loop acts on
    // the verdict alone, and the advice only grew its answer.
    let advice = args.advice || runtime.is_ci();
    // A filtered run times only some classes of a target, so its times want too few shards. An unsharded run, also one
    // with a strategy of the caller or `--test_output=streamed`, does not give each target the shards of its
    // `shard_count`.
    let shard_advice = if advice
        && all_classes
        && !repeated
        && !plan.unsharded
        && effective_output != Some(TestOutput::Streamed)
        && !names_a_sharding_strategy(&plan.passthrough)
    {
        shard_advice(&result)
    } else {
        Vec::new()
    };

    // Each run keeps its own BEP file and its evidence, and one result holds them all.
    let mut bazel_output = spawned.output;
    let mut analysis_ms = bep.analysis_ms;
    let mut results = vec![result];
    // Each further BEP file goes away with the invocation, as the first one does.
    let mut bep_files: Vec<TempFile<'_>> = Vec::new();
    for (index, resolution) in further_runs.into_iter().enumerate() {
        let bep_path = runtime
            .temp_file(&format!("bt-test-bep-{}", index + 2))
            .to_string_lossy()
            .into_owned();
        bep_files.push(TempFile {
            runtime,
            path: PathBuf::from(&bep_path),
        });
        let plan = class_run_plan(resolution, bep_path);
        let bazel_args = build_bazel_args(&plan);
        let command = bazel_command(runtime.repo_root(), runtime.platform(), &bazel_args);
        let run = run_bazel(runtime, &command, &bazel_args, &plan.bep_path, stream_output);
        let kept = keep_failed_evidence(runtime, &run.bep);
        if kept_run.is_none() {
            kept_run = kept;
        }
        bazel_output.push_str(&run.spawned.output);
        analysis_ms += run.bep.analysis_ms;
        results.push(run.result);
    }
    let mut result = if results.len() == 1 {
        results.remove(0)
    } else {
        RunResult::merge(results)
    };
    drop(bep_files);
    let repeats = args
        .runs
        .filter(|runs| *runs > 1)
        .map_or_else(Vec::new, |runs| fold_runs(&mut result, runs));
    if args.enforce_time_budget && !class_time_budget_violations.is_empty() && result.status == RunStatus::Pass {
        result.status = RunStatus::Fail;
        result.exit_code = exit::TEST_FAILED;
    }

    // The words of bazel are the only evidence when bt reads nothing structural from the run: an INFRA run, and a
    // failed build without a build error. Streaming mode already wrote every line live to stderr.
    if !stream_output && (result.status == RunStatus::Infra || (result.status == RunStatus::BuildFailed && result.build_errors.is_empty()))
    {
        runtime.write_error(&tail_lines(&bazel_output, DIGEST_TAIL_LINES));
    }
    // The flags of the caller after `--` can narrow the tests of the run, so such a run proves less.
    if let Some(commit) = changed.as_ref().and_then(ChangedTests::green_candidate)
        && result.status == RunStatus::Pass
        && args.passthrough.is_empty()
        && let Err(error) = runtime.set_green_snapshot(commit)
    {
        runtime.write_error(&format!("note: the next --changed run takes the whole change again: {error}"));
    }
    let time = RunTime {
        self_build_ms: runtime.self_build_ms(),
        bazel_ms: result.duration_ms,
        analysis_ms,
    };

    let rerun_hint = rerun_hint(bt_wrapper(runtime), &result.failures);
    let bazel_log = (result.status == RunStatus::BuildFailed)
        .then(|| keep_bazel_output(runtime, kept_run.as_deref(), &bazel_output))
        .flatten();
    let json = args.shared.json.then(|| {
        let mut payload = to_json(&result);
        payload.class_time_budget_violations = class_time_budget_violations.clone();
        payload.shard_advice = shard_advice.clone();
        payload.affected = affected.as_ref().map(AffectedPayload::of);
        payload.changed = changed.as_ref().map(ChangedPayload::of);
        payload
    });
    let text = render_digest(
        &result,
        &RenderOptions {
            max_failures: usize::try_from(args.max_failures).unwrap_or(usize::MAX),
            rerun_hint,
            method_filtered,
            no_tests_hint,
            kept_run: kept_run.clone(),
            class_time_budget_violations: if advice || args.enforce_time_budget {
                class_time_budget_violations
            } else {
                Vec::new()
            },
            class_time_budget_enforced: args.enforce_time_budget,
            shard_advice,
            time: Some(time),
            bazel_log,
            runs: args.runs.filter(|runs| *runs > 1),
            repeats,
        },
    );
    // A streamed run and a payload keep the whole digest on the stderr: the first is read live, the second by a
    // program. Each other digest stays within the bound, and the whole text goes to the run directory.
    let text = if stream_output || args.shared.json {
        text
    } else {
        bound_text(runtime, text, kept_run.as_deref())
    };
    Ok(Outcome {
        exit_code: result.exit_code,
        json,
        text,
    })
}

/// The digest within its bound, see [`bound_digest`]. A digest over the bound goes to `digest.txt` of the run directory
/// first, so the `more` line names a file that is there. When the file cannot be written, the digest stays whole: a cut
/// without the whole text would lose the failures.
fn bound_text(runtime: &dyn Runtime, text: String, kept_run: Option<&str>) -> String {
    if text.lines().count() <= DIGEST_MAX_LINES && text.len() <= DIGEST_MAX_BYTES {
        return text;
    }
    match keep_digest(runtime, kept_run, &text) {
        Some(whole) => bound_digest(&text, &whole),
        None => text,
    }
}

/// Whether a selector names a class, which accio resolves to its target and its filter.
const fn is_class_selector(selector: &Selector) -> bool {
    matches!(selector.kind, SelectorKind::SimpleName | SelectorKind::Fqn)
}

/// The rule whose targets share one bazel run. Its runners take the classes of each target by
/// [`bt_core::lanes::TARGET_CLASS_LIST_ENV`]. The other rule of a class, `starter_test`, starts a whole IDE, so its
/// targets run one after another.
const SHARED_RUN_RULE: &str = "jps_test";

/// The bazel runs of the classes of `targets`, one resolution a target. The targets of [`SHARED_RUN_RULE`] share the
/// first run, so bazel builds and tests them in parallel. Each other target has a run of its own. A shared command line
/// that the platform does not take leaves each target its own run.
fn class_runs(targets: Vec<Resolution>, platform: Platform) -> Vec<Resolution> {
    let (shared, mut alone): (Vec<_>, Vec<_>) = targets
        .into_iter()
        .partition(|target| target.rule.as_ref().is_some_and(|rule| rule.kind == SHARED_RUN_RULE));
    if shared.len() > 1 {
        let one_run = Resolution::classes_of_several_targets(shared.clone());
        if fits_one_command(platform, &one_run) {
            alone.insert(0, one_run);
            return alone;
        }
    }
    alone.splice(0..0, shared);
    alone
}

/// One bazel spawn, and what it produced.
pub(crate) struct BazelRun {
    pub(crate) spawned: SpawnResult,
    pub(crate) bep: BepSummary,
    pub(crate) result: RunResult,
}

/// Runs bazel (streaming live when requested, otherwise quiet with a heartbeat for a terminal), and reads its BEP and
/// its results.
pub(crate) fn run_bazel(
    runtime: &dyn Runtime,
    command: &[OsString],
    bazel_args: &[String],
    bep_path: &str,
    stream_output: bool,
) -> BazelRun {
    let started = runtime.now_ms();
    let (spawned, bep) = spawn_bazel(runtime, command, bazel_args, bep_path, stream_output);
    let result = collect_results(
        runtime,
        &bep,
        runtime.now_ms().saturating_sub(started),
        spawned.exit_code,
        &spawned.output,
    );
    BazelRun { spawned, bep, result }
}

/// Runs bazel and reads its BEP. A streaming run echoes the command line on the stderr first, and writes each line
/// of bazel. A quiet run writes nothing but the heartbeat of [`Runtime::heartbeats`]: the digest names the target, and
/// `--dry-run` shows the command line, so the echo would only grow a captured stderr.
///
/// The BEP path is stripped from the echo: it is a temporary file nobody can act on, and it would make every echoed
/// command line differ from the last.
fn spawn_bazel(
    runtime: &dyn Runtime,
    command: &[OsString],
    bazel_args: &[String],
    bep_path: &str,
    stream_output: bool,
) -> (SpawnResult, BepSummary) {
    let spawned = if stream_output {
        let echoed: Vec<&str> = bazel_args
            .iter()
            .map(String::as_str)
            .filter(|argument| !argument.strip_prefix(BEP_FLAG).is_some_and(|rest| rest.starts_with('=')))
            .collect();
        runtime.write_error(&format!("> bazel {}", echoed.join(" ")));
        let on_line = |line: &str| runtime.write_error(line);
        runtime.spawn_streaming(command, None, Some(&on_line))
    } else {
        let heartbeat = |elapsed: u64| {
            runtime.write_error(&format!("  … still running, {} elapsed", format_duration(elapsed)));
        };
        runtime.spawn_streaming(command, runtime.heartbeats().then_some(&heartbeat), None)
    };
    let bep = parse_bep(runtime.read_lines(Path::new(bep_path)), runtime.platform());
    (spawned, bep)
}

/// The effective `--test_output` mode requested by the caller: passthrough lands last and wins over direct flags.
fn effective_test_output(direct: Option<TestOutput>, passthrough: &[String]) -> Option<TestOutput> {
    match test_output_override(passthrough) {
        Some(raw) => TestOutput::parse(raw).ok(),
        None => direct,
    }
}

/// Whether the bazel arguments of the caller name a sharding strategy, which wins over the one of bt.
fn names_a_sharding_strategy(passthrough: &[String]) -> bool {
    passthrough.iter().any(|argument| argument.starts_with("--test_sharding_strategy"))
}

/// Whether the run gives each target all its classes: no test filter of bt or of the passthrough.
fn runs_all_classes(plan: &RunPlan) -> bool {
    let resolution = &plan.resolution;
    resolution.filter.is_none()
        && resolution.classes.is_empty()
        && resolution.classes_by_target.is_empty()
        && resolution.include_package.is_none()
        && test_filter_override(&plan.passthrough).is_none()
        && !plan.test_env.iter().any(|name| name.starts_with("JB_TEST_JUNIT5_FILTERS"))
        && !plan.passthrough.iter().any(|argument| argument.contains("JB_TEST_JUNIT5_FILTERS"))
}

/// How many classes the rerun hint of several failures names.
const RERUN_CLASSES: usize = 8;

/// The command that reruns the failures of a run, or `None` without a failure.
///
/// One failure, or failures that name no JVM class a selector can spell, rerun through the target and the filter of
/// the first failure ([`rerun_command`]), which needs no accio. Failures of several JVM classes rerun as one call with
/// the class of each, as `a.B#method` or `a.B`, so the hint is one command for the whole red set.
pub(crate) fn rerun_hint(wrapper: &str, failures: &[Failure]) -> Option<String> {
    let first = failures.first()?;
    let mut classes: Vec<String> = Vec::new();
    for failure in failures {
        let Some(filter) = rerun_filter(&failure.case) else {
            return Some(rerun_command(wrapper, first));
        };
        let is_fqn = Selector::classify(&filter).is_ok_and(|selector| selector.kind == SelectorKind::Fqn);
        if !is_fqn {
            return Some(rerun_command(wrapper, first));
        }
        if !classes.contains(&filter) {
            classes.push(filter);
        }
    }
    if classes.len() < 2 {
        return Some(rerun_command(wrapper, first));
    }
    let mut words = vec![wrapper.to_owned()];
    words.extend(classes.iter().take(RERUN_CLASSES).map(|class| posix_shell_quote(class)));
    if classes.len() > RERUN_CLASSES {
        words.push(format!("… (+{} more classes)", classes.len() - RERUN_CLASSES));
    }
    Some(words.join(" "))
}

/// The command that reruns one failure: the target that ran it, and the filter of the case in that target.
///
/// The label and the filter come from the run, so the command needs no accio. It finds the one class even when another
/// class has the same simple name, and it runs a module outside the migrated list as the run did. Each word is quoted,
/// because a Kotlin backticked name holds apostrophes.
pub(crate) fn rerun_command(wrapper: &str, failure: &Failure) -> String {
    let mut words = vec![wrapper.to_owned(), posix_shell_quote(&apparent_label(&failure.label))];
    if let Some(filter) = rerun_filter(&failure.case) {
        words.push("--filter".to_owned());
        words.push(posix_shell_quote(&filter));
    }
    words.join(" ")
}

/// A value quoted for a POSIX shell, so a rerun hint can be pasted as it stands.
pub(crate) fn posix_shell_quote(value: &str) -> String {
    format!("'{}'", value.replace('\'', r"'\''"))
}

/// Removes a temporary file that this invocation named, such as the BEP file of a bazel run, on every way out of the run.
pub(crate) struct TempFile<'r> {
    pub(crate) runtime: &'r dyn Runtime,
    pub(crate) path: PathBuf,
}

impl Drop for TempFile<'_> {
    fn drop(&mut self) {
        // Nothing to do about a file that cannot be removed: the answer is already decided, and it is a temp file.
        let _ = self.runtime.remove(&self.path);
    }
}

/// The text of a dry run: the resolution, and the bazel commands that a real run would start.
fn dry_run_text(resolution: &Resolution, command: &[OsString]) -> String {
    let first = resolution.labels.first().map_or("", String::as_str);
    let suffix = match resolution.labels.len() {
        0 | 1 => String::new(),
        count => format!(" (+{} more)", count - 1),
    };
    let mut lines = Vec::new();
    for target in &resolution.classes_by_target {
        lines.push(format!("label   {}", target.label));
        lines.push(format!("filter  {}", target.classes.join(";")));
    }
    if lines.is_empty() {
        let filter = resolution.filter_text().unwrap_or_else(|| "(none)".to_owned());
        lines.extend([format!("label   {first}{suffix}"), format!("filter  {filter}")]);
    }
    lines.extend(resolution.notes.iter().map(|note| format!("note    {note}")));
    lines.push(format!("argv    {}", command_line(command)));
    lines.join("\n")
}

/// One line of the selection of an `--affected` run: what it runs, for how many changed paths since which commit.
fn affected_summary(selection: &Selection, is_lane: bool) -> String {
    let change = &selection.change;
    let since = format!(
        "{} changed path(s) since {} (the merge base of HEAD and {})",
        change.paths.len(),
        change.short_merge_base(),
        change.base
    );
    match &selection.scope {
        Scope::WholeScope { reason, .. } => {
            let scope = if is_lane { "the whole lane" } else { "all requested targets" };
            format!("--affected runs {scope} for {since}: {reason}")
        }
        Scope::Targets(labels) => format!("--affected selects {} test target(s) for {since}", labels.len()),
    }
}

/// The lines of an `--affected` selection: the summary, the changed paths, the selected labels, and the query command.
fn affected_text(selection: &Selection, is_lane: bool) -> String {
    let mut lines = vec![format!("affected  {}", affected_summary(selection, is_lane))];
    for path in selection.change.paths.iter().take(AFFECTED_PATH_LINES) {
        lines.push(format!("path      {path}"));
    }
    if selection.change.paths.len() > AFFECTED_PATH_LINES {
        lines.push(format!("path      … {} more", selection.change.paths.len() - AFFECTED_PATH_LINES));
    }
    if let Scope::Targets(labels) = &selection.scope {
        for label in labels {
            lines.push(format!("target    {label}"));
        }
    }
    if let Some(query) = &selection.query {
        lines.push(format!("query     {}", command_line(query)));
    }
    let mut text = lines.join("\n");
    text.push('\n');
    text
}

/// The answer of a `--changed` run without a test to run: the change has none, or the run leaves out every one.
fn nothing_changed(args: &Args, changed: &ChangedTests) -> Outcome {
    let since = format!("the {} changed path(s) since {}", changed.change.paths.len(), changed.since());
    let mut lines = vec![match changed.left_out() {
        Some(tests) => format!("NOTHING RUN  the run leaves out every test of {since}: {tests}. So no test ran."),
        None if !changed.has_jvm_source() && !changed.change.paths.is_empty() => {
            format!("NOTHING CHANGED  no Kotlin or Java file and no Rust file of a crate with tests is among {since}, so no test ran.")
        }
        None => format!("NOTHING CHANGED  no test class reaches {since}, so no test ran."),
    }];
    lines.extend(changed.notes().iter().map(|note| format!("note   {note}")));
    let json = args.shared.json.then(|| {
        let mut payload = infra_payload("");
        payload.status = RunStatus::Pass;
        payload.exit_code = exit::GREEN;
        payload.errors = Vec::new();
        payload.changed = Some(ChangedPayload::of(changed));
        payload
    });
    Outcome {
        exit_code: exit::GREEN,
        text: lines.join("\n"),
        json,
    }
}

/// The answer of an `--affected` run that selects no test target. Nothing ran a test, so the run records no tree.
fn nothing_affected(args: &Args, selection: &Selection, is_lane: bool) -> Outcome {
    let scope = if is_lane {
        "no test target of the lane"
    } else {
        "no requested test target"
    };
    let text = format!(
        "NOTHING AFFECTED  {scope} reads the {} changed path(s) since {} ({}), so no test ran.\n{}",
        selection.change.paths.len(),
        selection.change.short_merge_base(),
        selection.change.base,
        affected_text(selection, is_lane).trim_end()
    );
    let json = args.shared.json.then(|| {
        let mut payload = infra_payload("");
        payload.status = RunStatus::Pass;
        payload.exit_code = exit::GREEN;
        payload.errors = Vec::new();
        payload.affected = Some(AffectedPayload::of(selection));
        payload
    });
    Outcome {
        exit_code: exit::GREEN,
        text,
        json,
    }
}

#[cfg(test)]
mod tests;
