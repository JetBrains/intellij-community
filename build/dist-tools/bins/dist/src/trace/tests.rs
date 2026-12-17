// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The files in `testdata/` are real output of the producers, copied byte for byte. `packed-jar.spans.json` is a
//! successful one-jar pack, and `failed-jar.spans.json` is a run that could not open its input and wrote a span file
//! anyway. `rust-packed-jar.spans.json` is the same one-jar pack by the Rust packer. The reader is tested against them,
//! because a crafted fixture only proves that the reader agrees with the guess that made it.

#![allow(
    clippy::cast_possible_truncation,
    clippy::unreadable_literal,
    reason = "the fixtures read microsecond values as the tool does and compare known floats"
)]

use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::time::Duration;

use serde::Deserialize;
use serde_json::{Map, Value};
use testkit::{TempDir, read_bytes, testdata, write_file};

use crate::bazel::Workspace;
use crate::trace::join::{
    BAZEL_PROCESS_ID, CACHED_ELSEWHERE, REASON_AMBIGUOUS, REASON_NO_ACTION, REASON_WRONG_TIME, SPAN_TAGS_KEY, action_span_id,
    build_trace_id, join_spans, merge, reason_orphaned_spans,
};
use crate::trace::profile::{
    Action, CHECK_OUTPUTS_PHASE, INPUT_STAGING_PHASE, PREPARE_PHASE, PhaseEvent, PhaseMicros, Profile, ProfileHeader, SUB_PHASE_CATEGORY,
    SUBPROCESS_PHASE, read_profile,
};
use crate::trace::spans::{SpanFile, parse_span_file, scan_span_files};
use crate::trace::summary::{
    ActionEnvelopeRow, ActionPhases, EnvelopeRow, MnemonicRow, PhaseTotal, PhaseTotals, Report, SpanRow, jvm_launch, render_summary,
    summarize,
};
use crate::trace::{DEFAULT_TRACE_OUTPUT, TraceOptions, check_profile_fields, trace};

mod envelope;
mod join;
mod output;
mod spans;

const REAL_PACKED_JAR: &str = "packed-jar.spans.json";
const REAL_FAILED_JAR: &str = "failed-jar.spans.json";
/// Two files that one worker process wrote for two requests: independent trace ids, overlapping windows.
const REAL_WORKER_A: &str = "worker-a.spans.json";
const REAL_WORKER_B: &str = "worker-b.spans.json";
/// The one-jar pack of the Rust `content-module-packer`, which writes its spans through the `trace` crate.
const REAL_RUST_PACKED_JAR: &str = "rust-packed-jar.spans.json";

/// Returns the epoch microseconds where the root span of a real span file starts. A crafted profile must be anchored
/// against it for that file to join.
fn root_start_of(content: &[u8]) -> i64 {
    let file = parse_span_file(content).unwrap();
    file.root().expect("the real span file has a root span").start_time
}

/// The instant that `ts == 0` names in a crafted profile. `profile_start_ts` is in milliseconds and the `startTime` of
/// a span file is in microseconds. A mistake in that pair would put each span 1000 times away from its action and still
/// write a file that opens.
const FIXTURE_START_MILLIS: i64 = 1_700_000_000_000;

fn anchor_of(start_millis: i64) -> i64 {
    start_millis * 1000
}

