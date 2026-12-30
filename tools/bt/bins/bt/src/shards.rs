//! `bt shards --write <pattern>...`: runs the test targets that the patterns name, as an unfiltered bt run without the
//! test cache, and writes the shares of the heavy test classes of each target into a file beside its `BUILD.bazel`. The
//! test plan of the target reads the file to split the classes across the shards by their shares.
//!
//! The file holds shares and no seconds, because the seconds of a class scale with the load of the host: one target took
//! 16.8 s on an idle host and 110 s in a loaded lane. A share of the class time of the target stays, as long as all
//! classes ran under one load. So the run takes no cached shard: a cached shard ran under the load of another run.
//!
//! The command reads only the reports of its own run, so the shares belong to the tree of the checkout and to each
//! class of the target. A target gets a file when it ran in more than one shard, each shard of its shard count wrote a
//! report of the runner, no shard timed out, and no class ran in two shards. A failed test does not stop the file,
//! because its shard wrote its report, but the command exits with the code of the failed run. A run that Bazel ended
//! without a verdict, such as after an interrupt, gives no file.
//!
//! The file of a target is [`CLASS_WEIGHTS_SUFFIX`] after the target name, in the directory of its package. Its first
//! line names the label and the command that writes it. Each other line is one top-level class: its share of the class
//! seconds of the target in percent with two decimals, a tab and the binary class name, in the order of the names. A
//! nested class counts in its top-level class. A class without a row gets the rest of the 100 percent from the test
//! plan, shared evenly, so the rows sum to at most 100 percent. The file holds no time and no host. A write merges the
//! run with the rows of the file, see [`merge_rows`], so the file changes only when a share changes much.

use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::path::PathBuf;

use bt_core::areas::Areas;
use bt_core::evidence::keep_failed_evidence;
use bt_core::lanes::{RunPlan, build_bazel_args, wildcard_guards};
use bt_core::modules::package_dir;
use bt_core::result::{ClassReport, RunStatus};
use bt_core::runtime::{Runtime, repo_file};
use bt_core::selector::{Resolution, apparent_label, check_package_dir, checkout_label};
use bt_core::shard_advice::top_level_seconds;
use bt_core::{Refusal, bazel_command, exit, fail_usage};

use crate::digest::{RenderOptions, render_digest, tail_lines};
use crate::execute::{BazelRun, DIGEST_TAIL_LINES, Outcome, TempFile, run_bazel};
use crate::options::ShardsArgs;

/// The least share of a top-level class that enters the file, in percent of an even shard. A class enters at
/// `ENTRY_SHARE_OF_EVEN_SHARD / K` percent of the target, for a run of K shards. With shards of 90 s this is about 2 s. A
/// lighter class gets its weight from the test plan. The threshold applies to the share before rounding, so a row can
/// show less, such as 0.31 for 2.5 / 8.
pub(crate) const ENTRY_SHARE_OF_EVEN_SHARD: f64 = 2.5;

/// The factor within which the new share of a class keeps the value of its row, see [`merge_rows`].
pub(crate) const KEEP_FACTOR: f64 = 1.5;

/// The end of the name of the file of a target, after the target name.
pub(crate) const CLASS_WEIGHTS_SUFFIX: &str = ".class-weights.tsv";

/// The whole 100 percent, in hundredths of a percent, as the rows hold a share.
const ALL_HUNDREDTHS: u64 = 10_000;

