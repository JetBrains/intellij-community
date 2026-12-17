// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The summary of a joined build: where the time went, per mnemonic, per span name and per action envelope.

use std::collections::HashMap;
use std::fmt::{self, Write as _};
use std::io::IsTerminal;
use std::sync::LazyLock;
use std::time::Duration;

use serde::Serialize;

use super::join::{CACHED_ELSEWHERE, Joined, UnjoinedFile, build_trace_id};
use super::profile::{CriticalPathComponent, PhaseMicros, Profile};
use crate::trace::base_name;

/// How far, in microseconds, the start and the end of a critical-path component can be from those of an action event.
/// Within this slack the two are the same action. On a real profile, `runfiles for //build/dist-tools/bins/dist:dist` starts 35
/// us before its `RunfilesTree` event and ends 28 us after it.
const COMPONENT_WINDOW_SLACK: i64 = 1000;

/// The label of an action event with no mnemonic.
const NO_MNEMONIC: &str = "(no mnemonic)";

/// Returns the index of the one action event that occupies the window of a component. Two candidates mean that the
/// window is not evidence, so the function refuses them.
fn action_in_the_same_window(profile: &Profile, component: &CriticalPathComponent) -> Option<usize> {
    let near = |a: i64, b: i64| a - b <= COMPONENT_WINDOW_SLACK && b - a <= COMPONENT_WINDOW_SLACK;
    let mut found = profile
        .actions
        .iter()
        .enumerate()
        .filter(|(_, action)| near(action.start_micros, component.start_micros) && near(action.end_micros(), component.end_micros()));
    match (found.next(), found.next()) {
        (Some((index, _)), None) => Some(index),
        _ => None,
    }
}

/// Returns the mnemonic of that action, when it has one. An action event with an empty mnemonic does not help to
/// attribute the critical path, so it reads as not found.
fn mnemonic_of_the_action_in_the_same_window<'a>(profile: &'a Profile, component: &CriticalPathComponent) -> Option<&'a str> {
    action_in_the_same_window(profile, component)
        .map(|index| profile.actions[index].mnemonic.as_str())
        .filter(|mnemonic| !mnemonic.is_empty())
}

#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub(crate) struct CriticalPathRow {
    pub(crate) name: String,
    pub(crate) total_micros: i64,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub(crate) struct MnemonicRow {
    pub(crate) mnemonic: String,
    pub(crate) count: usize,
    pub(crate) total_micros: i64,
    pub(crate) critical_path_micros: i64,
    pub(crate) critical_path_share: f64,
}

/// One `operationName` across each joined file.
///
/// Two duration columns on purpose. `total_micros` is the wall time under that name, so it counts the time of a parent
/// again in its children. For example, the fragment root `assemble distribution` is directly above its own child
/// `build ide`, with almost the same figure. `self_micros` is the same total minus the direct children, the column for
/// "where did the time go".
///
/// Neither column sums to the build, and `self_micros` only looks as if it did. It adds up over nesting and not over
/// concurrency. A fragment runs its phases in parallel, so two spans that overlap both add their whole self time. The
/// first cold run measured 162.31 s of self time against 110.60 s of root-span wall clock. The printed legend states
/// it.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct SpanRow {
    pub(crate) name: String,
    pub(crate) count: usize,
    pub(crate) total_micros: i64,
    pub(crate) self_micros: i64,
    pub(crate) max_micros: i64,
    /// How many of those spans the producer marked failed. A failed run still writes its span file, and a phase that is
    /// fast because it stopped looks like a phase that is fast.
    pub(crate) errors: usize,
}

