// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the span file reader and of the span tags in the merged trace.

use super::*;

/// The reader against the real files: the fields that it reads are beside fields that it must ignore. It reads the
/// root, the parent link, the microsecond times, the service name and the typed tags.
#[test]
fn the_span_file_reader_against_the_real_producer_files() {
    for name in [REAL_PACKED_JAR, REAL_FAILED_JAR, REAL_RUST_PACKED_JAR] {
        let file = parse_span_file(&read_bytes(testdata(name))).unwrap();
        assert_eq!(file.service_name, "content-module-packer", "{name}");
        assert_eq!(file.spans.len(), 2, "{name}");
        // The root is the span that nothing in the file parents. The real files write no `references` key on it.
        let root = file.root().unwrap_or_else(|| panic!("{name}: no root"));
        assert_eq!(root.operation_name, "pack content modules", "{name}");
        assert!(
            root.start_time >= 1_700_000_000_000_000,
            "{name}: startTime is not epoch microseconds"
        );
        let child = &file.spans[1];
        assert_eq!(child.parent_span_id(), root.span_id, "{name}");
        let tags: HashMap<&str, Value> = child.tags.iter().map(|tag| (tag.key.as_str(), tag.value())).collect();
        // A `long` written as the string "1" must come back as the number 1.
        assert!(
            tags["sources"].as_i64().is_some_and(|sources| sources >= 1),
            "{name}: sources came back as {:?}",
            tags["sources"]
        );
        assert!(
            tags["jar"].as_str().is_some_and(|jar| !jar.is_empty()),
            "{name}: jar came back as {:?}",
            tags["jar"]
        );
    }

    // Only the failed one is marked failed, on each span, with a `boolean` tag written as the string "true".
    let failed = parse_span_file(&read_bytes(testdata(REAL_FAILED_JAR))).unwrap();
    assert!(failed.spans.iter().all(crate::trace::spans::JaegerSpan::failed));
    for name in [REAL_PACKED_JAR, REAL_RUST_PACKED_JAR] {
        let clean = parse_span_file(&read_bytes(testdata(name))).unwrap();
        assert!(clean.spans.iter().all(|span| !span.failed()), "{name}");
    }
}

/// A file that the exporter did not close is a truncated JSON document. The scan reports it by name, as a miss, and
/// goes on. A killed measuring run leaves exactly this, and the tool must survive it.
#[test]
fn a_truncated_span_file_is_reported_by_name_and_does_not_fail_the_run() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/half.jar.spans.json",
        r#"{"data":[{"traceID":"aa","processes":{"p1":{"serviceName":"x","tags":[]}},"spans":["#,
    );
    // A healthy file beside it: the broken one must not cost this one its row.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text("content-module-packer", &[span("aa", "", "pack jar", 7_100_000, 200_000)]),
    );
    let files = scan(dir);
    assert_eq!(files.len(), 2);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!(matches.len(), 1);
    assert_eq!(matches[0].file.relative, "bazel-out/cfg/bin/build/mod.spans.json");
    assert_eq!(misses.len(), 1);
    assert!(misses[0].reason.contains("could not be read"), "{misses:?}");
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);
    let rendered = rendered_summary(&summary);
    assert!(rendered.contains("half.jar.spans.json"), "{rendered}");
    assert!(rendered.contains("pack jar"), "{rendered}");
}

/// A file whose spans name a parent that is not in the file is broken. The join must report it and not root it on its
/// earliest orphan. This is the regression test of the `BatchSpanProcessor` defect.
#[test]
fn a_span_file_whose_parent_is_missing_is_reported_not_rooted() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text(
            "content-module-packer",
            &[
                span("aa", "ffffffffffffffff", "pack jar", 7_100_000, 200_000),
                span("bb", "ffffffffffffffff", "pack jar", 7_150_000, 100_000),
            ],
        ),
    );
    let files = scan(dir);
    assert_eq!(files.len(), 1);
    // The parse separates the two facts: no span is without a parent, and both name an absent parent.
    assert!(files[0].root.is_none(), "rooted an orphan");
    assert_eq!(files[0].orphans, 2);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert!(matches.is_empty(), "joined a file whose span tree does not close");
    assert_eq!(misses.len(), 1);
    assert_eq!(misses[0].reason, reason_orphaned_spans(2, 2));
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);
    assert_eq!((summary.span_files.unjoined, summary.span_files.joined), (1, 0));
    let rendered = rendered_summary(&summary);
    assert!(
        rendered.contains("bazel-out/cfg/bin/build/mod.spans.json") && rendered.contains("name a parent that is not in this file"),
        "{rendered}"
    );
}