/// Runs one parsed `bt shards`. A filter, a shard count and another host are refused before the run, because each
/// makes the run give other shares or another place for the files.
///
/// The exit code is never below the one of the run: a red run still writes its files and exits with the code of
/// FAIL. A refused target makes the exit at least 3.
pub(crate) fn execute_shards(args: &ShardsArgs, runtime: &dyn Runtime, areas: &Areas) -> Result<Outcome, Refusal> {
    if args.filter.is_some() {
        return Err(fail_usage(
            "bt shards --write takes no --filter: it runs each target with all its classes",
        ));
    }
    if args.shards.is_some() {
        return Err(fail_usage(
            "bt shards --write takes no --shards: it runs each target in the shards of its shard_count",
        ));
    }
    if args.host.is_some() {
        return Err(fail_usage(
            "bt shards --write takes no --host, because it writes each file in the checkout where the run is",
        ));
    }
    let labels: Vec<String> = args.patterns.iter().map(|pattern| checkout_label(runtime, pattern)).collect();
    for label in &labels {
        check_package_dir(runtime, label)?;
    }
    let has_pattern = labels.iter().any(|label| is_pattern(label));
    let multi_target = labels.len() > 1 || has_pattern;
    let bep_path = runtime.temp_file("bt-test-bep").to_string_lossy().into_owned();
    let _bep_file = TempFile {
        runtime,
        path: PathBuf::from(&bep_path),
    };
    let plan = RunPlan {
        extra: if multi_target {
            wildcard_guards(areas, &labels)
        } else {
            Vec::new()
        },
        resolution: Resolution {
            labels,
            multi_target,
            ..Resolution::default()
        },
        bep_path,
        owns_bep_file: true,
        runs: None,
        // Each shard runs under the load of this run, so the shares of the classes of a target compare.
        no_cache: true,
        ..RunPlan::default()
    };
    let bazel_args = build_bazel_args(&plan);
    let command = bazel_command(runtime.repo_root(), runtime.platform(), &bazel_args);
    let BazelRun { spawned, bep, result } = run_bazel(runtime, &command, &bazel_args, &plan.bep_path, false);
    let kept_run = keep_failed_evidence(runtime, &bep);
    if result.status == RunStatus::Infra || (result.status == RunStatus::BuildFailed && result.build_errors.is_empty()) {
        runtime.write_error(&tail_lines(&spawned.output, DIGEST_TAIL_LINES));
    }
    let mut lines = vec![render_digest(
        &result,
        &RenderOptions {
            kept_run,
            ..RenderOptions::default()
        },
    )];
    let options = WriteOptions {
        dry_run: args.dry_run,
        fresh: args.fresh,
    };
    // By label, so two runs of one pattern give the lines in one order.
    let mut outcomes: Vec<(String, Written)> = Vec::new();
    for report in &result.class_reports {
        let written = if result.status == RunStatus::Infra {
            Written::Refused(format!(
                "the run ended without a verdict of bazel (exit {}), so its reports can miss classes",
                spawned.exit_code
            ))
        } else {
            write_target(runtime, report, options)
        };
        outcomes.push((apparent_label(&report.label), written));
    }
    for target in result.targets.iter().filter(|target| target.shards == 0) {
        outcomes.push((apparent_label(&target.label), Written::Refused("it did not build".to_owned())));
    }
    outcomes.sort_by(|left, right| left.0.cmp(&right.0));
    let mut refused = false;
    let mut one_shard = 0;
    let mut target_lines = Vec::new();
    for (label, written) in outcomes {
        match written {
            Written::Lines(written) => target_lines.extend(written),
            Written::OneShard if has_pattern => one_shard += 1,
            Written::OneShard => target_lines.push(format!("skip   {label}: it ran in one shard, so it needs no file")),
            Written::Refused(reason) => {
                refused = true;
                target_lines.push(format!("refuse {label}: {reason}"));
            }
        }
    }
    if one_shard > 0 {
        let (targets, need) = if one_shard == 1 { ("target", "needs") } else { ("targets", "need") };
        target_lines.push(format!("skip   {one_shard} {targets} of one shard, which {need} no file"));
    }
    if !target_lines.is_empty() {
        lines.push(String::new());
        lines.extend(target_lines);
    }
    let exit_code = if refused {
        result.exit_code.max(exit::TEST_FAILED)
    } else {
        result.exit_code
    };
    Ok(Outcome {
        exit_code,
        text: lines.join("\n"),
        json: None,
    })
}

/// Whether a target pattern names the targets of a package or of a tree, such as `//pkg:all` or `//pkg/...`.
fn is_pattern(label: &str) -> bool {
    label.ends_with("...") || [":all", ":*", ":all-targets"].iter().any(|name| label.ends_with(name))
}

/// What a write gives for one target: the lines of a file or of a skip, a target of one shard, or the reason of a
/// refusal.
enum Written {
    Lines(Vec<String>),
    /// A target of one shard. For a pattern, one line counts them.
    OneShard,
    Refused(String),
}

/// The repository, the package and the name of a label of a run, such as `@@community+//tools/t:t_test`.
fn split_label(label: &str) -> Option<(&str, &str, &str)> {
    let (repository, rest) = label.split_once("//")?;
    let (package, name) = rest.split_once(':')?;
    Some((repository.trim_start_matches('@').trim_end_matches('+'), package, name))
}