/// The joined actions of one mnemonic, split into the time in the tool that they ran and the time outside it.
///
/// An action event is wider than the work of its tool, and the gap has two ends with different causes and fixes:
///
/// - `pre_main_micros` is `span_start - action_start`: all before the root span of the tool opens. That is the sandbox,
///   the staged inputs, the JVM launch, the class loading and the way to `main`. A persistent worker or a `_deploy.jar`
///   tool removes the launch and the class loading, and a sandbox change removes the staging.
/// - `post_span_micros` is `action_end - span_end`: all after the root span closes. That is the declared outputs, written,
///   hashed and moved out of the sandbox. The shape of the declared tree changes it.
///
/// Per action the three columns are exact and complete: `pre-main + in tool + post-span` is the wall clock of that action.
/// Summed per mnemonic they are not a share of the build: the actions of one mnemonic run in parallel. Only
/// `action_micros` compares with the `total` of the mnemonic table, and then only for the joined subset of this row.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct EnvelopeRow {
    pub(crate) mnemonic: String,
    /// How many actions of that mnemonic have a span file that this build produced. The other columns are over those
    /// actions only.
    pub(crate) joined: usize,
    pub(crate) action_micros: i64,
    pub(crate) in_tool_micros: i64,
    pub(crate) pre_main_micros: i64,
    pub(crate) post_span_micros: i64,
    /// How many of those actions had a root span outside the window of their action. For each of them, one of the two
    /// figures was negative, and the summary clamped it, see [`envelopes`].
    pub(crate) skewed: usize,
    /// What the own sub-phase events of Bazel state about the time outside the tool, summed over the joined actions that
    /// carried each phase. It is last and nested, so a reader of the flat columns above sees no change.
    pub(crate) phase_totals: PhaseTotals,
}

/// One sub-phase summed over the joined actions of a mnemonic.
///
/// `actions` is the count that the sum is over, and it keeps the total readable. In a worker-strategy build, 12 of 1
/// 501 actions are sandboxed. A `staging` figure over those 12 is not a figure over the 1 501. `actions == 0` means
/// that no joined action of the mnemonic carried the phase.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct PhaseTotal {
    pub(crate) micros: i64,
    pub(crate) actions: usize,
}

impl PhaseTotal {
    const fn plus(self, phase: PhaseMicros) -> Self {
        if !phase.measured {
            return self;
        }
        Self {
            micros: self.micros + phase.micros,
            actions: self.actions + 1,
        }
    }
}

/// The four sub-phases of the joined actions of a mnemonic.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct PhaseTotals {
    pub(crate) prepare: PhaseTotal,
    pub(crate) input_staging: PhaseTotal,
    pub(crate) jvm_launch: PhaseTotal,
    pub(crate) check_outputs: PhaseTotal,
}

/// The same four sub-phases for one action.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct ActionPhases {
    pub(crate) prepare: PhaseMicros,
    pub(crate) input_staging: PhaseMicros,
    pub(crate) jvm_launch: PhaseMicros,
    pub(crate) check_outputs: PhaseMicros,
}

/// The envelope split of one action on the critical path.
///
/// The total of a mnemonic states how much work of that kind the build did. Only the critical path states whether less
/// of it makes the build shorter. So a pre-main figure in the rows per action becomes an argument for a worker.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct ActionEnvelopeRow {
    pub(crate) mnemonic: String,
    pub(crate) target: String,
    pub(crate) output: String,
    /// The critical-path component of this action, found by the two tiers of the mnemonic attribution. Tier one is an
    /// exact progress-message match of exactly one action. Tier two is the one action in the window of the component.
    /// It is not equal to `action_micros`, because the component of Bazel also covers the scheduling around the action.
    pub(crate) critical_path_micros: i64,
    pub(crate) action_micros: i64,
    pub(crate) in_tool_micros: i64,
    pub(crate) pre_main_micros: i64,
    pub(crate) post_span_micros: i64,
    pub(crate) skewed: bool,
    pub(crate) phases: ActionPhases,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct ProfileSummary {
    pub(crate) file: String,
    pub(crate) bazel_version: String,
    pub(crate) build_id: String,
    pub(crate) date: String,
    pub(crate) wall_clock_micros: i64,
    pub(crate) action_events: usize,
    pub(crate) critical_path_micros: i64,
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize)]
pub(crate) struct SpanFileCounts {
    pub(crate) found: usize,
    pub(crate) joined: usize,
    pub(crate) unjoined: usize,
}

