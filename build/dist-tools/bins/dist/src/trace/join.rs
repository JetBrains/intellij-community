// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The join of the span files with the actions of a profile, and the merged trace.
//!
//! The merged trace copies each Bazel event as its bytes. The former tool wrote the same JSON values, but not the same
//! bytes. It escaped `<`, `>` and `&` in strings, and it removed the indentation inside a copied Bazel event. So
//! compare a merged trace with a saved trace of the former tool as JSON, not as bytes.

use std::collections::{BTreeMap, HashMap};

use serde::{Serialize, Serializer};
use serde_json::Value;
use serde_json::value::RawValue;

use super::profile::{ACTION_CATEGORY, Action, Profile, ProfileHeader};
use super::spans::{SPAN_FILE_SUFFIX, SpanFile};
use crate::trace::base_name;

/// The process of the lanes of Bazel in the merged trace. The merge adds the other processes.
pub(crate) const BAZEL_PROCESS_ID: i64 = 1;
const ACTION_SPANS_PROCESS_ID: i64 = 2;

/// How much slack the window check allows on each side after strict containment found nothing, in microseconds.
///
/// The check keeps the span file of the previous run out of the timeline of this build. An action cache hit leaves that
/// file in place, with no action event in this profile. The slack is for a clock that is a little off. It must not make
/// a window wide enough to take the next action of the same target.
const SPAN_JOIN_SLACK: i64 = 5 * 1_000_000;

/// Where the own attributes of a span are in the `args` of a merged event. One key, so that a producer cannot name an
/// attribute that collides with a field of this tool. Perfetto shows a nested object as a group that opens.
pub(crate) const SPAN_TAGS_KEY: &str = "span_tags";

/// The bucket of a critical-path component whose action this build did not run.
pub(crate) const CACHED_ELSEWHERE: &str = "(cached, not run in this build)";

/// One action and the span file that the action wrote.
#[derive(Clone, Debug)]
pub(crate) struct Joined {
    pub(crate) action: Action,
    pub(crate) file: SpanFile,
}

/// A span file that this build did not produce, and why it looks that way.
#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub(crate) struct UnjoinedFile {
    pub(crate) file: String,
    pub(crate) reason: String,
}

// Each reason is a different fact about the build. The counts are useful only when a reader can tell "the action was
// cached" from "the file is from another build".
pub(crate) const REASON_NO_ACTION: &str =
    "no action in this profile produced that output (an action cache hit leaves the previous run's file in place)";
pub(crate) const REASON_WRONG_TIME: &str = "the action ran, but the spans are from another run of it (clock skew, or a stale file)";
pub(crate) const REASON_AMBIGUOUS: &str = "two actions of that target ran inside the window these spans cover, so the \
                                           output name does not say which one wrote them";
pub(crate) const REASON_NO_ROOT: &str = "no span in this file is a root, so its span tree does not close - the file is \
                                         truncated or its producer dropped spans";

/// A fact about the file and not about the build. A broken file must not stop the report on the other 1 500 files, so
/// it is a miss and not an error.
pub(crate) fn reason_orphaned_spans(orphans: usize, spans: usize) -> String {
    format!(
        "{orphans} of its {spans} spans name a parent that is not in this file, so it is truncated or its producer \
         dropped spans - refusing to place it rather than rooting an orphan"
    )
}

/// A file that could not be read at all. A measuring build that was killed leaves a half-written file.
fn reason_unreadable(error: &str) -> String {
    format!("this file could not be read: {error}")
}

/// Returns how a span file is not usable, when it is not: unreadable, or with a span tree that does not close.
///
/// The orphan count comes before a missing root, because it states more. A file that lost its root has both, because
/// each span below the root becomes an orphan.
pub(crate) fn broken_file_reason(file: &SpanFile) -> Option<String> {
    if let Some(error) = &file.unreadable {
        return Some(reason_unreadable(error));
    }
    if file.orphans != 0 {
        return Some(reason_orphaned_spans(file.orphans, file.spans.len()));
    }
    if file.root.is_none() {
        return Some(REASON_NO_ROOT.to_owned());
    }
    None
}

/// Returns the extension of the last element of a path: the text from the last dot of the element, with that dot. The
/// extension is empty when the element has no dot.
fn profile_extension(path: &str) -> &str {
    let element_start = path.rfind('/').map_or(0, |slash| slash + 1);
    path[element_start..].rfind('.').map_or("", |dot| &path[element_start + dot..])
}

