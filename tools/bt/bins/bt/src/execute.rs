//! One invocation end to end: resolve, spawn bazel, read the BEP and test.xml, answer the digest and the payload.

use std::ffi::OsString;
use std::path::{Path, PathBuf};

use bt_core::areas::{Area, Areas};
use bt_core::{Refusal, ResolutionInputs, exit, fail_usage};
use serde::{Deserialize, Serialize};

use crate::build::execute_build;
use crate::check::{Check, CheckCommand, record_green_run, tree_before_run};
use crate::digest::{
    DEFAULT_MAX_FRAMES, RenderOptions, RunTime, failure_detail, failure_message, failure_type, format_duration, render_digest,
    rerun_filter, tail_lines, trim_frames,
};
use crate::options::{Args, Invocation, parse_args};
use crate::remote::brd_host::BrdHost;
use crate::remote::{Host, HostLink, run_on_host};
use crate::shards::execute_shards;
use bt_core::affected_targets::{DEFAULT_BASE, Reach, Scope, Selection, read_change, select};
use bt_core::bep::{BepSummary, parse_bep};
use bt_core::evidence::{keep_bazel_output, keep_failed_evidence};
use bt_core::lanes::{BEP_FLAG, LaneSpec, RunPlan, bazel_command, bep_override, build_args, build_bazel_args, wildcard_guards};
use bt_core::modules::{bt_wrapper, resolve_module};
use bt_core::os_runtime::command_line;
use bt_core::result::{Failure, FlakyRun, RunResult, RunStatus, ShardTimeout, TargetResult, collect_results};
use bt_core::runtime::{Runtime, SpawnResult, repo_file};
use bt_core::selector::{
    Resolution, Selector, SelectorKind, apparent_label, as_filter_or_package, canonical_filter, filter_class, no_tests_hint,
    resolve_selector,
};
use bt_core::shard_advice::{ShardAdvice, shard_advice};
use bt_core::suites::resolve_suite_run;

/// The Bazel profile of the last run over many targets, relative to the checkout root. It shows the compile and the
/// tests apart: `bazel analyze-profile out/bt/profile.json.gz`.
const PROFILE_FILE: &str = "out/bt/profile.json.gz";

/// The labels of the last `--affected` run, one a line, relative to the checkout root. The test command reads them
/// through `--target_pattern_file`.
const AFFECTED_TARGETS_FILE: &str = "out/bt/affected-targets.txt";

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
                Scope::WholeLane { reason, .. } => Some(reason.clone()),
                Scope::Targets { .. } => None,
            },
            selected: selection.labels().unwrap_or_default(),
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
                let host = Host {
                    alias,
                    repo: args.shared.host_repo.as_deref(),
                };
                run_on_host(&host, CheckCommand::Build, args.shared.json, &argv, runtime, link)
            }
            None => execute_build(&args, runtime),
        },
        Invocation::Shards(args) => execute_shards(&args, runtime, &areas),
        Invocation::Run(args) => match &args.shared.host {
            Some(alias) => {
                let host = Host {
                    alias,
                    repo: args.shared.host_repo.as_deref(),
                };
                if args.selector.is_none() && args.module.is_none() && args.lane.is_none() {
                    return Err(fail_usage("Pass a selector, --module or --lane; see --help"));
                }
                let argv = with_affected_base(&args, argv, runtime)?;
                run_on_host(&host, CheckCommand::Test, args.shared.json, &argv, runtime, link)
            }
            None => execute_args(&args, runtime, &areas),
        },
    }
}