/// All that the summary prints and `--json` writes.
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub(crate) struct Report {
    pub(crate) profile: ProfileSummary,
    pub(crate) trace_id: String,
    pub(crate) spans_root: String,
    pub(crate) span_files: SpanFileCounts,
    pub(crate) critical_path_unattributed: Vec<CriticalPathRow>,
    pub(crate) mnemonics: Vec<MnemonicRow>,
    #[serde(rename = "span_names")]
    pub(crate) spans: Vec<SpanRow>,
    pub(crate) envelope: Vec<EnvelopeRow>,
    pub(crate) critical_path_envelope: Vec<ActionEnvelopeRow>,
    pub(crate) unjoined: Vec<UnjoinedFile>,
    pub(crate) merged_trace: String,
}

/// Turns the joined build into the tables that answer "where did the time go".
///
/// Per mnemonic: how many actions ran, how much wall clock they took in total, and how much of the critical path they
/// hold. Only the last states whether faster actions make the build shorter.
///
/// Per span name: the phase split in the instrumented actions. Only the spans of joined files count: a file with no
/// action event in this profile belongs to another build.
///
/// Per mnemonic again, the other way round, see [`envelopes`]: how much of the window of each action was not the tool.
pub(crate) fn summarize(profile: &Profile, matches: &[Joined], misses: Vec<UnjoinedFile>, spans_root: &str, found: usize) -> Report {
    let mut summary = Report {
        profile: ProfileSummary {
            file: profile.file.clone(),
            bazel_version: profile.header.bazel_version.clone(),
            build_id: profile.header.build_id.clone(),
            date: profile.header.date.clone(),
            wall_clock_micros: profile.wall_clock_micros,
            action_events: profile.actions.len(),
            critical_path_micros: 0,
        },
        trace_id: build_trace_id(&profile.header),
        spans_root: spans_root.to_owned(),
        span_files: SpanFileCounts {
            found,
            joined: matches.len(),
            unjoined: misses.len(),
        },
        unjoined: misses,
        ..Report::default()
    };

    // The critical path, attributed to a mnemonic in two tiers, never by a guess.
    //
    // The name of a component is the progress message of the action in `action '...'`, and the action events carry the
    // same message. So the name is unwrapped and looked up: tier one, exact. Tier two is the window. It is for the
    // components that Bazel names in another way than the action, such as `runfiles for //label` against a
    // `RunfilesTree` event. A component and its action agree on start and end within a millisecond.
    //
    // All other components are actions that this build did not run. An action cache hit writes no `action processing`
    // event, so its mnemonic is not in the profile. The first word of the progress message would invent one: `action
    // 'Creating symlink external/...'` would read as a mnemonic `Creating`. Those components count together in one row
    // and are listed one by one in `--json`.
    let mut by_name: HashMap<&str, &str> = HashMap::with_capacity(profile.actions.len());
    // The same lookup narrowed to a single action. A mnemonic is shared by each action of its kind, and an envelope
    // belongs to one action. So a progress message of two actions places the time of the component on a mnemonic but on
    // no action.
    let mut indices_by_name: HashMap<&str, Vec<usize>> = HashMap::with_capacity(profile.actions.len());
    for (index, action) in profile.actions.iter().enumerate() {
        by_name.insert(&action.name, &action.mnemonic);
        indices_by_name.entry(&action.name).or_default().push(index);
    }
    // Keyed by primary output, the key of the span join: a build guarantees that two actions cannot produce the same
    // output.
    let mut critical_by_output: HashMap<&str, i64> = HashMap::new();
    let mut critical_by_mnemonic: HashMap<&str, i64> = HashMap::new();
    for component in &profile.critical_path {
        summary.profile.critical_path_micros += component.duration_micros;
        let message = component.name.strip_prefix("action '").unwrap_or(&component.name);
        let message = message.strip_suffix('\'').unwrap_or(message);
        let mnemonic = by_name
            .get(message)
            .copied()
            .filter(|mnemonic| !mnemonic.is_empty())
            .or_else(|| mnemonic_of_the_action_in_the_same_window(profile, component));
        let mnemonic = mnemonic.unwrap_or_else(|| {
            summary.critical_path_unattributed.push(CriticalPathRow {
                name: component.name.clone(),
                total_micros: component.duration_micros,
            });
            CACHED_ELSEWHERE
        });
        *critical_by_mnemonic.entry(mnemonic).or_default() += component.duration_micros;
        // The same two tiers, resolved to the action and not to its mnemonic, with a refusal of ambiguity at both. The
        // table per action reads as "this action, on the critical path". A row on the wrong action of the right kind is
        // exactly the mistake that decision 2026-10-01-every-dist-tool-is-a-rust-binary is about.
        let placed = match indices_by_name.get(message).map(Vec::as_slice) {
            Some([index]) => Some(*index),
            None | Some([]) => action_in_the_same_window(profile, component),
            Some(_) => None,
        };
        if let Some(index) = placed
            && !profile.actions[index].primary_output.is_empty()
        {
            *critical_by_output.entry(&profile.actions[index].primary_output).or_default() += component.duration_micros;
        }
    }

    let mut counts: HashMap<&str, usize> = HashMap::new();
    let mut totals: HashMap<&str, i64> = HashMap::new();
    for action in &profile.actions {
        let mnemonic = if action.mnemonic.is_empty() {
            NO_MNEMONIC
        } else {
            &action.mnemonic
        };
        *counts.entry(mnemonic).or_default() += 1;
        *totals.entry(mnemonic).or_default() += action.duration_micros;
    }
    #[expect(clippy::iter_over_hash_type, reason = "the loop only inserts the missing keys")]
    for mnemonic in critical_by_mnemonic.keys() {
        counts.entry(mnemonic).or_default();
    }
    let critical_total = summary.profile.critical_path_micros;
    summary.mnemonics = counts
        .iter()
        .map(|(mnemonic, count)| {
            let critical = critical_by_mnemonic.get(mnemonic).copied().unwrap_or_default();
            MnemonicRow {
                mnemonic: (*mnemonic).to_owned(),
                count: *count,
                total_micros: totals.get(mnemonic).copied().unwrap_or_default(),
                critical_path_micros: critical,
                critical_path_share: if critical_total > 0 {
                    critical as f64 / critical_total as f64
                } else {
                    0.0
                },
            }
        })
        .collect();
    summary
        .mnemonics
        .sort_by(|a, b| b.total_micros.cmp(&a.total_micros).then_with(|| a.mnemonic.cmp(&b.mnemonic)));

    let mut rows: HashMap<&str, SpanRow> = HashMap::new();
    for joined in matches {
        // Per file, because a span id is unique in one file only. The ids come from the generator of the producer, and
        // the files of two actions are two independent traces.
        let mut child_duration: HashMap<&str, i64> = HashMap::new();
        for span in &joined.file.spans {
            let parent = span.parent_span_id();
            if !parent.is_empty() {
                *child_duration.entry(parent).or_default() += span.duration;
            }
        }
        for span in &joined.file.spans {
            let row = rows.entry(&span.operation_name).or_insert_with(|| SpanRow {
                name: span.operation_name.clone(),
                ..SpanRow::default()
            });
            row.count += 1;
            row.total_micros += span.duration;
            // Clamped at zero. The children of one span can overlap each other or run past it, so their sum has no
            // bound in the duration of the parent. A negative self time would be an artifact.
            let children = child_duration.get(span.span_id.as_str()).copied().unwrap_or_default();
            row.self_micros += (span.duration - children).max(0);
            row.max_micros = row.max_micros.max(span.duration);
            if span.failed() {
                row.errors += 1;
            }
        }
    }
    summary.spans = rows.into_values().collect();
    summary
        .spans
        .sort_by(|a, b| b.total_micros.cmp(&a.total_micros).then_with(|| a.name.cmp(&b.name)));

    (summary.envelope, summary.critical_path_envelope) = envelopes(profile, matches, &critical_by_output);
    summary
}

