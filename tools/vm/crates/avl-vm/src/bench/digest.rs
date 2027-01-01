//! The text digest of a summary, about 40 lines. It is advisory and can change; `summary.json` is the stable half.

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::time::SystemTime;

use jiff::Timestamp;
use jiff::tz::TimeZone;

use super::arm::ArmKind;
use super::memory::{MEMORY_ALL, MEMORY_METRICS, PROCESS_METRICS};
use super::profile::{FrameSamples, ProfileEvent, ProfileScope};
use super::record::{
    CARGO_SYNC_LOG_MS, CARGO_SYNC_STARTED, CLASS_ANCHORS, CLASS_EDT_TIME, CLASS_REQUESTS, CLASS_TIME, CLASSES_HIDDEN, CLASSES_JAR,
    CLASSES_JDK, CLASSES_NAMED, CLASSES_PLATFORM, CLASSES_PLUGINS, CREATE_CONTENT_PREFIX, EDITOR_HIGHLIGHTED, EDITOR_LOADED,
    EMPTY_STATE_BUILT, EMPTY_STATE_PREFIX, EMPTY_STATE_SPANS, END_SPANS, FIND_DIALOG_SPAN, FIND_DIRECTORY_PREFIX, FIND_IN_DIRECTORY,
    FIND_IN_FILES, FIND_IN_FILES_END, FIND_SEARCH_PREFIX, FRAME_BECAME_INTERACTIVE, FRAME_BECAME_VISIBLE, JVM_LOADING_TIME,
    JVM_PROCESS_START, MODAL_SPANS, OPEN_EDITOR_PAINT, OPEN_FRAME, OPEN_HIGHLIGHTED, PLATFORM_SPANS, PLUGIN_CLASSES, PLUGIN_LOG_STACK_MS,
    PLUGIN_LOG_WRITE_MS, TOTAL_DURATION, WELCOME_BECAME_VISIBLE, WELCOME_SPANS, edt_at, named_at, span_end,
};
use super::session::SUMMARY_FILE;
use super::summary::{ArmSummary, Summary};

/// The width of the metric name column.
pub(crate) const NAME_WIDTH: usize = 60;
/// The width of one number column.
pub(crate) const NUMBER_WIDTH: usize = 7;
/// The frames of the EDT block of the profile.
const PROFILE_FRAMES: usize = 10;
/// The frames of the trigger block of the profile.
const TRIGGER_FRAMES: usize = 5;
/// The longest frame name in the profile block.
const FRAME_WIDTH: usize = 100;

/// The metrics of the first block, in order.
const EVENT_METRICS: [&str; 9] = [
    WELCOME_BECAME_VISIBLE,
    FRAME_BECAME_VISIBLE,
    FRAME_BECAME_INTERACTIVE,
    TOTAL_DURATION,
    JVM_LOADING_TIME,
    JVM_PROCESS_START,
    CLASS_REQUESTS,
    CLASS_TIME,
    CLASS_EDT_TIME,
];

/// The metrics of the class block, in order. The rows of [`named_at`] follow them.
const CLASS_METRICS: [&str; 7] = [
    CLASSES_NAMED,
    CLASSES_HIDDEN,
    CLASSES_JDK,
    CLASSES_JAR,
    CLASSES_PLATFORM,
    CLASSES_PLUGINS,
    PLUGIN_CLASSES,
];

/// The metrics of the cost of `plugin-classes.txt`, which the IDE measures itself. Only a v2 log with its trailer has
/// them.
const PLUGIN_LOG_METRICS: [&str; 2] = [PLUGIN_LOG_WRITE_MS, PLUGIN_LOG_STACK_MS];

/// The metrics of the second project, in order.
const OPEN_METRICS: [&str; 3] = [OPEN_FRAME, OPEN_EDITOR_PAINT, OPEN_HIGHLIGHTED];

