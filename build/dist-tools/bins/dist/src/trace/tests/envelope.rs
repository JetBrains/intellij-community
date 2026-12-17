// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the per-span table, the action envelope and the sub-phases of Bazel.

use super::*;

/// The table per span has two duration columns, and the legend states what each is for.
#[test]
fn the_per_span_table_separates_total_from_self_time() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    // A root of 200 ms with one child of 150 ms: 50 ms of self time for the root, 150 ms for the child.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text(
            "collect packed jars",
            &[
                span("aa", "", "collect packed jars", 7_100_000, 200_000),
                span("bb", "aa", "collect platform jars", 7_110_000, 150_000),
            ],
        ),
    );
    let files = scan(dir);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!(matches.len(), 1);
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);
    let rows: HashMap<&str, &SpanRow> = summary.spans.iter().map(|row| (row.name.as_str(), row)).collect();
    assert_eq!(
        (rows["collect packed jars"].total_micros, rows["collect packed jars"].self_micros),
        (200_000, 50_000)
    );
    assert_eq!(
        (
            rows["collect platform jars"].total_micros,
            rows["collect platform jars"].self_micros
        ),
        (150_000, 150_000)
    );
    // In this fixture the two spans nest and do not overlap, so the self times add up to the duration of the root. That
    // is all that "additive over nesting" means.
    assert_eq!(summary.spans.iter().map(|row| row.self_micros).sum::<i64>(), 200_000);
    let rendered = rendered_summary(&summary);
    assert!(rendered.contains("self"));
    // Asserted as written, because this legend was wrong once.
    assert!(rendered.contains("neither column sums to the build"), "{rendered}");
    assert!(!rendered.contains("sums to the build once"), "{rendered}");
}

/// The envelope split: how much of the window of each action went before the first span of the tool and after its last.
/// The test also checks that the two numbers are those of the arithmetic.
#[test]
fn the_envelope_splits_pre_main_from_post_span() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    // `IntellijDevFragment` runs 1.0s to 6.0s and its root span 1.2s to 4.2s: 0.20s of pre-main, 1.80s of post-span.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/frag.jar.spans.json",
        span_file_text(
            "assemble distribution",
            &[
                span("aa", "", "assemble distribution", 1_200_000, 3_000_000),
                span("bb", "aa", "build plugins", 1_500_000, 2_000_000),
            ],
        ),
    );
    // `ContentModuleJar` runs 7.0s to 8.0s and its root span 7.1s to 7.3s: 0.10s and 0.70s.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text(
            "content-module-packer",
            &[span("cc", "", "pack content modules", 7_100_000, 200_000)],
        ),
    );
    // A file that no action of this profile produced. It must not reach one column below.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/stale.jar.spans.json",
        span_file_text(
            "assemble distribution",
            &[span("dd", "", "assemble distribution", 2_000_000, 900_000_000)],
        ),
    );
    let files = scan(dir);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!((matches.len(), misses.len()), (2, 1), "{misses:?}");
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);

    let envelope = |mnemonic: &str, action: i64, in_tool: i64, pre: i64, post: i64| EnvelopeRow {
        mnemonic: mnemonic.to_owned(),
        joined: 1,
        action_micros: action,
        in_tool_micros: in_tool,
        pre_main_micros: pre,
        post_span_micros: post,
        skewed: 0,
        phase_totals: PhaseTotals::default(),
    };
    assert_eq!(
        summary.envelope,
        [
            envelope("IntellijDevFragment", 5_000_000, 3_000_000, 200_000, 1_800_000),
            envelope("ContentModuleJar", 1_000_000, 200_000, 100_000, 700_000),
        ]
    );
    // Per action the three columns are the whole window, the one claim of the printed legend.
    for row in &summary.envelope {
        assert_eq!(row.pre_main_micros + row.in_tool_micros + row.post_span_micros, row.action_micros);
    }

    // Both actions are on the critical path. One is attributed by its progress message and one by its window. Each row
    // carries the envelope of that action and not of its mnemonic.
    let critical = |mnemonic: &str, target: &str, output: &str, on_path: i64, action: i64, in_tool: i64, pre, post| ActionEnvelopeRow {
        mnemonic: mnemonic.to_owned(),
        target: target.to_owned(),
        output: output.to_owned(),
        critical_path_micros: on_path,
        action_micros: action,
        in_tool_micros: in_tool,
        pre_main_micros: pre,
        post_span_micros: post,
        skewed: false,
        phases: ActionPhases::default(),
    };
    assert_eq!(
        summary.critical_path_envelope,
        [
            critical(
                "IntellijDevFragment",
                "//build:frag",
                "bazel-out/cfg/bin/build/frag.jar",
                5_000_000,
                5_000_000,
                3_000_000,
                200_000,
                1_800_000
            ),
            critical(
                "ContentModuleJar",
                "//build:mod",
                "bazel-out/cfg/bin/build/mod.jar",
                1_000_030,
                1_000_000,
                200_000,
                100_000,
                700_000
            ),
        ]
    );

    let rendered = rendered_summary(&summary);
    for expected in [
        "IntellijDevFragment 1 5.00s 0.20s 1.80s 3.00s 0",
        "ContentModuleJar 1 1.00s 0.10s 0.70s 0.20s 0",
        "5.00s 5.00s 0.20s 1.80s 3.00s IntellijDevFragment frag.jar",
        "1.00s 1.00s 0.10s 0.70s 0.20s ContentModuleJar mod.jar",
        "per action pre-main + in tool + post-span is exactly that action's wall clock",
        "summed per mnemonic they are totals over concurrent actions, so no column here sums to the build",
    ] {
        assert!(rendered.contains(expected), "the summary does not hold {expected:?}:\n{rendered}");
    }
}