/// Writes the file of one target of the run, or answers why it gets none.
fn write_target(runtime: &dyn Runtime, report: &ClassReport, options: WriteOptions) -> Written {
    let label = apparent_label(&report.label);
    let refuse = |reason: String| Written::Refused(reason);
    let Some((repository, package, name)) = split_label(&report.label) else {
        return refuse("bt reads no package from its label".to_owned());
    };
    let Some(dir) = package_dir(runtime, repository, package) else {
        return refuse("it is a target of another repository, and bt writes a file only for the checkout and @community".to_owned());
    };
    if report.shards < 2 {
        return Written::OneShard;
    }
    if report.reported_shards < report.shards {
        return refuse(format!(
            "{} of its {} shards reported, so the run ended early",
            report.reported_shards, report.shards
        ));
    }
    if report.cached_shards > 0 {
        return refuse(format!(
            "{} of its {} shards came from the test cache, which holds the times of another load",
            report.cached_shards, report.shards
        ));
    }
    if report.missing_reports > 0 {
        return refuse(format!(
            "{} of its {} shards wrote no report of the runner, so the shares miss classes",
            report.missing_reports, report.shards
        ));
    }
    if report.timed_out_shards > 0 {
        return refuse("a shard timed out, so its report misses the classes after the timeout".to_owned());
    }
    if let Some(class) = report.repeated_classes.first() {
        return refuse(format!("the reports of two shards name {class}, so the split ran a class twice"));
    }
    let classes = top_level_seconds(&report.class_seconds);
    if classes.values().sum::<f64>() <= 0.0 {
        return Written::Lines(vec![format!(
            "skip   {label}: its classes took no time in the run, so it needs no file"
        )]);
    }
    let file_name = format!("{name}{CLASS_WEIGHTS_SUFFIX}");
    let relative = if dir.is_empty() {
        file_name.clone()
    } else {
        format!("{dir}/{file_name}")
    };
    let path = repo_file(runtime, &relative);
    let on_disk = runtime.read_text_file(&path).ok();
    let on_disk_rows = match &on_disk {
        Some(text) => parse_rows(text),
        None => Ok(BTreeMap::new()),
    };
    let recorded = match (&on_disk_rows, options.fresh) {
        (Ok(rows), false) => rows.clone(),
        (Err(reason), false) => {
            return refuse(format!(
                "{relative}: {reason}; fix the file, or pass --fresh to write it from the run alone"
            ));
        }
        (_, true) => BTreeMap::new(),
    };
    let mut rows = merge_rows(&recorded, &classes, report.shards);
    let mut note = String::new();
    if rows.values().sum::<u64>() > ALL_HUNDREDTHS {
        rows = merge_rows(&BTreeMap::new(), &classes, report.shards);
        // Each share of the run is rounded down, so the rows of the run alone sum to at most 100 %.
        debug_assert!(rows.values().sum::<u64>() <= ALL_HUNDREDTHS, "{rows:?}");
        note.push_str("; the merged rows summed to more than 100 %, so every row comes from the run");
    }
    // Against the file on the disk, also for --fresh, so the counts name what the write changes.
    let counts = RowCounts::of(on_disk_rows.as_ref().unwrap_or(&recorded), &rows);
    let text = rows_text(&label, &rows);
    let verb = if on_disk.as_deref() == Some(text.as_str()) {
        "same  "
    } else if options.dry_run {
        "would "
    } else {
        if let Err(error) = runtime.write_text_file(&path, &text) {
            return refuse(format!("cannot write {relative}: {error}"));
        }
        "wrote "
    };
    if report.failed_tests > 0 {
        let _ = write!(
            note,
            "; {} failed tests, whose shards wrote their reports, so their shares count",
            report.failed_tests
        );
    }
    let mut lines = vec![format!(
        "{verb} {relative}  ({} {} of {} shards: {} changed, {} entered, {} left{note})",
        rows.len(),
        if rows.len() == 1 { "class" } else { "classes" },
        report.shards,
        counts.changed,
        counts.entered,
        counts.left
    )];
    if on_disk.is_none() {
        let build = if dir.is_empty() {
            "BUILD.bazel".to_owned()
        } else {
            format!("{dir}/BUILD.bazel")
        };
        lines.push(format!(
            "add    class_weights = \"{file_name}\" to the jps_test call of {name} in {build}"
        ));
    }
    Written::Lines(lines)
}

/// The options of `bt shards --write` that each target takes.
#[derive(Clone, Copy)]
struct WriteOptions {
    dry_run: bool,
    /// Ignore the file on the disk, so each row comes from the run alone.
    fresh: bool,
}

/// The rows of a file of a target, by class, each share in hundredths of a percent. The first line and each line that
/// starts with `#` are no row. The error names the first line that is no row, a share above 100 percent, a class of
/// two rows, or a sum above 100 percent.
pub(crate) fn parse_rows(text: &str) -> Result<BTreeMap<String, u64>, String> {
    let mut rows = BTreeMap::new();
    let mut sum = 0;
    for (index, line) in text.lines().enumerate() {
        let number = index + 1;
        if line.starts_with('#') || line.is_empty() {
            continue;
        }
        let row = line
            .split_once('\t')
            .and_then(|(share, class)| Some((parse_hundredths(share)?, class)))
            .filter(|(share, class)| *share <= ALL_HUNDREDTHS && !class.is_empty() && !class.contains('\t'));
        let Some((share, class)) = row else {
            return Err(format!(
                "line {number} is no row `<percent with two decimals, at most 100.00><TAB><class>`"
            ));
        };
        if rows.insert(class.to_owned(), share).is_some() {
            return Err(format!("line {number} names {class} a second time"));
        }
        sum += share;
        if sum > ALL_HUNDREDTHS {
            return Err(format!("the rows up to line {number} sum to more than 100 %"));
        }
    }
    Ok(rows)
}

