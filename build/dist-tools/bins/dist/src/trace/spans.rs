// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The reader of the Jaeger span files that the instrumented packaging actions write beside their outputs.

use std::collections::{HashMap, HashSet};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use anyhow::{Context, Result};
use rayon::prelude::*;
use serde::Deserialize;
use serde_json::Value;
use walkdir::WalkDir;

/// The suffix that an instrumented packaging action adds to its primary output to name the Jaeger file that it writes
/// beside it. It is the whole join key.
pub(crate) const SPAN_FILE_SUFFIX: &str = ".spans.json";

/// The file that `JaegerJsonSpanExporter` and the `trace` crate write. It has one `data` entry per trace, with its
/// `processes` and a flat `spans` array. The parent links of the spans are in `references`.
///
/// The reader is lenient on purpose. Both producers write `startTimeNano` and `durationNano` beside the microsecond
/// fields, and this tool does not use them. An absent field reads as empty.
#[derive(Deserialize, Default)]
#[serde(default)]
struct Jaeger {
    data: Vec<JaegerTrace>,
}

#[derive(Deserialize, Default)]
#[serde(default)]
struct JaegerTrace {
    processes: HashMap<String, JaegerProcess>,
    spans: Vec<JaegerSpan>,
}

#[derive(Deserialize, Default)]
#[serde(default)]
struct JaegerProcess {
    #[serde(rename = "serviceName")]
    service_name: String,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub(crate) struct JaegerSpan {
    #[serde(rename = "traceID")]
    pub(crate) trace_id: String,
    #[serde(rename = "spanID")]
    pub(crate) span_id: String,
    #[serde(rename = "operationName")]
    pub(crate) operation_name: String,
    /// Microseconds since the epoch.
    #[serde(rename = "startTime")]
    pub(crate) start_time: i64,
    /// Microseconds.
    pub(crate) duration: i64,
    pub(crate) tags: Vec<JaegerTag>,
    pub(crate) references: Vec<JaegerReference>,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub(crate) struct JaegerTag {
    pub(crate) key: String,
    #[serde(rename = "type")]
    pub(crate) tag_type: String,
    pub(crate) value: Value,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(default)]
pub(crate) struct JaegerReference {
    #[serde(rename = "refType")]
    pub(crate) ref_type: String,
    #[serde(rename = "spanID")]
    pub(crate) span_id: String,
}

impl JaegerTag {
    /// Returns the value of the tag as text. The exporters write each scalar attribute as a JSON string and an array
    /// attribute as a JSON array, and only a string loses its quotes.
    pub(crate) fn plain(&self) -> String {
        match &self.value {
            Value::String(text) => text.clone(),
            Value::Null => String::new(),
            other => other.to_string(),
        }
    }

    /// Returns the value of the tag with its declared `type` applied.
    ///
    /// Both writers write each scalar as text, so a `long` arrives as the string `"1014"` and a boolean as `"true"`,
    /// whatever the `type` field states. A sum over the text would be zero and would look like a measurement. So the
    /// type is applied here, once, and the merged trace carries real JSON numbers.
    pub(crate) fn value(&self) -> Value {
        let text = self.plain();
        let typed = match self.tag_type.as_str() {
            "long" => text.parse::<i64>().ok().map(Value::from),
            "double" => text.parse::<f64>().ok().and_then(serde_json::Number::from_f64).map(Value::Number),
            "boolean" => parse_bool_text(&text).map(Value::Bool),
            _ => None,
        };
        typed.unwrap_or(Value::String(text))
    }
}

/// Parses a boolean in the lower-case, the upper-case, the title-case and the one-letter spellings, and as `1` or `0`.
/// Other text is not a boolean.
fn parse_bool_text(text: &str) -> Option<bool> {
    match text {
        "1" | "t" | "T" | "TRUE" | "true" | "True" => Some(true),
        "0" | "f" | "F" | "FALSE" | "false" | "False" => Some(false),
        _ => None,
    }
}

impl JaegerSpan {
    /// Tells whether the exporter marked this span as failed. A failed run still writes its span file. The tags that it
    /// carries are `otel.status_code` = ERROR, `error` = true and `error.message`, ahead of the attributes of the span.
    pub(crate) fn failed(&self) -> bool {
        self.tags.iter().any(|tag| tag.key == "error" && tag.plain() == "true")
    }

    /// Returns the `CHILD_OF` reference, or an empty string for a root.
    pub(crate) fn parent_span_id(&self) -> &str {
        self.references
            .iter()
            .find(|reference| reference.ref_type == "CHILD_OF")
            .map_or("", |reference| reference.span_id.as_str())
    }
}

/// One Jaeger file found beside the outputs of an action.
#[derive(Clone, Debug, Default)]
pub(crate) struct SpanFile {
    /// The absolute path, as scanned.
    pub(crate) path: PathBuf,
    /// The path relative to the execution root, so that it compares with the `out` of a profile.
    pub(crate) relative: String,
    pub(crate) service_name: String,
    pub(crate) spans: Vec<JaegerSpan>,
    /// The index of the root span in `spans`.
    pub(crate) root: Option<usize>,
    /// The spans that name a parent that is not in this file, see [`root_span`].
    pub(crate) orphans: usize,
    /// Why this file could not be read at all.
    pub(crate) unreadable: Option<String>,
}

impl SpanFile {
    pub(crate) fn root(&self) -> Option<&JaegerSpan> {
        self.root.map(|index| &self.spans[index])
    }
}

/// Reads one span file. Returns `None` for a file that does not exist, and a file with the reason for any other
/// failure.
fn read_span_file(path: &Path, relative: String) -> Option<SpanFile> {
    let parsed = match fs::read(path) {
        Ok(source) => parse_span_file(&source),
        Err(error) if error.kind() == io::ErrorKind::NotFound => return None,
        Err(error) => Err(error.to_string()),
    };
    let mut file = parsed.unwrap_or_else(|error| SpanFile {
        unreadable: Some(error),
        ..SpanFile::default()
    });
    file.path = path.to_path_buf();
    file.relative = relative;
    Some(file)
}

/// Parses one span file. The reader reads the first JSON value and ignores what follows.
pub(crate) fn parse_span_file(source: &[u8]) -> Result<SpanFile, String> {
    let parsed: Jaeger = match serde_json::Deserializer::from_slice(source).into_iter::<Jaeger>().next() {
        Some(Ok(parsed)) => parsed,
        Some(Err(error)) => return Err(format!("not a Jaeger span file: {error}")),
        None => return Err("not a Jaeger span file: EOF".to_owned()),
    };
    // The exporter writes one trace per file. Each action writes a trace of its own: a trace id cannot go into an action
    // without becoming a part of its action key.
    let Some(entry) = parsed.data.into_iter().next() else {
        return Err("a Jaeger span file with no `data` entry".to_owned());
    };
    let (root, orphans) = root_span(&entry.spans);
    Ok(SpanFile {
        service_name: entry.processes.get("p1").map_or_default(|process| process.service_name.clone()),
        spans: entry.spans,
        root,
        orphans,
        ..SpanFile::default()
    })
}

/// Returns the root of the file, which is a span with no parent reference at all. Also returns the count of spans whose
/// parent reference names a span that is not in this file.
///
/// These are two different facts. A former version took an orphan as a root candidate, and a measurement tool must not.
/// `BatchSpanProcessor` dropped the span that ended last, so five of eight fragment files had no root. Each of them
/// joined on its earliest orphan. The phase table then showed `assemble distribution` with a count of 3, above its
/// own child `build ide` at 8. Nothing failed, and the number was wrong. A file that does not close is now a reported
/// miss, see [`super::join::reason_orphaned_spans`].
///
/// One root with many siblings is normal. A packing action writes a root and one child. The whole-tranche mode of the
/// packer writes one root with thousands of `pack jar` children in one file. When a file holds several true roots, the
/// function takes the earliest.
pub(crate) fn root_span(spans: &[JaegerSpan]) -> (Option<usize>, usize) {
    let present: HashSet<&str> = spans.iter().map(|span| span.span_id.as_str()).collect();
    let mut root: Option<usize> = None;
    let mut orphans = 0;
    for (index, span) in spans.iter().enumerate() {
        let parent = span.parent_span_id();
        if parent.is_empty() {
            if root.is_none_or(|current| span.start_time < spans[current].start_time) {
                root = Some(index);
            }
            continue;
        }
        if !present.contains(parent) {
            orphans += 1;
        }
    }
    (root, orphans)
}

/// Tells whether a `bazel-out` directory cannot hold the primary output of a packaging action and holds a large share of
/// the entries of the tree.
///
/// A runfiles tree is the most expensive one: a farm of links back to outputs that the walk reaches anyway. The rest are
/// scratch directories of the C++ and linker rules. `external` is not here: `@community//` is an external repository in
/// this monorepo, its outputs are below `external/community+/`, and half the packaging targets are its targets.
pub(crate) fn pruned_directory(name: &str) -> bool {
    name.ends_with(".runfiles") || name == "_tmp" || name == "_objs" || name == "_middlemen" || name.starts_with("_solib")
}

/// Returns each `*.spans.json` below `root`. Each file also carries its path in the form of the `out` of a profile:
/// relative to the parent of the `bazel-out` directory.
///
/// The walk covers the whole tree, not only the directories that the actions of this build wrote into. An action cache
/// hit writes no `action processing` event at all. So the span file of the previous run is in a directory that the
/// profile never names. That is exactly the file that the report must name as not of this build.
///
/// Each configuration directory has a walk of its own on the rayon pool. The work is `readdir` on a tree with many
/// links, and the file system limits it more than a core does.
///
/// The root is resolved through its links first. The default root is `out/bazel-out`, which is a link, and a walk that
/// does not follow links would find nothing below it.
pub(crate) fn scan_span_files(root: &Path) -> Result<Vec<SpanFile>> {
    let root = fscopy::resolve_links(root).unwrap_or_else(|_| root.to_path_buf());
    let base = root.parent().unwrap_or(&root).to_path_buf();
    let root_name = root.file_name().map_or_default(|name| name.to_string_lossy().into_owned());

    let mut found = Vec::new();
    let mut directories = Vec::new();
    for entry in fs::read_dir(&root).with_context(|| root.display().to_string())? {
        let entry = entry.with_context(|| root.display().to_string())?;
        let name = entry.file_name().to_string_lossy().into_owned();
        let file_type = entry.file_type().with_context(|| entry.path().display().to_string())?;
        if file_type.is_dir() {
            if !pruned_directory(&name) {
                directories.push(entry.path());
            }
            continue;
        }
        // `bazel-out` itself holds a few files, such as `stable-status.txt`. A walk of the configuration directories
        // only would miss a span file beside them.
        if name.ends_with(SPAN_FILE_SUFFIX)
            && let Some(file) = read_span_file(&entry.path(), format!("{root_name}/{name}"))
        {
            found.push(file);
        }
    }

    let walked = directories
        .par_iter()
        .map(|directory| walk_span_files(directory, &base))
        .collect::<Result<Vec<_>>>()?;
    found.extend(walked.into_iter().flatten());
    found.sort_by(|a, b| a.relative.cmp(&b.relative));
    Ok(found)
}

fn walk_span_files(directory: &Path, base: &Path) -> Result<Vec<SpanFile>> {
    let mut found = Vec::new();
    let mut walker = WalkDir::new(directory).into_iter();
    while let Some(entry) = walker.next() {
        let entry = match entry {
            Ok(entry) => entry,
            // Bazel can rewrite this tree during the walk, and that is no reason to report nothing.
            Err(error)
                if matches!(
                    error.io_error().map(io::Error::kind),
                    Some(io::ErrorKind::NotFound | io::ErrorKind::PermissionDenied)
                ) =>
            {
                continue;
            }
            Err(error) => return Err(error.into()),
        };
        let name = entry.file_name().to_string_lossy();
        if entry.file_type().is_dir() {
            if pruned_directory(&name) {
                walker.skip_current_dir();
            }
            continue;
        }
        if !name.ends_with(SPAN_FILE_SUFFIX) {
            continue;
        }
        let relative = entry
            .path()
            .strip_prefix(base)
            .ok()
            .and_then(distpath::slash_path)
            .unwrap_or_default();
        // A file that vanished during the walk is not a finding. Any other failure is a reported miss, and the walk
        // goes on. A killed measuring build leaves a truncated file, and the other 1 500 files still need their rows.
        if let Some(file) = read_span_file(entry.path(), relative) {
            found.push(file);
        }
    }
    Ok(found)
}