/// Renders the digest.
pub(crate) fn render(summary: &Summary) -> String {
    let arms: Vec<&ArmSummary> = summary.arms.values().collect();
    let mut text = String::new();
    let commit = short(&summary.git.commit);
    let dirty = if summary.git.dirty { " (dirty)" } else { "" };
    let start = if summary.cold { "cold" } else { "warm" };
    let max_load = summary.max_load.map_or_default(|load| format!(", max load {load}"));
    let modules = match summary.additional_modules.len() {
        0 => String::new(),
        count => format!(", with {count} additional modules"),
    };
    let _ = writeln!(
        text,
        "vm bench {}: {} at {commit}{dirty}, {start}, hold {} ms{max_load}{modules}",
        summary.command, summary.target, summary.hold_ms
    );
    let digest = short(&summary.dist_digest);
    let _ = writeln!(text, "dist {digest} staged at {}", summary.generation);
    if let Some(project) = &summary.project {
        match &summary.project_file {
            Some(file) => {
                let _ = writeln!(text, "project: {project}, prime file {file}");
            }
            None => {
                let _ = writeln!(text, "project: {project}");
            }
        }
    }
    header(&mut text, summary, &arms);

    let mut missing = Vec::new();
    let measured = arms.iter().any(|arm| arm.valid_runs > 0);
    for (title, rows) in metric_groups(&arms) {
        let (present, absent) = present_rows(rows, &arms);
        if measured {
            missing.extend(absent);
        }
        write_group(&mut text, title, &present, |metric| cells(summary, &arms, metric));
    }
    if !missing.is_empty() {
        let _ = writeln!(text, "not measured: {}", missing.join(", "));
    }
    if let Some(note) = &summary.delta_note {
        let _ = writeln!(text, "{note}");
    }
    failures(&mut text, &arms);
    for arm in &arms {
        profile(&mut text, arm, summary.profile_event);
    }
    load(&mut text, &arms);
    for warning in &summary.warnings {
        let _ = writeln!(text, "warning: {warning}");
    }
    let _ = write!(text, "session: {}  summary: {}/{SUMMARY_FILE}", summary.session, summary.session);
    text
}

fn header(text: &mut String, summary: &Summary, arms: &[&ArmSummary]) {
    let mut first = format!("{:<NAME_WIDTH$}", "");
    let mut second = Vec::new();
    for arm in arms {
        let title = format!("{} {}/{} valid", arm.arm.label(), arm.valid_runs, arm.runs.len());
        let _ = write!(first, " {title:>width$}", width = NUMBER_WIDTH * 3 + 2);
        second.extend(["median", "min", "max"].map(str::to_owned));
    }
    if !summary.delta.is_empty() {
        let _ = write!(first, " {:>NUMBER_WIDTH$}", "delta");
        second.push("B-A".to_owned());
    }
    let _ = writeln!(text, "{}", first.trim_end());
    let _ = writeln!(text, "{}", table_line("metric (ms or count)", &second));
}

