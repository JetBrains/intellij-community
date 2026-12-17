// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the join of the span files to the actions of the Bazel profile.

use super::*;

/// The whole command over one real span file that joins and one crafted file that does not.
#[test]
fn trace_joins_a_real_span_file_and_reports_an_unjoined_one() {
    let dir = TempDir::new();
    let dir = dir.path();
    let real = read_bytes(testdata(REAL_PACKED_JAR));
    // Anchor the profile so that the root span of the real file is 200 ms into the action that starts 1 s into the build.
    let start_millis = (root_start_of(&real) - 1_200_000) / 1000;
    let profile_file = craft_profile(dir, start_millis, true, true);
    write_span_file(dir, "bazel-out/cfg/bin/build/frag.jar.spans.json", &real);
    // Nothing in the profile produced `gone.jar`: what an action cache hit leaves from the previous run. No real run can
    // produce a file whose action is absent from the profile, so this fixture is crafted.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/gone.jar.spans.json",
        span_file_text("content-module-packer", &[span("dd", "", "pack content modules", 0, 100)]),
    );

    let parsed = read_profile(&profile_file).unwrap();
    let files = scan(dir);
    assert_eq!(files.len(), 2, "scanned span files");
    let found = files.len();

    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!(matches.len(), 1);
    assert_eq!(matches[0].action.mnemonic, "IntellijDevFragment");
    assert_eq!(misses.len(), 1);
    assert_eq!(misses[0].reason, REASON_NO_ACTION);
    assert_eq!(misses[0].file, "bazel-out/cfg/bin/build/gone.jar.spans.json");

    let merged = merge(&parsed, &matches);
    let summary = summarize(&parsed, &matches, misses, &dir.join("bazel-out").display().to_string(), found);
    assert_eq!(
        (summary.span_files.found, summary.span_files.joined, summary.span_files.unjoined),
        (2, 1, 1)
    );
    // The numbers of the real file in microseconds, and none of the unjoined file. The self time of the root is its 856
    // minus the 640 of its one child. This is real data, and the reason why the two columns differ.
    assert_eq!(
        summary.spans,
        [
            span_row("pack content modules", 1, 856, 216, 856),
            span_row("pack jar", 1, 640, 640, 640)
        ]
    );

    let (original, added) = merged_events(&merged);
    // Field for field: the merge keeps each event of Bazel.
    let events: Vec<Value> = parsed
        .events
        .iter()
        .map(|event| serde_json::from_str(event.get()).unwrap())
        .collect();
    assert_eq!(original, events, "the merge rewrote an event of Bazel");
    // And as its text: the merge copies the text of each event, so a float keeps each digit and the fields keep their
    // order.
    let text = String::from_utf8(merged).unwrap();
    for event in &parsed.events {
        assert!(text.contains(event.get()), "the merge rewrote the text of {}", event.get());
    }

    // The lane is keyed on the `serviceName` of the span file, which differs by producer on purpose.
    assert!(
        has_metadata(&added, "process_name", r#""content-module-packer""#),
        "no process named after the service of the producer:\n{added:?}"
    );

    // The trace-id rewrite: one id of the build on each emitted span, and the root of each file below its action.
    let trace_id = build_trace_id(&parsed.header);
    assert_eq!(trace_id, "bdae6c2ffe8149bfa09b1d096d5b7dd4");
    let action_span = action_span_id(&matches[0].action);
    let slices: Vec<&MergedEvent> = added.iter().filter(|event| event.phase == "X").collect();
    for event in &slices {
        assert_eq!(event.arg("trace_id"), format!("\"{trace_id}\""), "{:?}", event.name);
    }
    assert_eq!(slices.len(), 3, "the action plus its two spans");
    let (action, root, child) = (slices[0], slices[1], slices[2]);
    assert_eq!(action.arg("span_id"), format!("\"{action_span}\""));
    assert_eq!(root.arg("parent_span_id"), format!("\"{action_span}\""));
    assert_eq!(child.arg("parent_span_id"), r#""24a50b0e054c82ce""#);
    // The own trace id of the file stays beside the rewritten one, so a disagreement with the producer stays provable.
    assert_eq!(root.arg("source_trace_id"), r#""d5a45fa46ab807793787a88a7f42e318""#);

    // Each scalar tag arrives from the producers as a JSON string whatever its `type` states. The merged trace carries
    // real numbers.
    assert_eq!(child.producer_tag("sources"), "2");
    assert_eq!(child.producer_tag("bytes"), "789");
    assert_eq!(child.producer_tag("jar"), r#""example.jar""#);

    // The nesting is real only if each span is inside the action copy that leads the track.
    for one in [root, child] {
        assert_eq!(
            (one.process_id, one.thread_id),
            (action.process_id, action.thread_id),
            "{:?}",
            one.name
        );
        assert!(
            one.timestamp >= action.timestamp && one.timestamp + one.duration <= action.timestamp + action.duration,
            "{:?} escapes its action",
            one.name
        );
    }

    let rendered = rendered_summary(&summary);
    for expected in [
        "2 found, 1 joined, 1 unjoined",
        "pack content modules 1 0.00s 0.00s 0",
        "Unjoined span files: 1",
        REASON_NO_ACTION,
    ] {
        assert!(rendered.contains(expected), "the summary does not hold {expected:?}:\n{rendered}");
    }
}

/// The tallies and the printed tables, on crafted spans. The durations of the real files are below one millisecond, and
/// a table in which each row reads `0.00s` proves nothing about the arithmetic.
#[test]
fn summary_tallies_and_tables() {
    let dir = TempDir::new();
    let dir = dir.path();
    let profile_file = craft_profile(dir, FIXTURE_START_MILLIS, true, true);
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/frag.jar.spans.json",
        span_file_text(
            "assemble distribution",
            &[
                span("aa", "", "layout platform", 1_200_000, 3_000_000),
                span("bb", "aa", "build plugins", 1_500_000, 2_000_000),
                span("cc", "aa", "collect plugin component metadata", 3_600_000, 500_000),
            ],
        ),
    );

    let parsed = read_profile(&profile_file).unwrap();
    assert!(
        parsed.with_primary_output && parsed.with_target_label,
        "the fixture profile lost its measuring-run fields"
    );
    let files = scan(dir);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!((matches.len(), misses.len()), (1, 0), "{misses:?}");
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);

    assert_eq!(summary.profile.critical_path_micros, 6_500_030);
    // One component per attribution tier: the fragment by its name, `runfiles for //build:mod` by its window, and the
    // `GoStdlib` action that this build did not run. A cache hit writes no action event, so its mnemonic is not in the
    // profile, and a guess from the progress message would invent one.
    assert_eq!(summary.critical_path_unattributed.len(), 1);
    assert_eq!(
        summary.critical_path_unattributed[0].name,
        "action 'GoStdlib external/rules_go+/stdlib_/pkg'"
    );
    assert_eq!(summary.critical_path_unattributed[0].total_micros, 500_000);

    let want = [
        ("IntellijDevFragment", 1, 5_000_000, 5_000_000),
        ("ContentModuleJar", 1, 1_000_000, 1_000_030),
        (CACHED_ELSEWHERE, 0, 0, 500_000),
    ];
    assert_eq!(summary.mnemonics.len(), want.len(), "{:?}", summary.mnemonics);
    for (row, (mnemonic, count, total, critical)) in summary.mnemonics.iter().zip(want) {
        let MnemonicRow {
            mnemonic: got_mnemonic,
            count: got_count,
            total_micros,
            critical_path_micros,
            critical_path_share,
        } = row;
        assert_eq!(
            (got_mnemonic.as_str(), *got_count, *total_micros, *critical_path_micros),
            (mnemonic, count, total, critical)
        );
        assert_eq!(
            format!("{critical_path_share:.4}"),
            format!("{:.4}", critical as f64 / 6_500_030.0),
            "{mnemonic}"
        );
    }

    // `layout platform` holds `collect plugin component metadata`, so 3.00s of wall clock is 0.50s of own work. The
    // other two rows have no children, and their two columns agree.
    assert_eq!(
        summary.spans,
        [
            span_row("layout platform", 1, 3_000_000, 500_000, 3_000_000),
            span_row("build plugins", 1, 2_000_000, 2_000_000, 2_000_000),
            span_row("collect plugin component metadata", 1, 500_000, 500_000, 500_000),
        ]
    );

    let rendered = rendered_summary(&summary);
    for expected in [
        "IntellijDevFragment 1 5.00s 5.00s 76.9%",
        "ContentModuleJar 1 1.00s 1.00s 15.4%",
        &format!("{CACHED_ELSEWHERE} 0 0.00s 0.50s 7.7%"),
        &format!("{CACHED_ELSEWHERE}: 1 components, listed in --json"),
        "layout platform 1 3.00s 0.50s 3.00s 0",
        "collect plugin component metadata 1 0.50s 0.50s 0.50s 0",
    ] {
        assert!(rendered.contains(expected), "the summary does not hold {expected:?}:\n{rendered}");
    }
    assert!(!rendered.contains("marked failed"), "a clean build has failed spans:\n{rendered}");
}

/// A failed run still writes its span file. So the summary must tell a phase that is fast because it stopped apart from
/// a phase that is fast.
#[test]
fn failed_run_spans_are_counted_and_flagged() {
    let dir = TempDir::new();
    let dir = dir.path();
    let real = read_bytes(testdata(REAL_FAILED_JAR));
    let start_millis = (root_start_of(&real) - 1_200_000) / 1000;
    let profile_file = craft_profile(dir, start_millis, true, true);
    write_span_file(dir, "bazel-out/cfg/bin/build/frag.jar.spans.json", &real);

    let parsed = read_profile(&profile_file).unwrap();
    let files = scan(dir);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!(matches.len(), 1, "{misses:?}");
    let merged = merge(&parsed, &matches);
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);
    for row in &summary.spans {
        assert_eq!(row.errors, row.count, "each span in this file is marked failed: {row:?}");
    }
    let rendered = rendered_summary(&summary);
    assert!(
        rendered.contains("2 of the joined spans are marked failed"),
        "the failure is not reported:\n{rendered}"
    );

    // The error tags reach the merged trace, so the failure shows where the timing is.
    let (_, added) = merged_events(&merged);
    let failures: Vec<&MergedEvent> = added
        .iter()
        .filter(|event| event.phase == "X" && event.category == "action span")
        .collect();
    for event in &failures {
        assert_eq!(event.producer_tag("error"), "true", "{:?}", event.name);
        assert!(
            event.producer_tag("error.message").contains("no such file or directory"),
            "{:?} carries no error message",
            event.name
        );
    }
    assert_eq!(failures.len(), 2);
}