/// A root span that starts before the action that ran it is two clocks that disagree, not negative work. The split
/// clamps it at zero and counts it in a column of its own.
#[test]
fn a_span_starting_before_its_action_is_clamped_and_counted() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    // The action runs 1.0s to 6.0s. The root span claims 0.9s to 3.9s, 0.1s ahead of it.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/frag.jar.spans.json",
        span_file_text(
            "assemble distribution",
            &[span("aa", "", "assemble distribution", 900_000, 3_000_000)],
        ),
    );
    let files = scan(dir);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!(
        matches.len(),
        1,
        "the slack no longer joins a span 0.1s ahead of its action: {misses:?}"
    );
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);
    assert_eq!(summary.envelope.len(), 1);
    let row = &summary.envelope[0];
    assert_eq!(row.pre_main_micros, 0, "clamped to 0");
    assert_eq!(row.skewed, 1);
    assert_eq!(row.post_span_micros, 2_100_000, "the far end of the window is not changed");
    // The consequence of the clamp: the one case where the three columns are not the window of the action.
    assert_ne!(row.pre_main_micros + row.in_tool_micros + row.post_span_micros, row.action_micros);
    assert!(summary.critical_path_envelope[0].skewed);
}

/// The real profile of the reference figures, cut down to the three actions that they concern. It is a slice of a real
/// `--noslim_profile` run: the header and each event are the objects that `bazel 9.1.0-jb_20260505_126` wrote.
const REAL_SANDBOXED_ACTIONS: &str = "sandboxed-actions.profile.json";

/// The in-tool figures of the reference run are root-span durations from span files, which are not in the fixture.
const TREE_IN_TOOL_MICROS: i64 = 2_866_488;
const REST_IN_TOOL_MICROS: i64 = 7_629_063;