/// The metric groups of a table over `arms`, in order: a title and its rows. The editor needs the project
/// arm or the loaded-editor arm, the
/// welcome spans need an arm with the non-modal welcome screen, the modal spans need the modal arm, the find-in-files
/// group needs the find-in-files arm, and the second project needs the open-project arm. The project arm finds its editor spans in the platform spans. The class group
/// holds a row of [`named_at`] only for an anchor that an arm has. The cost of the plugin class log needs an arm with
/// the metric, so a log without the trailer adds no `not measured` row. The memory groups need an arm with a memory
/// sample, so a session from before the sample adds no such row. The span ends are on the clock of the anchors.
pub(crate) fn metric_groups(arms: &[&ArmSummary]) -> Vec<(&'static str, Vec<String>)> {
    let mut classes = CLASS_METRICS.map(str::to_owned).to_vec();
    classes.extend(
        CLASS_ANCHORS
            .iter()
            .flat_map(|anchor| [named_at(anchor), edt_at(anchor)])
            .filter(|metric| arms.iter().any(|arm| arm.summary.contains_key(metric))),
    );
    let mut groups = vec![
        ("events and report", EVENT_METRICS.map(str::to_owned).to_vec()),
        ("classes", classes),
    ];
    if arms
        .iter()
        .any(|arm| PLUGIN_LOG_METRICS.iter().any(|metric| arm.summary.contains_key(*metric)))
    {
        groups.push((
            "plugin class log cost (measured by the IDE)",
            PLUGIN_LOG_METRICS.map(str::to_owned).to_vec(),
        ));
    }
    if arms.iter().any(|arm| arm.summary.contains_key(MEMORY_ALL)) {
        groups.push(("memory at the gate (MB)", MEMORY_METRICS.map(str::to_owned).to_vec()));
        groups.push(("processes at the gate (count)", PROCESS_METRICS.map(str::to_owned).to_vec()));
    }
    if arms.iter().any(|arm| arm.arm.kind.restores_editor()) {
        groups.push(("editor", vec![EDITOR_LOADED.to_owned(), EDITOR_HIGHLIGHTED.to_owned()]));
    }
    if arms.iter().any(|arm| arm.arm.kind == ArmKind::EmptyEditor) {
        groups.push(("empty-state composer", empty_state_rows(arms)));
    }
    if arms.iter().any(|arm| arm.arm.kind == ArmKind::CargoSync) {
        groups.push(("cargo sync", vec![CARGO_SYNC_STARTED.to_owned(), CARGO_SYNC_LOG_MS.to_owned()]));
    }
    if arms.iter().any(|arm| arm.arm.kind == ArmKind::FindInFiles) {
        groups.push(("find in files", find_in_files_rows(arms)));
    }
    groups.push(("platform spans", PLATFORM_SPANS.map(str::to_owned).to_vec()));
    if arms
        .iter()
        .any(|arm| matches!(arm.arm.kind, ArmKind::NonModal | ArmKind::OpenProject))
    {
        groups.push(("welcome spans", welcome_rows(arms)));
    }
    if arms.iter().any(|arm| arm.arm.kind == ArmKind::Modal) {
        groups.push(("modal spans", MODAL_SPANS.map(str::to_owned).to_vec()));
    }
    groups.push(("span ends (ms from the process start)", END_SPANS.map(span_end).to_vec()));
    if arms.iter().any(|arm| arm.arm.kind == ArmKind::OpenProject) {
        groups.push(("second project", OPEN_METRICS.map(str::to_owned).to_vec()));
    }
    groups
}

/// Splits `rows` into the rows that an arm of `arms` has and the rows that no arm has, in their order.
pub(crate) fn present_rows(rows: Vec<String>, arms: &[&ArmSummary]) -> (Vec<String>, Vec<String>) {
    rows.into_iter()
        .partition(|metric| arms.iter().any(|arm| arm.summary.contains_key(metric)))
}

/// One group of a metric table: the title line, then one [`table_line`] per row with the cells that `cells` gives.
/// A group without a row prints nothing.
pub(crate) fn write_group(text: &mut String, title: &str, rows: &[String], cells: impl Fn(&str) -> Vec<String>) {
    if rows.is_empty() {
        return;
    }
    let _ = writeln!(text, "{title}:");
    for metric in rows {
        let name = format!("  {}", clip(metric, NAME_WIDTH - 2));
        let _ = writeln!(text, "{}", table_line(&name, &cells(metric)));
    }
}

/// One line of a metric table: the name in [`NAME_WIDTH`] columns, then each cell right-aligned in [`NUMBER_WIDTH`]
/// columns after a space. The line has no trailing space.
pub(crate) fn table_line(name: &str, cells: &[String]) -> String {
    let mut line = format!("{name:<NAME_WIDTH$}");
    for cell in cells {
        let _ = write!(line, " {cell:>NUMBER_WIDTH$}");
    }
    line.trim_end().to_owned()
}

/// The rows of the Air empty-state composer: its end, then each span under [`EMPTY_STATE_PREFIX`] that an arm has. The
/// spans follow the order of the median run of each arm, see [`super::record::RunRecord::empty_state_order`], else of
/// its first valid run with an order, so a nested span follows its parent. The spans with a fixed name that no order
/// holds follow, and then the other spans of the arms, in name order.
fn empty_state_rows(arms: &[&ArmSummary]) -> Vec<String> {
    let mut rows = vec![EMPTY_STATE_BUILT.to_owned()];
    let mut add = |name: &str| {
        if !rows.iter().any(|row| row == name) {
            rows.push(name.to_owned());
        }
    };
    for arm in arms {
        let ordered = arm
            .median_run()
            .filter(|run| !run.empty_state_order.is_empty())
            .or_else(|| arm.runs.iter().find(|run| run.valid && !run.empty_state_order.is_empty()));
        for name in ordered.iter().flat_map(|run| &run.empty_state_order) {
            add(name);
        }
    }
    for name in EMPTY_STATE_SPANS {
        add(name);
    }
    let others: BTreeSet<&String> = arms
        .iter()
        .flat_map(|arm| arm.summary.keys())
        .filter(|metric| metric.starts_with(EMPTY_STATE_PREFIX))
        .collect();
    for name in others {
        add(name);
    }
    rows
}