/// Two files of one worker process, whose windows overlap and whose trace ids are independent.
///
/// This is the adversarial case for both halves of the design. The join cannot use the window here: both actions ran at
/// once, and each root span falls in both windows. So the output path separates them. The stem-collision test is the
/// mirror image. And the rewrite has two different trace ids to join into one.
#[test]
fn two_worker_files_join_by_output_and_share_one_build_trace_id() {
    let dir = TempDir::new();
    let dir = dir.path();
    let (first, second) = (read_bytes(testdata(REAL_WORKER_A)), read_bytes(testdata(REAL_WORKER_B)));
    let start_millis = (root_start_of(&first) - 1_200_000) / 1000;
    // Two actions with the same window, so only the output path can tell their span files apart.
    let text = format!(
        r#"{{
  "otherData": {{"bazel_version": "b", "build_id": "bdae6c2f-fe81-49bf-a09b-1d096d5b7dd4", "output_base": "/o",
                "date": "d", "profile_start_ts": {start_millis}}},
  "traceEvents": [
    {{"cat": "action processing", "name": "PackContentModuleJar a.jar", "ph": "X", "ts": 1000000, "dur": 2000000,
     "pid": 1, "out": "bazel-out/cfg/bin/build/a.jar",
     "args": {{"target": "//build:a", "mnemonic": "PackContentModuleJar"}}, "tid": 1}},
    {{"cat": "action processing", "name": "PackContentModuleJar b.jar", "ph": "X", "ts": 1000000, "dur": 2000000,
     "pid": 1, "out": "bazel-out/cfg/bin/build/b.jar",
     "args": {{"target": "//build:b", "mnemonic": "PackContentModuleJar"}}, "tid": 2}}
  ]
}}
"#
    );
    let profile_file = dir.join("workers.profile.json");
    write_file(&profile_file, text);
    let parsed = read_profile(&profile_file).unwrap();
    write_span_file(dir, "bazel-out/cfg/bin/build/a.spans.json", &first);
    write_span_file(dir, "bazel-out/cfg/bin/build/b.spans.json", &second);

    let (matches, misses) = join_spans(&parsed, scan(dir));
    assert_eq!((matches.len(), misses.len()), (2, 0), "{misses:?}");
    // Each file reached the action whose output names it, not the other one.
    for joined in &matches {
        let output = crate::trace::base_name(&joined.action.primary_output);
        let wanted = output.strip_suffix(".jar").unwrap();
        assert_eq!(
            crate::trace::base_name(&joined.file.relative),
            format!("{wanted}.spans.json"),
            "joined to {}",
            joined.action.primary_output
        );
        let jar = joined
            .file
            .spans
            .iter()
            .flat_map(|span| &span.tags)
            .filter(|tag| tag.key == "jar")
            .map(crate::trace::spans::JaegerTag::plain)
            .next_back()
            .unwrap_or_default();
        assert_eq!(jar, format!("{wanted}.jar"));
    }

    // One trace id of the build over both files, each file keeping its own as `source_trace_id`.
    let trace_id = build_trace_id(&parsed.header);
    let (_, added) = merged_events(&merge(&parsed, &matches));
    let spans: Vec<&MergedEvent> = added
        .iter()
        .filter(|event| event.phase == "X" && event.category == "action span")
        .collect();
    assert_eq!(spans.len(), 4, "the two spans of each of the two files");
    let mut sources = HashSet::new();
    for event in &spans {
        assert_eq!(event.arg("trace_id"), format!("\"{trace_id}\""), "{:?}", event.name);
        sources.insert(event.arg("source_trace_id"));
    }
    assert_eq!(
        sources,
        HashSet::from([
            r#""be80c6f5cc471f92f49d4832aabae214""#.to_owned(),
            r#""fb9913f71d9534b778d2ad845e63d796""#.to_owned()
        ])
    );
}