/// The four sub-phases of real sandboxed actions, from a real profile. The figures are what Bazel recorded. The test
/// checks only that they go to the right action, not rounded, shifted or summed with a neighbor.
#[test]
fn sub_phases_of_real_sandboxed_actions() {
    let parsed = read_profile(&testdata(REAL_SANDBOXED_ACTIONS)).unwrap();
    assert_eq!(parsed.actions.len(), 3);
    let by_mnemonic: HashMap<&str, &Action> = parsed.actions.iter().map(|action| (action.mnemonic.as_str(), action)).collect();

    // Two of the three ran on one thread: `IntellijDevPluginsAir` right after `IntellijProjectModelTree`. The
    // `action.prepare` of `IntellijDevPluginsAir`, 16 176 us, is 49 ms after the window of the other closes.
    for (mnemonic, prepare, input_staging, subprocess, hashing) in [
        ("IntellijProjectModelTree", 7_627_067, 1_461_051, 3_444_441, 1_089_806),
        ("IntellijDevPluginsRest", 1_054_385, 3_765_400, 8_124_519, 251_923),
        ("IntellijDevPluginsAir", 16_176, 3_497_886, 6_301_588, 12_660),
    ] {
        let action = by_mnemonic[mnemonic];
        for (phase, got, want) in [
            (PREPARE_PHASE, action.prepare, prepare),
            (INPUT_STAGING_PHASE, action.input_staging, input_staging),
            (SUBPROCESS_PHASE, action.subprocess, subprocess),
            (CHECK_OUTPUTS_PHASE, action.check_outputs, hashing),
        ] {
            assert_eq!(got, PhaseMicros::measured(want), "{mnemonic} {phase}");
        }
    }

    // The one derived column over the same real inputs: the child process minus the work that the tool reported. decision
    // 2026-08-25-shrink-the-declaration-do-not-stop-the-checking quotes these two figures as the JVM launch.
    for (mnemonic, in_tool, launch) in [
        ("IntellijProjectModelTree", TREE_IN_TOOL_MICROS, 577_953),
        ("IntellijDevPluginsRest", REST_IN_TOOL_MICROS, 495_456),
    ] {
        assert_eq!(
            jvm_launch(by_mnemonic[mnemonic].subprocess, in_tool),
            PhaseMicros::measured(launch),
            "{mnemonic}"
        );
    }

    // The report shows `sandbox.createFileSystem` and not its child, because on all three actions the child is over
    // 99 % of the parent. The check is on the fixture, to keep the reason of a design decision true.
    let (mut parents, mut children) = (0, 0);
    for event in sub_phase_events(&testdata(REAL_SANDBOXED_ACTIONS)) {
        match event.name.as_str() {
            INPUT_STAGING_PHASE => parents += event.duration_micros,
            "sandbox.filterInputsAndDirsToCreate" => children += event.duration_micros,
            _ => {}
        }
    }
    assert!(
        parents != 0 && children * 1000 / parents >= 995,
        "sandbox.filterInputsAndDirsToCreate is {children} of {parents} us; the parent-only column needs a review"
    );
}

/// Reads the `general information` events of a profile again without the reader. So a claim about the content of a
/// fixture cannot become true through the code that reads it.
fn sub_phase_events(file: &Path) -> Vec<PhaseEvent> {
    let document: Value = serde_json::from_slice(&fs::read(file).unwrap()).unwrap();
    document["traceEvents"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|event| event["cat"] == SUB_PHASE_CATEGORY)
        .map(|event| PhaseEvent {
            name: event["name"].as_str().unwrap_or_default().to_owned(),
            thread_id: event["tid"].as_i64().unwrap_or_default(),
            start_micros: event["ts"].as_f64().unwrap_or_default() as i64,
            duration_micros: event["dur"].as_f64().unwrap_or_default() as i64,
        })
        .collect()
}

