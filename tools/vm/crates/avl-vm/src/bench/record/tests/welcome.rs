//! The welcome spans, the span ends, the gate, the report of a modal run and the name of a run directory.

use pretty_assertions::assert_eq;

use super::*;

/// The span ends of a run, see [`super::span_end`], by metric.
fn ends(record: &RunRecord) -> BTreeMap<&str, f64> {
    record
        .metrics
        .iter()
        .filter(|(metric, _)| metric.ends_with(" end"))
        .map(|(metric, value)| (metric.as_str(), *value))
        .collect()
}

/// A welcome span, a feature span of the right tab and a modal span are each the sum of the spans of their name, as
/// the perf test of the welcome screen sums them. A name that repeats is a note. A helper twin never counts.
#[test]
fn a_welcome_span_metric_is_the_sum_of_its_spans_and_a_repeated_name_is_a_note() {
    let (_dir, session) = fixture_session();
    let run = session.join("non-modal-run-01");
    append_spans(
        &run,
        &[
            ("welcome right tab creating", 2400, 10),
            ("welcome right tab creating: scheduled", 2399, 1),
            ("welcome right tab body: createContent trial.started.banner", 2500, 2),
            ("welcome right tab body: createContent whats.new", 2510, 5),
            ("welcome right tab body: createContent whats.new: scheduled", 2509, 1),
            ("welcome frame creating", 2600, 30),
            ("welcome frame creating", 2700, 20),
        ],
    );
    let record = collect(&run, &id(Arm::NON_MODAL), LaunchFacts::default());
    assert_eq!(record.reason, None);
    let metric = |name: &str| record.metrics.get(name).copied();
    assert_eq!(
        metric("welcome right tab creating"),
        Some(33.7),
        "23.7 ms of the fixture span and 10 ms"
    );
    assert_eq!(metric("welcome right tab body: createContent trial.started.banner"), Some(2.1));
    assert_eq!(metric("welcome right tab body: createContent whats.new"), Some(5.0));
    assert_eq!(metric("welcome frame creating"), Some(50.0));
    assert_eq!(metric("welcome left panel creating"), Some(73.2), "a span of one occurrence");
    assert!(
        !record.metrics.keys().any(|metric| metric.ends_with(": scheduled")),
        "{:?}",
        record.metrics.keys()
    );
    assert_eq!(
        record.notes,
        [
            r#"opentelemetry.json has 2 "welcome right tab creating" spans; the metric is their sum"#,
            r#"opentelemetry.json has 2 "welcome frame creating" spans; the metric is their sum"#,
            r#"opentelemetry.json has 2 "welcome right tab body: createContent trial.started.banner" spans; the metric is their sum"#,
            WHOLE_RUN_NOTE,
        ]
    );
}

/// The end of the first span of each name of the end list is a metric in ms from the process start, the clock of the
/// anchors. A span that the run lacks gives none, and a platform span keeps the duration of its first span. The
/// report gives `jvm.loadingTime`.
#[test]
fn the_span_ends_are_metrics_on_the_clock_of_the_anchors() {
    let (_dir, session) = fixture_session();
    let run = session.join("non-modal-run-01");
    append_spans(&run, &[("restoreEditors", 6000, 50), ("welcome frame creating", 2600, 30)]);
    let record = collect(&run, &id(Arm::NON_MODAL), LaunchFacts::default());
    assert_eq!(record.reason, None);
    assert_eq!(record.notes, [WHOLE_RUN_NOTE], "a platform span that repeats is no sum");
    assert_eq!(
        ends(&record),
        BTreeMap::from([
            ("app initialization end", 1225.7),
            ("welcome screen project opening end", 2533.0),
            ("toolwindow creating end", 2294.7),
            ("welcome left panel creating end", 2713.8),
            ("restoreEditors end", 2226.6),
            ("welcome frame creating end", 2630.0),
        ])
    );
    assert_eq!(record.metrics.get("restoreEditors"), Some(&210.7), "the first span");
    assert_eq!(record.metrics.get(JVM_LOADING_TIME), Some(&358.0));
}