/// The crafted helper above serves the join tests, and this test makes it evidence and not a guess. The fields that it
/// writes are exactly the fields of a real producer. If a producer adds one, this test fails.
#[test]
fn the_crafted_span_shape_agrees_with_the_real_files() {
    let keys_of = |content: &[u8]| -> Vec<Vec<String>> {
        let document: Value = serde_json::from_slice(content).unwrap();
        document["data"][0]["spans"]
            .as_array()
            .unwrap()
            .iter()
            .map(|span| {
                let mut keys: Vec<String> = span.as_object().unwrap().keys().cloned().collect();
                keys.sort();
                keys
            })
            .collect()
    };
    let crafted = keys_of(
        span_file_text(
            "content-module-packer",
            &[span("aa", "", "pack content modules", 0, 100), span("bb", "aa", "pack jar", 10, 50)],
        )
        .as_bytes(),
    );
    for name in [REAL_PACKED_JAR, REAL_RUST_PACKED_JAR] {
        assert_eq!(crafted, keys_of(&read_bytes(testdata(name))), "{name}");
    }
}

/// A profile of a run without the measuring flags joins nothing, and the tool says so. Otherwise the run would print a
/// timeline of Bazel only that reads like a finished measurement.
#[test]
fn a_profile_without_primary_outputs_is_refused() {
    let dir = TempDir::new();
    let parsed = read_profile(&craft_profile(dir.path(), FIXTURE_START_MILLIS, false, true)).unwrap();
    assert!(!parsed.with_primary_output);
    check_profile_fields(&parsed, 0).expect("a profile with no span files to join");
    let error = check_profile_fields(&parsed, 7).unwrap_err().to_string();
    for expected in ["7 span files", "--experimental_profile_include_primary_output"] {
        assert!(error.contains(expected), "the refusal does not name {expected:?}: {error}");
    }
    // The join must agree, and not match on something weaker.
    let file = SpanFile {
        relative: "bazel-out/cfg/bin/build/frag.jar.spans.json".to_owned(),
        ..SpanFile::default()
    };
    let (matches, misses) = join_spans(&parsed, vec![file]);
    assert_eq!((matches.len(), misses.len()), (0, 1));
}