/// Writes a Bazel profile with two action events and a critical path of three components.
///
/// It is a literal and not built from the types of the reader, so a change to the reader cannot change the fixture with
/// it. The field order and the top-level `out` are copied from a real `bazel 9.1.0-jb_20260505_126` profile.
///
/// `compressed` selects gzip: `command.profile.gz` is compressed and a `--profile=x.json` is not, and the reader tells
/// them apart by the magic bytes.
fn craft_profile(dir: &Path, start_millis: i64, with_primary_output: bool, compressed: bool) -> PathBuf {
    let out = |path: &str| {
        if with_primary_output {
            format!(r#""out": "{path}", "#)
        } else {
            String::new()
        }
    };
    let text = format!(
        r#"{{
  "otherData": {{
    "bazel_version": "release 9.1.0-jb_20260505_126 996316f",
    "build_id": "bdae6c2f-fe81-49bf-a09b-1d096d5b7dd4",
    "output_base": "/output/base",
    "date": "2023-11-14T22:13:20.000000Z",
    "profile_start_ts": {start_millis}
  }},
  "traceEvents": [
    {{"name": "thread_name", "ph": "M", "pid": 1, "tid": 0, "args": {{"name": "Critical Path"}}}},
    {{"name": "thread_sort_index", "ph": "M", "pid": 1, "tid": 0, "args": {{"sort_index": 0}}}},
    {{"name": "thread_name", "ph": "M", "pid": 1, "tid": 51789, "args": {{"name": "Main Thread"}}}},
    {{"cat": "build phase marker", "name": "Initialize command", "ph": "i", "ts": 0, "pid": 1, "tid": 51789}},
    {{"cat": "action processing", "name": "IntellijDevFragment build/frag.jar", "ph": "X", "ts": 1000000,
     "dur": 5000000, "pid": 1, {frag}"args": {{"target": "//build:frag", "mnemonic": "IntellijDevFragment"}},
     "tid": 52885}},
    {{"cat": "action processing", "name": "ContentModuleJar build/mod.jar", "ph": "X", "ts": 7000000,
     "dur": 1000000, "pid": 1, {module}"args": {{"target": "//build:mod", "mnemonic": "ContentModuleJar"}}, "tid": 52886}},
    {{"cat": "critical path component", "name": "action 'IntellijDevFragment build/frag.jar'", "ph": "X",
     "ts": 1000000, "dur": 5000000, "pid": 1, "args": {{"tid": 51789}}, "tid": 0}},
    {{"cat": "critical path component", "name": "runfiles for //build:mod", "ph": "X", "ts": 6999980,
     "dur": 1000030, "pid": 1, "args": {{"tid": 51789}}, "tid": 0}},
    {{"cat": "critical path component", "name": "action 'GoStdlib external/rules_go+/stdlib_/pkg'", "ph": "X",
     "ts": 500000, "dur": 500000, "pid": 1, "args": {{"tid": 51789}}, "tid": 0}}
  ]
}}
"#,
        frag = out("bazel-out/cfg/bin/build/frag.jar"),
        module = out("bazel-out/cfg/bin/build/mod.jar"),
    );
    if !compressed {
        let file = dir.join("command.profile.json");
        write_file(&file, text);
        return file;
    }
    let file = dir.join("command.profile.gz");
    let mut encoder = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
    encoder.write_all(text.as_bytes()).unwrap();
    write_file(&file, encoder.finish().unwrap());
    file
}

/// Builds a span file in the shape of the producers. That is not an assumption:
/// `the_crafted_span_shape_agrees_with_the_real_file` compares the field set of this helper with a real file. The real
/// files have durations below one millisecond, and a test about tallies wants round numbers.
fn span_file_text(service: &str, spans: &[String]) -> String {
    format!(
        r#"{{"data":[{{"traceID":"9c1e6f3b4a5d8e2f0b7c1a3d5e7f9012","processes":{{"p1":{{"serviceName":"{service}","tags":[{{"key":"time","type":"string","value":"Tue, 14 Nov 2023 22:13:20 GMT"}}]}}}},"spans":[{}]}}]}}"#,
        spans.join(",")
    )
}