/// Returns the child process minus the work that the tool reported inside it. The rest is the JVM start and class
/// loading before the first span opens, plus the shutdown after the last span closes.
///
/// The figure is derived and not measured, and it refuses two cases, and does not print a number that it cannot
/// support:
///
/// - Bazel writes no `subprocess.run` under the `local` strategy. This covers `no-sandbox` and the worker strategy,
///   which 1 501 of the 1 513 executed actions of the reference build used. There is nothing to subtract from. A zero
///   would read as "the JVM started at once".
/// - A root span longer than the process that ran it is not a negative launch. It is two facts about different
///   intervals: a span file joined through the slack from a run whose clock disagrees.
pub(crate) fn jvm_launch(subprocess: PhaseMicros, in_tool_micros: i64) -> PhaseMicros {
    if !subprocess.measured {
        return PhaseMicros::default();
    }
    let launch = subprocess.micros - in_tool_micros;
    if launch < 0 {
        return PhaseMicros::default();
    }
    PhaseMicros::measured(launch)
}

/// Returns the pre-main and post-span split of each joined action: per mnemonic, and one row per action on the critical
/// path.
///
/// Only joined files count, as in the table per span. An unjoined file has no action event in this profile to measure
/// against: a cache hit leaves the file of the previous run in place. So the split comes from `matches` and not from
/// the span files.
///
/// Clock skew is clamped and counted. The join accepts a root span that starts up to the slack outside the window of
/// its action. So `span_start - action_start` can be negative. That would read as a tool that starts before the action
/// that runs it. That is a disagreement of two clocks and not a measurement. So the figure is clamped at zero, and the
/// action counts in the `skewed` column. A clamped action is the one case where the three columns do not add up to its
/// window.
pub(crate) fn envelopes(
    profile: &Profile,
    matches: &[Joined],
    critical_by_output: &HashMap<&str, i64>,
) -> (Vec<EnvelopeRow>, Vec<ActionEnvelopeRow>) {
    let anchor = profile.start_epoch_micros();
    let mut rows: HashMap<&str, EnvelopeRow> = HashMap::new();
    let mut critical = Vec::new();
    for joined in matches {
        // The join refuses a file whose span tree does not close, so each joined file has a root.
        let Some(root) = joined.file.root() else {
            continue;
        };
        let action = &joined.action;
        let start = root.start_time - anchor;
        let end = start + root.duration;
        let pre = start - action.start_micros;
        let post = action.end_micros() - end;
        let skewed = pre < 0 || post < 0;
        let (pre, post) = (pre.max(0), post.max(0));

        let phases = ActionPhases {
            prepare: action.prepare,
            input_staging: action.input_staging,
            jvm_launch: jvm_launch(action.subprocess, root.duration),
            check_outputs: action.check_outputs,
        };

        let mnemonic = if action.mnemonic.is_empty() {
            NO_MNEMONIC
        } else {
            &action.mnemonic
        };
        let row = rows.entry(mnemonic).or_insert_with(|| EnvelopeRow {
            mnemonic: mnemonic.to_owned(),
            ..EnvelopeRow::default()
        });
        row.joined += 1;
        row.action_micros += action.duration_micros;
        row.in_tool_micros += root.duration;
        row.pre_main_micros += pre;
        row.post_span_micros += post;
        if skewed {
            row.skewed += 1;
        }
        row.phase_totals.prepare = row.phase_totals.prepare.plus(phases.prepare);
        row.phase_totals.input_staging = row.phase_totals.input_staging.plus(phases.input_staging);
        row.phase_totals.jvm_launch = row.phase_totals.jvm_launch.plus(phases.jvm_launch);
        row.phase_totals.check_outputs = row.phase_totals.check_outputs.plus(phases.check_outputs);

        let on_path = critical_by_output.get(action.primary_output.as_str()).copied().unwrap_or_default();
        if on_path != 0 {
            critical.push(ActionEnvelopeRow {
                mnemonic: mnemonic.to_owned(),
                target: action.target.clone(),
                output: action.primary_output.clone(),
                critical_path_micros: on_path,
                action_micros: action.duration_micros,
                in_tool_micros: root.duration,
                pre_main_micros: pre,
                post_span_micros: post,
                skewed,
                phases,
            });
        }
    }

    let mut envelope: Vec<EnvelopeRow> = rows.into_values().collect();
    // Sorted by the envelope and not by the action total, because the table is about the envelope. The mnemonic at the
    // top has the most time to win outside its tool.
    envelope.sort_by(|a, b| {
        (b.pre_main_micros + b.post_span_micros)
            .cmp(&(a.pre_main_micros + a.post_span_micros))
            .then_with(|| a.mnemonic.cmp(&b.mnemonic))
    });
    critical.sort_by(|a, b| {
        b.critical_path_micros
            .cmp(&a.critical_path_micros)
            .then_with(|| a.output.cmp(&b.output))
    });
    (envelope, critical)
}

