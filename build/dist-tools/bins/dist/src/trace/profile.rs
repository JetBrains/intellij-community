// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The reader of the Bazel `--profile` output: Chrome trace-event JSON with a header.

use std::collections::HashMap;
use std::fs;
use std::io::Read;
use std::path::Path;

use anyhow::{Context, Result, anyhow, bail};
use serde::{Deserialize, Serialize};
use serde_json::value::RawValue;

/// The profile categories that the tool reads. The merge copies all other events unchanged.
pub(crate) const ACTION_CATEGORY: &str = "action processing";
pub(crate) const CRITICAL_PATH_CATEGORY: &str = "critical path component";
/// Where Bazel writes the sub-phases of the execution of an action. Only `--noslim_profile` writes them.
pub(crate) const SUB_PHASE_CATEGORY: &str = "general information";

// The sub-phase events in one action that `--noslim_profile` records, named exactly as Bazel writes them.
//
// Without them the pre-main part of the envelope names three causes in one number and so names no fix. These four
// separate them:
//
// - `PREPARE_PHASE` is Bazel deleting the outputs of the previous run before it runs the action again. It is at the
//   start of the action and fully in pre-main. It grows with the declared file count: a tree artifact of 40 000 entries
//   is 40 000 unlinks.
// - `INPUT_STAGING_PHASE` is the construction of the sandbox: the input tree linked or copied into place. It is fully
//   in pre-main. Its child `sandbox.filterInputsAndDirsToCreate` is almost all of it: 1 458 023 of 1 461 051 us on the
//   reference run. So the report shows the parent and not the child.
// - `SUBPROCESS_PHASE` is the whole child process, from launch to exit. It has no column: the root span of the tool is
//   inside it, and the useful figure is the difference, see `jvm_launch`.
// - `CHECK_OUTPUTS_PHASE` is Bazel hashing what the action wrote. It is fully in post-span.
//
// None of the four is a partition of either end. The gaps between them (input prefetching, resource acquisition,
// `sandbox.copyOutputs`, `sandbox.delete`) are real, and the report does not show them.
pub(crate) const PREPARE_PHASE: &str = "action.prepare";
pub(crate) const INPUT_STAGING_PHASE: &str = "sandbox.createFileSystem";
pub(crate) const SUBPROCESS_PHASE: &str = "subprocess.run";
pub(crate) const CHECK_OUTPUTS_PHASE: &str = "checkOutputs";

/// The `otherData` header of a profile. The merged trace writes these five fields and no others.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub(crate) struct ProfileHeader {
    pub(crate) bazel_version: String,
    pub(crate) build_id: String,
    pub(crate) output_base: String,
    pub(crate) date: String,
    /// Milliseconds since the epoch. Bazel writes a JSON number.
    pub(crate) profile_start_ts: i64,
}

#[derive(Deserialize)]
struct RawProfile {
    #[serde(rename = "otherData", default)]
    other_data: ProfileHeader,
    #[serde(rename = "traceEvents", default)]
    trace_events: Vec<Box<RawValue>>,
}

/// The typed view of one Chrome trace event, with the two fields that a measuring run must ask for.
///
/// `out` is a top-level field, not an `args` entry. `--experimental_profile_include_primary_output` adds
/// `"out": "bazel-out/..."` beside `ts` and `dur`, while `--experimental_profile_include_target_label` adds
/// `args.target`. This is true for `bazel 9.1.0-jb_20260505_126`, the version that this repository pins.
#[derive(Deserialize, Default)]
#[serde(default)]
struct TraceEvent {
    #[serde(rename = "cat")]
    category: String,
    name: String,
    #[serde(rename = "ts")]
    timestamp: f64,
    #[serde(rename = "dur")]
    duration: f64,
    #[serde(rename = "tid")]
    thread_id: i64,
    #[serde(rename = "out")]
    primary_output: String,
    args: EventArgs,
}

#[derive(Deserialize, Default)]
#[serde(default)]
struct EventArgs {
    mnemonic: String,
    target: String,
}