/// Attaches each span file to the action that wrote it.
///
/// The key is the primary output, because a build guarantees that it is unique. Two actions cannot produce the same
/// output, so an output names exactly one action. A trace id would be the obvious key, but it is not available. An id
/// passed into an action goes into the action key, and then the key of each action changes on each build. So the join
/// is after the fact, and the output path is what both sides know.
///
/// Two names are accepted for a primary output `foo.jar`: `foo.jar.spans.json` and `foo.spans.json`. The first name is
/// tried first, so a directory that holds `foo.jar` and `foo.jar.spans.json` never matches by the stem. The producers
/// in `community/platform/build-scripts/bazel-rules/` use the second name.
///
/// So the start time is a tiebreaker as well as a check. The stem name is not unique: actions can declare `X.home` and
/// `X.jar` in one directory, and both ask for `X.spans.json`. The output narrows the candidates, and the window picks
/// one. The root span of a joined file must start in the window of its action. Two actions of one target do not run at
/// the same time.
///
/// The window also keeps the file of a previous run out of the timeline of this build. It is the only thing that can
/// catch a remote action whose clock disagrees.
pub(crate) fn join_spans(profile: &Profile, files: Vec<SpanFile>) -> (Vec<Joined>, Vec<UnjoinedFile>) {
    let mut exact: HashMap<String, Vec<usize>> = HashMap::new();
    let mut stem: HashMap<String, Vec<usize>> = HashMap::new();
    for (index, action) in profile.actions.iter().enumerate() {
        if action.primary_output.is_empty() {
            continue;
        }
        exact
            .entry(format!("{}{SPAN_FILE_SUFFIX}", action.primary_output))
            .or_default()
            .push(index);
        let extension = profile_extension(&action.primary_output);
        if !extension.is_empty() {
            let without = &action.primary_output[..action.primary_output.len() - extension.len()];
            stem.entry(format!("{without}{SPAN_FILE_SUFFIX}")).or_default().push(index);
        }
    }

    let mut matches = Vec::new();
    let mut misses = Vec::new();
    for file in files {
        // Before any output match: a file whose span tree does not close gives no total for the action, however well its
        // name fits.
        if let Some(reason) = broken_file_reason(&file) {
            misses.push(UnjoinedFile {
                file: file.relative,
                reason,
            });
            continue;
        }
        let candidates = exact
            .get(&file.relative)
            .filter(|candidates| !candidates.is_empty())
            .or_else(|| stem.get(&file.relative))
            .map_or_default(Vec::as_slice);
        if candidates.is_empty() {
            misses.push(UnjoinedFile {
                file: file.relative,
                reason: REASON_NO_ACTION.to_owned(),
            });
            continue;
        }
        // Strict first, and only then with the slack. The slack tolerates a clock and does not widen a window. Two
        // actions of one target 2 s apart both fall in a window with 5 s of slack. The choice between them is the whole
        // job here.
        let mut in_window = candidates_around(profile, candidates, &file, 0);
        if in_window.is_empty() {
            in_window = candidates_around(profile, candidates, &file, SPAN_JOIN_SLACK);
        }
        match in_window.as_slice() {
            [index] => matches.push(Joined {
                action: profile.actions[*index].clone(),
                file,
            }),
            [] => misses.push(UnjoinedFile {
                file: file.relative,
                reason: REASON_WRONG_TIME.to_owned(),
            }),
            _ => misses.push(UnjoinedFile {
                file: file.relative,
                reason: REASON_AMBIGUOUS.to_owned(),
            }),
        }
    }
    matches.sort_by(|a, b| {
        a.action
            .start_micros
            .cmp(&b.action.start_micros)
            .then_with(|| a.file.relative.cmp(&b.file.relative))
    });
    (matches, misses)
}

/// Returns the candidate actions whose window holds the root span of the file, widened by `slack` on each side.
fn candidates_around(profile: &Profile, candidates: &[usize], file: &SpanFile, slack: i64) -> Vec<usize> {
    let Some(root) = file.root() else {
        return Vec::new();
    };
    let start = root.start_time - profile.start_epoch_micros();
    candidates
        .iter()
        .copied()
        .filter(|&index| {
            let action = &profile.actions[index];
            start >= action.start_micros - slack && start <= action.end_micros() + slack
        })
        .collect()
}

