// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The `trace` command. It merges the Bazel profile of one build and the span files of its instrumented actions into
//! one Chrome trace-event file. It also prints a summary of where the time went.
//!
//! The two halves come from different places, and neither follows from the other. The profile of Bazel knows the
//! scheduling: which action ran when, on which thread, and which actions the critical path went through. It knows
//! nothing about the work inside an action. The span files know the phase split inside one action, such as `load
//! project` or `build plugins`. They know nothing about the rest of the build at that time. The merge turns "a fragment
//! costs N s" into "N s, of which M in `build plugins`, while the rest of the build waited".

pub(crate) mod join;
pub(crate) mod profile;
pub(crate) mod spans;
pub(crate) mod summary;

use std::fs;
use std::path::{Path, PathBuf};
use std::time::Instant;

use anyhow::{Context, Result, bail};

use crate::bazel::{Workspace, join_slash};
use join::{join_spans, merge};
use profile::{Profile, read_profile};
pub(crate) use spans::SPAN_FILE_SUFFIX;
use spans::scan_span_files;
use summary::{dim, render_summary, summarize};

/// Where `trace` writes the merged trace when `--out` names nothing, relative to the repository root. Git ignores
/// `out/`, so a measuring run leaves the working tree clean. The merged trace of one real build is tens of megabytes.
pub(crate) const DEFAULT_TRACE_OUTPUT: &str = "out/dist-trace.json";

/// The flags that a measuring run must use. Each failure that comes from a profile without them prints them, because
/// the failure otherwise looks like "nothing was instrumented".
pub(crate) const MEASURING_RUN_FLAGS: &str = "--profile=<file> --experimental_profile_include_primary_output \
                                              --experimental_profile_include_target_label --noslim_profile \
                                              --@community//platform/build-scripts/bazel-rules:trace_spans \
                                              --output_groups=+trace_spans";

/// The files that one `trace` run reads and writes. An absent path takes its default.
#[derive(Clone, Debug, Default)]
pub(crate) struct TraceOptions {
    pub(crate) profile: Option<PathBuf>,
    pub(crate) spans: Option<PathBuf>,
    pub(crate) out: Option<PathBuf>,
    pub(crate) json: Option<PathBuf>,
}

/// Merges the Bazel profile of one build and the span files of its instrumented actions into one Chrome trace-event
/// file. Then prints where the time of that build went.
///
/// A measuring run must ask for both halves, see [`MEASURING_RUN_FLAGS`]. The command refuses a profile without
/// `--experimental_profile_include_primary_output`, because the join has no other key. Otherwise the tool would write a
/// timeline with no spans, and each figure would be about Bazel only.
pub(crate) fn trace(workspace: &Workspace, options: &TraceOptions) -> Result<u8> {
    let profile_file = match &options.profile {
        Some(file) => file.clone(),
        None => default_profile_file(workspace)?,
    };
    let spans_dir = options.spans.clone().unwrap_or_else(|| workspace.exec_path("bazel-out"));
    let out_file = options
        .out
        .clone()
        .unwrap_or_else(|| join_slash(&workspace.root, DEFAULT_TRACE_OUTPUT));

    let parsed = read_profile(&profile_file)?;

    let started = Instant::now();
    let files = scan_span_files(&spans_dir)?;
    let scanned = started.elapsed();

    check_profile_fields(&parsed, files.len())?;
    if !parsed.actions.is_empty() && !parsed.with_target_label {
        eprintln!(
            "{}",
            dim(
                "warning: the profile carries no target labels (--experimental_profile_include_target_label); the \
                 merged trace names actions by mnemonic only"
            )
        );
    }

    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    let mut summary = summarize(&parsed, &matches, misses, &spans_dir.display().to_string(), found);
    summary.merged_trace = out_file.display().to_string();
    // The directory of the output is created for a named path as well as for the default. The `--json` write does the
    // same, so neither option fails on a directory that a checkout does not have yet.
    let mut merged = merge(&parsed, &matches);
    merged.push(b'\n');
    write_file(&out_file, &merged)?;

    let mut rendered = String::new();
    render_summary(&mut rendered, &summary, scanned)?;
    print!("{rendered}");
    println!();
    println!("Merged trace: {} (open it in https://ui.perfetto.dev)", out_file.display());

    if let Some(json_file) = &options.json {
        let mut encoded = serde_json::to_vec_pretty(&summary)?;
        encoded.push(b'\n');
        write_file(json_file, &encoded)?;
        println!("Wrote {}", json_file.display());
    }
    Ok(0)
}

fn write_file(file: &Path, content: &[u8]) -> Result<()> {
    if let Some(parent) = file.parent() {
        fs::create_dir_all(parent).with_context(|| parent.display().to_string())?;
    }
    fs::write(file, content).with_context(|| file.display().to_string())
}

/// Refuses a profile that cannot be joined, and does not write a timeline with no spans.
///
/// The primary output is the join key and there is no second one. A profile without
/// `--experimental_profile_include_primary_output` is not a degraded input: it answers another question, silently and
/// wrongly. A missing target label is not fatal: it costs the merged trace its labels only, so [`trace`] warns.
pub(crate) fn check_profile_fields(profile: &Profile, span_files: usize) -> Result<()> {
    if profile.actions.is_empty() {
        bail!(
            "{}: the profile has no action events, so it is not the profile of a build that ran anything.\nRe-run the \
             build with:\n  bazel build <target> {MEASURING_RUN_FLAGS}",
            profile.file
        );
    }
    if span_files != 0 && !profile.with_primary_output {
        bail!(
            "{}: {span_files} span files were found, but no action event in the profile carries a primary output, \
             which is the only key the two can be joined on.\nRe-run the build with:\n  bazel build <target> \
             {MEASURING_RUN_FLAGS}",
            profile.file
        );
    }
    Ok(())
}

/// Returns the profile of the last build in the output base of this checkout.
///
/// The output base comes from the `out/` symlink farm and not from `bazel info`. So the command reads a finished build
/// and does not wait for a running Bazel. `out/bazel-out` points at `<output base>/execroot/<workspace>/bazel-out`.
fn default_profile_file(workspace: &Workspace) -> Result<PathBuf> {
    if let Ok(resolved) = fscopy::resolve_links(&workspace.exec_path("bazel-out"))
        && let Some(output_base) = resolved.ancestors().nth(3)
    {
        let candidate = output_base.join("command.profile.gz");
        if candidate.exists() {
            return Ok(candidate);
        }
    }
    let output_base = workspace.output(&["info", "output_base"])?;
    let candidate = PathBuf::from(output_base.trim()).join("command.profile.gz");
    if !candidate.exists() {
        bail!(
            "no profile at {}; run the build with {MEASURING_RUN_FLAGS} and pass --profile",
            candidate.display()
        );
    }
    Ok(candidate)
}

/// Returns the last element of a path with `/` separators. Trailing separators do not count. An empty path gives `.`,
/// and a path of separators only gives `/`.
pub(crate) fn base_name(path: &str) -> &str {
    let trimmed = path.trim_end_matches('/');
    if trimmed.is_empty() {
        return if path.is_empty() { "." } else { "/" };
    }
    trimmed.rsplit('/').next().unwrap_or(trimmed)
}

#[cfg(test)]
mod tests;