/// The legend of both sub-phase blocks. It names the profile event of each column, because two column headers shorten
/// an event name of Bazel and the third is not an event. It also states the end of the envelope of each column.
const PHASE_LEGEND: &str = "  from Bazel's own events: prepare is action.prepare (deleting the previous outputs) and \
                            staging is sandbox.createFileSystem (the input tree), both inside pre-main; hashing is \
                            checkOutputs, inside post-span; jvm+class is subprocess.run minus the tool's own span, so it \
                            straddles the two";

/// The line instead of a table of dashes. A reader who expects the four columns and gets none needs to know that the
/// cause is the profile and not the build.
const NO_PHASES_IN_PROFILE: &str = "  the profile carries none of Bazel's own sub-phase events, so what pre-main and \
                                    post-span went on cannot be broken down; re-run the measuring build with \
                                    --noslim_profile";

/// Writes the summary. The column layout is fixed, so that the output of two runs compares by bytes.
pub(crate) fn render_summary(out: &mut String, summary: &Report, scanned: Duration) -> fmt::Result {
    let profile = &summary.profile;
    writeln!(out, "Bazel profile {}", profile.file)?;
    writeln!(
        out,
        "  {}, build {}, started {}",
        profile.bazel_version, profile.build_id, profile.date
    )?;
    writeln!(
        out,
        "  {} of wall clock, {} action events, {} on the critical path",
        seconds(profile.wall_clock_micros),
        profile.action_events,
        seconds(profile.critical_path_micros)
    )?;
    writeln!(
        out,
        "Span files under {}: {} found, {} joined, {} unjoined (scanned in {})",
        summary.spans_root,
        summary.span_files.found,
        summary.span_files.joined,
        summary.span_files.unjoined,
        format_duration(scanned)
    )?;
    let failed: usize = summary.spans.iter().map(|row| row.errors).sum();
    if failed != 0 {
        // A failed run writes its span file too. This line states that the figures below are of a build that did not
        // work, not of a quick build.
        writeln!(
            out,
            "  {failed} of the joined spans are marked failed; their phase times are of a run that gave up"
        )?;
    }

    writeln!(out)?;
    writeln!(
        out,
        "mnemonic                                         count      total  crit path   share"
    )?;
    for row in &summary.mnemonics {
        writeln!(
            out,
            "{:<46} {:>7} {:>10} {:>10} {:>6.1}%",
            row.mnemonic,
            row.count,
            seconds(row.total_micros),
            seconds(row.critical_path_micros),
            100.0 * row.critical_path_share
        )?;
    }

    writeln!(out)?;
    writeln!(
        out,
        "span                                             count      total       self        max  failed"
    )?;
    for row in &summary.spans {
        writeln!(
            out,
            "{:<46} {:>7} {:>10} {:>10} {:>10} {:>7}",
            row.name,
            row.count,
            seconds(row.total_micros),
            seconds(row.self_micros),
            seconds(row.max_micros),
            row.errors
        )?;
    }
    if summary.spans.is_empty() {
        writeln!(
            out,
            "{}",
            dim("  no joined span file holds a span; nothing was instrumented in this build")
        )?;
    } else {
        // An earlier text promised that `self` "sums to the build once". The first cold run gave 162.31 s of self time
        // against 110.60 s of root-span time, and the tool printed that overstatement itself.
        writeln!(
            out,
            "{}",
            dim(
                "  total counts a phase's children inside it, self does not; but phases inside one action run \
                 concurrently, so neither column sums to the build"
            )
        )?;
    }

    if !summary.envelope.is_empty() {
        writeln!(out)?;
        writeln!(
            out,
            "envelope, joined actions only                    joined     action   pre-main  post-span    in tool  skewed"
        )?;
        for row in &summary.envelope {
            writeln!(
                out,
                "{:<46} {:>7} {:>10} {:>10} {:>10} {:>10} {:>7}",
                row.mnemonic,
                row.joined,
                seconds(row.action_micros),
                seconds(row.pre_main_micros),
                seconds(row.post_span_micros),
                seconds(row.in_tool_micros),
                row.skewed
            )?;
        }
        // Per action the three columns add up exactly. Per mnemonic they are totals over concurrent actions and no share
        // of anything.
        writeln!(
            out,
            "{}",
            dim(
                "  pre-main is the sandbox, the staged inputs and the JVM launch before the tool's first span; \
                 post-span is its declared outputs being written and moved out"
            )
        )?;
        writeln!(
            out,
            "{}",
            dim(
                "  per action pre-main + in tool + post-span is exactly that action's wall clock; summed per \
                 mnemonic they are totals over concurrent actions, so no column here sums to the build"
            )
        )?;
        render_phase_totals(out, &summary.envelope)?;
    }

    if !summary.critical_path_envelope.is_empty() {
        writeln!(out)?;
        // The label is last in this table only, because its first column has no bound. The primary output of a fragment
        // is fifty characters long. A `{:<46}` column that overflows moves each number of the row.
        writeln!(out, "crit path     action   pre-main  post-span    in tool  critical-path action")?;
        for row in &summary.critical_path_envelope {
            writeln!(
                out,
                "{:>9} {:>10} {:>10} {:>10} {:>10}  {} {}",
                seconds(row.critical_path_micros),
                seconds(row.action_micros),
                seconds(row.pre_main_micros),
                seconds(row.post_span_micros),
                seconds(row.in_tool_micros),
                row.mnemonic,
                base_name(&row.output)
            )?;
        }
        writeln!(
            out,
            "{}",
            dim(
                "  these actions are the build's length: time removed here shortens it, and time removed from a \
                 mnemonic above may not"
            )
        )?;

        if any_action_phase_measured(&summary.critical_path_envelope) {
            writeln!(out)?;
            // The same rows in the same order, so the two blocks read as one wide table that would not fit.
            writeln!(out, "  prepare    staging  jvm+class    hashing  same actions, in the same order")?;
            for row in &summary.critical_path_envelope {
                writeln!(
                    out,
                    "{:>9} {:>10} {:>10} {:>10}  {} {}",
                    phase_seconds(row.phases.prepare),
                    phase_seconds(row.phases.input_staging),
                    phase_seconds(row.phases.jvm_launch),
                    phase_seconds(row.phases.check_outputs),
                    row.mnemonic,
                    base_name(&row.output)
                )?;
            }
            writeln!(out, "{}", dim(PHASE_LEGEND))?;
        }
    }

    if !summary.critical_path_unattributed.is_empty() {
        writeln!(out)?;
        writeln!(
            out,
            "{CACHED_ELSEWHERE}: {} components, listed in --json",
            summary.critical_path_unattributed.len()
        )?;
    }

    if !summary.unjoined.is_empty() {
        writeln!(out)?;
        writeln!(out, "Unjoined span files: {}", summary.unjoined.len())?;
        for miss in &summary.unjoined {
            writeln!(out, "  {}\n    {}", miss.file, dim(&miss.reason))?;
        }
    }
    Ok(())
}