/// One sub-phase of one action: how long it took, and whether the profile stated it at all.
///
/// `measured` is not the same as a zero duration. `--slim_profile` is the default of Bazel for a build of this size,
/// and it drops each of these events. The `local` strategy writes no `subprocess.run` even with `--noslim_profile`. A
/// column that printed `0.00s` there would say "this cost nothing", and the truth is "the profile did not say".
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct PhaseMicros {
    pub(crate) micros: i64,
    pub(crate) measured: bool,
}

impl PhaseMicros {
    pub(crate) const fn measured(micros: i64) -> Self {
        Self { micros, measured: true }
    }

    /// Adds another occurrence of the same phase. A retried action records its phases once per attempt, and both
    /// attempts really took the time.
    const fn plus(self, micros: i64) -> Self {
        Self::measured(self.micros + micros)
    }
}

/// One `action processing` event: a mnemonic, a primary output, and a window in profile time.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct Action {
    pub(crate) mnemonic: String,
    pub(crate) target: String,
    pub(crate) name: String,
    pub(crate) primary_output: String,
    /// The executor thread of the event. A sub-phase event carries no output and no target. So only the thread plus the
    /// window states which action it belongs to, see [`attribute_phases`].
    pub(crate) thread_id: i64,
    pub(crate) start_micros: i64,
    pub(crate) duration_micros: i64,
    /// The sub-phases of the execution of this action. [`attribute_phases`] fills them after it read each event,
    /// because an event goes to the window of an action that can come later in the file.
    pub(crate) prepare: PhaseMicros,
    pub(crate) input_staging: PhaseMicros,
    pub(crate) subprocess: PhaseMicros,
    pub(crate) check_outputs: PhaseMicros,
}

impl Action {
    pub(crate) const fn end_micros(&self) -> i64 {
        self.start_micros + self.duration_micros
    }
}

/// One sub-phase event as read, before it goes to an action.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(crate) struct PhaseEvent {
    pub(crate) name: String,
    pub(crate) thread_id: i64,
    pub(crate) start_micros: i64,
    pub(crate) duration_micros: i64,
}