/// Without a trace, the report items give the sums and the ends. An item starts in ms from the process start, the
/// clock of the anchors.
#[test]
fn a_run_without_a_trace_takes_the_sums_and_the_ends_from_the_report() {
    let (_dir, session) = fixture_session();
    let run = session.join("project-run-01");
    std::fs::remove_file(run.join("opentelemetry.json")).expect("a removal");
    let path = run.join("startup-stats.json");
    let mut report: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&path).expect("a report")).expect("a report");
    let items = report["items"].as_array_mut().expect("the items");
    for (start, duration) in [(1300, 40), (1400, 2)] {
        items.push(serde_json::json!({"n": "welcome frame creating", "s": start, "d": duration, "t": "edt"}));
    }
    std::fs::write(&path, report.to_string()).expect("a report");
    let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(record.reason, None);
    assert_eq!(
        ends(&record),
        BTreeMap::from([
            ("app initialization end", 1225.0),
            ("toolwindow creating end", 2294.0),
            ("restoreEditors end", 2225.0),
            ("welcome frame creating end", 1340.0),
        ])
    );
    assert_eq!(record.metrics.get("welcome frame creating"), Some(&42.0));
    assert_eq!(
        record.notes,
        [
            "no fus.jsonl",
            "no opentelemetry.json",
            r#"startup-stats.json has 2 "welcome frame creating" spans; the metric is their sum"#,
        ]
    );
}

#[test]
fn a_non_modal_run_passes_the_gate_and_has_the_welcome_spans() {
    let (_dir, session) = fixture_session();
    let record = collect(&session.join("non-modal-run-01"), &id(Arm::NON_MODAL), LaunchFacts::default());
    assert_eq!(record.reason, None);
    assert!(record.valid);
    for metric in [
        WELCOME_BECAME_VISIBLE,
        "frameBecameInteractive",
        "totalDuration",
        "classLoading.requests",
        "pluginClasses",
        "ProjectManager.openAsync",
        "welcome screen painted",
        "welcome left toolbar first fill",
        "welcome right tab body: createContent trial.started.banner",
    ] {
        assert!(record.metrics.contains_key(metric), "{metric}: {:?}", record.metrics.keys());
    }
    assert!(!record.metrics.keys().any(|metric| metric.ends_with(": scheduled")));
    assert!(record.edt_samples.is_some_and(|samples| samples > 0));
    assert_eq!(record.metrics.get("classLoading.count"), None, "the report key is a request count");
    assert!(!record.triggers.is_empty(), "the profile gives the class-loading triggers");
    assert!(
        record.define_share.is_some_and(|share| share > 0.0 && share < 1.0),
        "{:?}",
        record.define_share
    );
}

/// A modal run reads the start-up report that the IDE writes at the exit. A start without a project ends no start-up,
/// so a negative or a missing totalDuration is a note and no metric, and the other report metrics stay. The trace starts
/// with `bootstrap`, so the spans of the welcome frame and their ends are on the clock of the anchors.
#[test]
fn a_modal_run_reads_the_report_of_its_exit() {
    let (_dir, session) = fixture_session();
    let run = session.join("modal-run-01");
    let record = collect(&run, &id(Arm::MODAL), LaunchFacts::default());
    assert!(record.valid, "{:?}", record.reason);
    assert_eq!(
        record.notes,
        ["startup-stats.json has a negative totalDuration, as a start without a project writes it, so the run has none"]
    );
    let metric = |name: &str| record.metrics.get(name).copied();
    assert_eq!(metric(TOTAL_DURATION), None);
    for (name, value) in [
        (JVM_LOADING_TIME, 352.0),
        ("classLoading.time", 5240.0),
        ("classLoading.edtTime", 26.0),
        ("bootstrap", 44.1),
        ("app initialization", 940.2),
        ("welcome frame EDT waiting", 21.3),
        ("welcome frame creating", 612.4),
        ("welcome frame showing", 466.7),
        ("app initialized callback end", 1254.4),
        ("welcome frame creating end", 1863.0),
        ("classes.named@welcomeBecameVisible", 25.0),
        ("classes.named@quit", 27.0),
    ] {
        assert_eq!(metric(name), Some(value), "{name}");
    }
    assert!(
        !record.metrics.contains_key("ProjectManager.openAsync"),
        "a start without a project has no project span"
    );

    let path = run.join("startup-stats.json");
    let mut report: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&path).expect("a report")).expect("a report");
    report.as_object_mut().expect("an object").remove("totalDuration");
    std::fs::write(&path, report.to_string()).expect("a report");
    let record = collect(&run, &id(Arm::MODAL), LaunchFacts::default());
    assert_eq!(record.notes, ["startup-stats.json has no totalDuration"]);
    assert_eq!(record.metrics.get(JVM_LOADING_TIME), Some(&352.0));

    std::fs::remove_file(&path).expect("a removal");
    std::fs::remove_file(run.join("class-load.log")).expect("a removal");
    let record = collect(&run, &id(Arm::MODAL), LaunchFacts::default());
    assert!(record.valid, "{:?}", record.reason);
    assert_eq!(record.notes, ["no startup-stats.json", "no class-load.log"]);
    assert_eq!(record.metrics.get("pluginClasses"), Some(&157.0));
    assert_eq!(
        record.class_maps.classes_by_plugin.values().sum::<u64>(),
        157,
        "the plugin log alone gives the map"
    );
}