/// The two actions of `craft_profile`, with the own sub-phase events of Bazel inside them.
///
/// `IntellijDevFragment` ran sandboxed and has all four. `ContentModuleJar` ran under the `local` strategy, so Bazel wrote
/// no `subprocess.run` and no sandbox phase for it, and its `action.prepare` really took 0 us. A reader must be able to
/// tell apart one phase that cost nothing and two that the profile never named.
fn craft_phased_profile(dir: &Path, start_millis: i64) -> PathBuf {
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
    {{"cat": "action processing", "name": "IntellijDevFragment build/frag.jar", "ph": "X", "ts": 1000000,
     "dur": 5000000, "pid": 1, "out": "bazel-out/cfg/bin/build/frag.jar",
     "args": {{"target": "//build:frag", "mnemonic": "IntellijDevFragment"}}, "tid": 52885}},
    {{"cat": "general information", "name": "action.prepare", "ph": "X", "ts": 1000000, "dur": 500000,
     "pid": 1, "tid": 52885}},
    {{"cat": "general information", "name": "sandbox.createFileSystem", "ph": "X", "ts": 1600000, "dur": 300000,
     "pid": 1, "tid": 52885}},
    {{"cat": "general information", "name": "sandbox.filterInputsAndDirsToCreate", "ph": "X", "ts": 1610000,
     "dur": 290000, "pid": 1, "tid": 52885}},
    {{"cat": "general information", "name": "subprocess.run", "ph": "X", "ts": 1950000, "dur": 3250000,
     "pid": 1, "tid": 52885}},
    {{"cat": "general information", "name": "checkOutputs", "ph": "X", "ts": 5300000, "dur": 600000,
     "pid": 1, "tid": 52885}},
    {{"cat": "action dependency checking", "name": "checkOutputs", "ph": "X", "ts": 5000000, "dur": 40000,
     "pid": 1, "tid": 52885}},
    {{"cat": "action processing", "name": "ContentModuleJar build/mod.jar", "ph": "X", "ts": 7000000,
     "dur": 1000000, "pid": 1, "out": "bazel-out/cfg/bin/build/mod.jar",
     "args": {{"target": "//build:mod", "mnemonic": "ContentModuleJar"}}, "tid": 52886}},
    {{"cat": "general information", "name": "action.prepare", "ph": "X", "ts": 7000000, "dur": 0,
     "pid": 1, "tid": 52886}},
    {{"cat": "general information", "name": "checkOutputs", "ph": "X", "ts": 7800000, "dur": 50000,
     "pid": 1, "tid": 52886}},
    {{"cat": "general information", "name": "checkOutputs", "ph": "X", "ts": 9000000, "dur": 111111,
     "pid": 1, "tid": 52886}},
    {{"cat": "critical path component", "name": "action 'IntellijDevFragment build/frag.jar'", "ph": "X",
     "ts": 1000000, "dur": 5000000, "pid": 1, "args": {{"tid": 51789}}, "tid": 0}},
    {{"cat": "critical path component", "name": "runfiles for //build:mod", "ph": "X", "ts": 6999980,
     "dur": 1000030, "pid": 1, "args": {{"tid": 51789}}, "tid": 0}}
  ]
}}
"#
    );
    let file = dir.join("command.profile.json");
    write_file(&file, text);
    file
}

/// The four sub-phase columns, and the three ways in which a figure can be absent and not zero.
#[test]
fn the_envelope_carries_the_own_sub_phases_of_bazel() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_phased_profile(dir, FIXTURE_START_MILLIS)).unwrap();
    // The sandboxed action: `subprocess.run` runs 1.95s to 5.20s, and the root span runs 2.0s to 5.0s in it. So 0.25s
    // went on the JVM start, its class loading and its shutdown.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/frag.jar.spans.json",
        span_file_text(
            "assemble distribution",
            &[span("aa", "", "assemble distribution", 2_000_000, 3_000_000)],
        ),
    );
    // The local one: 7.1s to 7.3s, in an action that ran 7.0s to 8.0s.
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/mod.spans.json",
        span_file_text(
            "content-module-packer",
            &[span("cc", "", "pack content modules", 7_100_000, 200_000)],
        ),
    );
    let files = scan(dir);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!((matches.len(), misses.len()), (2, 0), "{misses:?}");
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);

    let measured = |micros| PhaseTotal { micros, actions: 1 };
    let want_totals = HashMap::from([
        // All four measured. `checkOutputs` is 0.60s and not 0.64s: the event of the same name in
        // `action dependency checking` is another category and not this phase.
        (
            "IntellijDevFragment",
            PhaseTotals {
                prepare: measured(500_000),
                input_staging: measured(300_000),
                jvm_launch: measured(250_000),
                check_outputs: measured(600_000),
            },
        ),
        // A prepare that really took 0 us, beside a staging and a JVM launch that the profile never named. And 0.05s of
        // hashing, not 0.16s: the second `checkOutputs` on that thread is outside each action window and is dropped.
        (
            "ContentModuleJar",
            PhaseTotals {
                prepare: PhaseTotal { micros: 0, actions: 1 },
                check_outputs: measured(50_000),
                ..PhaseTotals::default()
            },
        ),
    ]);
    for row in &summary.envelope {
        assert_eq!(row.phase_totals, want_totals[row.mnemonic.as_str()], "{}", row.mnemonic);
        // The flat columns are not changed.
        assert_eq!(row.pre_main_micros + row.in_tool_micros + row.post_span_micros, row.action_micros);
    }

    let want_phases = HashMap::from([
        (
            "IntellijDevFragment",
            ActionPhases {
                prepare: PhaseMicros::measured(500_000),
                input_staging: PhaseMicros::measured(300_000),
                jvm_launch: PhaseMicros::measured(250_000),
                check_outputs: PhaseMicros::measured(600_000),
            },
        ),
        (
            "ContentModuleJar",
            ActionPhases {
                prepare: PhaseMicros::measured(0),
                check_outputs: PhaseMicros::measured(50_000),
                ..ActionPhases::default()
            },
        ),
    ]);
    assert_eq!(summary.critical_path_envelope.len(), 2);
    for row in &summary.critical_path_envelope {
        assert_eq!(row.phases, want_phases[row.mnemonic.as_str()], "{}", row.mnemonic);
    }

    let rendered = rendered_summary(&summary);
    for expected in [
        // The dashes are in the assertion on purpose: an unmeasured phase printed as `0.00s` is the regression that
        // this pair of types prevents.
        "IntellijDevFragment 0.50s 0.30s 0.25s 0.60s",
        "ContentModuleJar 0.00s - - 0.05s",
        "0.50s 0.30s 0.25s 0.60s IntellijDevFragment frag.jar",
        "0.00s - - 0.05s ContentModuleJar mod.jar",
        "prepare is action.prepare (deleting the previous outputs)",
        "staging is sandbox.createFileSystem (the input tree), both inside pre-main",
        "hashing is checkOutputs, inside post-span",
        "jvm+class is subprocess.run minus the tool's own span, so it straddles the two",
        "a `-` is a phase this profile did not carry, never a phase that cost nothing",
    ] {
        assert!(rendered.contains(expected), "the summary does not hold {expected:?}:\n{rendered}");
    }
}