/// One entry of that array. `start_micros` is relative to the fixture anchor, so a test reads "1.2 s into the build"
/// and not a constant of 16 digits.
fn span(id: &str, parent: &str, name: &str, start_micros: i64, duration_micros: i64) -> String {
    let start = anchor_of(FIXTURE_START_MILLIS) + start_micros;
    let mut text = format!(
        r#"{{"traceID":"9c1e6f3b4a5d8e2f0b7c1a3d5e7f9012","spanID":"{id}","operationName":"{name}","processID":"p1","startTime":{start},"duration":{duration_micros},"startTimeNano":{},"durationNano":{},"tags":[{{"key":"module.count","type":"long","value":"12"}}]"#,
        start * 1000,
        duration_micros * 1000
    );
    if !parent.is_empty() {
        text.push_str(&format!(
            r#","references":[{{"refType":"CHILD_OF","traceID":"9c1e6f3b4a5d8e2f0b7c1a3d5e7f9012","spanID":"{parent}"}}]"#
        ));
    }
    text.push('}');
    text
}

fn write_span_file(root: &Path, relative: &str, content: impl AsRef<[u8]>) {
    write_file(crate::bazel::join_slash(root, relative), content);
}

/// One event read back from the merged trace, with `args` left as JSON. Whether a `long` tag arrives as `2` or as `"2"`
/// is one of the facts under test.
#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
struct MergedEvent {
    #[serde(rename = "cat")]
    category: String,
    name: String,
    #[serde(rename = "ph")]
    phase: String,
    #[serde(rename = "ts")]
    timestamp: f64,
    #[serde(rename = "dur")]
    duration: f64,
    #[serde(rename = "pid")]
    process_id: i64,
    #[serde(rename = "tid")]
    thread_id: i64,
    args: Map<String, Value>,
}

impl MergedEvent {
    fn arg(&self, key: &str) -> String {
        self.args.get(key).map_or_default(Value::to_string)
    }

    /// Returns one of the own attributes of the span. They are nested below `span_tags`, so that a producer cannot name
    /// one that collides with a field of this tool.
    fn producer_tag(&self, key: &str) -> String {
        let group = self
            .args
            .get(SPAN_TAGS_KEY)
            .unwrap_or_else(|| panic!("{:?} carries no {SPAN_TAGS_KEY} group; args {:?}", self.name, self.args));
        group
            .get(key)
            .unwrap_or_else(|| panic!("{:?} carries no tag {key:?}; tags {group}", self.name))
            .to_string()
    }
}

fn merged_document(merged: &[u8]) -> Vec<Value> {
    let document: Value = serde_json::from_slice(merged).unwrap();
    document["traceEvents"].as_array().unwrap().clone()
}

fn merged_events(merged: &[u8]) -> (Vec<Value>, Vec<MergedEvent>) {
    let mut original = Vec::new();
    let mut added = Vec::new();
    for encoded in merged_document(merged) {
        let event = MergedEvent::deserialize(&encoded).unwrap();
        if event.process_id <= BAZEL_PROCESS_ID {
            original.push(encoded);
        } else {
            added.push(event);
        }
    }
    (original, added)
}

/// Returns the printed summary with its runs of spaces collapsed: the column widths are cosmetic, the tallies are not.
fn rendered_summary(summary: &Report) -> String {
    let mut out = String::new();
    render_summary(&mut out, summary, Duration::ZERO).unwrap();
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Tells whether one of the added metadata events is `name` with the JSON `value` in its args.
fn has_metadata(events: &[MergedEvent], name: &str, value: &str) -> bool {
    let value: Value = serde_json::from_str(value).unwrap();
    events
        .iter()
        .filter(|event| event.phase == "M" && event.name == name)
        .any(|event| event.args.values().any(|argument| *argument == value))
}

fn scan(dir: &Path) -> Vec<SpanFile> {
    scan_span_files(&dir.join("bazel-out")).unwrap()
}

fn span_row(name: &str, count: usize, total: i64, own: i64, max: i64) -> SpanRow {
    SpanRow {
        name: name.to_owned(),
        count,
        total_micros: total,
        self_micros: own,
        max_micros: max,
        errors: 0,
    }
}