/// The command line of an `--affected` run for a host, with `--base <merge base>` of this checkout in place of the
/// `--base` of the caller. A revision such as `master` or `HEAD` names another commit in a host slot, while the merge
/// base is an ancestor of HEAD, so the host has it. The flag goes before `--`, whose arguments are bazel's.
fn with_affected_base(args: &Args, argv: Vec<OsString>, runtime: &dyn Runtime) -> Result<Vec<OsString>, Refusal> {
    if !args.affected {
        return Ok(argv);
    }
    let base = args.base.as_deref().unwrap_or(DEFAULT_BASE);
    let merge_base = runtime.merge_base(base).map_err(|error| {
        fail_usage(format!(
            "--affected finds no merge base of HEAD and {base}: {error}. Pass --base <rev>"
        ))
    })?;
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
    let selector = match &args.module {
        Some(module) => Some(Selector::new(SelectorKind::Module, module)),
        None => args.selector.as_deref().map(Selector::classify).transpose()?,
    };
    let lane_name = args.lane.as_deref();
    match (&selector, lane_name) {
        // A flow or a suite selector takes `--lane` as the answer to the two-lane refusal, which narrows the
        // selector rather than naming a second run.
        (Some(selector), Some(_)) if !selector.kind.names_suites() => {
            return Err(fail_usage("A selector and --lane are mutually exclusive"));
        }
        (None, None) => return Err(fail_usage("Pass a selector, --module or --lane; see --help")),
        _ => {}
    }
    let named_lane = match lane_name {
        Some(name) => Some(
            areas
                .lane(name)?
                .ok_or_else(|| fail_usage(format!("Unknown lane: {name}. Known lanes: {}", areas.lane_names().join(", "))))?,
        ),
        None => None,
    };
    let inputs = ResolutionInputs::new(runtime, areas);
    // The runner reads the value at the start of the test JVM, after the build. So bt reads its form first.
    let filter_form = args.filter.as_deref().map(|raw| canonical_filter(raw, &inputs)).transpose()?;
    let explicit_filter = filter_form.as_ref().map(|form| form.value.as_str());

    let mut lane: Option<(&Area, &LaneSpec)> = None;
    let mut extra: Vec<String> = Vec::new();
    let mut resolution = match &selector {
        None => {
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
        Some(selector) => {
            if explicit_filter.is_some() && !matches!(selector.kind, SelectorKind::Label | SelectorKind::Module) {
                return Err(fail_usage(
                    "--filter is only valid with an explicit label (//pkg:target or @repo//pkg:target) or --module; a name selector already implies a filter",
                ));
            }
            let mut resolution = if selector.kind.names_suites() {
                resolve_suite_run(runtime, areas.with_catalog()?, selector, lane_name)?
            } else if selector.kind == SelectorKind::Module {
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
            let suite_lane = match resolution.lane.as_deref() {
                Some(name) => {
                    let area = areas.with_catalog()?;
                    area.lanes().get(name).map(|spec| (area, spec))
                }
                None => None,
            };
            if let Some((area, spec)) = suite_lane {
                // The lane the suites belong to owns the flags and the shard count, as `--lane` would: a UI lane
                // launches one IDE, so it pins one shard.
                lane = Some((area, spec));
                extra = spec.extra.clone();
            } else if resolution.multi_target {
                extra = wildcard_guards(areas, &resolution.labels);
            }
            resolution
        }
    };
    resolution.notes.extend(filter_form.as_ref().and_then(|form| form.note.clone()));

    // A green run records this tree only when the files are the same after it. bt reads it before the first bazel
    // command of the run, and before the changed paths of `--affected`. A dry run records nothing.
    let record_started = runtime.now_ms();
    let tree_before = if args.shared.dry_run { None } else { tree_before_run(runtime) };
    let mut check_record_ms = runtime.now_ms().saturating_sub(record_started);

    let affected = match lane {
        Some((area, spec)) if args.affected => {
            // The tree of the check record names the local changes already, so the change reads only the commits.
            let local = tree_before.as_ref().map(|tree| tree.changed.as_slice());
            let change = read_change(runtime, args.base.as_deref(), local)?;
            let heartbeat = |elapsed: u64| {
                runtime.write_error(&format!(
                    "  … the query of --affected still runs, {} elapsed",
                    format_duration(elapsed)
                ));
            };
            let selection = select(runtime, area, spec, change, Some(&heartbeat))?;
            if let Some(labels) = selection.labels() {
                resolution.labels = labels;
                // A label of the selection can be incompatible with the host, such as a clippy test of a community crate
                // from the ultimate root. A pattern of the lane skips it, and a named label fails without the flag.
                extra.push("--skip_incompatible_explicit_targets".to_owned());
            }
            Some(selection)
        }
        _ => None,
    };

    let overridden_bep = bep_override(&args.passthrough);
    let lane_spec = lane.map(|(_, spec)| spec);
    let unsharded = args.shards.is_some() || lane_spec.is_some_and(|spec| spec.unsharded);
    let profile = resolution
        .multi_target
        .then(|| repo_file(runtime, PROFILE_FILE).to_string_lossy().into_owned());
    let class_time_budget_config = if resolution.multi_target {
        lane_spec.and_then(|spec| spec.class_time_budget.as_ref())
    } else {
        None
    };
    let owns_bep_file = overridden_bep.is_none();
    let bep_path = overridden_bep.unwrap_or_else(|| runtime.temp_file("air-bazel-test-bep").to_string_lossy().into_owned());
    // The file is ours from the moment it is named, because the OS runtime creates it to reserve the name: it goes
    // away on every way out, a dry run, a failed excluded build and a panic included. A leaked BEP file is tens of
    // MB for a lane run.
    let _bep_file = owns_bep_file.then(|| TempFile {
        runtime,
        path: PathBuf::from(&bep_path),
    });
    let method_filtered = resolution.filter.as_deref().is_some_and(|filter| filter.contains('#'));
    let no_tests_hint = no_tests_hint(explicit_filter);
    let target_pattern_file = affected
        .as_ref()
        .and_then(Selection::labels)
        .filter(|labels| !labels.is_empty())
        .map(|_| repo_file(runtime, AFFECTED_TARGETS_FILE).to_string_lossy().into_owned());
    let plan = RunPlan {
        resolution,
        extra,
        unsharded,
        bep_path,
        owns_bep_file,
        no_cache: args.no_cache,
        test_env: args.test_env.clone(),
        passthrough: args.passthrough.clone(),
        profile,
        target_pattern_file,
    };
    let all_classes = runs_all_classes(&plan);
    let class_time_budget = class_time_budget_config.filter(|_| all_classes);
    let bazel_args = build_bazel_args(&plan);
    let command = bazel_command(runtime.repo_root(), runtime.platform(), &bazel_args);
    let build_only = match lane {
        Some((area, spec)) => {
            let labels = spec.build_only(runtime, area)?;
            build_args(match &affected {
                Some(selection) => selection.reached_build_only(labels),
                None => labels,
            })
        }
        None => None,
    };

    if let Some(file) = &plan.target_pattern_file {
        let mut text = plan.resolution.labels.join("\n");
        text.push('\n');
        runtime
            .write_text_file(Path::new(file), &text)
            .map_err(|error| bt_core::fail_infra(format!("cannot write the labels of --affected to {file}: {error}")))?;
    }

    if args.shared.dry_run {
        let mut text = affected.as_ref().map_or_else(String::new, affected_text);
        let nothing = affected
            .as_ref()
            .and_then(Selection::labels)
            .is_some_and(|labels| labels.is_empty());
        if nothing {
            text.push_str(&build_only.as_ref().map_or_else(String::new, |args| {
                format!(
                    "build   {}",
                    command_line(&bazel_command(runtime.repo_root(), runtime.platform(), args))
                )
            }));
        } else {
            text.push_str(&dry_run_text(runtime, &plan.resolution, &command, build_only.as_deref()));
        }
        return Ok(Outcome {
            exit_code: exit::GREEN,
            text: text.trim_end().to_owned(),
            json: None,
        });
    }

    for note in &plan.resolution.notes {
        runtime.write_error(&format!("note: {note}"));
    }
    if let Some(selection) = &affected {
        runtime.write_error(&format!("note: {}", affected_summary(selection)));
        if selection.labels().is_some_and(|labels| labels.is_empty()) {
            return Ok(nothing_affected(runtime, args, selection, build_only.as_deref()));
        }
    }

    // Compile what the lane excludes from its run, before the run, so a compile break is the answer rather than a
    // long green lane that proved nothing about those targets.
    if let Some(build_only) = &build_only
        && let Some(failed) = build_excluded_targets(runtime, build_only)
    {
        return Ok(failed);
    }

    let class_time_budget_baseline = class_time_budget.map(|budget| budget.load_baseline(runtime)).transpose()?;

    // Bazel writes the profile into `out/bt/`.
    if let Some(dir) = plan.profile.as_deref().and_then(|profile| Path::new(profile).parent())
        && let Err(error) = runtime.create_dir_all(dir)
    {
        runtime.write_error(&format!("cannot create the directory of the profile {}: {error}", dir.display()));
    }

    let BazelRun { spawned, bep, mut result } = run_bazel(runtime, &command, &bazel_args, &plan.bep_path);

    // Before anything else reads the run: the next run of a failed target overwrites its logs.
    let kept_run = keep_failed_evidence(runtime, &bep);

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
    if !class_time_budget_violations.is_empty() && result.status == RunStatus::Pass {
        result.status = RunStatus::Fail;
        result.exit_code = exit::TEST_FAILED;
    }

    // A filtered run times only some classes of a target, so its times want too few shards. An unsharded run, also one
    // with a strategy of the caller, does not give each target the shards of its `shard_count`.
    let shard_advice = if all_classes && !plan.unsharded && !names_a_sharding_strategy(&plan.passthrough) {
        shard_advice(&result)
    } else {
        Vec::new()
    };

    // The words of bazel are the only evidence when bt reads nothing structural from the run: an INFRA run, and a
    // failed build without a build error. `--verbose` shows all of them already.
    if args.shared.verbose {
        runtime.write_error(&spawned.output);
    } else if result.status == RunStatus::Infra || (result.status == RunStatus::BuildFailed && result.build_errors.is_empty()) {
        runtime.write_error(&tail_lines(&spawned.output, DIGEST_TAIL_LINES));
    }
    if result.exit_code == exit::GREEN {
        let patterns = match (&affected, lane) {
            (Some(selection), Some((_, spec))) if selection.labels().is_some() => {
                let mut patterns = spec.targets.clone();
                patterns.extend(["--affected".to_owned(), selection.change.merge_base.clone()]);
                patterns
            }
            _ => checked_patterns(&plan.resolution),
        };
        let check = Check {
            command: CheckCommand::Test,
            patterns: &patterns,
            host: None,
        };
        let record_started = runtime.now_ms();
        record_green_run(runtime, tree_before.as_ref(), &check);
        check_record_ms += runtime.now_ms().saturating_sub(record_started);
    }
    let time = RunTime {
        self_build_ms: runtime.self_build_ms(),
        check_record_ms,
        bazel_ms: result.duration_ms,
        analysis_ms: bep.analysis_ms,
    };

    let rerun_hint = result.failures.first().map(|failure| rerun_command(bt_wrapper(runtime), failure));
    let bazel_log = (result.status == RunStatus::BuildFailed)
        .then(|| keep_bazel_output(runtime, kept_run.as_deref(), &spawned.output))
        .flatten();
    let json = args.shared.json.then(|| {
        let mut payload = to_json(&result);
        payload.class_time_budget_violations = class_time_budget_violations.clone();
        payload.shard_advice = shard_advice.clone();
        payload.affected = affected.as_ref().map(AffectedPayload::of);
        payload
    });
    let text = render_digest(
        &result,
        &RenderOptions {
            max_failures: usize::try_from(args.max_failures).unwrap_or(usize::MAX),
            rerun_hint,
            method_filtered,
            no_tests_hint,
            kept_run,
            class_time_budget_violations,
            shard_advice,
            time: Some(time),
            bazel_log,
        },
    );
    Ok(Outcome {
        exit_code: result.exit_code,
        json,
        text,
    })
}

/// What the check record of a test run names: the labels, then `--filter <value>` when the run took only some
/// classes, so a reader sees that `bt FooTest#one` ran one method and not the target.
fn checked_patterns(resolution: &Resolution) -> Vec<String> {
    let mut patterns = resolution.labels.clone();
    if let Some(filter) = filter_text(resolution) {
        patterns.extend(["--filter".to_owned(), filter]);
    }
    patterns
}

/// The test filter of a run as one value: a class or a method, a package, or the JUnit 5 filters of the suites.
fn filter_text(resolution: &Resolution) -> Option<String> {
    match (&resolution.filter, &resolution.include_package) {
        (Some(filter), _) => Some(filter.clone()),
        (None, Some(package)) => Some(package.clone()),
        (None, None) if !resolution.junit5_filters.is_empty() => Some(resolution.junit5_filters.join(";")),
        (None, None) => None,
    }
}

/// One bazel spawn, and what it produced.
pub(crate) struct BazelRun {
    pub(crate) spawned: SpawnResult,
    pub(crate) bep: BepSummary,
    pub(crate) result: RunResult,
}

/// Echoes the command line on the stderr, runs bazel with a heartbeat, and reads its BEP and its results.
pub(crate) fn run_bazel(runtime: &dyn Runtime, command: &[OsString], bazel_args: &[String], bep_path: &str) -> BazelRun {
    let started = runtime.now_ms();
    let (spawned, bep) = spawn_bazel(runtime, command, bazel_args, bep_path);
    let result = collect_results(
        runtime,
        &bep,
        runtime.now_ms().saturating_sub(started),
        spawned.exit_code,
        &spawned.output,
    );
    BazelRun { spawned, bep, result }
}

/// Echoes the command line on the stderr, runs bazel with a heartbeat, and reads its BEP.
///
/// The BEP path is stripped from the echo: it is a temporary file nobody can act on, and it would make every echoed
/// command line differ from the last.
fn spawn_bazel(runtime: &dyn Runtime, command: &[OsString], bazel_args: &[String], bep_path: &str) -> (SpawnResult, BepSummary) {
    let echoed: Vec<&str> = bazel_args
        .iter()
        .map(String::as_str)
        .filter(|argument| !argument.strip_prefix(BEP_FLAG).is_some_and(|rest| rest.starts_with('=')))
        .collect();
    runtime.write_error(&format!("> bazel {}", echoed.join(" ")));
    let heartbeat = |elapsed: u64| {
        runtime.write_error(&format!("  … still running, {} elapsed", format_duration(elapsed)));
    };
    let spawned = runtime.spawn(command, Some(&heartbeat));
    let bep = parse_bep(runtime.read_lines(Path::new(bep_path)), runtime.platform());
    (spawned, bep)
}

/// Whether the bazel arguments of the caller name a sharding strategy, which wins over the one of bt.
fn names_a_sharding_strategy(passthrough: &[String]) -> bool {
    passthrough.iter().any(|argument| argument.starts_with("--test_sharding_strategy"))
}

/// Whether the run gives each target all its classes: no test filter of bt, of a suite or of the passthrough.
fn runs_all_classes(plan: &RunPlan) -> bool {
    let resolution = &plan.resolution;
    resolution.filter.is_none()
        && resolution.include_package.is_none()
        && resolution.junit5_filters.is_empty()
        && !plan.test_env.iter().any(|name| name.starts_with("JB_TEST_JUNIT5_FILTERS"))
        && !plan
            .passthrough
            .iter()
            .any(|argument| argument.starts_with("--test_filter") || argument.contains("JB_TEST_JUNIT5_FILTERS"))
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
fn dry_run_text(runtime: &dyn Runtime, resolution: &Resolution, command: &[OsString], build_only: Option<&[String]>) -> String {
    let first = resolution.labels.first().map_or("", String::as_str);
    let suffix = match resolution.labels.len() {
        0 | 1 => String::new(),
        count => format!(" (+{} more)", count - 1),
    };
    let filter = filter_text(resolution).unwrap_or_else(|| "(none)".to_owned());
    let mut lines = vec![format!("label   {first}{suffix}")];
    lines.extend(
        resolution
            .suites
            .iter()
            .map(|suite| format!("suite   {} ({}, lane {})", suite.class, suite.suite, suite.lane)),
    );
    lines.push(format!("filter  {filter}"));
    lines.extend(resolution.notes.iter().map(|note| format!("note    {note}")));
    lines.push(format!("argv    {}", command_line(command)));
    if let Some(build_only) = build_only {
        lines.push(format!(
            "build   {}",
            command_line(&bazel_command(runtime.repo_root(), runtime.platform(), build_only))
        ));
    }
    lines.join("\n")
}

/// One line of the selection of an `--affected` run: what it runs, for how many changed paths since which commit.
fn affected_summary(selection: &Selection) -> String {
    let change = &selection.change;
    let since = format!(
        "{} changed path(s) since {} (the merge base of HEAD and {})",
        change.paths.len(),
        change.short_merge_base(),
        change.base
    );
    match &selection.scope {
        Scope::WholeLane { reason, .. } => format!("--affected runs the whole lane for {since}: {reason}"),
        Scope::Targets { targets, .. } => format!("--affected selects {} test target(s) for {since}", targets.len()),
    }
}

/// The lines of an `--affected` selection: the summary, each changed path with what it reaches, and each target with
/// its first reason.
fn affected_text(selection: &Selection) -> String {
    let mut lines = vec![format!("affected  {}", affected_summary(selection))];
    for reach in selection.paths.iter().take(AFFECTED_PATH_LINES) {
        let what = match &reach.reach {
            Reach::WholeLane(reason) => format!("the whole lane: {reason}"),
            Reach::Targets(count) => format!("{count} target(s)"),
            Reach::Nothing(reason) => format!("nothing: {reason}"),
        };
        lines.push(format!("path      {}: {what}", reach.path));
    }
    if selection.paths.len() > AFFECTED_PATH_LINES {
        lines.push(format!("path      … {} more", selection.paths.len() - AFFECTED_PATH_LINES));
    }
    if let Scope::Targets { targets, .. } = &selection.scope {
        for target in targets {
            let first = target.reasons.first().map_or("", String::as_str);
            let more = match target.reasons.len() {
                0 | 1 => String::new(),
                count => format!(" (+{} more)", count - 1),
            };
            lines.push(format!("target    {}  {first}{more}", target.label));
        }
    }
    if let Some(query) = &selection.query {
        lines.push(format!("query     {}", command_line(query)));
    }
    let mut text = lines.join("\n");
    text.push('\n');
    text
}

/// The answer of an `--affected` run that selects no test target. The libraries that the lane builds apart still
/// build when the change reaches one. Nothing ran a test, so the run records no tree.
fn nothing_affected(runtime: &dyn Runtime, args: &Args, selection: &Selection, build_only: Option<&[String]>) -> Outcome {
    if let Some(build_only) = build_only
        && let Some(failed) = build_excluded_targets(runtime, build_only)
    {
        return failed;
    }
    let built = build_only.map_or(String::new(), |args| {
        format!(
            " The {} test librar(ies) that the change reaches and that the lane builds apart build.",
            args.len() - 1
        )
    });
    let text = format!(
        "NOTHING AFFECTED  no test target of the lane reads the {} changed path(s) since {} ({}), so no test ran.{built}\n{}",
        selection.change.paths.len(),
        selection.change.short_merge_base(),
        selection.change.base,
        affected_text(selection).trim_end()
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

/// Runs a lane's extra `bazel build`, and answers the outcome when it failed.
///
/// A build failure here is [`exit::BUILD_FAILED`] like any other: nothing ran, and the reason is a compile or an
/// analysis error. Bazel's own words are the only evidence a build spawn produces, so the tail is printed.
fn build_excluded_targets(runtime: &dyn Runtime, args: &[String]) -> Option<Outcome> {
    runtime.write_error(&format!("> bazel {}", args.join(" ")));
    let heartbeat = |elapsed: u64| {
        runtime.write_error(&format!("  … still building, {} elapsed", format_duration(elapsed)));
    };
    let spawned = runtime.spawn(&bazel_command(runtime.repo_root(), runtime.platform(), args), Some(&heartbeat));
    if spawned.exit_code == 0 {
        return None;
    }
    runtime.write_error(&tail_lines(&spawned.output, DIGEST_TAIL_LINES));
    Some(Outcome {
        exit_code: exit::BUILD_FAILED,
        text: format!(
            "BUILD FAILED  the targets this lane excludes from its run do not compile. They were built by `bazel {}`",
            args.join(" ")
        ),
        json: None,
    })
}

#[cfg(test)]
mod tests;