/// Returns one sub-phase of one action as seconds, or a dash when the profile did not carry that phase. An unmeasured
/// phase printed as `0.00s` would be a claim, and a wrong one.
fn phase_seconds(phase: PhaseMicros) -> String {
    if phase.measured { seconds(phase.micros) } else { "-".to_owned() }
}

/// Returns the sub-phase total of a mnemonic as seconds, with a `*` when only some of the joined actions of the row
/// carried the phase. In the reference build, 12 of 1 513 executed actions were sandboxed. So a `staging` total on a
/// row with 1 501 joined actions is a figure over twelve of them. `--json` has the exact count.
fn phase_total_seconds(total: PhaseTotal, joined: usize) -> String {
    if total.actions == 0 {
        "-".to_owned()
    } else if total.actions != joined {
        format!("{}*", seconds(total.micros))
    } else {
        seconds(total.micros)
    }
}

fn any_phase_measured(rows: &[EnvelopeRow]) -> bool {
    rows.iter().any(|row| {
        let totals = &row.phase_totals;
        [totals.prepare, totals.input_staging, totals.jvm_launch, totals.check_outputs]
            .iter()
            .any(|total| total.actions != 0)
    })
}

fn any_action_phase_measured(rows: &[ActionEnvelopeRow]) -> bool {
    rows.iter().any(|row| {
        let phases = &row.phases;
        [phases.prepare, phases.input_staging, phases.jvm_launch, phases.check_outputs]
            .iter()
            .any(|phase| phase.measured)
    })
}