/// `--slim_profile` is the default of Bazel, and it drops each sub-phase event. The four columns must then not say
/// `0.00s` four times.
#[test]
fn a_slim_profile_leaves_the_sub_phase_columns_unmeasured() {
    let dir = TempDir::new();
    let dir = dir.path();
    let parsed = read_profile(&craft_profile(dir, FIXTURE_START_MILLIS, true, true)).unwrap();
    write_span_file(
        dir,
        "bazel-out/cfg/bin/build/frag.jar.spans.json",
        span_file_text(
            "assemble distribution",
            &[span("aa", "", "assemble distribution", 1_200_000, 3_000_000)],
        ),
    );
    let files = scan(dir);
    let found = files.len();
    let (matches, misses) = join_spans(&parsed, files);
    assert_eq!(matches.len(), 1, "{misses:?}");
    let summary = summarize(&parsed, &matches, misses, "bazel-out", found);
    assert_eq!(summary.envelope.len(), 1);
    assert_eq!(summary.envelope[0].phase_totals, PhaseTotals::default());
    assert_eq!(summary.critical_path_envelope[0].phases, ActionPhases::default());
    // The flat columns are not changed.
    assert_eq!(
        (summary.envelope[0].pre_main_micros, summary.envelope[0].post_span_micros),
        (200_000, 1_800_000)
    );
    let rendered = rendered_summary(&summary);
    assert!(
        rendered.contains("the profile carries none of Bazel's own sub-phase events")
            && rendered.contains("re-run the measuring build with --noslim_profile"),
        "{rendered}"
    );
    // Not a table of dashes, and not a table of zeros either.
    assert!(!rendered.contains("inside that envelope, from Bazel's own phases"), "{rendered}");
}

/// The two ways in which the one derived column refuses a figure. Both are a subtraction of two halves that do not
/// describe the same interval.
#[test]
fn the_jvm_launch_is_refused_rather_than_guessed() {
    assert!(!jvm_launch(PhaseMicros::default(), 3_000_000).measured);
    // A tool whose own span outlasts the process that ran it.
    assert!(!jvm_launch(PhaseMicros::measured(1_000_000), 1_200_000).measured);
    assert_eq!(jvm_launch(PhaseMicros::measured(1_200_000), 1_200_000), PhaseMicros::measured(0));
}