impl PhaseEvent {
    const fn end_micros(&self) -> i64 {
        self.start_micros + self.duration_micros
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct CriticalPathComponent {
    pub(crate) name: String,
    pub(crate) start_micros: i64,
    pub(crate) duration_micros: i64,
}

impl CriticalPathComponent {
    pub(crate) const fn end_micros(&self) -> i64 {
        self.start_micros + self.duration_micros
    }
}

/// The parsed Bazel profile: the events as they are, plus the typed lists that the join and the summary read.
///
/// The events stay the text that Bazel wrote, and the merge copies that text. So the merged file keeps each field of
/// the lanes of Bazel. This includes a field that a Bazel upgrade adds and that this tool does not read. A parse into a
/// JSON value and back would change a float of a counter event by one unit in the last place.
#[derive(Clone, Debug, Default)]
pub(crate) struct Profile {
    pub(crate) file: String,
    pub(crate) header: ProfileHeader,
    pub(crate) events: Vec<Box<RawValue>>,
    pub(crate) actions: Vec<Action>,
    pub(crate) critical_path: Vec<CriticalPathComponent>,
    pub(crate) wall_clock_micros: i64,
    pub(crate) with_primary_output: bool,
    pub(crate) with_target_label: bool,
}

impl Profile {
    /// The instant that `ts == 0` names. Bazel writes `profile_start_ts` in milliseconds and each `ts` in microseconds
    /// relative to it. Only this anchor puts the epoch microseconds of a span file on the axis of a Bazel lane.
    pub(crate) const fn start_epoch_micros(&self) -> i64 {
        self.header.profile_start_ts * 1000
    }
}

pub(crate) fn read_profile(file: &Path) -> Result<Profile> {
    let source = fs::read(file).with_context(|| file.display().to_string())?;
    let mut profile = parse_profile(&source).with_context(|| file.display().to_string())?;
    profile.file = file.display().to_string();
    Ok(profile)
}

/// Reads a Bazel JSON trace profile, compressed with gzip or not. `command.profile.gz` is compressed, and a
/// `--profile=x.json` is not. The magic bytes tell them apart, not the extension.
#[expect(
    clippy::cast_possible_truncation,
    reason = "the profile writes microseconds as JSON numbers, and a whole value fits"
)]
pub(crate) fn parse_profile(source: &[u8]) -> Result<Profile> {
    let mut inflated = Vec::new();
    let source = if source.starts_with(&[0x1f, 0x8b]) {
        flate2::read::MultiGzDecoder::new(source).read_to_end(&mut inflated)?;
        inflated.as_slice()
    } else {
        source
    };

    let raw: RawProfile = serde_json::from_slice(source).map_err(|error| anyhow!("not a Bazel JSON trace profile: {error}"))?;
    if raw.trace_events.is_empty() {
        bail!("the profile holds no trace events");
    }

    let mut profile = Profile {
        header: raw.other_data,
        ..Profile::default()
    };
    let mut phases = Vec::new();
    for encoded in &raw.trace_events {
        let event: TraceEvent = serde_json::from_str(encoded.get()).map_err(|error| anyhow!("cannot read a trace event: {error}"))?;
        profile.wall_clock_micros = profile.wall_clock_micros.max((event.timestamp + event.duration) as i64);
        match event.category.as_str() {
            ACTION_CATEGORY => {
                profile.with_primary_output |= !event.primary_output.is_empty();
                profile.with_target_label |= !event.args.target.is_empty();
                profile.actions.push(Action {
                    mnemonic: event.args.mnemonic,
                    target: event.args.target,
                    name: event.name,
                    primary_output: event.primary_output,
                    thread_id: event.thread_id,
                    start_micros: event.timestamp as i64,
                    duration_micros: event.duration as i64,
                    ..Action::default()
                });
            }
            CRITICAL_PATH_CATEGORY => profile.critical_path.push(CriticalPathComponent {
                name: event.name,
                start_micros: event.timestamp as i64,
                duration_micros: event.duration as i64,
            }),
            SUB_PHASE_CATEGORY
                if matches!(
                    event.name.as_str(),
                    PREPARE_PHASE | INPUT_STAGING_PHASE | SUBPROCESS_PHASE | CHECK_OUTPUTS_PHASE
                ) =>
            {
                phases.push(PhaseEvent {
                    name: event.name,
                    thread_id: event.thread_id,
                    start_micros: event.timestamp as i64,
                    duration_micros: event.duration as i64,
                });
            }
            _ => {}
        }
    }
    attribute_phases(&mut profile.actions, &phases);
    profile.events = raw.trace_events;
    Ok(profile)
}

/// Gives each sub-phase event to the action that it was recorded inside.
///
/// The key is the executor thread and the window, because the profile gives nothing else. A sub-phase event carries no
/// primary output and no target label, only its thread. Containment on one thread names exactly one action. The
/// reference profile has 1 514 actions. In it, no two `action processing` events on one thread overlap, and each
/// sub-phase event is inside exactly one of them.
///
/// The function drops an event that no action on its thread contains, or that two actions contain. A window that is not
/// evidence is no reason to place a figure. Then the column of the dropped event reads "the profile did not say" and
/// does not hold the time of another action.
///
/// The caller checks the category. `checkOutputs` is a plain name, and a future Bazel could write it in another
/// category. Then these columns go quiet and do not go wrong.
pub(crate) fn attribute_phases(actions: &mut [Action], events: &[PhaseEvent]) {
    if events.is_empty() {
        return;
    }
    let mut by_thread: HashMap<i64, Vec<usize>> = HashMap::with_capacity(actions.len());
    for (index, action) in actions.iter().enumerate() {
        by_thread.entry(action.thread_id).or_default().push(index);
    }
    for event in events {
        let mut containing = by_thread.get(&event.thread_id).into_iter().flatten().copied().filter(|&index| {
            let action = &actions[index];
            event.start_micros >= action.start_micros && event.end_micros() <= action.end_micros()
        });
        let (Some(found), None) = (containing.next(), containing.next()) else {
            continue;
        };
        let into = &mut actions[found];
        let phase = match event.name.as_str() {
            PREPARE_PHASE => &mut into.prepare,
            INPUT_STAGING_PHASE => &mut into.input_staging,
            SUBPROCESS_PHASE => &mut into.subprocess,
            CHECK_OUTPUTS_PHASE => &mut into.check_outputs,
            _ => continue,
        };
        *phase = phase.plus(event.duration_micros);
    }
}