/// A percent with two decimals, such as `12.34`, in hundredths of a percent.
fn parse_hundredths(text: &str) -> Option<u64> {
    let (whole, fraction) = text.split_once('.')?;
    let digits = |part: &str| !part.is_empty() && part.bytes().all(|byte| byte.is_ascii_digit());
    if !digits(whole) || fraction.len() != 2 || !digits(fraction) {
        return None;
    }
    whole
        .parse::<u64>()
        .ok()?
        .checked_mul(100)?
        .checked_add(fraction.parse::<u64>().ok()?)
}

/// How many rows of a file changed, entered and left in a write.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct RowCounts {
    pub(crate) changed: usize,
    pub(crate) entered: usize,
    pub(crate) left: usize,
}

impl RowCounts {
    /// The counts between the rows of the file and the rows of the write.
    pub(crate) fn of(recorded: &BTreeMap<String, u64>, rows: &BTreeMap<String, u64>) -> Self {
        Self {
            changed: rows
                .iter()
                .filter(|(class, share)| recorded.get(*class).is_some_and(|old| old != *share))
                .count(),
            entered: rows.keys().filter(|class| !recorded.contains_key(*class)).count(),
            left: recorded.keys().filter(|class| !rows.contains_key(*class)).count(),
        }
    }
}

/// Merges the recorded rows with the shares of the top-level classes of a complete run of `shards` shards, each share in
/// hundredths of a percent. `run` holds the seconds of each class, and their sum is more than zero.
///
/// A share is the seconds of a class over the seconds of all classes of the run. The share of a class varies between
/// runs, and each change of the file reruns every shard of the target. So a recorded row keeps its value while the new
/// share stays within [`KEEP_FACTOR`] of it. A row leaves only when its class is not in the run, or when its new share
/// falls below the entry share over [`KEEP_FACTOR`]. A class without a row enters at the entry share or more: the
/// [`ENTRY_SHARE_OF_EVEN_SHARD`] of an even shard. The tests compare the exact share, and a row takes the share rounded
/// down to a hundredth, so the rows of a run alone sum to at most 100 percent. A kept row can make the rows sum to more
/// than 100 percent, which the caller checks.
pub(crate) fn merge_rows(recorded: &BTreeMap<String, u64>, run: &BTreeMap<&str, f64>, shards: u32) -> BTreeMap<String, u64> {
    let total: f64 = run.values().sum();
    // In hundredths of a percent, as the rows hold them.
    let hundredths = |seconds: f64| seconds * 10_000.0 / total;
    let entry = ENTRY_SHARE_OF_EVEN_SHARD * 100.0 / f64::from(shards.max(1));
    let mut rows = BTreeMap::new();
    for (class, old) in recorded {
        let Some(&seconds) = run.get(class.as_str()) else {
            continue;
        };
        let share = hundredths(seconds);
        if share < entry / KEEP_FACTOR {
            continue;
        }
        #[expect(clippy::cast_precision_loss, reason = "a row holds at most 10 000 hundredths")]
        let ratio = share / *old as f64;
        let value = if (1.0 / KEEP_FACTOR..=KEEP_FACTOR).contains(&ratio) {
            *old
        } else {
            floored(share)
        };
        rows.insert(class.clone(), value);
    }
    for (class, seconds) in run {
        let share = hundredths(*seconds);
        if !recorded.contains_key(*class) && share >= entry {
            rows.insert((*class).to_owned(), floored(share));
        }
    }
    rows
}

/// Hundredths of a percent, rounded down. Rounded half away from zero, the shares 20.006, 30.006 and 49.988 % of one run
/// would sum to 100.01 %.
const fn floored(hundredths: f64) -> u64 {
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "a share between 0 and 10 000 hundredths"
    )]
    // A share that is a whole hundredth can come out of the division a little below it.
    let floored = (hundredths + 1e-6).floor().max(0.0) as u64;
    floored
}

/// The text of the file of a target: the first line, then one row per class, in the order of the names.
fn rows_text(label: &str, rows: &BTreeMap<String, u64>) -> String {
    let mut text =
        format!("# Share of the class time of {label}, in percent, for its heavy test classes. Written by: bt shards --write {label}\n");
    for (class, share) in rows {
        let _ = writeln!(text, "{}.{:02}\t{class}", share / 100, share % 100);
    }
    text
}

#[cfg(test)]
mod tests;