/// The find-in-files rows: the sum of the searches of each pass, the end of the last search and the dialog, then the
/// duration and the result count of each search, in name order.
fn find_in_files_rows(arms: &[&ArmSummary]) -> Vec<String> {
    let searches: BTreeSet<&String> = arms
        .iter()
        .flat_map(|arm| arm.summary.keys())
        .filter(|metric| metric.starts_with(FIND_SEARCH_PREFIX) || metric.starts_with(FIND_DIRECTORY_PREFIX))
        .collect();
    [FIND_IN_FILES, FIND_IN_DIRECTORY, FIND_IN_FILES_END, FIND_DIALOG_SPAN]
        .into_iter()
        .map(str::to_owned)
        .chain(searches.into_iter().cloned())
        .collect()
}

/// The welcome span rows: the fixed names, with the per-feature rows after the feature ids.
fn welcome_rows(arms: &[&ArmSummary]) -> Vec<String> {
    let features: Vec<String> = arms
        .iter()
        .flat_map(|arm| arm.summary.keys())
        .filter(|metric| metric.starts_with(CREATE_CONTENT_PREFIX))
        .cloned()
        .collect::<BTreeSet<String>>()
        .into_iter()
        .collect();
    let mut rows = Vec::new();
    for name in WELCOME_SPANS {
        rows.push(name.to_owned());
        if name == "welcome right tab body: feature ids" {
            rows.extend(features.iter().cloned());
        }
    }
    rows
}

/// The cells of one digest row: the median, the minimum and the maximum per arm, then the delta.
fn cells(summary: &Summary, arms: &[&ArmSummary], metric: &str) -> Vec<String> {
    let mut cells = Vec::new();
    for arm in arms {
        match arm.summary.get(metric) {
            Some(stat) => cells.extend([number(stat.median), number(stat.min), number(stat.max)]),
            None => cells.extend(["-".to_owned(), String::new(), String::new()]),
        }
    }
    if let Some(delta) = summary.delta.get(metric) {
        cells.push(signed(*delta));
    }
    cells
}

/// The failed runs and the notes of the valid runs.
fn failures(text: &mut String, arms: &[&ArmSummary]) {
    for arm in arms {
        let mut notes: BTreeMap<&str, usize> = BTreeMap::new();
        for run in &arm.runs {
            let terminated = if run.launch.terminated { " (terminated)" } else { "" };
            if !run.valid {
                let reason = run.reason.as_deref().unwrap_or("no reason");
                let _ = writeln!(text, "{} run {} failed{terminated}: {reason}", arm.arm.label(), run.index);
            } else if run.launch.terminated {
                let _ = writeln!(text, "{} run {} quit by a signal", arm.arm.label(), run.index);
            }
            for note in &run.notes {
                *notes.entry(note.as_str()).or_default() += 1;
            }
        }
        for (note, count) in notes {
            let _ = writeln!(text, "{} note: {note} ({count} of {} runs)", arm.arm.label(), arm.runs.len());
        }
    }
}

/// The top EDT frames of an arm, then its top class-loading triggers. The heading names the event of the samples and
/// the span of the runs that the profile covers, and a note names the samples of the profiler's own symbol parsing,
/// which neither block holds.
fn profile(text: &mut String, arm: &ArmSummary, event: ProfileEvent) {
    let Some(samples) = arm.edt_samples else {
        return;
    };
    let _ = writeln!(
        text,
        "{} EDT, top Java frames by samples ({samples} EDT {} samples, {}):",
        arm.arm.label(),
        event.option(),
        profile_scope(arm)
    );
    frames(text, &arm.edt_frames, PROFILE_FRAMES, samples);
    if let Some(excluded) = arm.excluded_samples.filter(|excluded| excluded.samples > 0) {
        let _ = writeln!(
            text,
            "{} note: profiler symbol parsing: {} samples excluded, {} of them on the EDT",
            arm.arm.label(),
            excluded.samples,
            excluded.edt_samples
        );
    }
    let Some(define_samples) = arm.define_samples else {
        return;
    };
    let share = arm
        .define_share
        .map_or_else(|| "-".to_owned(), |share| format!("{:.1}", share * 100.0));
    let _ = writeln!(
        text,
        "{} class-loading triggers, top Java frames by samples ({define_samples} define samples, {share} % of all):",
        arm.arm.label()
    );
    frames(text, &arm.triggers, TRIGGER_FRAMES, define_samples);
}