#[test]
fn the_gate_names_what_is_missing() {
    let (_dir, session) = fixture_session();
    let non_modal = session.join("non-modal-run-01");
    let record = collect(&non_modal, &id(Arm::MODAL), LaunchFacts::default());
    assert_eq!(
        record.reason.as_deref(),
        Some("welcome.screen.became.visible has is_modal=false, and the modal arm expects is_modal=true")
    );
    assert!(record.metrics.is_empty(), "a failed run reports no number");

    std::fs::write(non_modal.join("log/idea.log"), "nothing\n").expect("a log");
    let record = collect(&non_modal, &id(Arm::NON_MODAL), LaunchFacts::default());
    assert_eq!(
        record.reason.as_deref(),
        Some("log/idea.log has no line \"Opened the welcome screen project\"")
    );

    let failure = LaunchFacts {
        failure: Some("no welcome.screen.became.visible within 180 s".to_owned()),
        ..LaunchFacts::default()
    };
    let record = collect(&session.join("modal-run-01"), &id(Arm::MODAL), failure);
    assert_eq!(record.reason.as_deref(), Some("no welcome.screen.became.visible within 180 s"));

    std::fs::remove_file(session.join("modal-run-01/fus.jsonl")).expect("a removal");
    let record = collect(&session.join("modal-run-01"), &id(Arm::MODAL), LaunchFacts::default());
    assert_eq!(record.reason.as_deref(), Some("no fus.jsonl"));
}

#[test]
fn a_truncated_trace_is_a_note_and_an_unknown_report_is_a_failure() {
    let (_dir, session) = fixture_session();
    let run = session.join("non-modal-run-01");
    let trace = std::fs::read_to_string(run.join("opentelemetry.json")).expect("a trace");
    std::fs::write(run.join("opentelemetry.json"), &trace[..trace.len() / 2]).expect("a trace");
    let record = collect(&run, &id(Arm::NON_MODAL), LaunchFacts::default());
    assert!(record.valid, "{:?}", record.reason);
    assert!(
        record
            .notes
            .contains(&"opentelemetry.json is truncated; the reader closed it".to_owned())
    );

    let report = std::fs::read_to_string(run.join("startup-stats.json")).expect("a report");
    std::fs::write(run.join("startup-stats.json"), report.replace("\"38\"", "\"40\"")).expect("a report");
    let record = collect(&run, &id(Arm::NON_MODAL), LaunchFacts::default());
    assert_eq!(
        record.reason.as_deref(),
        Some("startup-stats.json: version 40 is not supported, only 38")
    );
}

#[test]
fn a_run_directory_name_round_trips() {
    for name in [
        "modal-prime",
        "non-modal-run-07",
        "open-project-run-12",
        "project-prime",
        "open-project-prime",
        "empty-editor-prime",
        "empty-editor-run-02",
        "project-without-com.intellij.air-prime",
        "empty-editor-without-com.intellij.air-run-03",
        "non-modal-without-Lombook Plugin-run-01",
    ] {
        assert_eq!(RunId::parse(name).map(|id| id.dir_name()).as_deref(), Some(name));
    }
    assert_eq!(
        RunId::parse("project-without-com.intellij.air-run-03").map(|id| id.arm),
        Some(Arm::PROJECT.without("com.intellij.air"))
    );
    for name in [
        "template",
        "modal-run-00",
        "sideways-run-01",
        "modal-run-x",
        "project-without--run-01",
        "project-sandbox",
    ] {
        assert_eq!(RunId::parse(name), None, "{name}");
    }
}