/// Writes the sub-phase block below the envelope table per mnemonic. It is a block of its own and not four more
/// columns. Nine numeric columns behind a mnemonic of 46 characters would wrap in a terminal.
fn render_phase_totals(out: &mut String, rows: &[EnvelopeRow]) -> fmt::Result {
    writeln!(out)?;
    if !any_phase_measured(rows) {
        writeln!(out, "{}", dim(NO_PHASES_IN_PROFILE))?;
        return Ok(());
    }
    writeln!(
        out,
        "inside that envelope, from Bazel's own phases       prepare    staging  jvm+class    hashing"
    )?;
    for row in rows {
        let totals = &row.phase_totals;
        writeln!(
            out,
            "{:<46} {:>10} {:>10} {:>10} {:>10}",
            row.mnemonic,
            phase_total_seconds(totals.prepare, row.joined),
            phase_total_seconds(totals.input_staging, row.joined),
            phase_total_seconds(totals.jvm_launch, row.joined),
            phase_total_seconds(totals.check_outputs, row.joined)
        )?;
    }
    writeln!(out, "{}", dim(PHASE_LEGEND))?;
    writeln!(
        out,
        "{}",
        dim(
            "  a `-` is a phase this profile did not carry, never a phase that cost nothing; a `*` is a total over \
             only some of the row's joined actions, counted exactly in --json"
        )
    )?;
    Ok(())
}