/// The span of the valid runs of an arm that the profile covers: to the gate, the whole run, or a mix of both.
pub(crate) fn profile_scope(arm: &ArmSummary) -> String {
    let scopes: Vec<ProfileScope> = arm
        .runs
        .iter()
        .filter(|run| run.valid)
        .filter_map(|run| run.profile_scope)
        .collect();
    let gate = scopes.iter().filter(|scope| **scope == ProfileScope::Gate).count();
    match (gate, scopes.len() - gate) {
        (_, 0) => "to the gate".to_owned(),
        (0, _) => "over the whole run".to_owned(),
        (gate, whole) => format!("{gate} runs to the gate and {whole} over the whole run"),
    }
}

/// One line per frame of a profile block, at most `limit`, with its share of `samples`.
fn frames(text: &mut String, frames: &[FrameSamples], limit: usize, samples: u64) {
    for frame in frames.iter().take(limit) {
        let share = if samples == 0 {
            0.0
        } else {
            frame.samples as f64 * 100.0 / samples as f64
        };
        let _ = writeln!(text, "  {share:5.1}% {:>6}  {}", frame.samples, clip(&frame.frame, FRAME_WIDTH));
    }
}

/// The 1-minute load average at the start of each measured run, per arm, and a warning for the runs that started
/// with more runnable threads than CPUs.
fn load(text: &mut String, arms: &[&ArmSummary]) {
    let mut saturated = 0;
    let mut cpus = 0;
    for arm in arms {
        let loads: Vec<String> = arm
            .runs
            .iter()
            .filter_map(|run| run.launch.load.as_ref())
            .map(|load| {
                cpus = load.cpus;
                saturated += usize::from(load.saturated());
                format!("{:.1}", load.one)
            })
            .collect();
        if !loads.is_empty() {
            let _ = writeln!(
                text,
                "{} host load at run start (1-minute average, {cpus} CPUs): {}",
                arm.arm.label(),
                loads.join(" ")
            );
        }
    }
    if saturated > 0 {
        let _ = writeln!(
            text,
            "warning: {saturated} runs started with a load above the CPU count; the host was busy, so the numbers are noisy"
        );
    }
}

/// A value: one decimal below 10, else a whole number.
pub(crate) fn number(value: f64) -> String {
    if value.abs() < 10.0 && value.fract() != 0.0 {
        format!("{value:.1}")
    } else {
        format!("{value:.0}")
    }
}

/// A value with its sign, at the precision of [`number`].
pub(crate) fn signed(value: f64) -> String {
    if value.abs() < 10.0 && value.fract() != 0.0 {
        format!("{value:+.1}")
    } else {
        format!("{value:+.0}")
    }
}

/// The first 12 characters of a commit or a digest, as the texts print them.
pub(crate) fn short(text: &str) -> String {
    text.chars().take(12).collect()
}

/// A time in `zone` to the minute, such as `2026-10-01 18:02`.
pub(crate) fn minute(time: SystemTime, zone: &TimeZone) -> String {
    Timestamp::try_from(time).map_or_else(
        |_| "an unknown time".to_owned(),
        |timestamp| timestamp.to_zoned_datetime(zone.clone()).strftime("%Y-%m-%d %H:%M").to_string(),
    )
}

/// Clips a text to `width` characters with an ellipsis.
pub(crate) fn clip(text: &str, width: usize) -> String {
    if text.chars().count() <= width {
        return text.to_owned();
    }
    let mut clipped: String = text.chars().take(width.saturating_sub(1)).collect();
    clipped.push('…');
    clipped
}

#[cfg(test)]
mod tests;