/// Returns the one trace id that each span in the merged file carries.
///
/// Each span file has its own random trace id, and that is correct. A shared id cannot go to a producer, because an
/// argument becomes a part of the action key. So the rewrite of the ids is the job of this tool.
///
/// The id comes from the build id and is not generated. So two runs of `trace` over one profile write the same file,
/// and a diff of two merged files is possible.
pub(crate) fn build_trace_id(header: &ProfileHeader) -> String {
    let id = header.build_id.replace('-', "");
    if id.len() >= 32 && id.is_char_boundary(32) {
        return id[..32].to_owned();
    }
    format!("{:016x}{:016x}", fnv64a(&header.build_id), fnv64a(&header.date))
}

/// Returns the synthetic span that the slice of the action stands for, so that the root span of a file has a parent. It
/// comes from the primary output, which names exactly one action.
pub(crate) fn action_span_id(action: &Action) -> String {
    format!("{:016x}", fnv64a(&action.primary_output))
}

/// FNV-1a with 64 bits. Earlier merged traces use the same hash, so a new merged trace of a build keeps the same ids.
fn fnv64a(text: &str) -> u64 {
    text.bytes().fold(0xcbf2_9ce4_8422_2325, |hash, byte| {
        (hash ^ u64::from(byte)).wrapping_mul(0x0000_0100_0000_01b3)
    })
}

/// The process of the track of a joined action, when its span file names no service.
const UNNAMED_SERVICE: &str = "(no service name)";

fn service_of(file: &SpanFile) -> &str {
    if file.service_name.is_empty() {
        UNNAMED_SERVICE
    } else {
        &file.service_name
    }
}

/// One event that this tool adds. The declaration order is the field order of the output, and the serializer omits an
/// empty `cat` and empty `args`. `ts` and `dur` are always present. Zero is a real value, and an `X` event with no
/// `dur` is not a closed slice.
#[derive(Serialize)]
struct EmittedEvent<'a> {
    #[serde(skip_serializing_if = "str::is_empty")]
    cat: &'a str,
    name: &'a str,
    ph: &'a str,
    ts: i64,
    dur: i64,
    pid: i64,
    tid: i64,
    #[serde(skip_serializing_if = "BTreeMap::is_empty")]
    args: BTreeMap<&'static str, Value>,
}

#[derive(Serialize)]
struct MergedProfile<'a> {
    #[serde(rename = "otherData")]
    other_data: &'a ProfileHeader,
    #[serde(rename = "traceEvents")]
    trace_events: EventList<'a>,
}

struct EventList<'a> {
    original: &'a [Box<RawValue>],
    added: &'a [EmittedEvent<'a>],
}

/// One event of the merged trace: an event of Bazel as the profile holds it, or an event that this tool adds.
#[derive(Serialize)]
#[serde(untagged)]
enum MergedEvent<'a> {
    Original(&'a RawValue),
    Added(&'a EmittedEvent<'a>),
}

impl Serialize for EventList<'_> {
    fn serialize<S: Serializer>(&self, serializer: S) -> Result<S::Ok, S::Error> {
        serializer.collect_seq(
            self.original
                .iter()
                .map(|event| MergedEvent::Original(event))
                .chain(self.added.iter().map(MergedEvent::Added)),
        )
    }
}