/// The output path names the action, but only the start time says that the file is of this run. An action cache hit
/// runs nothing and leaves the file of the previous run in place under the same name.
#[test]
fn a_stale_span_file_is_unjoined_by_its_start_time() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    // An hour before this profile started, under the name that the second action of the profile would claim.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.jar.spans.json",
        span_file_text("content-module-packer", &[span("aa", "", "pack jar", -3600 * 1_000_000, 200_000)]),
    );
    let (matches, misses) = join_spans(&parsed, scan(dir));
    assert!(matches.is_empty(), "joined a file from an hour earlier");
    assert_eq!(misses.len(), 1);
    assert_eq!(misses[0].reason, REASON_WRONG_TIME);
}

/// `<output>.spans.json` is one name, and `<output stem>.spans.json` is the other, which the producers use.
#[test]
fn a_stem_named_span_file_joins() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text("content-module-packer", &[span("aa", "", "pack jar", 7_100_000, 200_000)]),
    );
    let (matches, misses) = join_spans(&parsed, scan(dir));
    assert_eq!(matches.len(), 1, "{misses:?}");
    assert_eq!(matches[0].action.primary_output, "bazel-out/cfg/bin/build/mod.jar");
}

/// That stem is not unique: actions can declare `X.home` and `X.jar` in one directory, and both ask for `X.spans.json`.
/// The window picks the right one, so an output name with several candidates must not be a miss.
///
/// The fixture is a plain `--profile=x.json`, and the reader reads it the same way: the gzip magic bytes tell the two
/// apart, not the extension.
#[test]
fn a_stem_collision_is_resolved_by_the_window() {
    let dir = TempDir::new();
    let dir = dir.path();
    let text = format!(
        r#"{{
  "otherData": {{"bazel_version": "b", "build_id": "i", "output_base": "/o", "date": "d", "profile_start_ts": {FIXTURE_START_MILLIS}}},
  "traceEvents": [
    {{"cat": "action processing", "name": "IntellijDevFragment build/frag.home", "ph": "X", "ts": 1000000,
     "dur": 2000000, "pid": 1, "out": "bazel-out/cfg/bin/build/frag.home",
     "args": {{"target": "//build:frag", "mnemonic": "IntellijDevFragment"}}, "tid": 1}},
    {{"cat": "action processing", "name": "ContentModuleJar build/frag.jar", "ph": "X",
     "ts": 5000000, "dur": 1000000, "pid": 1, "out": "bazel-out/cfg/bin/build/frag.jar",
     "args": {{"target": "//build:frag", "mnemonic": "ContentModuleJar"}}, "tid": 1}}
  ]
}}
"#
    );
    let profile_file = dir.join("plain.profile.json");
    write_file(&profile_file, text);
    let parsed = read_profile(&profile_file).unwrap();
    // The spans are in the window of the second action, so only the second can claim them.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/frag.spans.json",
        span_file_text(
            "collect packed jars",
            &[span("aa", "", "collect platform jars", 5_100_000, 800_000)],
        ),
    );
    let (matches, misses) = join_spans(&parsed, scan(dir));
    assert_eq!(matches.len(), 1, "{misses:?}");
    assert_eq!(matches[0].action.mnemonic, "ContentModuleJar");
}

/// When the window cannot tell the candidates apart either, the file is reported and not attached to a guess.
#[test]
fn a_span_file_whose_window_matches_two_actions_is_reported_ambiguous() {
    let action = |mnemonic: &str, output: &str| Action {
        mnemonic: mnemonic.to_owned(),
        primary_output: output.to_owned(),
        start_micros: 1_000_000,
        duration_micros: 2_000_000,
        ..Action::default()
    };
    let profile = Profile {
        header: ProfileHeader {
            profile_start_ts: FIXTURE_START_MILLIS,
            ..ProfileHeader::default()
        },
        actions: vec![action("A", "bazel-out/cfg/bin/x.home"), action("B", "bazel-out/cfg/bin/x.jar")],
        with_primary_output: true,
        ..Profile::default()
    };
    let mut file =
        parse_span_file(span_file_text("content-module-packer", &[span("aa", "", "pack jar", 1_500_000, 100_000)]).as_bytes()).unwrap();
    file.relative = "bazel-out/cfg/bin/x.spans.json".to_owned();
    let (matches, misses) = join_spans(&profile, vec![file]);
    assert!(matches.is_empty());
    assert_eq!(misses.len(), 1);
    assert_eq!(misses[0].reason, REASON_AMBIGUOUS);
}