/// A file that lost only its root is the same kind of broken, and reports the orphan that is left.
#[test]
fn a_span_file_missing_only_its_root_is_reported() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text(
            "content-module-packer",
            &[
                span("aa", "ffffffffffffffff", "pack content modules", 7_100_000, 200_000),
                span("bb", "aa", "pack jar", 7_110_000, 100_000),
            ],
        ),
    );
    let (matches, misses) = join_spans(&parsed, scan(dir));
    assert!(matches.is_empty());
    assert_eq!(misses.len(), 1);
    assert_eq!(misses[0].reason, reason_orphaned_spans(1, 2));
}

/// A producer attribute can have any name, also the name of a field of this tool, and must not overwrite that field.
#[test]
fn a_producer_tag_cannot_overwrite_the_tools_own_fields() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    // Each key that the merge writes, claimed as a producer attribute of one span.
    let hostile = format!(
        r#"{{"traceID":"9c1e6f3b4a5d8e2f0b7c1a3d5e7f9012","spanID":"aa","operationName":"pack jar","processID":"p1","startTime":{},"duration":200000,"tags":[{{"key":"service","type":"string","value":"not-the-producer"}},{{"key":"span_id","type":"string","value":"deadbeef"}},{{"key":"trace_id","type":"string","value":"deadbeef"}},{{"key":"parent_span_id","type":"string","value":"deadbeef"}},{{"key":"source_trace_id","type":"string","value":"deadbeef"}},{{"key":"epoch_micros","type":"long","value":"1"}}]}}"#,
        anchor_of(FIXTURE_START_MILLIS) + 7_100_000
    );
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text("content-module-packer", &[hostile]),
    );
    let (matches, misses) = join_spans(&parsed, scan(dir));
    assert_eq!(matches.len(), 1, "{misses:?}");
    let (_, added) = merged_events(&merge(&parsed, &matches));
    let span = added.iter().find(|event| event.name == "pack jar").expect("the span was emitted");
    // The own fields of the tool, unchanged.
    assert_eq!(span.arg("service"), r#""content-module-packer""#);
    assert_eq!(span.arg("span_id"), r#""aa""#);
    assert_ne!(span.arg("epoch_micros"), "1");
    // And the values of the producer are all there, below their own key.
    assert_eq!(span.producer_tag("service"), r#""not-the-producer""#);
    assert_eq!(span.producer_tag("epoch_micros"), "1");
}

/// `ts` and `dur` are written even when zero. A span whose duration truncates to 0 us is a real span, and an `X` event
/// with no `dur` is not a closed slice.
#[test]
fn a_zero_duration_span_still_carries_its_duration() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text("content-module-packer", &[span("aa", "", "pack jar", 7_100_000, 0)]),
    );
    let (matches, _) = join_spans(&parsed, scan(dir));
    assert_eq!(matches.len(), 1);
    // Read as text: an absent `dur` and a `dur` of 0 both decode to zero, so a typed read cannot tell them apart.
    let texts: Vec<String> = merged_document(&merge(&parsed, &matches))
        .iter()
        .map(Value::to_string)
        .filter(|text| text.contains(r#""pack jar""#))
        .collect();
    assert_eq!(texts.len(), 1);
    assert!(texts[0].contains(r#""dur":0"#) && texts[0].contains(r#""ts":"#), "{}", texts[0]);
}