/// Returns the events of Bazel as Bazel wrote them, plus one track per joined action. A track holds a copy of the slice
/// of the action, with the spans of the action inside it.
///
/// The copy is the point. The literal nesting would put the spans on the executor thread of Bazel that ran the action,
/// and that would be wrong. That thread already carries the own sub-slices of the action, such as `check cache hit` and
/// `local execution`. A span tree that starts with the action would only partly overlap them. A trace viewer draws
/// slices that partly overlap on one track as a malformed stack. A track per action holds the action slice and nothing
/// else, so the nesting is real. Each span keeps its own time through the `profile_start_ts` anchor.
///
/// The tracks are grouped into one process per `serviceName`. The producers use different service names on purpose: the
/// Kotlin actions use their root span name, and the packer uses `content-module-packer`. It is the one field that
/// states which binary a lane came from.
///
/// Each emitted span carries the trace id of the build from [`build_trace_id`]. The root span of each file gets the
/// synthetic span of its action as its parent. The trace-event form draws by process, thread and time, not by these
/// ids. The rewrite keeps the ids in the file coherent, one build and not N unrelated traces.
pub(crate) fn merge(profile: &Profile, matches: &[Joined]) -> Vec<u8> {
    let mut added: Vec<EmittedEvent<'_>> = Vec::with_capacity(8 * matches.len());
    let mut emit = |event| added.push(event);

    if !matches.is_empty() {
        let trace_id = build_trace_id(&profile.header);

        let mut services: Vec<&str> = Vec::new();
        for joined in matches {
            let service = service_of(&joined.file);
            if !services.contains(&service) {
                services.push(service);
            }
        }
        services.sort_unstable();
        let mut process: HashMap<&str, i64> = HashMap::with_capacity(services.len());
        for (process_id, service) in (ACTION_SPANS_PROCESS_ID..).zip(&services) {
            process.insert(*service, process_id);
            emit(metadata("process_name", process_id, 0, "name", Value::from(*service)));
            emit(metadata(
                "process_sort_index",
                process_id,
                0,
                "sort_index",
                Value::from(BAZEL_PROCESS_ID + 1 + process_id - ACTION_SPANS_PROCESS_ID),
            ));
        }

        let anchor = profile.start_epoch_micros();
        let mut tracks: HashMap<i64, i64> = HashMap::new();
        for joined in matches {
            let action = &joined.action;
            let service = service_of(&joined.file);
            let process_id = process[service];
            let track = tracks.entry(process_id).or_default();
            *track += 1;
            let track = *track;
            let label = if action.mnemonic.is_empty() {
                "(no mnemonic)"
            } else {
                &action.mnemonic
            };
            let parent = action_span_id(action);
            emit(metadata(
                "thread_name",
                process_id,
                track,
                "name",
                Value::from(format!("{label} {}", base_name(&action.primary_output))),
            ));
            emit(metadata("thread_sort_index", process_id, track, "sort_index", Value::from(track)));
            emit(EmittedEvent {
                cat: ACTION_CATEGORY,
                name: &action.name,
                ph: "X",
                ts: action.start_micros,
                dur: action.duration_micros,
                pid: process_id,
                tid: track,
                args: BTreeMap::from([
                    ("mnemonic", Value::from(action.mnemonic.as_str())),
                    ("target", Value::from(action.target.as_str())),
                    ("out", Value::from(action.primary_output.as_str())),
                    ("spans", Value::from(joined.file.relative.as_str())),
                    ("trace_id", Value::from(trace_id.as_str())),
                    ("span_id", Value::from(parent.as_str())),
                ]),
            });
            for span in &joined.file.spans {
                let mut arguments = BTreeMap::from([
                    ("span_id", Value::from(span.span_id.as_str())),
                    ("trace_id", Value::from(trace_id.as_str())),
                    ("epoch_micros", Value::from(span.start_time)),
                    ("service", Value::from(service)),
                ]);
                // The own trace id of the file stays beside the rewritten one. It identifies the file of the span.
                // Without it, a disagreement with the producer could not be proved.
                if !span.trace_id.is_empty() {
                    arguments.insert("source_trace_id", Value::from(span.trace_id.as_str()));
                }
                let own_parent = span.parent_span_id();
                let parent_span = if own_parent.is_empty() { parent.as_str() } else { own_parent };
                arguments.insert("parent_span_id", Value::from(parent_span));
                // The own attributes of the producer go below one key of their own. The attribute names are free and
                // grow. Otherwise a tag named `service` would give a lane to the wrong binary, and nothing in the file
                // would show it.
                if !span.tags.is_empty() {
                    // Sorted by key, so that the tag order of the producer does not change the bytes. A later tag of
                    // the same key wins.
                    let tags: BTreeMap<String, Value> = span.tags.iter().map(|tag| (tag.key.clone(), tag.value())).collect();
                    arguments.insert(SPAN_TAGS_KEY, Value::Object(tags.into_iter().collect()));
                }
                emit(EmittedEvent {
                    cat: "action span",
                    name: &span.operation_name,
                    ph: "X",
                    ts: span.start_time - anchor,
                    dur: span.duration,
                    pid: process_id,
                    tid: track,
                    args: arguments,
                });
            }
        }
    }

    let document = MergedProfile {
        other_data: &profile.header,
        trace_events: EventList {
            original: &profile.events,
            added: &added,
        },
    };
    // The document holds strings, numbers and maps of them, so the encoding cannot fail.
    serde_json::to_vec(&document).expect("the merged trace is JSON")
}

fn metadata(name: &'static str, process_id: i64, thread_id: i64, key: &'static str, value: Value) -> EmittedEvent<'static> {
    EmittedEvent {
        cat: "",
        name,
        ph: "M",
        ts: 0,
        dur: 0,
        pid: process_id,
        tid: thread_id,
        args: BTreeMap::from([(key, value)]),
    }
}