/// Returns microseconds as seconds, the unit of each figure in `dist-measurements.md`.
pub(crate) fn seconds(micros: i64) -> String {
    format!("{:.2}s", micros as f64 / 1e6)
}

/// Returns a duration rounded to milliseconds, as text such as `0s`, `12ms`, `1.5s` or `1h0m2s`. Under one second the
/// unit is `ms`. From one second on, the seconds carry a fraction without trailing zeros. Minutes show when the
/// duration is one minute or more, and hours when it is one hour or more.
fn format_duration(duration: Duration) -> String {
    let millis = (duration.as_nanos() + 500_000) / 1_000_000;
    if millis == 0 {
        return "0s".to_owned();
    }
    if millis < 1000 {
        return format!("{millis}ms");
    }
    let (hours, rest) = (millis / 3_600_000, millis % 3_600_000);
    let (minutes, rest) = (rest / 60_000, rest % 60_000);
    let (whole, fraction) = (rest / 1000, rest % 1000);
    let mut text = String::new();
    if hours > 0 {
        let _ = write!(text, "{hours}h");
    }
    if hours > 0 || minutes > 0 {
        let _ = write!(text, "{minutes}m");
    }
    let _ = write!(text, "{whole}");
    if fraction > 0 {
        let digits = format!("{fraction:03}");
        let _ = write!(text, ".{}", digits.trim_end_matches('0'));
    }
    text.push('s');
    text
}

static IS_TERMINAL: LazyLock<bool> = LazyLock::new(|| std::io::stdout().is_terminal());

/// Returns the text in the dim style of the terminal, or unchanged when stdout is not a terminal.
pub(crate) fn dim(text: &str) -> String {
    if *IS_TERMINAL {
        format!("\x1b[2m{text}\x1b[0m")
    } else {
        text.to_owned()
    }
}
